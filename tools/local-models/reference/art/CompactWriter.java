import java.io.IOException;
import java.math.BigInteger;
import java.util.Arrays;
import javax.crypto.Mac;

/** Interval generation shared by frozen vectors and fresh public trials. */
final class CompactWriter {
    static final class EarlyStop extends IllegalArgumentException {}
    static final class IncompleteSections extends IllegalArgumentException {}
    enum Limit { SECTIONS, ANSWER_TOKENS, PREDICTIONS, BLOCK_STEPS, TAIL_TOKENS }
    static final class Capacity extends RuntimeException {
        final Limit limit;
        Capacity(Limit limit) { this.limit = limit; }
    }
    private final PublicPredictor model;
    private final boolean botanical;
    final PublicPredictor.Section[] sections = new PublicPredictor.Section[8];
    private final StringBuilder document = new StringBuilder();
    private String prefix, context, reply;
    private int current = -1, completed = -1, count;
    int predictions;
    int budget = 8 * 513;
    boolean cancelAfterFirst;
    java.util.function.BiConsumer<Integer, int[][]> observeRow;
    private Evidence[] evidence;

    // Sender-local only. Keep unpermuted rows and their exact public token path until verification.
    private static final class Evidence {
        final int[][][] rows = new int[512][][];
        final int[] tokens = new int[512];
        int length;
        boolean stopped;
    }

    void retainRows() {
        check(current < 0);
        evidence = new Evidence[sections.length];
        Arrays.setAll(evidence, i -> new Evidence());
    }

    byte[] verifyVisible(String carrier, byte[] profile, String phrase) throws Exception {
        String[] text = carrier.split("\n\n(?=## )", -1);
        check(evidence != null && text.length == sections.length);
        PublicPredictor.Section[] parsed = new PublicPredictor.Section[text.length];
        for (int i = 0; i < parsed.length; ++i) {
            Evidence path = evidence[i];
            PublicPredictor.Section part = model.parse(text[i]);
            check(part.opening.equals(sections[i].opening) && Arrays.equals(part.prefix, sections[i].prefix));
            check(part.body.length == path.length);
            for (int step = 0; step < path.length; ++step) {
                check(part.body[step] == path.tokens[step]);
                part.rows[step] = path.rows[step];
                part.tailTokens[step] = model.continuation(part.rows[step]);
            }
            // Only a real stop may advance early. A boundary without a prediction must
            // follow from the completed block or token budget, never an assumed EOS.
            if (!path.stopped) part.rows[path.length] = new int[0][];
            parsed[i] = part;
        }
        evidence = null;
        return new CompactIntervals(parsed).receive(profile, phrase);
    }

    private static void check(boolean condition) { PublicPredictor.require(condition); }

    CompactWriter(PublicPredictor model, boolean botanical, String[] openings) throws IOException {
        this.model = model;
        this.botanical = botanical;
        check(openings.length == sections.length);
        for (int i=0; i<sections.length; i++) {
            int[] front = PublicPredictor.ids(model.tokenize(openings[i] + "\n\n"));
            sections[i] = new PublicPredictor.Section(openings[i], front, new int[0]);
        }
    }

    private boolean sentenceEnd() {
        return !reply.isEmpty() && ".!?。！？".indexOf(reply.charAt(reply.length()-1)) >= 0;
    }

    private void advance() throws IOException {
        if (++current >= sections.length) throw new Capacity(Limit.SECTIONS);
        if (current != 0) document.append("\n\n");
        PublicPredictor.Section part = sections[current];
        String front = part.opening + "\n\n";
        document.append(front);
        prefix = model.tokenize(front);
        context = model.header(part, botanical);
        reply = "";
        count = 0;
    }

    private int[][] predict() throws IOException {
        if (cancelAfterFirst && predictions > 0) throw new java.util.concurrent.CancellationException();
        if (count >= 512) throw new Capacity(Limit.ANSWER_TOKENS);
        if (++predictions > budget) throw new Capacity(Limit.PREDICTIONS);
        int[][] row = model.predict(sections[current], botanical, context, reply, prefix);
        if (row != null && observeRow != null) observeRow.accept(current, row);
        if (evidence != null) {
            if (row == null) evidence[current].stopped = true;
            // reorder moves pairs without changing their values.
            else evidence[current].rows[count] = row.clone();
        }
        return row;
    }

    private int[][] next() throws IOException {
        if (!Rules.SECTIONED && (current <= completed || count >= 448) && sentenceEnd()) advance();
        int[][] row = predict();
        if (row == null) {
            if (!sentenceEnd()) throw new EarlyStop();
            advance();
            row = predict();
        }
        if (row == null) throw new EarlyStop();
        return row;
    }

    private void append(int token) throws IOException {
        check(token >= 0);
        String fragment = model.piece(token);
        check(!fragment.isEmpty());
        reply += fragment;
        document.append(fragment);
        prefix += " " + token;
        context += " " + token;
        if (evidence != null) {
            evidence[current].tokens[count] = token;
            evidence[current].length++;
        }
        count++;
    }

    private static void reorder(int[][] row, Mac hmac, int layer, int index) {
        if (hmac == null) return;
        byte[][] ranks = new byte[row.length][];
        for (int i=0; i<row.length; i++) {
            int[] pair = row[i];
            byte[] rank = CompactIntervals.order(hmac, layer, index, pair[0]);
            int at = i;
            while (at > 0 && CompactIntervals.earlier(rank, pair[0], ranks[at-1], row[at-1][0])) {
                ranks[at] = ranks[at-1];
                row[at] = row[at-1];
                --at;
            }
            ranks[at] = rank;
            row[at] = pair;
        }
    }

    // Keep the public block midpoint and both interval bounds in the same integer units.
    private void block(byte[] data, Mac hmac, int layer) throws IOException {
        int bits = data.length * 8;
        BigInteger target = new BigInteger(1, data);
        BigInteger point = target.shiftLeft(1).add(BigInteger.ONE);
        BigInteger low = BigInteger.ZERO, width = BigInteger.ONE.shiftLeft(bits+1);
        for (int index=0; index<2048; index++) {
            int[][] row = next();
            reorder(row, hmac, layer, index);
            point = point.shiftLeft(16);
            low = low.shiftLeft(16);
            // Check the full value before narrowing on Android releases without intValueExact().
            BigInteger offset = point.subtract(low);
            check(offset.signum() >= 0 && offset.compareTo(width.shiftLeft(16)) < 0);
            int slot = offset.divide(width).intValue();
            int start = 0;
            for (int[] pair : row) {
                if (slot < start + pair[1]) {
                    append(pair[0]);
                    low = low.add(width.multiply(BigInteger.valueOf(start)));
                    width = width.multiply(BigInteger.valueOf(pair[1]));
                    break;
                }
                start += pair[1];
            }
            int shift = (index + 1)*16 + 1;
            check(low.compareTo(point) <= 0 && low.add(width).compareTo(point) > 0);
            if (low.shiftRight(shift).equals(target) &&
                    low.add(width).subtract(BigInteger.ONE).shiftRight(shift).equals(target)) return;
        }
        throw new Capacity(Limit.BLOCK_STEPS);
    }

    byte[] generate(byte[] salt, byte[] wire, Mac mapping) throws Exception {
        advance();
        block(salt, null, 0);
        block(new byte[]{(byte)wire.length}, mapping, 1);
        int offset = 0;
        for (int i=0; i<sections.length; ++i) {
            int end = offset + CompactIntervals.partLength(i, wire.length);
            block(Arrays.copyOfRange(wire, offset, end), mapping, i+2);
            offset = end;
            completed = i;
            // A model stop at a complete sentence may have moved the unfinished
            // block forward. Pay off that remainder before closing this section.
            if (Rules.SECTIONED && current == i && i + 1 < sections.length) {
                finishSentence();
                advance();
            }
        }
        check(offset == wire.length);
        if (current != sections.length - 1) throw new IncompleteSections();
        finishSentence();
        return PublicPredictor.bytes(document.toString());
    }

    private void finishSentence() throws IOException {
        int start = count;
        while (!sentenceEnd()) {
            if (count - start >= 64) throw new Capacity(Limit.TAIL_TOKENS);
            int[][] row = predict();
            if (row == null) throw new EarlyStop();
            int token = model.continuation(row);
            if (token < 0) throw new PublicPredictor.NoChoices();
            append(token);
        }
    }
}

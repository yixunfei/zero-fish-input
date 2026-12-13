import java.io.IOException;
import java.math.BigInteger;
import java.util.Arrays;
import javax.crypto.Mac;

/** ART regeneration of two fixed public test vectors. No message, prompt or credential arguments. */
public final class PublicSender {
    private final PublicPredictor model;
    private final boolean botanical;
    private final PublicPredictor.Section[] sections = new PublicPredictor.Section[8];
    private final StringBuilder document = new StringBuilder();
    private String prefix, context, reply;
    private int current = -1, completed = -1, count, predictions;

    private static void check(boolean condition) { PublicPredictor.require(condition); }

    private PublicSender(PublicPredictor model, boolean botanical, String[] openings) throws IOException {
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
        check(++current < sections.length);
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
        check(count < 512 && ++predictions <= 8 * 513);
        return model.predict(sections[current], botanical, context, reply, prefix);
    }

    private int[][] next() throws IOException {
        if ((current <= completed || count >= 448) && sentenceEnd()) advance();
        int[][] row = predict();
        if (row == null) {
            check(sentenceEnd());
            advance();
            row = predict();
        }
        check(row != null);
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
        count++;
    }

    private static void reorder(int[][] row, Mac hmac, int layer, int index) {
        if (hmac == null) return;
        byte[][] ranks = new byte[row.length][];
        for (int i=0; i<row.length; i++) {
            int[] pair = row[i];
            byte[] rank = PublicIntervals.order(hmac, layer, index, pair[0]);
            int at = i;
            while (at > 0 && PublicIntervals.earlier(rank, pair[0], ranks[at-1], row[at-1][0])) {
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
        throw new IllegalArgumentException("Public block limit");
    }

    private byte[] generate(byte[] salt, byte[] wire) throws Exception {
        Mac mapping = new PublicIntervals(sections).publicMapping(botanical, salt, wire,
                botanical ? Inputs.BOTANICAL_ENVELOPE : Inputs.DRAWING_ENVELOPE, Inputs.PAYLOAD);
        advance();
        block(salt, null, 0);
        block(new byte[]{(byte)wire.length}, mapping, 1);
        int offset = 0;
        for (int i=0; i<sections.length; ++i) {
            int end = offset + PublicIntervals.partLength(i, wire.length);
            block(Arrays.copyOfRange(wire, offset, end), mapping, i+2);
            offset = end;
            completed = i;
        }
        check(offset == wire.length && current == sections.length - 1);
        int start = count;
        while (!sentenceEnd()) {
            check(count - start < 64);
            int[][] row = predict();
            check(row != null);
            append(model.continuation(row));
        }
        byte[] result = PublicPredictor.bytes(document.toString());
        check(predictions == (botanical ? 451 : 402));
        check(PublicPredictor.hex(PublicReceiver.sha(result)).equals(
                botanical ? Rules.BOTANICAL_CARRIER : Rules.DRAWING_CARRIER));
        return result;
    }

    public static void main(String[] args) {
        try {
            check(args.length == 1 && (args[0].equals("drawing") || args[0].equals("botanical")));
            boolean botanical = args[0].equals("botanical");
            PublicReceiver.checkModel();
            byte[] result;
            try (PublicPredictor model = new PublicPredictor()) {
                PublicSender sender = new PublicSender(model, botanical,
                        botanical ? Inputs.BOTANICAL : Inputs.DRAWING);
                result = sender.generate(PublicPredictor.unhex(botanical ? Inputs.BOTANICAL_SALT : Inputs.DRAWING_SALT),
                        PublicPredictor.unhex(botanical ? Inputs.BOTANICAL_WIRE : Inputs.DRAWING_WIRE));
            }
            // ADB may translate embedded newlines on Windows. Keep the public bytes exact.
            System.out.println(PublicPredictor.hex(result));
        } catch (Throwable failure) {
            System.err.println("Rejected public generation " + failure.getClass().getSimpleName());
            System.exit(1);
        }
    }
}

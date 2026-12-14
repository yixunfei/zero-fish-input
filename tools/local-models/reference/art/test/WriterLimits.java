import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Compiled only in a temporary JVM test directory, never in either trial role. */
public final class WriterLimits {
    public static void main(String[] args) throws Exception {
        if (Rules.SECTIONED) {
            for (int size : new int[]{88, 152, 216}) verifySections(size, false);
            verifySections(88, true);
        }
        for (CompactWriter.Limit limit : CompactWriter.Limit.values()) {
            String[] openings = new String[8];
            Arrays.fill(openings, "sample");
            CompactWriter writer = new CompactWriter(new PublicPredictor(limit), false, openings);
            if (limit == CompactWriter.Limit.PREDICTIONS) writer.budget = 1;
            try {
                writer.generate(new byte[16], new byte[88], null);
                throw new AssertionError("Unexpected document");
            } catch (CompactWriter.Capacity failure) {
                if (failure.limit != limit) throw new AssertionError("Unexpected limit");
                int expected = switch (limit) {
                    case PREDICTIONS -> 2;
                    case ANSWER_TOKENS -> 512;
                    case BLOCK_STEPS -> 2048 + (Rules.SECTIONED ? 4 : 0); // four extra EOS predictions
                    case SECTIONS -> 16;
                    case TAIL_TOKENS -> (16 + 1 + 88) * 8 + 64;
                };
                if (writer.predictions != expected) throw new AssertionError("Unexpected stop position for " + limit);
            }
        }
    }

    private static void verifySections(int size, boolean carry) throws Exception {
        int[] lengths = {18, 13, 13, 13, 12, 12, 12, 12};
        for (int i=0; i<8; i++) lengths[i] = (lengths[i] + (size - 88)/8)*8;
        if (carry) {
            lengths[1] += lengths[0] - 80;
            lengths[0] = 80;
        }
        String[] openings = new String[8];
        Arrays.fill(openings, "sample");
        PublicPredictor model = new PublicPredictor(null);
        model.lengths = lengths;
        model.stopFirst = carry;
        byte[] salt = new byte[16], profile = new byte[32], wire = new byte[size];
        wire[0] = 1;
        wire[1] = 2;
        String phrase = "synthetic section test";
        CompactWriter writer = new CompactWriter(model, false, openings);
        byte[] visible = writer.generate(salt, wire, CompactIntervals.mapping(salt, profile, phrase));
        String[] bodies = new String(visible, StandardCharsets.UTF_8).split("sample\n\n");
        if (bodies.length != 9) throw new AssertionError("Missing section");
        PublicPredictor.Section[] parts = new PublicPredictor.Section[8];
        for (int i=0; i<8; i++) {
            String body = bodies[i+1].trim();
            int tail = carry && i == 0 ? 0 : 1;
            if (body.length() != lengths[i]+tail || !body.endsWith(".")) throw new AssertionError("Wrong boundary");
            parts[i] = sample(body);
            if (tail == 0) parts[i].rows[body.length()] = null;
        }
        CompactIntervals reader = new CompactIntervals(parts);
        if (!Arrays.equals(salt, reader.block(16, null, 0)) ||
                !Arrays.equals(wire, reader.restore(salt, profile, phrase))) throw new AssertionError("Wrong bytes");
        if (carry) {
            // A sentence boundary alone cannot authorize crossing a section during a block.
            parts[0].rows[80] = new int[][]{{1, 65536}};
            try {
                new CompactIntervals(parts).block(16, null, 0);
                throw new AssertionError("Accepted unconfirmed stop");
            } catch (IllegalArgumentException expected) {
                return;
            }
        }
        if (size != 88) return;
        String original = bodies[3].trim();
        for (String changed : new String[]{original + ".", original.substring(0, original.length()-3) + ".",
                original.replace(".", "b."), original.replace(".", "a".repeat(64) + ".")}) {
            parts[2] = sample(changed);
            reader = new CompactIntervals(parts);
            reader.block(16, null, 0);
            try {
                reader.restore(salt, profile, phrase);
                throw new AssertionError("Accepted changed boundary");
            } catch (IllegalArgumentException expected) {
                // No fallback to another section or a different termination point.
            }
        }
    }

    private static PublicPredictor.Section sample(String body) {
        PublicPredictor.Section part = new PublicPredictor.Section("sample", new int[0], new int[body.length()]);
        for (int i=0; i<body.length(); i++) {
            part.body[i] = body.charAt(i) == 'b' ? 2 : 1;
            part.fragments[i] = body.substring(i,i+1);
            part.rows[i] = new int[][]{{1, 32768}, {2, 32768}};
            part.tailTokens[i] = 1;
        }
        part.rows[body.length()] = new int[][]{{1, 65536}};
        return part;
    }
}

/** Synthetic rows exercise the compiled writer without a model, secrets or JNI. */
final class PublicPredictor {
    private final CompactWriter.Limit limit;
    private int section;
    int[] lengths;
    boolean stopFirst;
    private int step;

    PublicPredictor(CompactWriter.Limit limit) { this.limit = limit; }
    static void require(boolean value) { if (!value) throw new IllegalArgumentException(); }
    static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }
    static int[] ids(String text) { return new int[]{1}; }
    String tokenize(String text) { return "1"; }
    String header(Section part, boolean botanical) { section++; step = 0; return "1"; }
    int continuation(int[][] row) { return row[0][0]; }

    String piece(int token) {
        if (lengths != null) {
            step++;
            if (step > lengths[section-1] || (stopFirst && section == 1 && step == 80)) return ".";
            return token == 1 ? "a" : "b";
        }
        if (limit == CompactWriter.Limit.ANSWER_TOKENS ||
                (limit == CompactWriter.Limit.TAIL_TOKENS && section == 8)) return "a";
        return ".";
    }

    int[][] predict(Section part, boolean botanical, String context, String reply, String prefix) {
        if (stopFirst && section == 1 && step == 80) return null;
        if (Rules.SECTIONED && limit == CompactWriter.Limit.BLOCK_STEPS && reply.length() == 511) return null;
        if (limit == CompactWriter.Limit.SECTIONS && !reply.isEmpty()) return null;
        // A single choice carries no bits. Two equal choices consume exactly one per step.
        if (lengths != null || limit == CompactWriter.Limit.TAIL_TOKENS) return new int[][]{{1, 32768}, {2, 32768}};
        return new int[][]{{1, 65536}};
    }

    static final class Section {
        final String opening;
        final int[] prefix, body, tailTokens;
        final int[][][] rows;
        final String[] fragments;
        Section(String opening, int[] prefix, int[] body) {
            this.opening = opening;
            this.prefix = prefix;
            this.body = body;
            this.rows = new int[body.length+1][][];
            this.tailTokens = new int[body.length];
            this.fragments = new String[body.length];
        }
    }
}

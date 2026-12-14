import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Compiled only in a temporary JVM test directory, never in either trial role. */
public final class WriterLimits {
    public static void main(String[] args) throws Exception {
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
                    case BLOCK_STEPS -> 2048;
                    case SECTIONS -> 16;
                    case TAIL_TOKENS -> (16 + 1 + 88) * 8 + 64;
                };
                if (writer.predictions != expected) throw new AssertionError("Unexpected stop position");
            }
        }
    }
}

/** Synthetic rows exercise the compiled writer without a model, secrets or JNI. */
final class PublicPredictor {
    private final CompactWriter.Limit limit;
    private int section;

    PublicPredictor(CompactWriter.Limit limit) { this.limit = limit; }
    static void require(boolean value) { if (!value) throw new AssertionError(); }
    static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }
    static int[] ids(String text) { return new int[]{1}; }
    String tokenize(String text) { return "1"; }
    String header(Section part, boolean botanical) { section++; return "1"; }
    int continuation(int[][] row) { return row[0][0]; }

    String piece(int token) {
        if (limit == CompactWriter.Limit.ANSWER_TOKENS ||
                (limit == CompactWriter.Limit.TAIL_TOKENS && section == 8)) return "a";
        return ".";
    }

    int[][] predict(Section part, boolean botanical, String context, String reply, String prefix) {
        if (limit == CompactWriter.Limit.SECTIONS && !reply.isEmpty()) return null;
        // A single choice carries no bits. Two equal choices consume exactly one per step.
        if (limit == CompactWriter.Limit.TAIL_TOKENS) return new int[][]{{1, 32768}, {2, 32768}};
        return new int[][]{{1, 65536}};
    }

    static final class Section {
        final String opening;
        final int[] prefix;
        Section(String opening, int[] prefix, int[] body) {
            this.opening = opening;
            this.prefix = prefix;
        }
    }
}

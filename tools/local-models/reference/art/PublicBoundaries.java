import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import dev.zeroinput.security.message.MessageFailure;

/** Synthetic transport only. The visible public document is the sole input. */
public final class PublicBoundaries {
    private static void require(boolean ok) { PublicPredictor.require(ok); }

    private static PublicPredictor.Section replay(String text) {
        String[] fields = text.split("\n\n", -1);
        require(fields.length == 2 && fields[0].startsWith("## ") && !fields[1].isEmpty());
        String body = fields[1];
        require(body.length() <= 512);
        int[] tokens = new int[body.length()];
        for (int i = 0; i < tokens.length; i++) tokens[i] = body.charAt(i);
        PublicPredictor.Section part = new PublicPredictor.Section(fields[0], new int[0], tokens);
        // The synthetic tokenizer uses one Unicode scalar per piece, all in the BMP here.
        // All sixty ASCII alternatives in synthetic_rows.ROW fail the Mandarin prose filter.
        for (int i = 0; i <= tokens.length; ++i) {
            int[][] options = new int[4][];
            int count = 0;
            String prefix = body.substring(0, i);
            for (char token : new char[]{'。', '丙', '乙', '甲'}) {
                if (part.accepts(prefix + token, false)) {
                    options[count++] = new int[]{token, token == '。' ? 0 : -12};
                }
            }
            require(count > 0);
            part.rows[i] = PublicPredictor.weights(Arrays.copyOf(options, count));
            if (i == tokens.length) break;
            part.fragments[i] = String.valueOf(body.charAt(i));
            int largest = 0;
            for (int[] pair : part.rows[i]) {
                if (pair[1] > largest) {
                    largest = pair[1];
                    part.tailTokens[i] = pair[0];
                }
            }
        }
        return part;
    }

    private static String recover(String text) throws Exception {
        String[] sections = text.split("\n\n(?=## )", -1);
        require(sections.length == 8);
        PublicPredictor.Section[] parts = new PublicPredictor.Section[8];
        for (int i = 0; i < parts.length; ++i) parts[i] = replay(sections[i]);
        return new PublicIntervals(parts).verify(false);
    }

    private static void rejectTail(String damaged) throws Exception {
        try { recover(damaged); }
        catch (IllegalArgumentException expected) { return; }
        throw new IllegalStateException("Expected a rejected interval tail");
    }

    private static String run() throws Exception {
        byte[] buffer = new byte[16385];
        int length = 0;
        while (length < buffer.length) {
            int count = System.in.read(buffer, length, buffer.length - length);
            if (count == -1) break;
            require(count > 0);
            length += count;
        }
        require(length > 0 && length < buffer.length);
        byte[] raw = Arrays.copyOf(buffer, length);
        String hash = PublicPredictor.hex(PublicReceiver.sha(raw));
        require(Arrays.asList(BoundaryRules.CARRIERS).contains(hash));
        String text = new String(raw, StandardCharsets.UTF_8);
        require(text.length() <= 8192 && Arrays.equals(raw, PublicPredictor.bytes(text)));
        String result = recover(text);
        // Check interval completion independently of the file digest.
        rejectTail(text.substring(0, text.length() - 1));
        rejectTail(text + "。");
        // Bypass the input allowlist for an internal negative. Only an authentication
        // failure counts, since the synthetic predictions do not depend on the time.
        String changed = text.replace("14:20", "14:21");
        require(!changed.equals(text));
        try { recover(changed); }
        catch (MessageFailure expected) { return result; }
        throw new IllegalStateException("Expected a failed public binding");
    }

    public static void main(String[] args) {
        try {
            require(args.length == 0);
            System.out.println("Verified " + run());
        } catch (Throwable failure) {
            System.exit(1);
        }
    }
}

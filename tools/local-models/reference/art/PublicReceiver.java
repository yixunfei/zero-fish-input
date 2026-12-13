import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.Arrays;

/** Offline ART experiment, restricted to the two reviewed public byte strings. */
public final class PublicReceiver {
    static void require(boolean condition) {
        PublicPredictor.require(condition);
    }

    static byte[] sha(byte[] input) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(input);
    }

    static void checkModel() throws Exception {
        File model = new File("public.gguf");
        require(model.length() == 396705472L);
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[65536];
        try (InputStream stream = new FileInputStream(model)) {
            int length;
            while ((length = stream.read(block)) != -1) hash.update(block, 0, length);
        }
        require(PublicPredictor.hex(hash.digest()).equals(Rules.MODEL));
    }

    private static String numbers(int[] row) {
        return Arrays.toString(row).replace(" ", "");
    }

    // Canonical trace serialization is fixed for these two public vectors (LF is the only control).
    static String record(String text, PublicPredictor.Section section) {
        require(!text.contains("\"") && !text.contains("\\"));
        StringBuilder json = new StringBuilder("{\"text\":\"").append(text.replace("\n", "\\n"))
                .append("\",\"prefix\":").append(numbers(section.prefix))
                .append(",\"body\":").append(numbers(section.body))
                .append(",\"widths\":").append(numbers(section.widths)).append(",\"rows\":[");
        for (int i=0; i<section.rows.length; ++i) {
            if (i != 0) json.append(',');
            int[][] row = section.rows[i];
            if (row == null) json.append("\"end\"");
            else json.append(Arrays.deepToString(row).replace(" ", ""));
        }
        return json.append("]}").toString();
    }

    static void run(boolean botanical) throws Exception {
        require(Files.size(Paths.get("carrier.txt")) <= 16384);
        byte[] carrier = Files.readAllBytes(Paths.get("carrier.txt"));
        require(PublicPredictor.hex(sha(carrier)).equals(botanical ? Rules.BOTANICAL_CARRIER : Rules.DRAWING_CARRIER));
        String[] text = new String(carrier, StandardCharsets.UTF_8).split("\n\n(?=## )", -1);
        require(text.length == 8);
        checkModel();
        PublicPredictor.Section[] sections = new PublicPredictor.Section[8];
        StringBuilder trace = new StringBuilder("[");
        int total = 0, stops = 0;
        try (PublicPredictor model = new PublicPredictor()) {
            for (int i = 0; i < sections.length; i++) {
                sections[i] = model.replay(text[i], botanical);
                if (i != 0) trace.append(',');
                String json = record(text[i], sections[i]);
                trace.append(json);
                total += sections[i].rows.length;
                for (int[][] row : sections[i].rows) if (row == null) stops++;
            }
        }
        String fingerprint = PublicPredictor.hex(sha(PublicPredictor.bytes(trace.append(']').toString())));
        require(fingerprint.equals(botanical ? Rules.BOTANICAL_TRACE : Rules.DRAWING_TRACE));
        String envelope = new PublicIntervals(sections).verify(botanical);
        System.out.println("Verified " + fingerprint + " " + total + " " + stops + " " + envelope + " " + Rules.PAYLOAD);
    }

    public static void main(String[] args) {
        try {
            require(args.length == 1 && (args[0].equals("drawing") || args[0].equals("botanical")));
            run(args[0].equals("botanical"));
        } catch (Throwable failure) {
            System.err.println("Rejected public replay " + failure.getClass().getSimpleName());
            System.exit(1);
        }
    }
}

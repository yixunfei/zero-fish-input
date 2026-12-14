import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.security.MessageDigest;
import java.util.concurrent.TimeUnit;
import java.util.regex.*;

/** Command pipe to the standalone one-thread reference model. Only public text enters this pipe. */
final class PublicPredictor implements AutoCloseable {
    static final class NoChoices extends IllegalArgumentException {}
    static final class UnverifiedModel extends IOException {}
    private final Process child;
    private final Runnable checkpoint;
    private final BufferedReader replies;
    private final BufferedWriter requests;
    private AutoCloseable stopHook;
    private volatile boolean aborted;
    private final Map<Integer,byte[]> pieces = new HashMap<>();
    private String fixedHeader;
    private static final Pattern PROSE = Pattern.compile(Rules.PROSE);
    private static final Pattern MEDIA = Pattern.compile(Rules.MEDIA);
    private static final Pattern[] BLOCKED = blocked();

    private static Pattern[] blocked() {
        Pattern[] patterns = new Pattern[Rules.BLOCKED.length];
        for (int i = 0; i < patterns.length; ++i) patterns[i] = Pattern.compile(Rules.BLOCKED[i]);
        return patterns;
    }

    static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("Invalid public replay");
    }

    static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    static String hex(byte[] data) {
        final String digits = "0123456789abcdef";
        StringBuilder out = new StringBuilder(data.length * 2);
        for (byte value : data) out.append(digits.charAt((value & 255) >>> 4)).append(digits.charAt(value & 15));
        return out.toString();
    }

    static byte[] unhex(String text) {
        require(text.length() % 2 == 0);
        byte[] out = new byte[text.length() / 2];
        for (int i = 0; i < out.length; ++i) {
            int a = Character.digit(text.charAt(2 * i), 16), b = Character.digit(text.charAt(2 * i + 1), 16);
            require(a >= 0 && b >= 0);
            out[i] = (byte)(a * 16 + b);
        }
        return out;
    }

    static void checkModel(File model) throws Exception {
        checkModel(model, () -> {});
    }

    static void checkModel(File model, Runnable checkpoint) throws Exception {
        if (!model.isFile() || model.length() != 396705472L) throw new UnverifiedModel();
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[65536];
        try (InputStream stream = new FileInputStream(model)) {
            int length;
            while ((length = stream.read(block)) != -1) {
                checkpoint.run();
                hash.update(block, 0, length);
            }
        }
        if (!hex(hash.digest()).equals(Rules.MODEL)) throw new UnverifiedModel();
    }

    PublicPredictor() throws IOException {
        this("./probe", "public.gguf", () -> {});
    }

    PublicPredictor(String probe, String weights, Runnable checkpoint) throws IOException {
        this.checkpoint = checkpoint;
        child = new ProcessBuilder(probe, weights).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        replies = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.US_ASCII));
        requests = new BufferedWriter(new OutputStreamWriter(child.getOutputStream(), StandardCharsets.US_ASCII));
    }

    private void send(String line) throws IOException {
        if (!line.equals("Q")) checkpoint.run();
        require(line.length() < 32772);
        requests.write(line);
        requests.write('\n');
        requests.flush();
    }

    private String receive() throws IOException {
        checkpoint.run();
        String line = replies.readLine();
        checkpoint.run();
        require(line != null && line.length() <= 32772);
        return line;
    }

    private String request(String line) throws IOException {
        return request(line, null);
    }

    private String request(String line, Runnable dispatched) throws IOException {
        send(line);
        if (dispatched != null) dispatched.run();
        String result = receive();
        require(result.startsWith("OK "));
        return result.substring(3);
    }

    String tokenize(String text) throws IOException { return request("T " + hex(bytes(text))); }

    private String special(String text) throws IOException { return request("S " + hex(bytes(text))); }

    private byte[] rawPiece(int token) throws IOException {
        if (!pieces.containsKey(token)) pieces.put(token, unhex(request("R " + token)));
        return pieces.get(token);
    }

    String piece(int token) throws IOException {
        byte[] raw = rawPiece(token);
        String text = new String(raw, StandardCharsets.UTF_8);
        return Arrays.equals(raw, bytes(text)) ? text : "";
    }

    private static Set<String> media(String text) {
        Set<String> result = new HashSet<>();
        Matcher m = MEDIA.matcher(text);
        while (m.find()) {
            int index = Arrays.asList(Rules.ALIASES).indexOf(m.group());
            result.add(index < 0 ? m.group() : Rules.NAMES[index]);
        }
        return result;
    }

    static boolean validCue(String text) {
        if (!PROSE.matcher(text).matches() || Section.REPEATED.matcher(text).find()) return false;
        for (Pattern blocked : BLOCKED) if (blocked.matcher(text).find()) return false;
        return true;
    }

    static final class Section {
        final String opening, scene, question;
        final int[] prefix, body, widths, tailTokens;
        final String[] fragments;
        final Set<String> declared;
        final int[][][] rows;

        Section(String opening, int[] prefix, int[] body) {
            this.opening = opening;
            this.prefix = prefix;
            this.body = body;
            widths = new int[prefix.length + body.length];
            fragments = new String[body.length];
            tailTokens = new int[body.length];
            Arrays.fill(tailTokens, -1);
            rows = new int[body.length + 1][][];
            String paragraph = opening.substring(opening.indexOf('\n') + 1);
            Matcher sentences = Pattern.compile(Rules.SENTENCES).matcher(paragraph);
            String prior = "", last = "";
            int pos = 0;
            while (sentences.find()) {
                require(sentences.start() == pos);
                prior = last;
                last = sentences.group();
                pos = sentences.end();
            }
            require(pos == paragraph.length() && prior.endsWith("。") && last.endsWith("？"));
            scene = prior;
            question = last;
            declared = media(scene + question);
        }

        boolean accepts(String reply, boolean botanical) {
            if (reply.isEmpty() || reply.startsWith("\n") || reply.contains("\n\n\n")
                    || !PROSE.matcher(reply).matches() || reply.contains(scene) || reply.contains(question)
                    || reply.contains(opening.substring(opening.indexOf('\n') + 1))) return false;
            for (Pattern p : BLOCKED) if (p.matcher(reply).find()) return false;
            for (String term : Rules.FORMALITIES)
                if (reply.contains(term) && !opening.substring(opening.indexOf('\n') + 1).contains(term)) return false;
            if (botanical) {
                for (String term : Rules.EXCLUDED) if (reply.contains(term)) return false;
                if (!declared.isEmpty() && !declared.containsAll(media(reply))) {
                    if (!reply.endsWith("水彩") || !declared.contains("水彩笔")
                            || !declared.containsAll(media(reply.substring(0, reply.length()-2)))) return false;
                }
            }
            return !REPEATED.matcher(reply).find();
        }

        // PROSE admits only Han, punctuation and LF. Count identical punctuation across intervening LF.
        private static final Pattern REPEATED = Pattern.compile("(\\p{P})(?:\\n*\\1){7}");
    }

    static int[] ids(String line) {
        String[] values = line.split(" ");
        require(values.length > 0 && values.length < 2048);
        int[] out = new int[values.length];
        for (int i = 0; i < out.length; ++i) {
            out[i] = Integer.parseInt(values[i]);
            require(out[i] >= 0);
        }
        return out;
    }

    private String instruction(boolean botanical) throws IOException {
        return special(Rules.SYSTEM) + " " + tokenize(botanical ? Rules.BOTANICAL : Rules.DRAWING)
                + " " + special(Rules.USER);
    }

    void reuseInstruction() throws IOException {
        require(fixedHeader == null);
        String header = instruction(false);
        int tokens = ids(header).length;
        require(tokens <= 32 && request("F " + header).equals(Integer.toString(tokens)));
        fixedHeader = header;
    }

    String header(Section part, boolean botanical) throws IOException {
        require(!botanical || fixedHeader == null);
        String head = fixedHeader == null ? instruction(botanical) : fixedHeader;
        return head + " " + tokenize(part.scene + part.question) + " " + special(Rules.ASSISTANT);
    }

    String predictRow(String context, Runnable dispatched) throws IOException {
        return request("P " + context, dispatched);
    }

    int[][] predict(Section part, boolean botanical, String context, String reply, String prefix) throws IOException {
        return condition(part, botanical, predictRow(context, null), part.opening + "\n\n", reply, prefix);
    }

    int continuation(int[][] row) throws IOException {
        // IDs are ascending. Equal weights keep the lower ID.
        int highest = 0, token = -1;
        for (int[] choice : row) {
            if (choice[1] > highest && !piece(choice[0]).endsWith("\n")) {
                token = choice[0];
                highest = choice[1];
            }
        }
        return token;
    }

    Section parse(String visible) throws IOException {
        int split = visible.indexOf("\n\n");
        require(split > 0 && visible.startsWith("## ") && visible.indexOf('\n') < split);
        String front = visible.substring(0, split + 2);
        String prefix = tokenize(front), all = tokenize(visible);
        require(all.startsWith(prefix + " "));
        String suffix = all.substring(prefix.length() + 1);
        Section part = new Section(visible.substring(0, split), ids(prefix), ids(suffix));
        require(part.body.length <= 512);
        int index = 0;
        // The question can contain split UTF-8 characters even though each answer token must be complete.
        ByteArrayOutputStream rendered = new ByteArrayOutputStream();
        for (int token : ids(all)) {
            byte[] raw = rawPiece(token);
            require(raw.length > 0 && rendered.size() + raw.length <= 16384);
            rendered.write(raw);
            if (index >= part.prefix.length) {
                String fragment = piece(token);
                require(!fragment.isEmpty());
                part.fragments[index - part.prefix.length] = fragment;
            }
            part.widths[index++] = raw.length;
            if (index == part.prefix.length) require(Arrays.equals(bytes(front), rendered.toByteArray()));
        }
        require(Arrays.equals(bytes(visible), rendered.toByteArray()));
        return part;
    }

    private static String tokenList(int[] tokens) {
        StringBuilder out = new StringBuilder();
        for (int token : tokens) {
            if (out.length() != 0) out.append(' ');
            out.append(token);
        }
        return out.toString();
    }

    Section replay(String visible, boolean botanical) throws IOException {
        Section part = parse(visible);
        String front = part.opening + "\n\n";
        String prefix = tokenList(part.prefix), suffix = tokenList(part.body);
        String header = header(part, botanical);
        int first = ids(header).length - 1;
        require(first + part.rows.length < 2048);
        send("B batch32 " + first + " " + header + " " + suffix);
        String[] raw = new String[part.rows.length];
        for (int i = 0; i < raw.length; ++i) {
            String label = "ROW " + (first + i) + " OK ";
            String line = receive();
            require(line.startsWith(label));
            raw[i] = line.substring(label.length());
        }
        require(receive().matches("DONE [0-9]{1,7}"));
        String reply = "";
        for (int i = 0; i < raw.length; ++i) {
            part.rows[i] = condition(part, botanical, raw[i], front, reply, prefix);
            if (i < part.body.length) {
                require(part.rows[i] != null);
                part.tailTokens[i] = continuation(part.rows[i]);
                reply += part.fragments[i];
                prefix += " " + part.body[i];
            }
        }
        return part;
    }

    private int[][] condition(Section part, boolean botanical, String line, String front, String reply, String prefix)
            throws IOException {
        String[] items = line.split(" ");
        require(items.length == 65 && (items[0].equals("end=1") || items[0].equals("end=0")));
        boolean stop = items[0].equals("end=1");
        Set<Integer> seen = new HashSet<>();
        int[][] options = new int[24][2];
        int n = 0, previous = -1, last = 0;
        for (int i = 1; i < items.length; ++i) {
            int split = items[i].indexOf('=');
            require(split > 0);
            int token = Integer.parseInt(items[i].substring(0, split));
            int delta = Integer.parseInt(items[i].substring(split + 1));
            require(token >= 0 && seen.add(token) && delta >= -32768 && (i != 1 || delta == 0)
                    && (delta < last || (delta == last && token > previous)));
            last = delta;
            previous = token;
            if (stop || n == options.length) continue;
            String fragment = piece(token);
            if (fragment.isEmpty()) continue;
            String text = reply + fragment;
            if (bytes(text).length <= 6000 && part.accepts(text, botanical)
                    && tokenize(front + text).equals(prefix + " " + token)) {
                options[n][0] = token;
                options[n++][1] = delta;
            }
        }
        if (stop) return null;
        if (n == 0) throw new NoChoices();
        return weights(Arrays.copyOf(options, n));
    }

    static int[][] weights(int[][] selected) {
        int top = selected[0][1];
        long sum = 0;
        for (int[] pair : selected) {
            pair[1] = Rules.MASS[Math.max(0, Rules.MASS.length - 1 + pair[1] - top)];
            sum += pair[1];
        }
        final long mass = sum;
        final long budget = 65536 - selected.length;
        Arrays.sort(selected, (a,b) -> {
            int cmp = Long.compare(b[1]*budget % mass, a[1]*budget % mass);
            return cmp != 0 ? cmp : Integer.compare(a[0], b[0]);
        });
        int left = 65536;
        for (int[] pair : selected) {
            pair[1] = 1 + (int)(pair[1]*budget / mass);
            left -= pair[1];
        }
        for (int i = 0; i < left; ++i) selected[i][1]++;
        Arrays.sort(selected, (a,b) -> Integer.compare(a[0], b[0]));
        return selected;
    }

    void attach(AutoCloseable hook) {
        require(stopHook == null);
        stopHook = hook;
    }

    void abort() {
        aborted = true;
        child.destroyForcibly();
    }

    boolean running() { return child.isAlive(); }

    @Override public void close() throws Exception {
        // Only the worker waits for termination. Keep the hook live through a normal quit.
        try (AutoCloseable hook = stopHook; BufferedReader input = replies; BufferedWriter output = requests) {
            try {
                if (!aborted) {
                    send("Q");
                    require(child.waitFor(15, TimeUnit.SECONDS) && child.exitValue() == 0);
                }
            } finally {
                if (running()) {
                    child.destroyForcibly();
                    require(child.waitFor(5, TimeUnit.SECONDS));
                }
            }
        }
    }
}

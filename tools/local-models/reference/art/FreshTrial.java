import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import dev.zeroinput.security.message.MessageFailure;
import dev.zeroinput.ime.core.stego.StegoOperationGate;
import dev.zeroinput.ime.localmodel.LocalModelExecutor;
import kotlin.Unit;

/** One bounded public test request on stdin. No draft, password or message CLI options. */
abstract class FreshTrial {
    final byte[] profile = PublicPredictor.unhex(Rules.DRAWING_PROFILE);
    String phrase;
    private static final class Expired extends RuntimeException {}
    static final class GenerationFailure extends RuntimeException {
        final int code;
        GenerationFailure(int code) { this.code = code; }
    }
    private LocalModelExecutor.Task workerTask;
    private boolean prefix;
    byte[] rowDigest;

    /** Bind every emitted token's public, pre-permutation CDF, including unchosen candidates. */
    static final class Rows {
        private final java.security.MessageDigest hash;
        private final ByteBuffer buffer = ByteBuffer.allocate(2 + 24 * 8);
        private int lastSection = -1;

        Rows() throws java.security.NoSuchAlgorithmException {
            hash = java.security.MessageDigest.getInstance("SHA-256");
        }

        void add(int section, int[][] row) {
            check(section == lastSection || section == lastSection + 1);
            lastSection = section;
            check(row.length >= 1 && row.length <= 24);
            buffer.clear();
            buffer.put((byte)section).put((byte)row.length);
            int cumulative = 0, previous = -1;
            for (int[] choice : row) {
                check(choice[0] > previous && choice[1] > 0 && choice[1] <= 65536);
                previous = choice[0];
                cumulative += choice[1];
                buffer.putInt(previous).putInt(cumulative);
            }
            check(cumulative == 65536);
            hash.update(buffer.array(), 0, buffer.position());
        }

        byte[] finish() {
            check(lastSection == 7);
            return hash.digest();
        }
    }

    final void checkpoint() {
        if (workerTask == null || !workerTask.getCancelled()) return;
        if (workerTask.getStopReason() == LocalModelExecutor.Task.Stop.TIMEOUT) throw new Expired();
        throw new CancellationException();
    }

    final PublicPredictor predictor(String probe, String weights) throws IOException {
        return openPredictor(probe, weights, workerTask, prefix, this::checkpoint);
    }

    static PublicPredictor openPredictor(String probe, String weights, LocalModelExecutor.Task task,
                                         boolean prefix, Runnable checkpoint) throws IOException {
        checkpoint.run();
        PublicPredictor model = new PublicPredictor(probe, weights, checkpoint);
        try {
            if (task != null) {
                model.attach(task.registerCancellation(() -> {
                    model.abort();
                    return Unit.INSTANCE;
                }));
                checkpoint.run();
            }
            if (prefix) model.reuseInstruction();
            return model;
        } catch (IOException | RuntimeException failure) {
            try { model.close(); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private long last = System.nanoTime();

    final void measure(String phase) {
        long now = System.nanoTime();
        System.err.println("trial-ms " + phase + " " + (now - last) / 1_000_000);
        last = now;
    }

    final byte[] receive(String carrier, PublicPredictor model) throws Exception {
        openings(carrier, true);
        String[] sections = carrier.split("\n\n(?=## )", -1);
        PublicPredictor.Section[] parts = new PublicPredictor.Section[sections.length];
        Rows rows = new Rows();
        for (int i = 0; i < parts.length; i++) {
            parts[i] = model.replay(sections[i], false);
            for (int step = 0; step < parts[i].body.length; step++) rows.add(i, parts[i].rows[step]);
        }
        byte[] replayed = rows.finish();
        if (rowDigest != null && !Arrays.equals(rowDigest, replayed)) throw new GenerationFailure(9);
        rowDigest = replayed;
        return new CompactIntervals(parts).receive(profile, phrase);
    }

    static void check(boolean ok) { PublicPredictor.require(ok); }

    static String text(byte[] bytes) throws IOException {
        check(bytes.length > 0 && bytes.length <= 16384);
        String value = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        check(value.length() <= 8192 && !value.contains("\r") && !value.contains("\0"));
        return value;
    }

    static String[] openings(String document, boolean carrier) {
        String[] sections = document.split("\n\n(?=## )", -1);
        check(sections.length == 8);
        Set<String> titles = new HashSet<>(), questions = new HashSet<>();
        for (int i = 0; i < sections.length; i++) {
            int end = sections[i].indexOf("\n\n");
            check(carrier ? end > 0 && end + 2 < sections[i].length() : end == -1);
            String opening = carrier ? sections[i].substring(0, end) : sections[i];
            int lf = opening.indexOf('\n');
            check(lf > 3 && lf <= 35 && opening.startsWith("## ") && opening.lastIndexOf('\n') == lf);
            if (carrier) {
                String answer = sections[i].substring(end + 2);
                check(!answer.startsWith("\n") && PublicPredictor.bytes(answer).length <= 6000);
            }
            String title = opening.substring(3, lf), paragraph = opening.substring(lf + 1);
            check(title.matches(Rules.TITLE) && titles.add(title));
            check(PublicPredictor.bytes(paragraph).length <= 1024 && !paragraph.contains("<|")
                    && !paragraph.contains("|>") && !paragraph.matches("(?s).*\\p{C}.*"));
            PublicPredictor.Section part = new PublicPredictor.Section(opening, new int[0], new int[0]);
            check(part.scene.length() > 1 && part.question.length() > 1 &&
                    part.scene.codePointCount(0, part.scene.length()) <= 64 &&
                    part.question.codePointCount(0, part.question.length()) <= 96 &&
                    PublicPredictor.validCue(part.scene) && PublicPredictor.validCue(part.question) &&
                    questions.add(part.question));
            sections[i] = opening;
        }
        return sections;
    }

    abstract boolean isReader();

    abstract byte[] execute(DataInputStream input, String probe, String weights) throws Exception;

    static String document(DataInputStream input) throws IOException {
        int length = input.readUnsignedShort();
        check(length > 0 && length <= 16384);
        byte[] raw = new byte[length];
        input.readFully(raw);
        check(input.read() == -1);
        return text(raw);
    }

    // Windows adb can treat a random 0x1a as EOF or translate CRLF on stdin.
    // Keep this adapter outside the visible document and the model protocol.
    private static DataInputStream input(boolean android) throws IOException {
        BufferedInputStream stream = new BufferedInputStream(System.in);
        if (!android) return new DataInputStream(stream);
        int limit = (16 + 2 + 156 + 2 + 16384) * 2;
        StringBuilder hex = new StringBuilder();
        for (int c; (c = stream.read()) != -1; ) {
            check(hex.length() < limit && ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')));
            hex.append((char)c);
        }
        return new DataInputStream(new ByteArrayInputStream(PublicPredictor.unhex(hex.toString())));
    }

    // Only the isolated command-line judge waits. The gate belongs to the caller thread.
    private byte[] scheduled(DataInputStream input, String probe, String weights, long remaining) throws Exception {
        if (remaining <= 0) throw new Expired();
        CompletableFuture<byte[]> released = new CompletableFuture<>();
        try (LocalModelExecutor worker = new LocalModelExecutor()) {
            var handle = worker.submitCarrier("qwen3-0-6b", remaining, (task, result) -> {
                released.complete(result);
                return Unit.INSTANCE;
            }, task -> {
                workerTask = task;
                try {
                    checkpoint();
                    return execute(input, probe, weights);
                } catch (Exception failure) {
                    workerFailure = failure;
                    return null;
                }
            });
            if (handle == null) throw new IllegalStateException();
            byte[] output = released.get(remaining + 30_000, TimeUnit.MILLISECONDS);
            try {
                check(worker.activeModelId() == null);
                checkpoint();
                if (workerFailure != null) throw workerFailure;
                return Objects.requireNonNull(output);
            } catch (Exception failure) {
                if (output != null) Arrays.fill(output, (byte) 0);
                throw failure;
            }
        } catch (java.util.concurrent.TimeoutException stalled) {
            throw new Expired();
        }
    }

    private Exception workerFailure;

    final void run(String[] args) {
        try {
            String mode = args.length == 0 ? "" : args[args.length - 1];
            prefix = mode.equals("--workspace-prefix");
            boolean timed = prefix || mode.equals("--workspace");
            int paths = args.length - (timed ? 1 : 0);
            check(paths == 0 || paths == 2);
            String probe = paths == 0 ? "./probe" : args[0];
            String weights = paths == 0 ? "public.gguf" : args[1];
            DataInputStream input = input(paths == 0);
            byte[] id = new byte[16];
            input.readFully(id);
            phrase = "public trial " + PublicPredictor.hex(id);
            StegoOperationGate gate = new StegoOperationGate(() -> System.nanoTime() / 1_000_000);
            if (timed) gate.open();
            long token = timed ? Objects.requireNonNull(gate.begin()) : 0;
            byte[] output = timed ? scheduled(input, probe, weights, gate.remainingMillis())
                                  : execute(input, probe, weights);
            try {
                if (timed) {
                    boolean result = isReader();
                    var phase = result ? StegoOperationGate.Phase.RESULT : StegoOperationGate.Phase.PREVIEW;
                    // The isolated judge consumes one public result. No editor or insertion path.
                    if (!gate.complete(token, result) || !gate.consume(phase)) throw new Expired();
                    check(!gate.consume(phase));
                }
                System.err.println("trial-rows " + PublicPredictor.hex(rowDigest));
                System.out.println(PublicPredictor.hex(output));
            } finally { Arrays.fill(output, (byte)0); }
        } catch (GenerationFailure failure) {
            System.exit(failure.code);
        } catch (Expired limit) {
            System.exit(5);
        } catch (PublicPredictor.UnverifiedModel missing) {
            System.exit(10);
        } catch (CompactIntervals.Capacity limit) {
            System.exit(4);
        } catch (CancellationException cancelled) {
            System.exit(3);
        } catch (IllegalArgumentException | MessageFailure | EOFException | java.nio.charset.CharacterCodingException invalid) {
            System.exit(2);
        } catch (Exception failure) {
            System.exit(1);
        }
    }
}

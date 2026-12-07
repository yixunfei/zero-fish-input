import dev.zeroinput.ime.core.stego.VerseTestCapacityFailure;
import dev.zeroinput.ime.core.stego.VerseTestSurface;
import dev.zeroinput.ime.core.stego.WordContextBody;
import dev.zeroinput.security.message.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Measure the compiled Debug seven-character verse codec on public calibration bodies. */
class SevenVerseControl {
    public static void main(String[] args) throws Exception {
        var assets = Path.of(args[0]);
        var table = Files.readAllBytes(assets.resolve("seven.bin"));
        var model = Files.readAllBytes(assets.resolve("word-context-v1.bin"));
        var hash = MessageDigest.getInstance("SHA-256");
        byte[] tableHash = hash.digest(table), modelHash = hash.digest(model);
        hash.update("ZeroInput/natural-wording-trial/profile/v3/verse-seven\0".getBytes(StandardCharsets.US_ASCII));
        hash.update(tableHash);
        var digest = hash.digest(modelHash);
        if (!HexFormat.of().formatHex(digest).equals("41c2538dfef35d10b6855c01bbc053458877e5cc43c37d29c7a2767bad362874"))
            throw new IOException("unexpected Debug profile");
        boolean shared = args[1].equals("shared");
        if (!shared && !args[1].equals("passphrase")) throw new IllegalArgumentException("suite");
        byte[] fixture = new byte[32];
        for (int i = 0; i < fixture.length; i++) fixture[i] = (byte)i;
        var chars = (shared ? Base64.getUrlEncoder().withoutPadding().encodeToString(fixture)
                : "public host fixture only!!!!!!!!").toCharArray();
        var mode = shared ? MessageCredentialMode.RANDOM_KEY : MessageCredentialMode.PASSPHRASE;
        var kdf = shared ? MessageKdf.NONE : MessageKdf.STANDARD;
        var stages = List.of(new MessageStage(MessageCipher.AES, 256), new MessageStage(MessageCipher.XCHACHA20, 256));
        var tx = new VerseTestSurface(table, VerseTestSurface.Form.SEVEN);
        var rx = new VerseTestSurface(table, VerseTestSurface.Form.SEVEN);
        var writer = new WordContextBody(model);
        var reader = new WordContextBody(model);
        var crypto = WrappedWordingEnvelope.INSTANCE;
        var input = new DataInputStream(System.in);
        var output = new DataOutputStream(new BufferedOutputStream(System.out));
        try (var key = new MessageCredential(mode, chars, null, null)) {
            int count = input.readUnsignedShort();
            for (int i = 0; i < count; i++) {
                int size = input.readUnsignedShort();
                if (size < 1 || size > 2048) throw new IOException("body bounds");
                byte[] raw = new byte[size];
                input.readFully(raw);
                byte[] packet;
                try {
                    packet = writer.encode(raw, n -> crypto.size(n, stages), () -> true);
                } catch (Exception error) {
                    if (!(error instanceof VerseTestCapacityFailure)) throw error;
                    output.writeShort(0);
                    output.writeShort(0);
                    continue;
                }
                int expected = crypto.size(packet.length, stages);
                output.writeShort(expected);
                String poem;
                byte[] wire;
                try {
                    tx.checkWrappedCapacity(expected, WrappedWordingEnvelope.MAX_BYTES);
                    wire = crypto.seal(digest, packet, key, stages, kdf);
                    poem = tx.encodeWrapped(wire, WrappedWordingEnvelope.MAX_BYTES, () -> true);
                } catch (Exception error) {
                    if (!(error instanceof VerseTestCapacityFailure)) throw error;
                    output.writeShort(0);
                    continue;
                }
                var extracted = rx.decodeWrapped(poem, WrappedWordingEnvelope.MAX_BYTES, () -> true);
                if (!Arrays.equals(wire, extracted) || wire.length != expected ||
                        !crypto.inspect(extracted).equals(new MessageRequirements(mode, kdf)))
                    throw new IOException("Debug transport mismatch");
                var opened = crypto.open(digest, extracted, key, kdf);
                if (!Arrays.equals(packet, opened) || !Arrays.equals(reader.decode(opened, () -> true), raw))
                    throw new IOException("Debug authenticated body mismatch");
                var bytes = poem.getBytes(StandardCharsets.UTF_8);
                if (bytes.length > 16384 || poem.length() > 8192) throw new IOException("carrier bounds");
                output.writeShort(bytes.length);
                output.write(bytes);
            }
        }
        if (input.read() != -1) throw new IOException("trailing fixture");
        output.flush();
    }
}

import dev.zeroinput.security.message.MessageCipher;
import dev.zeroinput.security.message.MessageCredential;
import dev.zeroinput.security.message.MessageCredentialMode;
import dev.zeroinput.security.message.MessageKdf;
import dev.zeroinput.security.message.MessageKeys;
import dev.zeroinput.security.message.MessagePrimitives;
import dev.zeroinput.security.message.MessageKeysKt;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import org.bouncycastle.crypto.params.HKDFParameters;
import dev.zeroinput.ime.core.stego.VerseTestBody;
import dev.zeroinput.ime.core.stego.VerseTestCapacityFailure;
import dev.zeroinput.ime.core.stego.VerseTestFormatFailure;
import dev.zeroinput.ime.core.stego.WordContextBody;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

/** Host reference for public interop fixtures. Its pipe and review binding are separate from the IME. */
class CompactSevenReview {
    static final byte[] DOMAIN = ascii("ZeroInput/host-metrical-compact/v1/xchacha20/original-buckets");
    static final SecureRandom RANDOM = new SecureRandom();

    static byte[] ascii(String s) { return s.getBytes(StandardCharsets.US_ASCII); }
    static byte[] fields(byte[]... parts) { return MessageKeysKt.fields(parts); }
    static int frameSize(int n) { return ((n + 36 + 63) / 64) * 64 - 34; }
    static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Rejected public fixture");
    }

    static byte[] profile(Path assets) throws Exception {
        var sha = MessageDigest.getInstance("SHA-256");
        byte[] table = sha.digest(Files.readAllBytes(assets.resolve("seven.bin")));
        byte[] model = sha.digest(Files.readAllBytes(assets.resolve("word-context-v1.bin")));
        sha.update(ascii("ZeroInput/natural-wording-trial/profile/v3/verse-seven\0"));
        sha.update(table);
        String v3 = HexFormat.of().formatHex(sha.digest(model));
        require(v3.equals("41c2538dfef35d10b6855c01bbc053458877e5cc43c37d29c7a2767bad362874"));
        var hex = HexFormat.of();
        String mapping = hex.formatHex(sha.digest(Files.readAllBytes(assets.resolve("gb-map.bin"))));
        String dictionary = hex.formatHex(sha.digest(Files.readAllBytes(assets.resolve("gb18030.zdict"))));
        return sha.digest(fields(ascii("ZeroInput/compact-seven/review-v2/zwc1-and-gb4"), ascii(v3),
                ascii(mapping), ascii(dictionary)));
    }

    static byte[] aead(boolean encrypt, int suite, byte[] header, byte[] profile,
                       MessageCredential credential, byte[] data) throws Exception {
        boolean shared = suite == 1;
        require(credential.getMode() == (shared ? MessageCredentialMode.RANDOM_KEY : MessageCredentialMode.PASSPHRASE));
        byte[] nonce = Arrays.copyOfRange(header, header.length - 24, header.length);
        byte[] salt = shared ? new byte[0] : Arrays.copyOfRange(header, 2, 18);
        var keys = MessageKeys.INSTANCE;
        // root extracts with the nonce. The passphrase factor uses the independent 16-byte salt.
        byte[] prk = keys.root(credential, nonce, shared ? MessageKdf.NONE : MessageKdf.STANDARD, 1,
                (text, ignored, cost) -> keys.argon(text, salt, cost));
        try {
            var info = fields(DOMAIN, ascii("key"), Arrays.copyOf(header, 2), profile);
            var hkdf = new HKDFBytesGenerator(new SHA256Digest());
            hkdf.init(HKDFParameters.skipExtractParameters(prk, info));
            byte[] key = new byte[32];
            hkdf.generateBytes(key, 0, key.length);
            try {
                return MessagePrimitives.INSTANCE.aead(encrypt, MessageCipher.XCHACHA20, key, nonce,
                        fields(DOMAIN, ascii("aad"), profile, header), data);
            } finally { Arrays.fill(key, (byte)0); }
        } finally { Arrays.fill(prk, (byte)0); }
    }

    static byte[] seal(int suite, byte[] profile, MessageCredential credential, byte[] packet) throws Exception {
        require(packet.length >= 1 && packet.length <= 2048);
        byte[] header = new byte[suite == 1 ? 26 : 42], frame = new byte[frameSize(packet.length)];
        RANDOM.nextBytes(header);
        header[0] = 1;
        header[1] = (byte)suite;
        RANDOM.nextBytes(frame);
        ByteBuffer.wrap(frame).putShort((short)packet.length).put(packet);
        try {
            byte[] ciphertext = aead(true, suite, header, profile, credential, frame);
            return ByteBuffer.allocate(header.length + ciphertext.length).put(header).put(ciphertext).array();
        } finally { Arrays.fill(frame, (byte)0); }
    }

    static byte[] open(int suite, byte[] profile, MessageCredential credential, byte[] wire) throws Exception {
        int headerBytes = suite == 1 ? 26 : 42;
        int frameBytes = wire.length - headerBytes - 16;
        require(frameBytes >= frameSize(1) && frameBytes <= frameSize(2048) && (frameBytes - frameSize(1)) % 64 == 0);
        require(wire[0] == 1 && wire[1] == suite);
        byte[] frame = aead(false, suite, Arrays.copyOf(wire, headerBytes), profile, credential,
                Arrays.copyOfRange(wire, headerBytes, wire.length));
        try {
            int size = Short.toUnsignedInt(ByteBuffer.wrap(frame).getShort());
            require(size >= 1 && size <= 2048 && frame.length == frameSize(size));
            return Arrays.copyOfRange(frame, 2, 2 + size);
        } finally { Arrays.fill(frame, (byte)0); }
    }

    static byte[] field(DataInputStream input, int max) throws IOException {
        int n = input.readUnsignedShort();
        if (n == 0 || n > max) {
            input.skipNBytes(n);
            return null;
        }
        byte[] value = new byte[n];
        input.readFully(value);
        return value;
    }

    public static void main(String[] args) throws Exception {
        var assets = Path.of(args[0]);
        byte[] profile = profile(assets);
        var body = new ReviewBody(assets);
        var input = new DataInputStream(new BufferedInputStream(System.in));
        var output = new DataOutputStream(new BufferedOutputStream(System.out));
        int count = input.readUnsignedShort();
        for (int i = 0; i < count; i++) {
            int operation = input.readUnsignedByte(), suite = input.readUnsignedByte();
            require((suite == 1 || suite == 2) && operation >= 1 && operation <= 4);
            byte[] text = field(input, 1024), data = field(input, 2200);
            var mode = suite == 1 ? MessageCredentialMode.RANDOM_KEY : MessageCredentialMode.PASSPHRASE;
            byte[] result;
            try {
                require(text != null && data != null);
                var chars = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(text));
                char[] exact = new char[chars.remaining()];
                chars.get(exact);
                try (var credential = new MessageCredential(mode, exact, null, null)) {
                    result = switch (operation) {
                        case 1 -> seal(suite, profile, credential, data);
                        case 2 -> open(suite, profile, credential, data);
                        case 3 -> seal(suite, profile, credential, body.encode(data, suite));
                        default -> body.decode(open(suite, profile, credential, data));
                    };
                } finally { Arrays.fill(exact, '\0'); }
            } catch (dev.zeroinput.security.message.MessageFailure | IOException |
                     VerseTestCapacityFailure | VerseTestFormatFailure e) {
                result = new byte[0];
            }
            output.writeShort(result.length);
            output.write(result);
        }
        require(input.read() == -1);
        output.flush();
    }

    static class ReviewBody {
        // Conservative complete-envelope bound of the pinned seven-character surface.
        // Python independently derives it from the minimum radix and the full UTF-8 limit.
        static final int GUARANTEED = 1229;
        final WordContextBody word;
        final VerseTestBody gb;

        ReviewBody(Path assets) throws IOException {
            word = new WordContextBody(Files.readAllBytes(assets.resolve("word-context-v1.bin")));
            gb = new VerseTestBody(Files.readAllBytes(assets.resolve("gb-map.bin")),
                    Files.readAllBytes(assets.resolve("gb18030.zdict")));
        }

        void valid(byte[] raw) throws IOException {
            require(raw.length >= 1 && raw.length <= 2048);
            for (byte b : raw) require(b != 0);
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw));
        }

        byte[] encode(byte[] raw, int suite) throws Exception {
            valid(raw);
            byte[] original = null;
            try {
                original = word.encode(raw, CompactSevenReview::frameSize, () -> true);
            } catch (Exception e) {
                if (!(e instanceof VerseTestCapacityFailure)) throw e;
            }
            int overhead = suite == 1 ? 42 : 58;
            if (original != null && overhead + frameSize(original.length) <= GUARANTEED) return original;
            try {
                byte[] alt = gb.encode(raw);
                if ((original == null || frameSize(alt.length) < frameSize(original.length))
                        && Arrays.equals(raw, decode(alt))) return alt;
            } catch (VerseTestFormatFailure | VerseTestCapacityFailure e) {
                if (original == null) throw e;
            }
            if (original == null) throw new VerseTestCapacityFailure();
            return original;
        }

        byte[] decode(byte[] packet) throws Exception {
            require(packet.length >= 4 && packet.length <= 2048);
            byte[] raw;
            if (packet[0] == 4) {
                require(packet.length >= 9 && (packet[4] & 32) != 0);
                raw = gb.decode(packet);
            } else {
                raw = word.decode(packet, () -> true);
            }
            valid(raw);
            return raw;
        }
    }
}

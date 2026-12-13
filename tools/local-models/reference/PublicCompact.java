import dev.zeroinput.security.message.MessageCredential;
import dev.zeroinput.security.message.MessageCredentialMode;
import dev.zeroinput.security.message.MessageFailure;
import dev.zeroinput.security.message.MessageKdf;
import dev.zeroinput.security.message.MessageKeys;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/** Standalone checker for fixed public compact passphrase samples. */
public final class PublicCompact {
    private static final String PHRASE = "public calibration passphrase v1";
    private static final String WRONG = "public calibration passphrase v2";
    private static final int BINDING_BYTES = 32;
    private static final int MAX_PAYLOAD = 156;
    private static final int MAX_WIRE = 42 + CompactSevenReview.frameSize(MAX_PAYLOAD) + 16;

    private static byte[] sample(int length) {
        if (length < 1 || length > MAX_PAYLOAD) throw new IllegalArgumentException();
        return Arrays.copyOf("public sectioned password".repeat(7).getBytes(StandardCharsets.UTF_8), length);
    }

    private static MessageCredential credential(String phrase) {
        return new MessageCredential(MessageCredentialMode.PASSPHRASE, phrase.toCharArray(), null, null);
    }

    private static void reject(byte[] binding, byte[] wire, String phrase) throws Exception {
        try (var key = credential(phrase)) {
            CompactSevenReview.open(2, binding, key, wire);
        } catch (MessageFailure expected) {
            return;
        }
        throw new IllegalStateException("Accepted a damaged public sample");
    }

    private static byte[] read(int size) throws Exception {
        byte[] input = System.in.readNBytes(size + 1);
        if (input.length != size) throw new IllegalArgumentException();
        return input;
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("derive")) {
            byte[] root = MessageKeys.INSTANCE.argon(PHRASE.getBytes(StandardCharsets.UTF_8), read(16), MessageKdf.STANDARD);
            try {
                System.out.write(root);
            } finally {
                Arrays.fill(root, (byte) 0);
            }
            return;
        }
        try (var key = credential(PHRASE)) {
            if (args.length == 2 && args[0].equals("seal")) {
                byte[] message = sample(Integer.parseInt(args[1]));
                System.out.write(CompactSevenReview.seal(2, read(BINDING_BYTES), key, message));
                return;
            }
            if (args.length != 1 || !args[0].equals("check")) throw new IllegalArgumentException();
            byte[] input = System.in.readNBytes(BINDING_BYTES + MAX_WIRE + 1);
            int size = input.length - BINDING_BYTES;
            if (size != 88 && size != 152 && size != MAX_WIRE) throw new IllegalArgumentException();
            byte[] binding = Arrays.copyOf(input, BINDING_BYTES);
            byte[] wire = Arrays.copyOfRange(input, BINDING_BYTES, input.length);
            // Only the authenticated frame determines the message length within its bucket.
            byte[] decoded = CompactSevenReview.open(2, binding, key, wire);
            try {
                if (!MessageDigest.isEqual(sample(decoded.length), decoded)) {
                    throw new IllegalStateException("Wrong public sample");
                }
                reject(binding, wire, WRONG);
                binding[0] ^= 1;
                reject(binding, wire, PHRASE);
                binding[0] ^= 1;
                wire[wire.length - 1] ^= 1;
                reject(binding, wire, PHRASE);
                System.out.write(MessageDigest.getInstance("SHA-256").digest(decoded));
            } finally {
                Arrays.fill(decoded, (byte) 0);
            }
        }
    }
}

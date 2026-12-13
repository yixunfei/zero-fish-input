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
        if (args.length != 2) throw new IllegalArgumentException();
        int length = Integer.parseInt(args[1]);
        if (length < 1 || length > 156) throw new IllegalArgumentException();
        byte[] sample = Arrays.copyOf("public sectioned password".repeat(7).getBytes(StandardCharsets.UTF_8), length);
        try (var key = credential(PHRASE)) {
            if (args[0].equals("seal")) {
                System.out.write(CompactSevenReview.seal(2, read(32), key, sample));
                return;
            }
            if (!args[0].equals("check")) throw new IllegalArgumentException();
            byte[] input = read(32 + 42 + CompactSevenReview.frameSize(length) + 16);
            byte[] binding = Arrays.copyOf(input, 32);
            byte[] wire = Arrays.copyOfRange(input, 32, input.length);
            byte[] decoded = CompactSevenReview.open(2, binding, key, wire);
            if (!MessageDigest.isEqual(sample, decoded)) throw new IllegalStateException("Wrong public sample");
            reject(binding, wire, WRONG);
            binding[0] ^= 1;
            reject(binding, wire, PHRASE);
            binding[0] ^= 1;
            wire[wire.length - 1] ^= 1;
            reject(binding, wire, PHRASE);
            System.out.write(MessageDigest.getInstance("SHA-256").digest(decoded));
        }
    }
}

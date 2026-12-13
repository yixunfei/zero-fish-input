import dev.zeroinput.security.message.MessageCredential;
import dev.zeroinput.security.message.MessageCredentialMode;
import dev.zeroinput.security.message.MessageEnvelope;
import dev.zeroinput.security.message.MessageFailure;
import dev.zeroinput.security.message.MessageKdf;
import dev.zeroinput.security.message.MessageKeys;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/** JVM side of the fixed public experiment. No input for choosing passwords or sealing data. */
public final class PublicContext {
    private static final String PUBLIC_PHRASE = "public fixture passphrase";
    private static final String WRONG_PHRASE = "different public fixture passphrase";

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException();
        int length = switch (args[0]) {
            case "derive" -> 16;
            case "check" -> 64 + 162;
            default -> throw new IllegalArgumentException();
        };
        byte[] input = System.in.readNBytes(length + 1);
        if (input.length != length) throw new IllegalArgumentException();
        if (args[0].equals("derive")) {
            byte[] password = PUBLIC_PHRASE.getBytes(StandardCharsets.UTF_8);
            byte[] root = MessageKeys.INSTANCE.argon(password, input, MessageKdf.STANDARD);
            try {
                System.out.write(root);
            } finally {
                Arrays.fill(root, (byte) 0);
            }
            return;
        }
        String cover = new String(input, 0, 64, StandardCharsets.US_ASCII);
        if (!cover.matches("[0-9a-f]{64}")) throw new IllegalArgumentException();
        byte[] wire = Arrays.copyOfRange(input, 64, input.length);
        byte[] digest = open(cover, wire, PUBLIC_PHRASE);
        requireRejection(cover, wire, WRONG_PHRASE);
        wire[wire.length - 1] ^= 1;
        requireRejection(cover, wire, PUBLIC_PHRASE);
        System.out.write(digest);
    }

    private static byte[] open(String cover, byte[] wire, String phrase) throws Exception {
        try (var credential = new MessageCredential(MessageCredentialMode.PASSPHRASE, phrase.toCharArray(), null, null)) {
            char[] decoded = new MessageEnvelope().open(cover.toCharArray(), wire, credential,
                    kdf -> kdf == MessageKdf.STANDARD);
            byte[] payload = new String(decoded).getBytes(StandardCharsets.UTF_8);
            try {
                if (payload.length != 25) throw new IllegalStateException("Unexpected public message size");
                return MessageDigest.getInstance("SHA-256").digest(payload);
            } finally {
                Arrays.fill(decoded, '\0');
                Arrays.fill(payload, (byte) 0);
            }
        }
    }

    private static void requireRejection(String cover, byte[] wire, String phrase) throws Exception {
        try {
            open(cover, wire, phrase);
        } catch (MessageFailure rejected) {
            return;
        }
        throw new IllegalStateException("Unexpected public authentication success");
    }
}

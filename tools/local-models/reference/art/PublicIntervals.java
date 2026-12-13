import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Mac;
import dev.zeroinput.security.message.MessageCredential;
import dev.zeroinput.security.message.MessageCredentialMode;
import dev.zeroinput.security.message.MessageFailure;

/** Extra checks and credentials for the original frozen samples only. */
final class PublicIntervals extends CompactIntervals {
    private static final String PUBLIC = "public calibration passphrase v1";
    private static final String WRONG = "public calibration passphrase v2";

    PublicIntervals(PublicPredictor.Section[] sections) { super(sections); }

    // Only the fixed authenticated public envelope may drive the separate generation test.
    Mac publicMapping(boolean botanical, byte[] salt, byte[] wire, String envelope, String payload) throws Exception {
        check(salt.length == 16 && wire.length == 88);
        check(PublicPredictor.hex(PublicReceiver.sha(wire)).equals(envelope));
        byte[] profile = PublicPredictor.unhex(botanical ? Rules.BOTANICAL_PROFILE : Rules.DRAWING_PROFILE);
        byte[] digest = authenticate(binding(profile, salt), wire, PUBLIC);
        check(MessageDigest.isEqual(digest, PublicPredictor.unhex(payload)));
        return mapping(salt, profile, PUBLIC);
    }

    private static byte[] authenticate(byte[] binding, byte[] wire, String phrase) throws Exception {
        try (MessageCredential key = new MessageCredential(MessageCredentialMode.PASSPHRASE,
                phrase.toCharArray(), null, null)) {
            byte[] decoded = CompactSevenReview.open(2, binding, key, wire);
            try { return PublicReceiver.sha(decoded); }
            finally { Arrays.fill(decoded, (byte)0); }
        }
    }

    private static void reject(byte[] binding, byte[] wire, String phrase) throws Exception {
        try { authenticate(binding, wire, phrase); }
        catch (MessageFailure expected) { return; }
        throw new IllegalStateException("Public authentication negative failed");
    }

    private void rejectMapping(byte[] profile, String phrase) throws Exception {
        byte[] salt = block(16, null, 0);
        try {
            byte[] wire = restore(salt, profile, phrase);
            authenticate(binding(profile, salt), wire, phrase);
        } catch (IllegalArgumentException | MessageFailure expected) { return; }
        throw new IllegalStateException("Public interval negative failed");
    }

    String verify(boolean botanical) throws Exception {
        byte[] profile = PublicPredictor.unhex(botanical ? Rules.BOTANICAL_PROFILE : Rules.DRAWING_PROFILE);
        byte[] salt = block(16, null, 0);
        byte[] wire = restore(salt, profile, PUBLIC);
        byte[] binding = binding(profile, salt);
        byte[] digest = authenticate(binding, wire, PUBLIC);
        String envelope = PublicPredictor.hex(PublicReceiver.sha(wire));
        new PublicIntervals(sections).rejectMapping(profile, WRONG);
        new PublicIntervals(sections).rejectMapping(
                PublicPredictor.unhex(botanical ? Rules.DRAWING_PROFILE : Rules.BOTANICAL_PROFILE), PUBLIC);
        reject(binding, wire, WRONG);
        binding[0] ^= 1;
        reject(binding, wire, PUBLIC);
        binding[0] ^= 1;
        wire[wire.length-1] ^= 1;
        reject(binding, wire, PUBLIC);
        return envelope + " " + PublicPredictor.hex(digest);
    }
}

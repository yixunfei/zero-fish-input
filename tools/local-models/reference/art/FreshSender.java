import java.io.*;
import java.util.Arrays;
import java.security.SecureRandom;
import dev.zeroinput.security.message.MessageCredential;
import dev.zeroinput.security.message.MessageCredentialMode;

/** Public calibration data only. Never packaged in the app. */
public final class FreshSender extends FreshTrial {
    @Override byte[] execute(DataInputStream input, String probe, String weights) throws Exception {
        int mode = input.readUnsignedByte();
        int size = input.readUnsignedByte();
        check(mode <= 2 && size >= 1 && size <= 156);
        byte[] payload = new byte[size];
        try {
            input.readFully(payload);
            return generate(mode, payload, openings(document(input), false), probe, weights);
        } finally { Arrays.fill(payload, (byte)0); }
    }

    private byte[] generate(int mode, byte[] payload, String[] source, String probe, String weights) throws Exception {
        PublicPredictor.checkModel(new File(weights));
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        try (PublicPredictor model = new PublicPredictor(probe, weights);
             MessageCredential key = new MessageCredential(MessageCredentialMode.PASSPHRASE,
                     phrase.toCharArray(), null, null)) {
            CompactWriter writer = new CompactWriter(model, false, source);
            if (mode == 1) writer.budget = 1;
            writer.cancelAfterFirst = mode == 2;
            CompactIntervals intervals = new CompactIntervals(writer.sections);
            byte[] wire = CompactSevenReview.seal(2, intervals.binding(profile, salt), key, payload);
            try {
                byte[] output = writer.generate(salt, wire, CompactIntervals.mapping(salt, profile, phrase));
                check(Arrays.equals(source, openings(text(output), true)));
                return output;
            } finally { Arrays.fill(wire, (byte)0); }
        }
    }

    public static void main(String[] args) { new FreshSender().run(args); }
}

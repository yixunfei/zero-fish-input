import java.io.*;
import java.util.Arrays;
import java.security.SecureRandom;
import dev.zeroinput.security.message.MessageCredential;
import dev.zeroinput.security.message.MessageCredentialMode;

/** Public calibration data only. Never packaged in the app. */
public final class FreshSender extends FreshTrial {
    @Override boolean isReader() { return false; }

    @Override byte[] execute(DataInputStream input, String probe, String weights) throws Exception {
        int mode = input.readUnsignedByte();
        int size = input.readUnsignedByte();
        check(mode <= 3 && size >= 1 && size <= 156);
        byte[] payload = new byte[size];
        try {
            input.readFully(payload);
            return generate(mode, payload, openings(document(input), false), probe, weights);
        } catch (PublicPredictor.NoChoices filtered) {
            throw new GenerationFailure(6);
        } catch (CompactWriter.EarlyStop stopped) {
            throw new GenerationFailure(7);
        } catch (CompactWriter.IncompleteSections incomplete) {
            throw new GenerationFailure(8);
        } catch (CompactWriter.Capacity exhausted) {
            // Fixed, content-free process results. Never expose the failing row or partial text.
            throw new GenerationFailure(switch (exhausted.limit) {
                case SECTIONS -> 11;
                case ANSWER_TOKENS -> 12;
                case PREDICTIONS -> 13;
                case BLOCK_STEPS -> 14;
                case TAIL_TOKENS -> 15;
            });
        } finally { Arrays.fill(payload, (byte)0); }
    }

    private byte[] generate(int mode, byte[] payload, String[] source, String probe, String weights) throws Exception {
        PublicPredictor.checkModel(new File(weights), this::checkpoint);
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        try (PublicPredictor model = predictor(probe, weights);
             MessageCredential key = new MessageCredential(MessageCredentialMode.PASSPHRASE,
                     phrase.toCharArray(), null, null)) {
            CompactWriter writer = new CompactWriter(model, false, source);
            Rows rows = new Rows();
            writer.observeRow = rows::add;
            measure("prepare");
            if (mode == 3) writer.retainRows();
            if (mode == 1) writer.budget = 1;
            writer.cancelAfterFirst = mode == 2;
            CompactIntervals intervals = new CompactIntervals(writer.sections);
            byte[] wire = CompactSevenReview.seal(2, intervals.binding(profile, salt), key, payload);
            try {
                var mapping = CompactIntervals.mapping(salt, profile, phrase);
                measure("seal");
                byte[] output = writer.generate(salt, wire, mapping);
                rowDigest = rows.finish();
                measure("generate");
                String document = text(output);
                check(Arrays.equals(source, openings(document, true)));
                byte[] decoded = mode == 3 ? writer.verifyVisible(document, profile, phrase)
                        : receive(document, model);
                try { check(java.security.MessageDigest.isEqual(decoded, payload)); }
                finally { Arrays.fill(decoded, (byte)0); }
                measure("selfcheck");
                return output;
            } finally { Arrays.fill(wire, (byte)0); }
        }
    }

    public static void main(String[] args) { new FreshSender().run(args); }
}

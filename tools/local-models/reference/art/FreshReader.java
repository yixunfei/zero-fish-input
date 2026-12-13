import java.io.*;

/** No fixture identities, expected outputs, original openings or token rows. */
public final class FreshReader extends FreshTrial {
    @Override byte[] execute(DataInputStream input, String probe, String weights) throws Exception {
        String carrier = document(input);
        openings(carrier, true);
        String[] sections = carrier.split("\n\n(?=## )", -1);
        PublicPredictor.Section[] parts = new PublicPredictor.Section[sections.length];
        PublicPredictor.checkModel(new File(weights));
        try (PublicPredictor model = new PublicPredictor(probe, weights)) {
            for (int i = 0; i < parts.length; i++) parts[i] = model.replay(sections[i], false);
        }
        return new CompactIntervals(parts).receive(profile, phrase);
    }

    public static void main(String[] args) { new FreshReader().run(args); }
}

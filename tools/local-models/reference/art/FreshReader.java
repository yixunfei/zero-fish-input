import java.io.*;

/** No fixture identities, expected outputs, original openings or token rows. */
public final class FreshReader extends FreshTrial {
    @Override boolean isReader() { return true; }

    @Override byte[] execute(DataInputStream input, String probe, String weights) throws Exception {
        String carrier = document(input);
        openings(carrier, true);
        PublicPredictor.checkModel(new File(weights), this::checkpoint);
        try (PublicPredictor model = predictor(probe, weights)) {
            model.tokenize("## ");
            measure("prepare");
            byte[] result = receive(carrier, model);
            measure("recover");
            return result;
        }
    }

    public static void main(String[] args) { new FreshReader().run(args); }
}

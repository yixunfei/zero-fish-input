import javax.crypto.Mac;

/** ART regeneration of two fixed public test vectors. No message, prompt or credential arguments. */
public final class PublicSender {
    private static void check(boolean condition) { PublicPredictor.require(condition); }

    public static void main(String[] args) {
        try {
            check(args.length == 1 && (args[0].equals("drawing") || args[0].equals("botanical")));
            boolean botanical = args[0].equals("botanical");
            PublicReceiver.checkModel();
            byte[] result;
            try (PublicPredictor model = new PublicPredictor()) {
                CompactWriter sender = new CompactWriter(model, botanical,
                        botanical ? Inputs.BOTANICAL : Inputs.DRAWING);
                byte[] salt = PublicPredictor.unhex(botanical ? Inputs.BOTANICAL_SALT : Inputs.DRAWING_SALT);
                byte[] wire = PublicPredictor.unhex(botanical ? Inputs.BOTANICAL_WIRE : Inputs.DRAWING_WIRE);
                Mac mapping = new PublicIntervals(sender.sections).publicMapping(botanical, salt, wire,
                        botanical ? Inputs.BOTANICAL_ENVELOPE : Inputs.DRAWING_ENVELOPE, Inputs.PAYLOAD);
                result = sender.generate(salt, wire, mapping);
                check(sender.predictions == (botanical ? 451 : 402));
                check(PublicPredictor.hex(PublicReceiver.sha(result)).equals(
                        botanical ? Rules.BOTANICAL_CARRIER : Rules.DRAWING_CARRIER));
            }
            // ADB may translate embedded newlines on Windows. Keep the public bytes exact.
            System.out.println(PublicPredictor.hex(result));
        } catch (Throwable failure) {
            System.err.println("Rejected public generation " + failure.getClass().getSimpleName());
            System.exit(1);
        }
    }
}

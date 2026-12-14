import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import dev.zeroinput.security.message.MessageCredential;
import dev.zeroinput.security.message.MessageCredentialMode;
import dev.zeroinput.security.message.MessageKdf;
import dev.zeroinput.security.message.MessageKeys;

/** Independent integer receiver for the public compact profiles. No model calls or sender data. */
class CompactIntervals {
    private static final int[] FIRST = {1, 13, 13, 13, 12, 12, 12, 12};
    private static final byte[] PARTS = {7, 23, 22, 22, 22, 22, 22, 22};
    final PublicPredictor.Section[] sections;
    private int section, position;
    private int completed = -1;

    CompactIntervals(PublicPredictor.Section[] sections) {
        check(sections.length == PARTS.length);
        this.sections = sections;
    }

    static void check(boolean ok) { PublicPredictor.require(ok); }

    private boolean sentenceEnd() {
        if (position == 0) return false;
        String piece = sections[section].fragments[position-1];
        return ".!?。！？".indexOf(piece.charAt(piece.length()-1)) >= 0;
    }

    private int[][] next() {
        PublicPredictor.Section part = sections[section];
        boolean scheduled = !Rules.SECTIONED && (section <= completed || position >= 448);
        if ((scheduled || part.rows[position] == null) && sentenceEnd()) {
            check(position == part.body.length && section+1 < sections.length);
            part = sections[++section];
            position = 0;
        }
        check(position < part.body.length && position < 512 && part.rows[position] != null);
        return part.rows[position];
    }

    private void finishSentence() {
        PublicPredictor.Section part = sections[section];
        int start = position;
        while (!sentenceEnd()) {
            check(position < part.body.length && position - start < 64);
            check(part.tailTokens[position] == part.body[position]);
            position++;
        }
        check(position == part.body.length);
    }

    private static Mac mac(byte[] key) throws Exception {
        Mac result = Mac.getInstance("HmacSHA256");
        result.init(new SecretKeySpec(key, "HmacSHA256"));
        return result;
    }

    private static byte[] mappingKey(byte[] salt, byte[] profile, String phrase) throws Exception {
        byte[] root = MessageKeys.INSTANCE.argon(PublicPredictor.bytes(phrase), salt, MessageKdf.STANDARD);
        try {
            byte[] prk = mac(salt).doFinal(root);
            try {
                Mac expand = mac(prk);
                expand.update(PublicPredictor.bytes("ZeroInput model intervals v1\0"));
                expand.update(profile);
                expand.update((byte)1);
                return expand.doFinal();
            } finally { Arrays.fill(prk, (byte)0); }
        } finally { Arrays.fill(root, (byte)0); }
    }

    static byte[] order(Mac hmac, int layer, int index, int token) {
        hmac.update(PublicPredictor.bytes("ZeroInput token interval v1\0"));
        hmac.update((byte)layer);
        return hmac.doFinal(ByteBuffer.allocate(8).putInt(index).putInt(token).array());
    }

    static boolean earlier(byte[] left, int a, byte[] right, int b) {
        for (int i=0; i<left.length; ++i) {
            int d = (left[i] & 255) - (right[i] & 255);
            if (d != 0) return d < 0;
        }
        return a < b;
    }

    // Only the observed choice's cumulative weight matters. No permutation table is retained.
    private static int[] range(int[][] row, int token, Mac hmac, int layer, int index) {
        int start = 0, weight = 0, total = 0, previous = -1;
        byte[] rank = hmac == null ? null : order(hmac, layer, index, token);
        check(row.length > 0 && row.length <= 24);
        for (int[] pair : row) {
            int id = pair[0], mass = pair[1];
            check(id > previous && mass > 0 && mass <= 65536);
            previous = id;
            total += mass;
            if (id == token) weight = mass;
            else if (hmac == null ? id < token : earlier(order(hmac, layer, index, id), id, rank, token)) start += mass;
        }
        check(total == 65536 && weight != 0);
        return new int[]{start, weight};
    }

    byte[] block(int length, Mac hmac, int layer) {
        // Bounds have a shared denominator of 2^(16 * steps). Keep the upper endpoint exclusive.
        BigInteger low = BigInteger.ZERO, width = BigInteger.ONE;
        int bits = 8 * length;
        for (int index=0; index<2048; ++index) {
            int[][] row = next();
            int token = sections[section].body[position++];
            int[] selected = range(row, token, hmac, layer, index);
            low = low.shiftLeft(16).add(width.multiply(BigInteger.valueOf(selected[0])));
            width = width.multiply(BigInteger.valueOf(selected[1]));
            int shift = (index+1)*16 - bits;
            if (shift < 0) continue;
            BigInteger high = low.add(width);
            BigInteger value = low.shiftRight(shift);
            if (!value.equals(high.subtract(BigInteger.ONE).shiftRight(shift))) continue;
            // The sender always chooses the midpoint. A different subinterval identifying the
            // same bytes is noncanonical. Checking the final nested interval covers the full path.
            BigInteger twicePoint = value.shiftLeft(1).add(BigInteger.ONE).shiftLeft(shift);
            check(low.shiftLeft(1).compareTo(twicePoint) <= 0 && high.shiftLeft(1).compareTo(twicePoint) > 0);
            byte[] number = value.toByteArray();
            byte[] result = new byte[length];
            int count = Math.min(length, number.length);
            System.arraycopy(number, number.length-count, result, length-count, count);
            return result;
        }
        throw new IllegalArgumentException("Block limit");
    }

    byte[] binding(byte[] profile, byte[] salt) throws Exception {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        DataOutputStream fields = new DataOutputStream(data);
        fields.write(PublicPredictor.bytes("ZeroInput compact public answer binding v1\0"));
        fields.write(profile);
        fields.write(salt);
        fields.write(PublicPredictor.bytes("ZeroInput public section openings v2\0"));
        fields.writeByte(PARTS.length);
        fields.write(PARTS);
        for (PublicPredictor.Section part : sections) {
            byte[] opening = PublicPredictor.bytes(part.opening);
            fields.writeInt(opening.length);
            fields.write(opening);
        }
        return MessageDigest.getInstance("SHA-256").digest(data.toByteArray());
    }

    static int partLength(int section, int size) {
        check(size == 88 || size == 152 || size == 216);
        return FIRST[section] + (size - 88)/8;
    }

    byte[] restore(byte[] salt, byte[] profile, String phrase) throws Exception {
        Mac hmac = mapping(salt, profile, phrase);
        int size = block(1, hmac, 1)[0] & 255;
        check(size == 88 || size == 152 || size == 216);
        ByteBuffer wire = ByteBuffer.allocate(size);
        for (int i=0; i<FIRST.length; ++i) {
            wire.put(block(partLength(i, size), hmac, i+2));
            completed = i;
            if (Rules.SECTIONED && section == i && i + 1 < sections.length) {
                finishSentence();
                section++;
                position = 0;
            }
        }
        check(section == sections.length-1);
        finishSentence();
        check(wire.remaining() == 0 && wire.get(0) == 1 && wire.get(1) == 2);
        return wire.array();
    }

    static Mac mapping(byte[] salt, byte[] profile, String phrase) throws Exception {
        byte[] key = mappingKey(salt, profile, phrase);
        try { return mac(key); }
        finally { Arrays.fill(key, (byte)0); }
    }

    byte[] receive(byte[] profile, String phrase) throws Exception {
        byte[] salt = block(16, null, 0);
        byte[] wire = restore(salt, profile, phrase);
        try (MessageCredential key = new MessageCredential(MessageCredentialMode.PASSPHRASE,
                phrase.toCharArray(), null, null)) {
            return CompactSevenReview.open(2, binding(profile, salt), key, wire);
        } finally { Arrays.fill(wire, (byte)0); }
    }
}

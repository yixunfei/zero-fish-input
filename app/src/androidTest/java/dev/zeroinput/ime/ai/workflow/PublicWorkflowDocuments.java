package dev.zeroinput.ime.ai.workflow;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Runs in the test APK's own process, with only Android and Java dependencies. */
public final class PublicWorkflowDocuments extends DocumentsProvider {
    public static final String TITLE = "ZeroInput Public CSV";
    public static final String SENTINEL = "public content already exists";
    public static final String CSV_A = "name,quantity,price\nNotebook,2,4.5\nClips,3,1.25\nPencil,3,3";
    public static final String CSV_B = "name,quantity,price\nPaper,1,9\nBrush,4,1.875";
    private static final String ROOT_ID = "public-root";
    private static final Pattern DESTINATION = Pattern.compile("created-[0-9]{3}\\.json");
    private static final Map<String, String> FIXTURES = new LinkedHashMap<>();
    static {
        FIXTURES.put("fixture-a.csv", CSV_A);
        FIXTURES.put("fixture-b.csv", CSV_B);
        FIXTURES.put("invalid.csv", "name,quantity,price\nx,no,2");
    }

    @Override public boolean onCreate() { return true; }

    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection == null ? new String[]{
                Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES
        } : projection);
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(Root.COLUMN_ROOT_ID, ROOT_ID);
        values.put(Root.COLUMN_DOCUMENT_ID, ROOT_ID);
        values.put(Root.COLUMN_TITLE, TITLE);
        values.put(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_CREATE);
        values.put(Root.COLUMN_MIME_TYPES, "text/csv\napplication/json");
        add(cursor, values);
        return cursor;
    }

    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        MatrixCursor cursor = documents(projection);
        addDocument(cursor, id);
        return cursor;
    }

    @Override public Cursor queryChildDocuments(String parent, String[] projection, String order)
            throws FileNotFoundException {
        if (!ROOT_ID.equals(parent)) throw new FileNotFoundException();
        MatrixCursor cursor = documents(projection);
        for (String id : FIXTURES.keySet()) addDocument(cursor, id);
        File[] files = folder().listFiles((dir, name) -> DESTINATION.matcher(name).matches());
        if (files != null) {
            for (File file : files) addDocument(cursor, file.getName());
        }
        return cursor;
    }

    @Override public boolean isChildDocument(String parent, String id) {
        return ROOT_ID.equals(parent) && (FIXTURES.containsKey(id) || DESTINATION.matcher(id).matches());
    }

    @Override public synchronized String createDocument(String parent, String mime, String name)
            throws FileNotFoundException {
        if (!ROOT_ID.equals(parent) || !"application/json".equals(mime)) throw new FileNotFoundException();
        for (int number = 100; number <= 999; number++) {
            String id = "created-" + number + ".json";
            File file = new File(folder(), id);
            if (file.exists()) continue;
            write(file, flag("nonempty") ? SENTINEL : "");
            write(new File(folder(), "last-id"), id);
            return id;
        }
        throw new FileNotFoundException();
    }

    @Override public synchronized ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        if (signal != null) signal.throwIfCanceled();
        String csv = FIXTURES.get(id);
        if (csv != null && "r".equals(mode)) {
            count("reads");
            File file = new File(folder(), id);
            if (flag("unavailable")) throw new FileNotFoundException();
            if (flag("empty")) write(file, "");
            else if (flag("too-large")) write(file, new byte[32_769]);
            else if (flag("invalid-encoding")) write(file, new byte[]{(byte) 0xC0});
            else write(file, csv);
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        File file = destination(id);
        if (!"rw".equals(mode)) throw new FileNotFoundException();
        count("writes");
        if (flag("pipe")) {
            try {
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                pipe[0].close();
                return pipe[1];
            } catch (IOException error) {
                throw new FileNotFoundException();
            }
        }
        int descriptorMode = flag("readonly") ? ParcelFileDescriptor.MODE_READ_ONLY : ParcelFileDescriptor.MODE_READ_WRITE;
        return ParcelFileDescriptor.open(file, descriptorMode);
    }

    private File folder() {
        File file = new File(getContext().getFilesDir(), "public-workflow");
        file.mkdirs();
        return file;
    }

    private File destination(String id) throws FileNotFoundException {
        if (!DESTINATION.matcher(id).matches()) throw new FileNotFoundException();
        File file = new File(folder(), id);
        if (!file.isFile()) throw new FileNotFoundException();
        return file;
    }

    private boolean flag(String name) { return new File(folder(), name + ".flag").isFile(); }

    private void count(String name) throws FileNotFoundException {
        File file = new File(folder(), name);
        try {
            int old = file.isFile() ? Integer.parseInt(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)) : 0;
            write(file, Integer.toString(old + 1));
        } catch (IOException | NumberFormatException error) {
            throw new FileNotFoundException();
        }
    }

    private static void write(File file, String value) throws FileNotFoundException {
        write(file, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void write(File file, byte[] value) throws FileNotFoundException {
        try {
            Files.write(file.toPath(), value);
        } catch (IOException error) {
            throw new FileNotFoundException();
        }
    }

    private static MatrixCursor documents(String[] projection) {
        return new MatrixCursor(projection == null ? new String[]{
                Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
                Document.COLUMN_FLAGS, Document.COLUMN_SIZE
        } : projection);
    }

    private void addDocument(MatrixCursor cursor, String id) throws FileNotFoundException {
        boolean root = ROOT_ID.equals(id);
        String csv = FIXTURES.get(id);
        long size = root ? 0 : csv != null ? csv.getBytes(StandardCharsets.UTF_8).length : destination(id).length();
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(Document.COLUMN_DOCUMENT_ID, id);
        values.put(Document.COLUMN_DISPLAY_NAME, root ? TITLE : csv != null ? id : "result-" + id);
        String fileType = csv != null ? "text/csv" : flag("type-changed") ? "text/plain" : "application/json";
        values.put(Document.COLUMN_MIME_TYPE, root ? Document.MIME_TYPE_DIR : fileType);
        values.put(Document.COLUMN_FLAGS, root ? Document.FLAG_DIR_SUPPORTS_CREATE : 0);
        values.put(Document.COLUMN_SIZE, size);
        add(cursor, values);
    }

    private static void add(MatrixCursor cursor, Map<String, ?> values) {
        String[] names = cursor.getColumnNames();
        Object[] row = new Object[names.length];
        for (int index = 0; index < names.length; index++) row[index] = values.get(names[index]);
        cursor.addRow(row);
    }
}

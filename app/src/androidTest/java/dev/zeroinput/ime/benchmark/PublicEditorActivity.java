package dev.zeroinput.ime.benchmark;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.view.WindowManager;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** Fixed public editor in the test APK's process, with a real remote InputConnection. */
public final class PublicEditorActivity extends Activity {
    static final String READY = "public_editor_ready";
    static final String LEARNING = "public_editor_learning";
    static final int PREPARE = 1, READ = 2, CLOSE = 3;
    static final int SLOW = 1;
    static final int HOLD = 1, UNICODE = 2, SELECTED = 3;
    static final long LOOKUP = 1, COMPOSE = 2, COMMIT = 3, DELETE = 4;
    static final int OTHER = 0, CHINESE_COMMITTED = 1, FLAG_DELETED = 2, ACCENT_DELETED = 3,
        EMOJI_DELETED = 4, SELECTION_DELETED = 5, HAS_COMPOSITION = 6;
    private static final String EMOJI = "x👩🏽‍🚀";
    private static final String ACCENT = EMOJI + "e\u0301";
    private static final String FLAG = ACCENT + "🇨🇳";

    private final long[] events = new long[2048];
    private int eventSize;
    private EditText editor;
    private boolean slow;
    private boolean reject;
    private int imeUid;

    @Override @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(null);
        ResultReceiver ready = getIntent().getParcelableExtra(READY);
        if (ready == null) { finish(); return; }
        try {
            String pkg = getPackageName();
            imeUid = getPackageManager().getApplicationInfo(pkg.substring(0, pkg.length() - 5), 0).uid;
        } catch (PackageManager.NameNotFoundException missing) {
            finish();
            return;
        }
        editor = new EditText(this) {
            @Override public InputConnection onCreateInputConnection(EditorInfo info) {
                InputConnection connection = super.onCreateInputConnection(info);
                return connection == null ? null : recordingConnection(connection);
            }
        };
        editor.setSingleLine();
        if (!getIntent().getBooleanExtra(LEARNING, false)) {
            editor.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        }
        editor.setSaveEnabled(false);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        setContentView(editor);
        editor.requestFocus();
        Bundle reply = new Bundle();
        reply.putInt("pid", Process.myPid());
        reply.putParcelable("commands", new Messenger(new Handler(Looper.getMainLooper(), this::handleCommand)));
        ready.send(0, reply);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && editor != null) getSystemService(InputMethodManager.class).showSoftInput(editor, 0);
    }

    private boolean handleCommand(Message request) {
        if (request.sendingUid != imeUid) return false;
        Message reply = Message.obtain();
        switch (request.what) {
            case PREPARE:
                prepare(request.arg1 == SLOW, request.arg2, request.getData().getBoolean("reject"));
                break;
            case READ:
                reply.getData().putLongArray("events", Arrays.copyOf(events, eventSize));
                reply.getData().putInt("state", state());
                break;
            case CLOSE:
                finish();
                break;
            default:
                return false;
        }
        try {
            if (request.replyTo != null) request.replyTo.send(reply);
        } catch (RemoteException gone) {
            finish();
        }
        return true;
    }

    private void prepare(boolean slower, int seed, boolean rejectEdits) {
        slow = slower;
        reject = rejectEdits;
        String text = switch (seed) {
            case HOLD -> "publicbenchmarkpublicbenchmarkpublicbenchmarkpublicbenchmark";
            case UNICODE -> FLAG;
            case SELECTED -> "xABCy";
            default -> "";
        };
        BaseInputConnection.removeComposingSpans(editor.getText());
        editor.getText().replace(0, editor.length(), text);
        if (seed == SELECTED) editor.setSelection(1, 4); else editor.setSelection(text.length());
        eventSize = 0;
    }

    private int state() {
        return switch (editor.getText().toString()) {
            case "你好" -> CHINESE_COMMITTED;
            case ACCENT -> FLAG_DELETED;
            case EMOJI -> ACCENT_DELETED;
            case "x" -> EMOJI_DELETED;
            case "xy" -> SELECTION_DELETED;
            default -> editor.length() > 0 && BaseInputConnection.getComposingSpanStart(editor.getText()) >= 0
                ? HAS_COMPOSITION : OTHER;
        };
    }

    private InputConnection recordingConnection(InputConnection connection) {
        return new InputConnectionWrapper(connection, false) {
            @Override public boolean setComposingText(CharSequence text, int cursor) {
                return record(COMPOSE, 8, () -> super.setComposingText(text, cursor));
            }

            @Override public boolean commitText(CharSequence text, int cursor) {
                return record(COMMIT, 18, () -> !reject && super.commitText(text, cursor));
            }

            @Override public CharSequence getTextBeforeCursor(int length, int flags) {
                long start = System.nanoTime();
                if (slow) SystemClock.sleep(46);
                CharSequence text = super.getTextBeforeCursor(length, flags);
                add(LOOKUP, start, text != null);
                return text;
            }

            @Override public boolean deleteSurroundingText(int before, int after) {
                return record(DELETE, 5, () -> !reject && super.deleteSurroundingText(before, after));
            }
        };
    }

    private boolean record(long kind, long delayMs, BooleanSupplier operation) {
        long start = System.nanoTime();
        if (slow) SystemClock.sleep(delayMs);
        boolean accepted = operation.getAsBoolean();
        add(kind, start, accepted);
        return accepted;
    }

    private void add(long kind, long start, boolean accepted) {
        long end = System.nanoTime();
        if (eventSize == events.length) return;
        events[eventSize++] = kind;
        events[eventSize++] = start;
        events[eventSize++] = end;
        events[eventSize++] = accepted ? 1 : 0;
    }
}

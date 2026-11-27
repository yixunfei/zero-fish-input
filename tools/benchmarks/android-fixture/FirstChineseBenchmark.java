package dev.zeroinput.ime.benchmark;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.BooleanSupplier;

/** Runs in the test package so observing first input cannot start ZeroInput. */
public final class FirstChineseBenchmark extends Instrumentation {
    private static final String APP = "dev.zeroinput.ime.debug";
    private static final String IME = APP + "/dev.zeroinput.ime.ZeroInputService";
    private static final String LATIN = "com.android.inputmethod.latin";
    private static final String TARGET = "你好";
    private static final long ENTRY_GAP_MS = 8000;
    private Bundle arguments;
    private Editor fixture;
    private UiAutomation automation;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        arguments = args;
        start();
    }

    @Override public void onStart() {
        Bundle outcome = new Bundle();
        try {
            automation = getUiAutomation();
            var service = automation.getServiceInfo();
            service.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            automation.setServiceInfo(service);
            measure(arguments.getString("entry"), outcome);
            finish(Activity.RESULT_OK, outcome);
        } catch (IOException | RuntimeException | AssertionError failure) {
            outcome.putString("failure", failure.toString());
            finish(Activity.RESULT_CANCELED, outcome);
        } finally {
            if (fixture != null) runOnMainSync(fixture::finish);
        }
    }

    private void measure(String entry, Bundle outcome) throws IOException {
        long entryStart = SystemClock.uptimeMillis();
        switch (entry) {
            case "direct": break;
            case "settings":
                launch("settings.MainActivity", "settings.MainActivity");
                break;
            case "ai":
                launch("ai.AiAssistantLauncherActivity", "ai.AiAssistantActivity");
                break;
            default: throw new IllegalArgumentException("Unexpected benchmark entry");
        }
        fixture = (Editor) startActivitySync(new Intent(getTargetContext(), Editor.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        await(() -> keyboard(LATIN) != null, 6000, "AOSP keyboard");
        if ("direct".equals(entry) && !shell("pidof " + APP).isEmpty())
            throw new IllegalStateException("ZeroInput started before the direct request");
        if (!"direct".equals(entry)) {
            long remaining = entryStart + ENTRY_GAP_MS - SystemClock.uptimeMillis();
            if (remaining < 200) throw new IllegalStateException("Missed fixed entry interval");
            SystemClock.sleep(remaining - 200);
        }
        if (!shell("run-as " + APP + " pwd").endsWith("/" + APP))
            throw new IllegalStateException("Could not access the debug deployment state");
        outcome.putString("verified_before_request", verifiedDeployment() ? "yes" : "no");
        if (!"direct".equals(entry)) SystemClock.sleep(Math.max(0, entryStart + ENTRY_GAP_MS - SystemClock.uptimeMillis()));
        long start = SystemClock.uptimeMillis();
        if (!"direct".equals(entry)) outcome.putLong("entry_gap_ms", start - entryStart);
        if (!shell("ime set " + IME).contains("selected"))
            throw new IllegalStateException("Could not select ZeroInput");
        String pinyin = "nihao";
        for (int index = 1; index <= pinyin.length(); index++) {
            click(awaitKey(pinyin.substring(index - 1, index), false));
            String prefix = pinyin.substring(0, index);
            await(() -> prefix.equals(fixture.composing), 2000, "accepted composing key " + index);
        }
        await(() -> fixture.firstCompositionMs != 0, 1000, "first accepted composing key");
        if (fixture.firstCompositionMs < start) throw new IllegalStateException("Unexpected first composing time");
        outcome.putLong("key_ms", fixture.firstCompositionMs - start);
        AccessibilityNodeInfo candidate = awaitKey(TARGET, true);
        outcome.putLong("candidate_ms", SystemClock.uptimeMillis() - start);
        click(candidate);
        await(() -> fixture.commitMs != 0, 3000, "accepted candidate commit");
        outcome.putLong("commit_ms", fixture.commitMs - start);
        outcome.putString("verified_after_commit", verifiedDeployment() ? "yes" : "no");
    }

    private boolean verifiedDeployment() throws IOException {
        String size = shell("run-as " + APP + " stat -c %s no_backup/rime/verified-generation");
        return !size.isEmpty() && Long.parseLong(size) > 0;
    }

    private void launch(String component, String resumed) throws IOException {
        String result = shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "
            + APP + "/dev.zeroinput.ime." + component);
        if (result.contains("Status: ok")) {
            for (String line : shell("dumpsys activity activities").split("\\n")) {
                if (line.contains("mResumedActivity") && line.contains("/dev.zeroinput.ime." + resumed)) return;
            }
        }
        throw new IllegalStateException("Wrong entry activity");
    }

    private String shell(String command) throws IOException {
        try (var stream = new ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))) {
            var output = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            for (int count; (count = stream.read(buffer)) != -1;) output.write(buffer, 0, count);
            return new String(output.toByteArray(), StandardCharsets.UTF_8).trim();
        }
    }

    private AccessibilityNodeInfo awaitKey(String label, boolean candidate) {
        AccessibilityNodeInfo[] match = new AccessibilityNodeInfo[1];
        await(() -> {
            match[0] = find(keyboard(APP), label, candidate);
            return match[0] != null;
        }, 25000, candidate ? "correct selectable candidate" : "visible keyboard key");
        return match[0];
    }

    private AccessibilityNodeInfo keyboard(String pkg) {
        for (AccessibilityWindowInfo window : automation.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root != null && pkg.contentEquals(root.getPackageName())) return root;
        }
        return null;
    }

    private AccessibilityNodeInfo find(AccessibilityNodeInfo node, String label, boolean candidate) {
        if (node == null) return null;
        String description = String.valueOf(node.getContentDescription());
        if (node.isVisibleToUser() && node.isEnabled() && node.isClickable() &&
            (label.contentEquals(String.valueOf(node.getText())) ||
                (!candidate && description.equals(label)))) {
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            if (!bounds.isEmpty()) return node;
        }
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo child = find(node.getChild(index), label, candidate);
            if (child != null) return child;
        }
        return null;
    }

    private void click(AccessibilityNodeInfo node) {
        if (!node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            throw new IllegalStateException("Visible keyboard action was rejected");
    }

    private void await(BooleanSupplier ready, long timeout, String endpoint) {
        long deadline = SystemClock.uptimeMillis() + timeout;
        while (!ready.getAsBoolean()) {
            if (SystemClock.uptimeMillis() >= deadline)
                throw new IllegalStateException("Missing " + endpoint);
            SystemClock.sleep(25);
        }
    }

    public static final class Editor extends Activity {
        private EditText editor;
        private volatile String composing = "";
        private volatile long firstCompositionMs;
        private volatile long commitMs;

        @Override public void onCreate(Bundle saved) {
            super.onCreate(null);
            editor = new EditText(this) {
                @Override public InputConnection onCreateInputConnection(EditorInfo info) {
                    InputConnection connection = super.onCreateInputConnection(info);
                    if (connection == null) return null;
                    return new InputConnectionWrapper(connection, false) {
                        @Override public boolean setComposingText(CharSequence text, int cursor) {
                            boolean accepted = super.setComposingText(text, cursor);
                            if (accepted) {
                                if (firstCompositionMs == 0 && "n".contentEquals(text))
                                    firstCompositionMs = SystemClock.uptimeMillis();
                                composing = text.toString().replace(" ", "").replace("'", "");
                            }
                            return accepted;
                        }

                        @Override public boolean commitText(CharSequence text, int cursor) {
                            boolean accepted = super.commitText(text, cursor);
                            if (accepted && TARGET.contentEquals(text) && TARGET.contentEquals(getText()))
                                commitMs = SystemClock.uptimeMillis();
                            return accepted;
                        }
                    };
                }
            };
            editor.setSingleLine();
            editor.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            editor.setSaveEnabled(false);
            setContentView(editor);
            editor.requestFocus();
        }

        @Override public void onWindowFocusChanged(boolean focused) {
            super.onWindowFocusChanged(focused);
            if (focused) editor.post(() -> {
                if (hasWindowFocus()) getSystemService(InputMethodManager.class).showSoftInput(editor, 0);
            });
        }
    }
}

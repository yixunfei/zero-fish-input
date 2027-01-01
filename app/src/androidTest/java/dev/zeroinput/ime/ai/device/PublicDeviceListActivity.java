package dev.zeroinput.ime.ai.device;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Public list in the fixture APK, with no dependencies on the app under test. */
public final class PublicDeviceListActivity extends Activity {
    public static final String MARKER = "Public lower list marker";
    public static final int MARKER_INDEX = 5;
    public static final int ROWS = 12;
    public static final int ROW_DP = 160;
    public static final String COUNTER = "public-list-actions.txt";
    public static final String SENSITIVE = "public-list-sensitive.flag";
    public static final String SEARCH = "public-list-search.flag";
    private int handledActions;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        writeCounter();
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setFocusableInTouchMode(true);
        if (new File(getFilesDir(), SENSITIVE).isFile()) {
            EditText field = new EditText(this);
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            field.setHint("Public protected field");
            content.addView(field);
        }
        ScrollView scroll = new ScrollView(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                // Keep the marker below the initial viewport and inside the next page on tall phones.
                int page = Math.min(MeasureSpec.getSize(heightSpec), dp((MARKER_INDEX - 1) * ROW_DP));
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(page, MeasureSpec.EXACTLY));
            }

            @Override public boolean performAccessibilityAction(int action, Bundle args) {
                boolean handled = super.performAccessibilityAction(action, args);
                if (handled) {
                    handledActions++;
                    writeCounter();
                }
                return handled;
            }
        };
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        boolean withSearch = new File(getFilesDir(), SEARCH).isFile();
        if (withSearch) scroll.setContentDescription("Public list");
        for (int i = 0; i < ROWS; i++) {
            if (withSearch && i == 0) {
                EditText search = new EditText(this);
                search.setInputType(InputType.TYPE_CLASS_TEXT);
                search.setHint("Public search");
                rows.addView(search, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ROW_DP)));
                continue;
            }
            TextView row = new TextView(this);
            row.setText(i == MARKER_INDEX ? MARKER : "Public list row " + (i + 1));
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), 0, dp(16), 0);
            rows.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ROW_DP)));
        }
        scroll.addView(rows);
        content.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(content);
        content.requestFocus();
    }

    private void writeCounter() {
        try {
            File target = new File(getFilesDir(), COUNTER);
            Files.write(target.toPath(), Integer.toString(handledActions).getBytes(StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new IllegalStateException("Public action counter unavailable", error);
        }
    }

    private int dp(int value) { return (int)(getResources().getDisplayMetrics().density * value); }
}

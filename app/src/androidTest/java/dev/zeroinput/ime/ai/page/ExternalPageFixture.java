package dev.zeroinput.ime.ai.page;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Public, fixed data only. This component runs in the separate test APK UID. */
public final class ExternalPageFixture extends Activity {
    private static final String PUBLIC_SCROLL_STEPS = "public_device_agent_scroll_steps";
    private static final int MAX_SCROLL_STEPS = 300;
    private EditText editor;
    private ScrollView publicScroll;
    private Runnable scrollStep;

    @Override public void onCreate(Bundle state) {
        super.onCreate(null);
        if (getIntent().hasExtra(PUBLIC_SCROLL_STEPS)) {
            showPublicScrollPage();
            return;
        }
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(24, 70, 24, 24);
        body.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                view.setPadding(bars.left + 24, bars.top + 24, bars.right + 24, bars.bottom + 24);
            }
            return insets;
        });
        body.addView(label("Public first reference"));
        body.addView(label("Public unchecked reference"));
        EditText password = new EditText(this);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setText("Public password fixture");
        password.setSaveEnabled(false);
        body.addView(password);
        TextView hidden = label("Public invisible fixture");
        hidden.setVisibility(View.GONE);
        body.addView(hidden);
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            TextView sensitive = label("Public sensitive fixture");
            sensitive.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES);
            body.addView(sensitive);
        }
        editor = new EditText(this);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        editor.setText("Public editable fixture");
        editor.setSaveEnabled(false);
        body.addView(editor);
        Button clickTarget = new Button(this);
        clickTarget.setText("Public click target");
        TextView clickResult = label("Public click result: not clicked");
        clickTarget.setOnClickListener(view -> clickResult.setText("Public click result: clicked"));
        body.addView(clickTarget);
        body.addView(clickResult);
        LinearLayout filler = new LinearLayout(this);
        filler.setOrientation(LinearLayout.VERTICAL);
        for (int index = 0; index < 8; index++) filler.addView(label("Public scroll row " + index));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(filler);
        body.addView(scroll);
        setContentView(body);
        editor.requestFocus();
    }

    private TextView label(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(18);
        view.setSaveEnabled(false);
        return view;
    }

    private void showPublicScrollPage() {
        publicScroll = new ScrollView(this);
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        for (int index = 1; index <= 120; index++) {
            rows.addView(label("Public device agent fixture row " + index));
        }
        publicScroll.addView(rows);
        setContentView(publicScroll);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        int steps = intent.getIntExtra(PUBLIC_SCROLL_STEPS, 0);
        if (publicScroll == null || steps < 1 || steps > MAX_SCROLL_STEPS || !hasWindowFocus()) return;
        cancelPublicScroll();
        scrollStep = new Runnable() {
            private int sent;

            @Override public void run() {
                if (!hasWindowFocus()) return;
                publicScroll.scrollTo(0, sent++ % 2 == 0 ? 96 : 0);
                if (sent < steps) publicScroll.postDelayed(this, 120);
            }
        };
        publicScroll.post(scrollStep);
    }

    @Override protected void onPause() {
        cancelPublicScroll();
        super.onPause();
    }

    private void cancelPublicScroll() {
        if (scrollStep != null) publicScroll.removeCallbacks(scrollStep);
        scrollStep = null;
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && editor != null) editor.post(() -> {
            if (!isFinishing() && hasWindowFocus())
                getSystemService(InputMethodManager.class).showSoftInput(editor, 0);
        });
    }

    @Override public void onSaveInstanceState(Bundle state) {}
}

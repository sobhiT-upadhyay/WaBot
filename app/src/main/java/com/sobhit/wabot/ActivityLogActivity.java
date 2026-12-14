package com.sobhit.wabot;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** Standalone audit Activity delegating layout rendering to ActivityRenderer. */
public class ActivityLogActivity extends Activity {
    private LinearLayout root;
    private final ActivityRenderer.State renderState = new ActivityRenderer.State();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(UiKit.BG);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        Button shareBtn = UiKit.outlineButton(this, "Share", v -> ActivityRenderer.shareLog(this, ActivityLog.all(this)), 36);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.rightMargin = UiKit.dp(this, 6);
        actions.addView(shareBtn, slp);

        Button clearBtn = UiKit.outlineButton(this, "Clear", v -> ActivityRenderer.confirmClear(this, this::render), 36);
        clearBtn.setTextColor(UiKit.DANGER_TEXT);
        actions.addView(clearBtn);

        shell.addView(UiKit.topBar(this, "Activity", actions, true));

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        UiKit.polishScroll(sv);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 16), UiKit.dp(this, 16), UiKit.dp(this, 16));
        sv.addView(root);
        shell.addView(UiKit.maxWidthContainer(this, sv),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(shell);
    }

    @Override protected void onResume() {
        super.onResume();
        if (!MainActivity.unlocked(this)) { finish(); return; }
        render();
    }

    private void render() {
        ActivityRenderer.render(this, root, renderState, false, this::render);
    }
}

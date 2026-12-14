package com.sobhit.wabot;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Offline setup, couple playbook, and anchored error guide loaded from assets/guide.html. */
public class GuideActivity extends Activity {
    static final String EXTRA_ANCHOR = "com.sobhit.wabot.ANCHOR";
    private WebView webView;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(UiKit.BG);
        shell.addView(UiKit.topBar(this, "Setup & Error Guide", null, true));

        String rawAnchor = getIntent() != null ? getIntent().getStringExtra(EXTRA_ANCHOR) : null;
        String targetUrl = "file:///android_asset/guide.html"
                + (DraftLogic.isValidGuideAnchor(rawAnchor) ? "#" + rawAnchor : "");

        try {
            webView = new WebView(this);
            webView.setBackgroundColor(UiKit.BG);
            if (Build.VERSION.SDK_INT >= 29) webView.setForceDarkAllowed(false);
            webView.getSettings().setJavaScriptEnabled(false);
            webView.getSettings().setAllowFileAccess(false);
            webView.getSettings().setAllowContentAccess(false);
            webView.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                    String url = req != null && req.getUrl() != null ? req.getUrl().toString() : "";
                    return !url.startsWith("file:///android_asset/guide.html");
                }
            });
            webView.loadUrl(targetUrl);
            shell.addView(webView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        } catch (Throwable ignored) {
            ScrollView sv = new ScrollView(this);
            TextView tv = UiKit.text(this, "Could not open WebView. View assets/guide.html for setup docs.",
                    14, UiKit.INK_SEC, false);
            int p = UiKit.dp(this, 16);
            tv.setPadding(p, p, p, p);
            sv.addView(tv);
            shell.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }
        setContentView(shell);
    }

    @Override protected void onResume() {
        super.onResume();
        if (!MainActivity.unlocked(this)) finish();
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}

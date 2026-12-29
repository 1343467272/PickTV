package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.view.Gravity;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

/** In-app browser for the Node sidecar configuration center. */
public final class NodeWebsiteDialog extends FrameLayout implements DialogInterface.OnDismissListener {
    private final String url;
    private final WebView webView;
    private final TextView errorView;

    private NodeWebsiteDialog(Context context, String url) {
        super(context);
        this.url = url;
        setBackgroundColor(Color.WHITE);
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        setMinimumWidth((int) (metrics.widthPixels * 0.9f));
        setMinimumHeight((int) (metrics.heightPixels * 0.85f));
        webView = new WebView(context);
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setAllowFileAccess(false);
        webView.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) { return false; }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                if (request.isForMainFrame()) showError();
            }
            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
                if (request.isForMainFrame() && response.getStatusCode() >= 400) showError();
            }
        });
        addView(webView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        errorView = new TextView(context);
        errorView.setText("配置中心加载失败");
        errorView.setGravity(Gravity.CENTER);
        errorView.setTextColor(Color.DKGRAY);
        errorView.setFocusable(true);
        errorView.setClickable(true);
        errorView.setVisibility(GONE);
        errorView.setOnClickListener(v -> retry());
        addView(errorView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    public static void show(Context context, String url) {
        NodeWebsiteDialog view = new NodeWebsiteDialog(context, url);
        WebDialog.create(view).show();
        view.webView.loadUrl(url);
    }

    private void showError() {
        webView.setVisibility(INVISIBLE);
        errorView.setVisibility(VISIBLE);
        errorView.setText("配置中心加载失败，点击重试");
    }

    private void retry() {
        errorView.setVisibility(GONE);
        webView.setVisibility(VISIBLE);
        webView.loadUrl(url);
    }

    @Override public void onDismiss(DialogInterface ignored) {
        webView.stopLoading();
        webView.setWebViewClient(null);
        webView.destroy();
    }
}

package com.fongmi.android.tv.watchparty;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class WatchPartyChatOverlay {

    private static final long ANIMATION_MILLIS = 160L;

    private final WatchPartyChatQueue queue = new WatchPartyChatQueue();
    private final Map<String, TextView> views = new HashMap<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ViewGroup parent;
    private final LinearLayout container;
    private final Runnable cleanup = this::removeExpired;
    private final View.OnLayoutChangeListener layoutListener = (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> updateWidth();

    public WatchPartyChatOverlay(ViewGroup parent) {
        this.parent = parent;
        this.container = createContainer(parent.getContext());
        parent.addView(container, createLayoutParams(parent.getContext()));
        parent.addOnLayoutChangeListener(layoutListener);
        updateWidth();
    }

    public void show(WatchPartyModels.ChatMessage message) {
        if (!queue.add(message, SystemClock.uptimeMillis())) return;
        render();
        scheduleCleanup();
    }

    public void clear() {
        handler.removeCallbacks(cleanup);
        queue.clear();
        for (TextView view : views.values()) view.animate().cancel();
        views.clear();
        container.removeAllViews();
        container.setVisibility(View.GONE);
    }

    public void destroy() {
        clear();
        parent.removeOnLayoutChangeListener(layoutListener);
        parent.removeView(container);
    }

    LinearLayout viewForTest() {
        return container;
    }

    private LinearLayout createContainer(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.START);
        layout.setClipChildren(false);
        layout.setClipToPadding(false);
        layout.setClickable(false);
        layout.setFocusable(false);
        layout.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        layout.setVisibility(View.GONE);
        return layout;
    }

    private ViewGroup.LayoutParams createLayoutParams(Context context) {
        boolean television = isTelevision(context);
        int horizontalMargin = dp(context, television ? 24 : 16);
        int topMargin = dp(context, television ? 24 : 56);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.TOP);
        params.setMargins(horizontalMargin, topMargin, horizontalMargin, 0);
        return params;
    }

    private void render() {
        List<WatchPartyChatQueue.Entry> current = queue.snapshot();
        Set<String> active = new HashSet<>();
        for (WatchPartyChatQueue.Entry entry : current) active.add(entry.messageId());
        for (String id : Set.copyOf(views.keySet())) {
            if (active.contains(id)) continue;
            TextView removed = views.remove(id);
            container.removeView(removed);
        }
        for (WatchPartyChatQueue.Entry entry : current) {
            if (views.containsKey(entry.messageId())) continue;
            TextView view = createMessageView(entry);
            views.put(entry.messageId(), view);
            container.addView(view);
            view.setAlpha(0f);
            view.setTranslationY(-dp(parent.getContext(), 6));
            view.animate().alpha(1f).translationY(0f).setDuration(ANIMATION_MILLIS).start();
        }
        container.setVisibility(current.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private TextView createMessageView(WatchPartyChatQueue.Entry entry) {
        Context context = parent.getContext();
        TextView view = new TextView(context);
        String nickname = entry.nickname().isEmpty() ? "?" : entry.nickname();
        SpannableString content = new SpannableString(nickname + ": " + entry.text());
        content.setSpan(new StyleSpan(Typeface.BOLD), 0, nickname.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        view.setText(content);
        view.setTextColor(Color.WHITE);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, isTelevision(context) ? 16 : 14);
        view.setMaxLines(2);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setClickable(false);
        view.setFocusable(false);
        view.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        int horizontal = dp(context, 10);
        int vertical = dp(context, 7);
        view.setPadding(horizontal, vertical, horizontal, vertical);
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xCC17191D);
        background.setCornerRadius(dp(context, 6));
        view.setBackground(background);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(context, 6);
        view.setLayoutParams(params);
        return view;
    }

    private void removeExpired() {
        long now = SystemClock.uptimeMillis();
        if (!queue.removeExpired(now)) {
            scheduleCleanup();
            return;
        }
        List<WatchPartyChatQueue.Entry> current = queue.snapshot();
        Set<String> active = new HashSet<>();
        for (WatchPartyChatQueue.Entry entry : current) active.add(entry.messageId());
        for (String id : Set.copyOf(views.keySet())) {
            if (active.contains(id)) continue;
            TextView view = views.remove(id);
            view.animate().alpha(0f).setDuration(ANIMATION_MILLIS).withEndAction(() -> {
                container.removeView(view);
                if (views.isEmpty()) container.setVisibility(View.GONE);
            }).start();
        }
        scheduleCleanup();
    }

    private void scheduleCleanup() {
        handler.removeCallbacks(cleanup);
        long next = queue.nextExpiry();
        if (next > 0) handler.postDelayed(cleanup, Math.max(1, next - SystemClock.uptimeMillis()));
    }

    private void updateWidth() {
        int width = parent.getWidth();
        if (width <= 0) return;
        int absoluteMax = dp(parent.getContext(), isTelevision(parent.getContext()) ? 480 : 360);
        int maxWidth = Math.max(1, Math.min(absoluteMax, Math.round(width * 0.6f)));
        for (TextView view : views.values()) view.setMaxWidth(maxWidth);
        container.setLayoutParams(withWidth(container.getLayoutParams(), maxWidth));
    }

    private ViewGroup.LayoutParams withWidth(ViewGroup.LayoutParams params, int width) {
        params.width = width;
        return params;
    }

    private static boolean isTelevision(Context context) {
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION;
    }

    private static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }
}

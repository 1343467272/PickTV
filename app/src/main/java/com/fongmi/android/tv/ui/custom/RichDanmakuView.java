package com.fongmi.android.tv.ui.custom;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.transition.Transition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

/** Hardware accelerated rich-danmaku overlay. Unknown effects render as text. */
public final class RichDanmakuView extends View {
    // Only tolerate the few milliseconds needed for the first UI frame; a
    // larger tolerance makes several glyphs visible at once on entry.
    private static final float SCROLL_ENTRY_TOLERANCE = 0.01f;
    private static final long BADGE_PRELOAD_MS = 30_000;
    private static final int BADGE_PRELOAD_LIMIT = 24;
    private static final int BADGE_LOAD_CONCURRENCY = 8;
    private static final int[] PORTRAIT_PHOTO_IDS = {614810,415829,220453,774909,2379004,1239291,1222271,733872,1681010,91227,1181686,1130626,1043471,1040880,1036623,1674752,1587009,697509,712513,874158,428364};
    public static final class EffectsConfig {
        public boolean enabled = true, auto = true, randomColor = true, gradient = true, trail = true, badge = true, bubble = true, heart = true;
        public float textScale = 1f;
        public float scrollAreaRatio = .5f, lineSpacing = 1.4f;
        public int maxScrollLines, maxTopLines, maxBottomLines;
        public boolean allowOverlap;
    }
    public static final class Item {
        public final int sequence;
        public final long timeMs, durationMs;
        public final int type, color;
        public final float size;
        public final String text, effect;
        public final Map<String, Object> data;
        public Item(long timeMs, long durationMs, int type, int color, float size, String text, String effect) {
            this(0, timeMs, durationMs, type, color, size, text, effect, Collections.emptyMap());
        }
        public Item(long timeMs, long durationMs, int type, int color, float size, String text, String effect, Map<String, Object> data) {
            this(0, timeMs, durationMs, type, color, size, text, effect, data);
        }
        public Item(int sequence, long timeMs, long durationMs, int type, int color, float size, String text, String effect, Map<String, Object> data) {
            this.sequence = Math.max(0, sequence);
            this.timeMs = Math.max(0, timeMs); this.durationMs = Math.max(1, durationMs);
            this.type = type; this.color = color; this.size = size; this.text = text == null ? "" : text;
            this.effect = effect == null ? "" : effect.toLowerCase(java.util.Locale.ROOT);
            this.data = data == null ? Collections.emptyMap() : Collections.unmodifiableMap(new java.util.HashMap<>(data));
        }
    }
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Map<String, Float> widthCache = new LinkedHashMap<String, Float>(256, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Float> e) { return size() > 512; }
    };
    private List<Item> items = Collections.emptyList();
    private final RichDanmakuPlaybackState playbackState = new RichDanmakuPlaybackState();
    private final StableDanmakuLanes lanes = new StableDanmakuLanes();
    private long lastBadgePreloadPositionMs = Long.MIN_VALUE;
    private int maxVisible = 48;
    /**
     * Whether this overlay is allowed to run at all. It stays false while the user keeps
     * 高级弹幕特效 off (the standard piliplus-style renderer paints the danmaku then), so the
     * overlay neither animates nor preloads badge images for content nobody can see. While it is
     * true the overlay also keeps preparing frames at alpha 0 until its first frame lands, which is
     * what promotes it to the visible renderer.
     */
    private boolean active;
    private EffectsConfig effects = new EffectsConfig();
    private boolean firstFramePending;
    private Runnable firstFrameListener;
    private final Map<String, Bitmap> badgeImages = new LinkedHashMap<>();
    private final Set<String> badgeLoads = new HashSet<>();
    private final Set<String> suppressedItems = new HashSet<>();
    private final Map<String, Integer> resolvedScrollLanes = new HashMap<>();
    private final Set<String> enteredScrollItems = new HashSet<>();
    private final Runnable frameCallback = new Runnable() {
        @Override public void run() {
            playbackState.consumeFrame();
            if (!shouldAnimate()) return;
            long positionMs = currentPositionMs();
            if (lastBadgePreloadPositionMs == Long.MIN_VALUE ||
                    Math.abs(positionMs - lastBadgePreloadPositionMs) >= 1000) {
                preloadUpcomingBadges(positionMs);
            }
            postInvalidateOnAnimation();
            scheduleFrame();
        }
    };

    public RichDanmakuView(Context context, @Nullable AttributeSet attrs) { super(context, attrs); setLayerType(View.LAYER_TYPE_HARDWARE, null); }
    public void setItems(List<Item> value) {
        items = value == null ? new ArrayList<>() : new ArrayList<>(value);
        suppressedItems.clear();
        resolvedScrollLanes.clear();
        enteredScrollItems.clear();
        firstFramePending = !items.isEmpty();
        items.sort((left, right) -> left.timeMs == right.timeMs
                ? Integer.compare(left.sequence, right.sequence)
                : Long.compare(left.timeMs, right.timeMs));
        if (active) preloadUpcomingBadges(currentPositionMs());
        updateFrameLoop();
        invalidate();
    }
    public void setOnFirstFrameListener(Runnable listener) { firstFrameListener = listener; }
    public void setPlayback(long positionMs, boolean playing, float rate) {
        setPlayback(positionMs, playing, rate, false);
    }

    public void setPlayback(long positionMs, boolean playing, float rate, boolean allowRewind) {
        if (allowRewind) enteredScrollItems.clear();
        playbackState.update(positionMs, playing, rate, SystemClock.elapsedRealtime(), allowRewind);
        lastBadgePreloadPositionMs = Long.MIN_VALUE;
        if (!active) return;
        preloadUpcomingBadges(currentPositionMs());
        updateFrameLoop();
        invalidate();
    }
    public void clearCache() { widthCache.clear(); invalidate(); }
    public void setMaxVisible(int maxVisible) { this.maxVisible = Math.max(1, Math.min(200, maxVisible)); invalidate(); }
    public void setEffectsConfig(EffectsConfig config) { effects = config == null ? new EffectsConfig() : config; invalidate(); }

    /**
     * Enables or parks the overlay. With advanced effects off the overlay is parked: it stops its
     * frame loop and badge preloading instead of animating invisible content behind the standard
     * danmaku renderer.
     */
    public void setDanmakuActive(boolean value) {
        setVisibility(VISIBLE);
        if (active == value) {
            updateFrameLoop();
            return;
        }
        active = value;
        if (active) preloadUpcomingBadges(currentPositionMs());
        updateFrameLoop();
        invalidate();
    }

    /** Alpha 1 once the overlay owns the danmaku, alpha 0 while it only prepares its first frame. */
    public void setDanmakuVisible(boolean visible) {
        setVisibility(VISIBLE);
        setAlpha(visible ? 1f : 0f);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (active) preloadUpcomingBadges(currentPositionMs());
        updateFrameLoop();
    }

    @Override protected void onDetachedFromWindow() {
        stopFrameLoop();
        try { Glide.with(this).clear(this); } catch (Throwable ignored) { }
        synchronized (badgeLoads) { badgeImages.clear(); badgeLoads.clear(); }
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!active) return;
        super.onDraw(canvas); if (items.isEmpty() || getWidth() <= 0) return;
        long positionMs = currentPositionMs();
        float preferenceScale = Math.max(.5f, Math.min(3f, effects.textScale));
        float scrollHeight = getHeight() * Math.max(.1f, Math.min(1f, effects.scrollAreaRatio));
        int scrollLines = effects.maxScrollLines > 0 ? effects.maxScrollLines : 18;
        float line = Math.max(24, scrollHeight / scrollLines) * Math.max(.5f, Math.min(3f, effects.lineSpacing));
        int visible = 0;
        int scrollLimit = Math.max(1, effects.maxScrollLines > 0 ? effects.maxScrollLines : (int) (scrollHeight / line));
        int topLimit = effects.maxTopLines > 0 ? effects.maxTopLines : Math.min(5, scrollLimit);
        int bottomLimit = effects.maxBottomLines > 0 ? effects.maxBottomLines : Math.min(5, scrollLimit);
        int[] laneForItem = new int[1];
        List<RectF> scrollingBounds = new ArrayList<>();
        lanes.beginFrame();
        for (Item item : items) {
            long elapsed = positionMs - item.timeMs; if (!RichDanmakuPlaybackState.isActive(positionMs, item.timeMs, item.durationMs) || item.text.isEmpty()) continue;
            String laneKey = item.sequence + "|" + item.timeMs + "|" + item.text;
            if (suppressedItems.contains(laneKey)) continue;
            float progress = elapsed / (float) item.durationMs;
            float eased = progress * progress * (3f - 2f * progress);
            String effect = item.effect;
            if (effect.isEmpty() && isAutoBadge(item)) effect = "badge";
            else effect = effectiveEffect(item);
            if (visible >= maxVisible) break;
            Map<String, Object> renderData = new java.util.HashMap<>(item.data);
            if ("badge".equals(effect)) {
                renderData.putIfAbsent("avatarColor", avatarColor(item));
                renderData.putIfAbsent("avatarStyle", stableHash(item.sequence + "|" + item.timeMs + "|" + item.text) % 5);
                if (!renderData.containsKey("avatar") && !renderData.containsKey("icon") && !renderData.containsKey("badgeIcon"))
                    renderData.put("avatar", generatedAvatarUrl(item));
            }
            if (!effects.enabled || !effectEnabled(effect)) effect = "";
            float fade = fade(item, eased);
            float textSize = Math.max(12, Math.min(96, item.size)) * preferenceScale * scale(item, eased);
            paint.setTextSize(textSize);
            Paint.FontMetrics metrics = paint.getFontMetrics();
            float contentHeight = metrics.descent - metrics.ascent;
            float decorationHeight = contentHeight + Math.max(5f, textSize * .14f);
            int baseColor = effects.randomColor || effects.auto ? autoColor(item) : item.color;
            int textColor = (baseColor & 0xFFFFFF) | ((int)(255 * fade) << 24);
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            float measuredWidth = paint.measureText(item.text);
            float textPadding = Math.max(5f, textSize * .14f);
            float strokeAllowance = Math.max(2f, textSize * .09f) * 2f;
            float width = (float) Math.ceil(measuredWidth + strokeAllowance);
            float avatarInset = "badge".equals(effect) ? decorationHeight : 0;
            float decorationPadding = "badge".equals(effect) || "bubble".equals(effect) ? textPadding * 2f : 0f;
            float totalWidth = width + avatarInset + decorationPadding;
            float x = item.type == 4 || item.type == 5 ? (getWidth() - totalWidth) / 2 : getWidth() - progress * (getWidth() + totalWidth);
            if (item.type != 4 && item.type != 5 && !enteredScrollItems.contains(laneKey)) {
                if (progress > SCROLL_ENTRY_TOLERANCE) continue;
                enteredScrollItems.add(laneKey);
            }
            float textX = x + avatarInset + (decorationPadding > 0 ? textPadding : 0f);
            float y;
            int laneSpan = Math.max(1, (int) Math.ceil((decorationHeight + Math.max(2f, textSize * .08f)) / line));
            if (item.type == 5) laneForItem[0] = lanes.lane(StableDanmakuLanes.TOP, item.sequence, item.timeMs, item.text, topLimit, laneSpan, effects.allowOverlap);
            else if (item.type == 4) laneForItem[0] = lanes.lane(StableDanmakuLanes.BOTTOM, item.sequence, item.timeMs, item.text, bottomLimit, laneSpan, effects.allowOverlap);
            else {
                Integer resolved = resolvedScrollLanes.get(laneKey);
                if (resolved != null && resolved + laneSpan <= scrollLimit) {
                    laneForItem[0] = resolved;
                } else {
                    int preferred = lanes.lane(StableDanmakuLanes.SCROLL, item.sequence, item.timeMs, item.text, scrollLimit, laneSpan, true);
                    laneForItem[0] = effects.allowOverlap ? preferred : findFreeScrollingLane(preferred, laneSpan, scrollLimit, line, decorationHeight, x, totalWidth, scrollingBounds);
                    if (laneForItem[0] >= 0) resolvedScrollLanes.put(laneKey, laneForItem[0]);
                }
            }
            if (laneForItem[0] < 0) {
                suppressedItems.add(laneKey);
                continue;
            }
            visible++;
            if (item.type == 5) y = (laneForItem[0] + 1) * line;
            else if (item.type == 4) y = getHeight() - (laneForItem[0] + 1) * line;
            else {
                y = (laneForItem[0] + laneSpan) * line;
                scrollingBounds.add(new RectF(x, y - decorationHeight, x + totalWidth, y));
            }
            canvas.save(); canvas.rotate((float) number(item.data.get("rotate"), 0), x + totalWidth / 2, y - decorationHeight / 2);
            Item renderItem = new Item(item.sequence, item.timeMs, item.durationMs, item.type, item.color, item.size, item.text, effect, renderData);
            drawEffect(canvas, renderItem, effect, x, y, totalWidth, decorationHeight, eased, fade, avatarInset);
            paint.setTextSize(textSize);
            paint.setTextAlign(Paint.Align.LEFT);
            Shader textShader = ("gradient".equals(effect) || "color_gradient".equals(effect)) && effects.gradient
                    ? gradientShader(item, textX, y, width, fade) : null;
            drawOutlinedText(canvas, item.text, textX, y, textColor, textShader, fade);
            paint.setShader(null);
            canvas.restore();
        }
        if (firstFramePending) {
            firstFramePending = false;
            if (firstFrameListener != null) post(firstFrameListener);
        }
    }

    private int findFreeScrollingLane(int preferred, int span, int limit, float line, float height,
                                      float left, float width, List<RectF> occupied) {
        float gap = Math.max(4f, line * .12f);
        for (int n = 0; n < limit * 2 - 1; n++) {
            int distance = (n + 1) / 2;
            int candidate = n == 0 ? preferred : n % 2 == 1 ? preferred + distance : preferred - distance;
            if (candidate < 0 || candidate + span > limit) continue;
            float bottom = (candidate + span) * line;
            RectF bounds = new RectF(left - gap, bottom - height - gap, left + width + gap, bottom + gap);
            boolean collision = false;
            for (RectF other : occupied) {
                if (RectF.intersects(bounds, other)) { collision = true; break; }
            }
            if (!collision) return candidate;
        }
        return -1;
    }
    private void drawEffect(Canvas c, Item i, String effect, float x, float y, float w, float h, float p, float fade, float avatarInset) {
        paint.setShader(null);
        if ("bubble".equals(i.effect)) {
            float padY = Math.max(5f, h * .10f);
            RectF box = new RectF(x,y-h+padY,x+w,y+padY);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(box.left, box.top, box.right, box.bottom,
                    new int[]{0xC06D247F, 0xB042285F, 0xB0C68A36}, null, Shader.TileMode.CLAMP));
            c.drawRoundRect(box, h * .48f, h * .48f, paint);
            paint.setShader(null); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.5f); paint.setColor(0xFFFFD166);
            c.drawRoundRect(box, h * .48f, h * .48f, paint);
            Path tail = new Path(); tail.moveTo(box.left + 18, box.bottom); tail.lineTo(box.left + 30, box.bottom); tail.lineTo(box.left + 22, box.bottom + 10); tail.close();
            paint.setStyle(Paint.Style.FILL); paint.setColor(0xB06D247F); c.drawPath(tail, paint);
        }
        else if ("heart".equals(i.effect) || "heart_glow".equals(i.effect)) {
            // Animated floating hearts: phase-shifted particles rise and sway with progress.
            int count = "heart_glow".equals(i.effect) ? 7 : 6;
            for (int n = 0; n < count; n++) {
                float phase = (p + n * .16f) % 1.15f;
                float hx = x + w * (.25f + n / (float) (count + 1)) + (float) Math.sin((p * 7 + n) * 1.7) * 12;
                float hy = y + h * .15f - phase * h * 2.5f;
                float s = .55f + .45f * (float) Math.sin((p * 10 + n) * 1.3);
                float a = fade * Math.max(0, 1f - phase / 1.15f);
                Path path = new Path();
                float r = Math.max(5, h * .26f * s);
                path.moveTo(hx, hy + r * .9f);
                path.cubicTo(hx - r * 1.8f, hy - r * .2f, hx - r * 1.2f, hy - r * 1.5f, hx, hy - r * .45f);
                path.cubicTo(hx + r * 1.2f, hy - r * 1.5f, hx + r * 1.8f, hy - r * .2f, hx, hy + r * .9f);
                paint.setStyle(Paint.Style.FILL);
                if ("heart_glow".equals(i.effect)) { paint.setColor(((int) (45 * a) << 24) | 0xFFFF9A); c.drawCircle(hx, hy, r * 2.2f, paint); }
                paint.setColor(((int) (255 * a) << 24) | 0xFFFF4D88); c.drawPath(path, paint);
            }
        }
        else if ("wave".equals(i.effect)) { Path path = new Path(); for (float q=0;q<=w;q+=3) { float yy=y+3+(float)Math.sin(q/12+p*Math.PI*2)*4; if(q==0)path.moveTo(x,yy);else path.lineTo(x+q,yy); } paint.setStyle(Paint.Style.STROKE); paint.setColor(0xFF75D6FF); c.drawPath(path,paint); paint.setStyle(Paint.Style.FILL); }
        else if ("badge".equals(i.effect)) {
            float padY = Math.max(4f, h * .08f);
            RectF box = new RectF(x,y-h+padY,x+w,y+padY);
            paint.setStyle(Paint.Style.FILL); paint.setColor(((int)(205*fade)<<24)|0x181510); c.drawRoundRect(box,h*.45f,h*.45f,paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.5f); paint.setColor(((int)(255*fade)<<24)|0xFFC83D); c.drawRoundRect(box,h*.45f,h*.45f,paint);
            if (avatarInset > 0) {
                float avatarPadding = Math.max(4f, h * .08f);
                float avatarSize = Math.max(18, box.height() - avatarPadding * 2);
                RectF avatar = new RectF(box.left + avatarPadding, box.top + avatarPadding, box.left + avatarPadding + avatarSize, box.top + avatarPadding + avatarSize);
                paint.setStyle(Paint.Style.FILL); paint.setColor(((int)(255*fade)<<24)|0xFFC83D); c.drawCircle(avatar.centerX(), avatar.centerY(), avatar.width()/2 + 2, paint);
                String image = string(i.data.get("avatar"), string(i.data.get("icon"), string(i.data.get("badgeIcon"), "")));
                Bitmap bitmap = image.isEmpty() ? null : badgeImages.get(image);
                if (bitmap != null && !bitmap.isRecycled()) {
                    c.save(); Path clip = new Path(); clip.addCircle(avatar.centerX(), avatar.centerY(), avatar.width()/2, Path.Direction.CW); c.clipPath(clip);
                    c.drawBitmap(bitmap, null, avatar, paint); c.restore();
                } else {
                    paint.setColor(((int)(255*fade)<<24)|0xFF3A2810); c.drawCircle(avatar.centerX(), avatar.centerY(), avatar.width()/2, paint);
                    paint.setColor(((int)(255*fade)<<24)|0xFFFFD166); paint.setTextSize(avatar.height() * .55f); paint.setTextAlign(Paint.Align.CENTER);
                    int style = (int) number(i.data.get("avatarStyle"), 0);
                    String[] marks = {"★", "●", "◆", "✦", "✿"};
                    String mark = marks[Math.abs(style) % marks.length]; c.drawText(mark, avatar.centerX(), avatar.centerY() - (paint.ascent()+paint.descent())/2, paint); paint.setTextAlign(Paint.Align.LEFT);
                }
            }
        }
        else if ("particle".equals(i.effect)) {
            int count = Math.max(1, Math.min(16, (int) number(i.data.get("particleCount"), 5)));
            paint.setColor(((int)(220*fade)<<24)|0xFFD166);
            for (int n=0;n<count;n++) c.drawCircle(x+w*(n+1)/(count+1), y-h/2-(p*12+n*3)%14, 1.5f, paint);
        }
        paint.setShader(null); paint.setStyle(Paint.Style.FILL);
    }

    private void drawOutlinedText(Canvas canvas, String text, float x, float y, int color, Shader shader, float fade) {
        paint.setShader(shader); paint.setStyle(Paint.Style.FILL); paint.setColor(color);
        canvas.drawText(text, x, y, paint);
    }

    private float number(Object value, float fallback) { if (value instanceof Number) return ((Number)value).floatValue(); try { return Float.parseFloat(String.valueOf(value)); } catch (Exception ignored) { return fallback; } }
    private String string(Object value, String fallback) { return value == null ? fallback : String.valueOf(value); }

    private void requestBadgeImageUrl(String url) {
        if (url.isEmpty() || !(url.startsWith("http://") || url.startsWith("https://"))) return;
        synchronized (badgeLoads) { if (badgeImages.containsKey(url) || badgeLoads.size() >= BADGE_LOAD_CONCURRENCY || !badgeLoads.add(url)) return; }
        try {
            Glide.with(this).asBitmap().load(url).override(96, 96).into(new CustomTarget<Bitmap>() {
                @Override public void onResourceReady(Bitmap resource, Transition<? super Bitmap> transition) { synchronized (badgeLoads) { badgeImages.put(url, resource); badgeLoads.remove(url); } postInvalidateOnAnimation(); }
                @Override public void onLoadCleared(android.graphics.drawable.Drawable placeholder) { }
                @Override public void onLoadFailed(android.graphics.drawable.Drawable errorDrawable) { synchronized (badgeLoads) { badgeLoads.remove(url); } }
            });
        } catch (Throwable ignored) { synchronized (badgeLoads) { badgeLoads.remove(url); } }
    }

    private long currentPositionMs() {
        return playbackState.positionAt(SystemClock.elapsedRealtime());
    }

    private boolean shouldAnimate() {
        return active && isAttachedToWindow() && getVisibility() == VISIBLE && playbackState.isPlaying() && !items.isEmpty();
    }

    private void updateFrameLoop() {
        if (shouldAnimate()) scheduleFrame();
        else stopFrameLoop();
    }

    private void scheduleFrame() {
        if (shouldAnimate() && playbackState.requestFrame()) postOnAnimation(frameCallback);
    }

    private void stopFrameLoop() {
        if (playbackState.cancelFrame()) removeCallbacks(frameCallback);
    }

    private void preloadUpcomingBadges(long positionMs) {
        if (!active) return;
        lastBadgePreloadPositionMs = positionMs;
        long end = positionMs + BADGE_PRELOAD_MS;
        int requested = 0;
        for (Item item : items) {
            if (item.timeMs < positionMs) continue;
            if (item.timeMs > end || requested >= BADGE_PRELOAD_LIMIT) break;
            if (!"badge".equals(item.effect) && !isAutoBadge(item)) continue;
            String url = string(item.data.get("avatar"), string(item.data.get("icon"), string(item.data.get("badgeIcon"), "")));
            requestBadgeImageUrl(url.isEmpty() ? generatedAvatarUrl(item) : url);
            requested++;
            synchronized (badgeLoads) { if (badgeLoads.size() >= BADGE_LOAD_CONCURRENCY) break; }
        }
    }
    private float scale(Item i, float p) { float from = number(i.data.get("scaleFrom"), 1); float to = number(i.data.get("scaleTo"), 1); return Math.max(.25f, Math.min(4, from + (to-from)*p)); }
    private float fade(Item i, float p) { float from = number(i.data.get("opacityFrom"), 1); float to = number(i.data.get("opacityTo"), 1); return Math.max(0, Math.min(1, from + (to-from)*p)); }

    private String effectiveEffect(Item item) {
        if (item.effect != null && !item.effect.isEmpty()) return item.effect;
        if (!effects.auto) return "";
        int bucket = hashBucket(item.sequence + "|" + item.timeMs + "|" + item.text, 10);
        if (bucket < 4) return "gradient";
        if (bucket == 4) return "trail";
        if (bucket == 5) return "bubble";
        if (bucket == 6) return "heart_glow";
        if (bucket == 7) return "particle";
        if (bucket == 8) return "wave";
        return "color_gradient";
    }

    private Shader gradientShader(Item item, float left, float baseline, float width, float fade) {
        int[][] palettes = {
                {0xFFFF4D8D,0xFFFFD166,0xFF5EEAD4}, {0xFF67E8F9,0xFFA78BFA,0xFFF472B6},
                {0xFFFF8A65,0xFFFFE066,0xFF7AE582}, {0xFF60A5FA,0xFF34D399,0xFFFDE047},
                {0xFFF9A8D4,0xFFC4B5FD,0xFF93C5FD}, {0xFFFF6B6B,0xFFFFD93D,0xFF6BCB77},
                {0xFF22D3EE,0xFF818CF8,0xFFE879F9}, {0xFFFFB86C,0xFFFF79C6,0xFF8BE9FD},
                {0xFFFF7A90,0xFFFFC857,0xFF8AC926}, {0xFF00F5D4,0xFF00BBF9,0xFF9B5DE5},
                {0xFFFF595E,0xFFFFCA3A,0xFF8AC926}, {0xFFB8F2E6,0xFF80ED99,0xFF64DFDF},
                {0xFFFFA69E,0xFFFFE66D,0xFFB8B8FF}, {0xFFE0AAFF,0xFFBDE0FE,0xFFA2D2FF},
                {0xFFFF9F1C,0xFFFFBF69,0xFF2EC4B6}, {0xFFEF476F,0xFFFFD166,0xFF06D6A0}
        };
        int index = hashBucket(item.sequence + "|" + item.timeMs + "|" + item.text + "|gradient", palettes.length);
        int alpha = Math.max(0, Math.min(255, (int) (255 * fade)));
        int[] colors = palettes[index].clone();
        for (int n = 0; n < colors.length; n++) colors[n] = (colors[n] & 0xFFFFFF) | (alpha << 24);
        return new LinearGradient(left, baseline, left + Math.max(1, width), baseline,
                colors, new float[]{0, .5f, 1}, Shader.TileMode.CLAMP);
    }
    private boolean effectEnabled(String effect) {
        if (effect == null || effect.isEmpty()) return false;
        if ("gradient".equals(effect)) return effects.gradient;
        if ("trail".equals(effect)) return effects.trail;
        if ("badge".equals(effect)) return effects.badge;
        if ("bubble".equals(effect)) return effects.bubble;
        if ("heart".equals(effect) || "heart_glow".equals(effect)) return effects.heart;
        return true;
    }

    private boolean isAutoBadge(Item item) {
        if (!item.data.isEmpty()) return false;
        return stableHash(item.sequence + "|" + item.timeMs + "|" + item.text) % 5 == 0;
    }

    private int avatarColor(Item item) {
        int[] colors = {0xFF6D4C9A, 0xFFB07A39, 0xFF3E7894, 0xFF8A4F68, 0xFF4D7A58, 0xFFB23A48, 0xFF247BA0, 0xFF7B2CBF, 0xFF2A9D8F, 0xFFE76F51, 0xFF3A86FF, 0xFFFF006E};
        return colors[stableHash(item.sequence + "|" + item.timeMs + "|" + item.text) % colors.length];
    }

    private int stableHash(String value) {
        int hash = 0x811c9dc5;
        for (int n = 0; n < value.length(); n++) hash = (hash ^ value.charAt(n)) * 0x01000193;
        return hash & 0x7fffffff;
    }

    private String generatedAvatarUrl(Item item) {
        int hash = stableHash(item.sequence + "|" + item.timeMs + "|" + item.text);
        int source = hashBucket("avatar-source|" + hash, 3);
        String seed = "picktv-" + hash;
        if (source == 0) return "https://randomuser.me/api/portraits/" + (hashBucket("avatar-gender|" + hash, 2) == 0 ? "men" : "women") + "/" + hashBucket("randomuser|" + hash, 96) + ".jpg?v=" + seed;
        if (source == 1) { int id = PORTRAIT_PHOTO_IDS[hashBucket("portrait-photo|" + hash, PORTRAIT_PHOTO_IDS.length)]; return "https://images.pexels.com/photos/" + id + "/pexels-photo-" + id + ".jpeg?auto=compress&fit=crop&w=96&h=96&v=" + seed; }
        return "https://i.pravatar.cc/96?u=" + seed;
    }
    private int hashBucket(String value, int count) { return (stableHash(value) >>> 16) % count; }
    private int autoColor(Item item) {
        int[] colors = {0xFF5EEAD4, 0xFFFF8FAB, 0xFFFDE68A, 0xFF93C5FD, 0xFFC4B5FD, 0xFFFF9F1C, 0xFF80ED99, 0xFF00BBF9, 0xFFE0AAFF, 0xFFFF6B6B, 0xFFB8F2E6, 0xFFFFD166, 0xFF06D6A0, 0xFFFF70A6, 0xFFA2D2FF, 0xFFCAFFBF};
        int seed = (item.text.hashCode() * 31 + (int) item.timeMs) & 0x7fffffff;
        return colors[seed % colors.length];
    }
}

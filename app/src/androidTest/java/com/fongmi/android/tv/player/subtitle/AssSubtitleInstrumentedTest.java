package com.fongmi.android.tv.player.subtitle;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import android.view.View;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.fongmi.android.tv.BuildConfig;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

@RunWith(AndroidJUnit4.class)
public final class AssSubtitleInstrumentedTest {
    private static final int WIDTH = 320;
    private static final int HEIGHT = 180;
    private static final byte[] SCRIPT = ("[Script Info]\n" +
            "ScriptType: v4.00+\n" +
            "PlayResX: 320\n" +
            "PlayResY: 180\n" +
            "[V4+ Styles]\n" +
            "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, " +
            "OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, " +
            "ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, " +
            "MarginR, MarginV, Encoding\n" +
            "Style: Default,sans-serif,32,&H00FFFFFF,&H000000FF,&H00000000,&H80000000," +
            "0,0,0,0,100,100,0,0,1,2,1,2,10,10,18,1\n" +
            "[Events]\n" +
            "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
            "Dialogue: 0,0:00:00.00,0:00:05.00,Default,,0,0,0,,{\\k20}PickTV {\\k20}libass{\\frz8}\\N" +
            "{\\t(0,500,\\fscx130\\fscy130)}styled karaoke\n")
            .getBytes(StandardCharsets.UTF_8);

    private static final byte[] SECONDARY_SCRIPT = ("[Script Info]\n" +
            "ScriptType: v4.00+\nPlayResX: 320\nPlayResY: 180\n" +
            "[V4+ Styles]\n" +
            "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, " +
            "OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, " +
            "ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, " +
            "MarginR, MarginV, Encoding\n" +
            "Style: Default,sans-serif,26,&H0000FF00,&H0000FF00,&H00000000,&H80000000," +
            "0,0,0,0,100,100,0,0,1,2,1,8,10,10,18,1\n" +
            "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
            "Dialogue: 0,0:00:00.00,0:00:05.00,Default,,0,0,0,,Independent secondary\n")
            .getBytes(StandardCharsets.UTF_8);

    @Test
    public void requestedBackendCreatesRendersResizesAndReleasesRepeatedly() {
        if (!BuildConfig.PICKTV_LIBASS_REQUESTED) {
            assertFalse(LibassBridge.isAvailable());
            return;
        }
        assertTrue("Explicit libass acceptance build must expose the real backend",
                LibassBridge.isAvailable());
        File fonts = InstrumentationRegistry.getInstrumentation()
                .getTargetContext().getDir("ass-test-fonts", 0);
        for (int iteration = 0; iteration < 8; iteration++) {
            try (LibassBridge bridge = LibassBridge.create(WIDTH, HEIGHT, fonts.getAbsolutePath())) {
                assertNotNull(bridge);
                assertTrue(bridge.setSubtitleTrack("instrumented", SCRIPT));
                Overlay overlay = new Overlay(WIDTH, HEIGHT);
                assertEquals(LibassBridge.RENDER_UPDATED, overlay.render(bridge, 1_000_000L, WIDTH, HEIGHT));
                assertVisible(overlay);
                // An identical timestamp must not recompose, copy or repaint a single pixel.
                int[] composed = overlay.snapshot();
                assertEquals(LibassBridge.RENDER_UNCHANGED, overlay.render(bridge, 1_000_000L, WIDTH, HEIGHT));
                assertArrayEquals(composed, overlay.snapshot());
                // A new size means a blank overlay, so the whole subtitle is composed again.
                assertEquals(LibassBridge.RENDER_UPDATED, overlay.render(bridge, 2_000_000L, 400, 240));
                assertVisible(overlay);
                assertTrue(bridge.setStyle(1.75f, 0.75f));
                // Scale and line position invalidate the previous composition.
                assertEquals(LibassBridge.RENDER_UPDATED, overlay.render(bridge, 3_000_000L, 400, 240));
                assertVisible(overlay);
                assertFalse(bridge.setStyle(0.1f, 0.5f));
                assertFalse(bridge.setFontAttachment("", new byte[] {1}));
                byte[] systemFont = readFirstSystemFont();
                if (systemFont != null) {
                    assertTrue("valid system font attachment was rejected",
                            bridge.setFontAttachment("instrumented-system-font.ttf", systemFont));
                }
                // Flushing the events erases the subtitle and converges to an idle overlay.
                bridge.flushEvents();
                assertEquals(LibassBridge.RENDER_CLEARED, overlay.render(bridge, 4_000_000L, 400, 240));
                assertFalse(overlay.hasVisiblePixel());
                assertEquals(LibassBridge.RENDER_UNCHANGED, overlay.render(bridge, 5_000_000L, 400, 240));
                bridge.reset();
                assertEquals(LibassBridge.RENDER_UNCHANGED, overlay.render(bridge, 6_000_000L, 400, 240));
            }
        }
    }

    @Test
    public void independentSessionsKeepDistinctTracksAndCanCloseSeparately() {
        if (!BuildConfig.PICKTV_LIBASS_REQUESTED) {
            assertFalse(LibassBridge.isAvailable());
            return;
        }
        assertTrue(LibassBridge.isAvailable());
        try (LibassBridge primary = LibassBridge.create(WIDTH, HEIGHT, "");
             LibassBridge secondary = LibassBridge.create(WIDTH, HEIGHT, "")) {
            assertNotNull(primary);
            assertNotNull(secondary);
            Overlay primaryOverlay = new Overlay(WIDTH, HEIGHT);
            Overlay secondaryOverlay = new Overlay(WIDTH, HEIGHT);
            assertTrue(primary.setSubtitleTrack("primary", SCRIPT));
            assertTrue(secondary.setSubtitleTrack("secondary", SECONDARY_SCRIPT));
            assertEquals(LibassBridge.RENDER_UPDATED, primaryOverlay.render(primary, 1_000_000L, WIDTH, HEIGHT));
            assertEquals(LibassBridge.RENDER_UPDATED, secondaryOverlay.render(secondary, 1_000_000L, WIDTH, HEIGHT));
            assertVisible(primaryOverlay);
            assertVisible(secondaryOverlay);
            assertTrue("independent tracks unexpectedly produced identical pixels",
                    countDifferentBytes(primaryOverlay.snapshot(), secondaryOverlay.snapshot()) > 32);
            // Flushing the primary session erases its overlay without touching the secondary one.
            primary.flushEvents();
            assertEquals(LibassBridge.RENDER_CLEARED, primaryOverlay.render(primary, 2_000_000L, WIDTH, HEIGHT));
            assertFalse(primaryOverlay.hasVisiblePixel());
            assertEquals(LibassBridge.RENDER_UNCHANGED, primaryOverlay.render(primary, 3_000_000L, WIDTH, HEIGHT));
            assertTrue(secondaryOverlay.render(secondary, 2_000_000L, WIDTH, HEIGHT)
                    != LibassBridge.RENDER_FAILED);
            assertVisible(secondaryOverlay);
            primary.reset();
            assertEquals(LibassBridge.RENDER_UNCHANGED, primaryOverlay.render(primary, 4_000_000L, WIDTH, HEIGHT));
            secondaryOverlay.render(secondary, 3_000_000L, WIDTH, HEIGHT);
            assertVisible(secondaryOverlay);
        }
    }

    /**
     * A flush drops every parsed event, which is exactly why the embedded renderer
     * must never touch a session an externally loaded file owns.
     */
    @Test
    public void flushingASessionDiscardsTheLoadedScript() {
        if (!BuildConfig.PICKTV_LIBASS_REQUESTED) {
            assertFalse(LibassBridge.isAvailable());
            return;
        }
        assertTrue(LibassBridge.isAvailable());
        try (LibassBridge bridge = LibassBridge.create(WIDTH, HEIGHT, "")) {
            assertNotNull(bridge);
            Overlay overlay = new Overlay(WIDTH, HEIGHT);
            assertTrue(bridge.setSubtitleTrack("external", SCRIPT));
            assertEquals(LibassBridge.RENDER_UPDATED, overlay.render(bridge, 1_000_000L, WIDTH, HEIGHT));
            assertVisible(overlay);
            bridge.reset();
            overlay.render(bridge, 1_500_000L, WIDTH, HEIGHT);
            overlay.render(bridge, 1_600_000L, WIDTH, HEIGHT);
            assertFalse("a flushed script unexpectedly kept its events", overlay.hasVisiblePixel());
        }
    }

    /**
     * Regression test for the applied-but-invisible subtitle: the host claims the
     * overlay, loads an external file and then disables the text track type, which
     * tears the embedded renderer down. None of those callbacks may flush the
     * external script, otherwise the subtitle disappears from the video.
     */
    @Test
    public void embeddedRendererTeardownKeepsAnExternallyLoadedPrimaryScript() throws Exception {
        if (!BuildConfig.PICKTV_LIBASS_REQUESTED) {
            assertFalse(LibassBridge.isAvailable());
            return;
        }
        assertTrue(LibassBridge.isAvailable());
        AssSubtitleView view = createOverlayView(WIDTH, HEIGHT);
        try (AssSubtitleSession session = new AssSubtitleSession(view)) {
            assertTrue(session.configure(WIDTH, HEIGHT, ""));
            AssSubtitleRenderer.setDefaultSession(session);
            AssSubtitleRenderer renderer = new AssSubtitleRenderer((AssSubtitleSession) null);
            AssSubtitleRenderer.setExternalOwner(AssSubtitleRenderer.Target.PRIMARY, true);
            assertTrue(session.setTrack("external", SCRIPT));
            assertTrue(session.render(1_000_000L));
            assertTrue("the applied external subtitle is not visible", overlayHasContent(view));
            renderer.onDisabled();
            renderer.onReset();
            renderer.onPositionReset(3_000_000L, false, false);
            assertTrue(session.render(3_000_000L));
            assertTrue("the embedded renderer flushed the external script", overlayHasContent(view));
        } finally {
            AssSubtitleRenderer.setExternalOwner(AssSubtitleRenderer.Target.PRIMARY, false);
            AssSubtitleRenderer.setDefaultSession(null);
        }
    }

    /**
     * The secondary overlay stays disabled until a secondary subtitle exists, so
     * reconfiguring it must still report success. Propagating the render result here
     * used to abort every secondary load with "can not load ASS subtitle".
     */
    @Test
    public void configureSucceedsWhileTheOverlayIsDisabled() throws Exception {
        if (!BuildConfig.PICKTV_LIBASS_REQUESTED) {
            assertFalse(LibassBridge.isAvailable());
            return;
        }
        assertTrue(LibassBridge.isAvailable());
        AssSubtitleView view = createOverlayView(WIDTH, HEIGHT);
        try (AssSubtitleSession session = new AssSubtitleSession(view)) {
            assertTrue(session.configure(WIDTH, HEIGHT, ""));
            view.setEnabled(false);
            assertTrue("reconfiguring a disabled overlay reported failure",
                    session.configure(WIDTH, HEIGHT, ""));
            assertTrue(session.setTrack("secondary", SCRIPT));
            view.setEnabled(true);
            assertTrue(session.render(1_000_000L));
            assertTrue("the secondary subtitle was not composed", overlayHasContent(view));
        }
    }

    private static AssSubtitleView createOverlayView(int width, int height) throws Exception {
        AssSubtitleView[] holder = new AssSubtitleView[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            AssSubtitleView view = new AssSubtitleView(
                    InstrumentationRegistry.getInstrumentation().getTargetContext());
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            view.layout(0, 0, width, height);
            holder[0] = view;
        });
        return holder[0];
    }

    private static boolean overlayHasContent(AssSubtitleView view) {
        Bitmap bitmap = view.overlayBitmap();
        if (bitmap == null || bitmap.isRecycled()) return false;
        int[] pixels = new int[bitmap.getWidth() * bitmap.getHeight()];
        bitmap.getPixels(pixels, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight());
        for (int pixel : pixels) {
            if ((pixel >>> 24) != 0) return true;
        }
        return false;
    }

    private static void assertVisible(Overlay overlay) {
        assertTrue("libass reported a failed frame", overlay.status() != LibassBridge.RENDER_FAILED);
        assertTrue("dirty rectangle escaped the overlay", overlay.insideFrame());
        assertTrue("libass composed a fully transparent frame", overlay.hasVisiblePixel());
    }

    private static int countDifferentBytes(int[] first, int[] second) {
        int count = 0;
        for (int i = 0; i < Math.min(first.length, second.length); i++) {
            if (first[i] != second[i]) count++;
        }
        return count;
    }


    /**
     * Mirrors AssSubtitleView: keeps the composed frame so the dirty rectangle
     * contract (only the reported area is written, identical frames write nothing)
     * can be asserted on a real device.
     */
    private static final class Overlay {
        private final int[] bounds = new int[4];
        private int width;
        private int height;
        private int[] pixels;
        private int[] frame;
        private boolean force = true;
        private int status = LibassBridge.RENDER_FAILED;

        Overlay(int width, int height) { resize(width, height); }

        int render(LibassBridge bridge, long timeUs, int width, int height) {
            if (width != this.width || height != this.height) {
                resize(width, height);
                force = true;
            }
            status = bridge.renderInto(timeUs, width, height, pixels, bounds, force);
            force = false;
            // UPDATED composes images, CLEARED only erases: both write the rectangle.
            if (status != LibassBridge.RENDER_UPDATED && status != LibassBridge.RENDER_CLEARED) return status;
            int left = bounds[0], top = bounds[1], right = bounds[2], bottom = bounds[3];
            if (right <= left || bottom <= top) return status;
            int dirtyWidth = right - left;
            for (int y = top; y < bottom; y++) {
                System.arraycopy(pixels, (y - top) * dirtyWidth, frame, y * this.width + left, dirtyWidth);
            }
            return status;
        }

        int status() { return status; }

        boolean insideFrame() {
            return bounds[0] >= 0 && bounds[1] >= 0 && bounds[2] <= width && bounds[3] <= height;
        }

        boolean hasVisiblePixel() {
            for (int pixel : frame) {
                if ((pixel >>> 24) != 0) return true;
            }
            return false;
        }

        int[] snapshot() { return Arrays.copyOf(frame, frame.length); }

        private void resize(int width, int height) {
            this.width = width;
            this.height = height;
            this.pixels = new int[width * height];
            this.frame = new int[width * height];
        }
    }

    private static byte[] readFirstSystemFont() {
        String[] candidates = {
                "/system/fonts/Roboto-Regular.ttf",
                "/system/fonts/NotoSans-Regular.ttf",
                "/system/fonts/NotoSansCJK-Regular.ttc"
        };
        for (String candidate : candidates) {
            File file = new File(candidate);
            if (!file.isFile() || file.length() <= 0 || file.length() > 16 * 1024 * 1024) continue;
            try (FileInputStream input = new FileInputStream(file)) {
                byte[] bytes = new byte[(int) file.length()];
                int offset = 0;
                while (offset < bytes.length) {
                    int read = input.read(bytes, offset, bytes.length - offset);
                    if (read < 0) return null;
                    offset += read;
                }
                return bytes;
            } catch (IOException ignored) {
                // Try the next platform font path.
            }
        }
        return null;
    }
}

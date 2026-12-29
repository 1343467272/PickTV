package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class WatchPartyChatOverlayTest {

    @Test
    public void longMessageStaysCompactAndDoesNotTakeFocus() {
        try (ActivityScenario<WatchPartyHostActivity> scenario = ActivityScenario.launch(WatchPartyHostActivity.class)) {
            scenario.onActivity(activity -> {
                FrameLayout video = new FrameLayout(activity);
                activity.setContentView(video);
                video.layout(0, 0, 1_000, 600);
                WatchPartyChatOverlay overlay = new WatchPartyChatOverlay(video);
                WatchPartyModels.ChatMessage message = new WatchPartyModels.ChatMessage();
                message.id = "message-1";
                message.nickname = "Very long participant nickname that must remain bounded";
                message.text = new String(new char[500]).replace('\0', 'x');

                overlay.show(message);

                assertEquals(1, overlay.viewForTest().getChildCount());
                TextView popup = (TextView) overlay.viewForTest().getChildAt(0);
                assertEquals(2, popup.getMaxLines());
                assertFalse(popup.isFocusable());
                assertFalse(popup.isClickable());
                assertTrue(overlay.viewForTest().getLayoutParams().width <= Math.round(video.getWidth() * 0.6f));
                assertEquals(View.VISIBLE, overlay.viewForTest().getVisibility());
                overlay.destroy();
            });
        }
    }
}

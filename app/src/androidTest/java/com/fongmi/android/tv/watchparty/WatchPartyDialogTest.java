package com.fongmi.android.tv.watchparty;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.action.ViewActions.replaceText;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.isChecked;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.ui.dialog.WatchPartyDialog;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class WatchPartyDialogTest {

    @Test
    public void joinPanelIsAvailableOnCurrentFlavor() {
        try (ActivityScenario<WatchPartyHostActivity> scenario = ActivityScenario.launch(WatchPartyHostActivity.class)) {
            scenario.onActivity(activity -> WatchPartyDialog.create(null).show(activity));
            onView(withId(R.id.server)).check(matches(isDisplayed()));
            onView(withId(R.id.roomCode)).check(matches(isDisplayed()));
            onView(withId(R.id.join)).check(matches(isDisplayed()));
            onView(withId(R.id.chatPopups)).check(matches(isChecked()));
        }
    }

    @Test
    public void roomCodeAcceptsZeroAndOneAndLimitsLength() {
        try (ActivityScenario<WatchPartyHostActivity> scenario = ActivityScenario.launch(WatchPartyHostActivity.class)) {
            scenario.onActivity(activity -> WatchPartyDialog.create(null).show(activity));
            onView(withId(R.id.roomCode)).perform(replaceText("A10B0C7")).check(matches(withText("A10B0C")));
        }
    }
}

package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.setting.WindowsFetchSetting;
import com.fongmi.android.tv.utils.Notify;

/** Routes watch-party deep links without replacing the current playback intent. */
public final class WatchPartyInviteActivity extends Activity {

    public static final String EXTRA_INVITE = "watch_party_pending_invite";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        route(getIntent());
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        route(intent);
        finish();
        overridePendingTransition(0, 0);
    }

    private void route(Intent source) {
        Uri invite = source == null ? null : source.getData();
        if (!isInvite(invite)) return;
        // The Windows-fetch mode plays a locally transcoded stream, which cannot be kept in sync.
        if (WindowsFetchSetting.isEnabled()) {
            Notify.show(R.string.party_windows_fetch_blocked);
            return;
        }
        if (PlaybackActivity.routePartyInvite(this, invite)) return;
        Intent home = new Intent(this, HomeActivity.class)
                .putExtra(EXTRA_INVITE, invite.toString())
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(home);
    }

    private boolean isInvite(Uri value) {
        return value != null && "picktv".equalsIgnoreCase(value.getScheme()) &&
                "party".equalsIgnoreCase(value.getHost());
    }
}

package com.fongmi.android.tv.service;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Owns the activity's binding to {@link PlaybackService} so that binding is idempotent.
 *
 * <p>Binding used to be a bare {@code bindService}/{@code unbindService} pair inside the playback
 * activity. Two things went wrong with that: a second bind while the first was still connecting
 * registered the {@link ServiceConnection} (and therefore the player callback) twice, and a
 * connection that arrived after the screen had already detached was delivered to a dead listener.</p>
 *
 * <p>The binder is cached here and re-delivered synchronously to whoever attaches next, so a
 * listener that attaches twice — or attaches right after a configuration change — never observes a
 * "connected but null service" window. The service itself is not kept alive by this class: the
 * activity still decides when the session is released, because playback survives screen changes
 * independently of any binding.</p>
 */
public final class PlaybackServiceConnection {

    public interface Listener {
        void onConnected(PlaybackService service);
    }

    private final Context context;
    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            connected = true;
            service = binder instanceof PlaybackService.LocalBinder local ? local.getService() : null;
            if (listener != null && service != null) listener.onConnected(service);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            connected = false;
            service = null;
        }
    };

    private Listener listener;
    private PlaybackService service;
    private boolean bound;
    private boolean connected;

    public PlaybackServiceConnection(Context context) {
        this.context = context.getApplicationContext();
    }

    /**
     * Starts the binding once and delivers the service to {@code listener}: immediately when it is
     * already connected, otherwise as soon as the connection lands.
     */
    public void attach(@NonNull Listener listener) {
        this.listener = listener;
        if (service != null) {
            listener.onConnected(service);
            return;
        }
        if (bound) return;
        Intent intent = new Intent(context, PlaybackService.class);
        context.startService(intent);
        bound = true;
        if (!context.bindService(intent.setAction(PlaybackService.LOCAL_BIND_ACTION), connection, Context.BIND_AUTO_CREATE)) {
            bound = false;
        }
    }

    /** Drops the listener; the binding stays until {@link #release()}. */
    public void detach(@Nullable Listener listener) {
        if (this.listener == listener) this.listener = null;
    }

    /** Whether the binder has been delivered at least once for the current binding. */
    public boolean isConnected() {
        return connected && service != null;
    }

    public void release() {
        listener = null;
        service = null;
        connected = false;
        if (!bound) return;
        bound = false;
        try {
            context.unbindService(connection);
        } catch (IllegalArgumentException ignored) {
            // Already unbound (service died first); nothing left to do.
        }
    }
}

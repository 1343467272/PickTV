package com.fongmi.android.tv.node;

public final class NodeSourceStatus {
    public enum State { IDLE, DOWNLOADING, VERIFYING, STARTING, HEALTHY, UPDATING, FAILED }

    public final State state;
    public final String stage;
    public final String error;
    public final int port;
    public final long updatedAt;
    public final String runtimeVersion;

    public NodeSourceStatus(State state, String stage, String error, int port, long updatedAt) {
        this.state = state;
        this.stage = stage == null ? "" : stage;
        this.error = error == null ? "" : error;
        this.port = port;
        this.updatedAt = updatedAt;
        this.runtimeVersion = AndroidNodeSourceManager.RUNTIME_VERSION;
    }

    public static NodeSourceStatus idle() {
        return new NodeSourceStatus(State.IDLE, "", "", 0, 0);
    }
}

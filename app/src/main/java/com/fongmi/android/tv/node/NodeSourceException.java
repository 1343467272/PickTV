package com.fongmi.android.tv.node;

public final class NodeSourceException extends Exception {
    private final String stage;
    private final int statusCode;

    public NodeSourceException(String stage, String message) { this(stage, message, 0); }

    public NodeSourceException(String stage, String message, int statusCode) {
        super(message);
        this.stage = stage;
        this.statusCode = statusCode;
    }

    public String getStage() { return stage; }
    public int getStatusCode() { return statusCode; }
}

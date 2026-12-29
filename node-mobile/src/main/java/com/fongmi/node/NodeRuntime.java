package com.fongmi.node;

public final class NodeRuntime {
    static { System.loadLibrary("picktv-node"); }
    private NodeRuntime() {}
    public static native int start(String[] arguments, String modulesPath);
}

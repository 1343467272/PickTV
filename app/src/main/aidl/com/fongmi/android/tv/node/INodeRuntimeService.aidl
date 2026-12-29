package com.fongmi.android.tv.node;

import com.fongmi.android.tv.node.INodeRuntimeCallback;

interface INodeRuntimeService {
    void start(String bootstrapPath, String configPath, String modulesPath, INodeRuntimeCallback callback);
    void stop();
    int pid();
    boolean isRunning();
}

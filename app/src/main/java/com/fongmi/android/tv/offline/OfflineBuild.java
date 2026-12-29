package com.fongmi.android.tv.offline;

import com.fongmi.android.tv.bean.Flag;

/** The synthetised episode list for an offline item plus the show id it resolved to. */
public final class OfflineBuild {

    public final Flag flag;
    public final String vodId;

    public OfflineBuild(Flag flag, String vodId) {
        this.flag = flag;
        this.vodId = vodId == null ? "" : vodId;
    }
}

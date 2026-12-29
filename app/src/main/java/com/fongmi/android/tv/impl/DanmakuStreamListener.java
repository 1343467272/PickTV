package com.fongmi.android.tv.impl;

import java.util.List;

/**
 * 流式弹幕搜索回调（对齐影视搜索「每个来源到达即上屏」的行为）：
 * 每个来源（站点直连 / 亲和节点 / extcomment 节点 / fallback 节点 / 目录接口 / 360kan 关联）
 * 独立并发请求，谁先返回就先回调 {@link #onPartial}；全部来源结束后回调一次 {@link #onComplete}。
 *
 * <p>单个来源失败或返回空不会产生错误回调，也不会拖慢其它来源的展示；只有当所有来源都
 * 没有给出任何结果时，{@code onComplete} 才会携带聚合后的异常（可为 null，表示单纯无结果）。</p>
 */
public interface DanmakuStreamListener {

    /** 一个（或一组）来源的结果到达；items 非空。在主线程回调。 */
    void onPartial(List<com.fongmi.android.tv.bean.Danmaku> items);

    /** 所有来源已结束。found 为 false 时 error 为聚合错误（可能为 null）；在主线程回调。 */
    void onComplete(boolean found, Exception error);
}

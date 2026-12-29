package com.fongmi.android.tv.setting;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Backup;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.node.LocalNodeBoot;
import com.fongmi.android.tv.node.LocalNodeProject;
import com.fongmi.android.tv.node.LocalNodeProjectStore;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.utils.Prefers;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 懒人版内置默认配置。
 *
 * <p>首次安装（数据库里还没有任何配置源）时，把随包携带的配置源 / 设置一次性写入，
 * 并把内置的本地 Node 项目（danmu_api）后台解压注册，用户开箱即用。</p>
 *
 * <p>只在主进程执行；已经有数据的用户（升级安装）不会被覆盖。 {@code lazy_default.json}
 * 或 {@code lazy_danmu_api.zip} 资源不存在时（普通构建）本类静默跳过。</p>
 */
public final class BuiltinDefaults {

    /** 配置源 / 设置备份（Backup JSON，已剔除历史记录与设备绑定密钥）。 */
    private static final String BACKUP_ASSET = "lazy_default.json";
    /** 内置本地 Node 项目（danmu_api）。 */
    private static final String NODE_PROJECT_ASSET = "lazy_danmu_api.zip";
    private static final String NODE_PROJECT_NAME = "1.20.9版（自动更新版）danmu_api";
    /** GitHub 仓库，供内置 danmu_api 项目的“手动更新”使用。 */
    private static final String NODE_PROJECT_REPO = "https://github.com/huangxd-/danmu_api";

    private static final String BACKUP_MARKER = "builtin_default_backup_applied";
    private static final String NODE_MARKER = "builtin_default_node_project_imported";

    /** 本地 Node 项目在后台解压完成前，自启流程需要等待它。 */
    private static final CountDownLatch READY = new CountDownLatch(1);

    private BuiltinDefaults() {
    }

    public static void apply() {
        if (!LocalNodeBoot.isMainProcessName(LocalNodeBoot.currentProcessName())) {
            READY.countDown();
            return;
        }
        applyBackupOnce();
        importNodeProjectOnceAsync();
    }

    /** 配置源 + 设置数据量很小，直接同步写入，保证首个界面就能看到内容。 */
    private static void applyBackupOnce() {
        try {
            if (Prefers.getBoolean(BACKUP_MARKER, false)) return;
            // 已有配置源说明是老用户升级，只打标记，绝不覆盖用户数据。
            if (AppDatabase.get().getConfigDao().findAll().isEmpty()) {
                String json = readTextAsset(BACKUP_ASSET);
                if (json != null && !json.isEmpty()) Backup.objectFrom(json).restore();
            }
        } catch (Throwable ignored) {
        } finally {
            Prefers.put(BACKUP_MARKER, true);
        }
    }

    /**
     * 本地 Node 项目解压后接近 90MB，放到后台线程，避免阻塞首帧。
     * 失败时保留标记为 false，下次启动会重试（资源缺失时会立即失败，无额外开销）。
     */
    private static void importNodeProjectOnceAsync() {
        Task.execute(() -> {
            try {
                LocalNodeProjectStore store = LocalNodeProjectStore.get();
                if (!Prefers.getBoolean(NODE_MARKER, false)) {
                    if (store.list().isEmpty()) {
                        LocalNodeProject project = store.importAssetZip(NODE_PROJECT_ASSET, NODE_PROJECT_NAME);
                        // 内置弹幕 Node 服务默认不随应用自启，需要时在“本地 Node 服务”里手动打开。
                        project.setAutoStart(false);
                        project.setUpdateUrl(NODE_PROJECT_REPO);
                        store.put(project);
                    }
                    Prefers.put(NODE_MARKER, true);
                }
                // 老用户已有项目但没有更新地址，这里补上，让“手动更新”入口出现。
                migrateUpdateSource(store);
            } catch (Throwable ignored) {
            } finally {
                READY.countDown();
            }
        });
    }

    /** 为已导入的内置 danmu_api 项目补写 GitHub 更新地址（幂等）。 */
    private static void migrateUpdateSource(LocalNodeProjectStore store) {
        for (LocalNodeProject project : store.list()) {
            if (project.hasUpdateSource()) continue;
            File dir = store.projectDir(project);
            if (!new File(dir, "danmu_api/server.js").isFile()) continue;
            if (!new File(dir, ".danmu_api_release_state.json").isFile()) continue;
            project.setUpdateUrl(NODE_PROJECT_REPO);
            store.put(project);
        }
    }

    /** 供 LocalNodeBoot 在自启本地 Node 项目前调用，等待内置项目导入完成。 */
    public static void awaitReady() {
        try {
            READY.await(180, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private static String readTextAsset(String asset) {
        try (InputStream input = App.get().getAssets().open(asset)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable error) {
            return null;
        }
    }
}

package com.fongmi.android.tv.utils;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.BuildConfig;
import com.github.catvod.net.OkHttp;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * In-app update from the project's GitHub releases.
 *
 * <p>The app is distributed outside app stores, so the only update channel is the release page.
 * This checks the newest release, compares its tag with the running version, picks the asset that
 * matches the device ABI and hands the downloaded APK to the system installer.</p>
 *
 * <p>Nothing is installed silently: the user still confirms in the system dialog, and on Android 8+
 * the "install unknown apps" permission has to be granted first. Every failure is reported as
 * "no update" rather than an error, because a missing network must not nag during normal use.</p>
 */
public final class Updater {

    private static final String TAG = "PickTVUpdate";

    /** Owner/repo that publishes the APKs. Change here if releases move. */
    public static final String REPO = "1343467272/PickTV";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String DIR = "update";

    private Updater() {
    }

    public interface Callback {

        /** {@code release} is null when the running version is current or the check failed. */
        void onResult(@Nullable Release release, boolean failed);
    }

    public record Release(String version, String url, String name) {
    }

    /** Runs the check off the main thread; the callback always fires on the main thread. */
    public static void check(Callback callback) {
        Task.execute(() -> {
            Release release = null;
            boolean failed = false;
            try {
                release = fetchLatest();
            } catch (Throwable e) {
                failed = true;
                Log.w(TAG, "check failed: " + e.getMessage());
            }
            Release result = release;
            boolean error = failed;
            App.post(() -> callback.onResult(result, error));
        });
    }

    @Nullable
    private static Release fetchLatest() throws Exception {
        Map<String, String> headers = new HashMap<>();
        headers.put("Accept", "application/vnd.github+json");
        headers.put("User-Agent", "PickTV/" + BuildConfig.VERSION_NAME);
        String body = OkHttp.string(API, headers);
        if (TextUtils.isEmpty(body)) return null;
        JSONObject json = new JSONObject(body);
        String tag = json.optString("tag_name", "");
        String version = normalize(tag);
        if (version.isEmpty() || !isNewer(version, BuildConfig.VERSION_NAME)) return null;
        JSONArray assets = json.optJSONArray("assets");
        if (assets == null) return null;
        String abi = preferredAbi();
        JSONObject fallback = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) continue;
            String name = asset.optString("name", "");
            if (!name.toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
            String url = asset.optString("browser_download_url", "");
            if (TextUtils.isEmpty(url)) continue;
            if (matchesAbi(name, abi)) return new Release(version, url, name);
            if (fallback == null) fallback = asset;
        }
        if (fallback == null) return null;
        return new Release(version, fallback.optString("browser_download_url", ""), fallback.optString("name", ""));
    }

    /** Downloads the APK into the cache directory. Blocking; call from a background thread. */
    @Nullable
    public static File download(Release release) {
        if (release == null || TextUtils.isEmpty(release.url())) return null;
        try {
            File dir = new File(App.get().getCacheDir(), DIR);
            if (!dir.isDirectory() && !dir.mkdirs()) return null;
            File target = new File(dir, "picktv-" + release.version() + ".apk");
            if (target.length() > 0) return target;
            File temporary = new File(dir, target.getName() + ".part");
            Request request = new Request.Builder().url(release.url()).header("User-Agent", "PickTV/" + BuildConfig.VERSION_NAME).build();
            try (Response response = OkHttp.client().newCall(request).execute()) {
                ResponseBody body = response.body();
                if (!response.isSuccessful() || body == null) return null;
                try (InputStream input = body.byteStream(); FileOutputStream output = new FileOutputStream(temporary)) {
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
                }
            }
            if (!temporary.renameTo(target)) return null;
            return target;
        } catch (Throwable e) {
            Log.w(TAG, "download failed: " + e.getMessage());
            return null;
        }
    }

    /** Whether the system will currently accept an install from this app. */
    public static boolean canInstall(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true;
        return activity.getPackageManager().canRequestPackageInstalls();
    }

    /** Opens the "install unknown apps" screen for this app. */
    public static void requestInstallPermission(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).setData(Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(intent);
        } catch (Throwable ignored) {
            // Some ROMs do not expose this screen; the installer dialog explains the rest.
        }
    }

    /** Hands a downloaded APK to the system installer. */
    public static boolean install(Activity activity, File apk) {
        if (apk == null || !apk.isFile()) return false;
        try {
            Uri uri = FileProvider.getUriForFile(activity, BuildConfig.APPLICATION_ID + ".provider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "install failed: " + e.getMessage());
            return false;
        }
    }

    static String preferredAbi() {
        String[] abis = Build.SUPPORTED_ABIS;
        return abis == null || abis.length == 0 ? "" : abis[0];
    }

    static boolean matchesAbi(String name, String abi) {
        String lower = name.toLowerCase(Locale.ROOT);
        if ("arm64-v8a".equals(abi)) return lower.contains("arm64") || lower.contains("v8a");
        if ("armeabi-v7a".equals(abi)) return lower.contains("v7a") || lower.contains("armv7") || lower.contains("armeabi");
        if ("x86_64".equals(abi)) return lower.contains("x86_64") || lower.contains("x64");
        return false;
    }

    /** "v5.5.27" / "5.5.27" → "5.5.27"; anything else is left as-is for the comparison below. */
    static String normalize(String tag) {
        if (tag == null) return "";
        String version = tag.trim();
        if (version.startsWith("v") || version.startsWith("V")) version = version.substring(1);
        int dash = version.indexOf('-');
        return dash > 0 ? version.substring(0, dash) : version;
    }

    /** Numeric comparison of dot-separated versions; a malformed remote version is never newer. */
    static boolean isNewer(String remote, String local) {
        int[] a = parts(remote);
        int[] b = parts(local);
        if (a.length == 0) return false;
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int left = i < a.length ? a[i] : 0;
            int right = i < b.length ? b[i] : 0;
            if (left != right) return left > right;
        }
        return false;
    }

    private static int[] parts(String version) {
        if (TextUtils.isEmpty(version)) return new int[0];
        String[] split = version.split("\\.");
        int[] parts = new int[split.length];
        try {
            for (int i = 0; i < split.length; i++) parts[i] = Integer.parseInt(split[i].trim());
        } catch (NumberFormatException e) {
            return new int[0];
        }
        return parts;
    }
}

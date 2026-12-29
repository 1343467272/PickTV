package com.github.tvbox.osc.base;

import android.app.Activity;
import android.webkit.CookieSyncManager;
import androidx.multidex.MultiDexApplication;

import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.callback.EmptyCallback;
import com.github.tvbox.osc.callback.LoadingCallback;
import com.github.tvbox.osc.data.AppDataManager;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.util.AppManager;
import com.github.tvbox.osc.util.DeviceProfile;
import com.github.tvbox.osc.util.EpgUtil;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.PlayerHelper;
import com.kingja.loadsir.core.LoadSir;
import com.orhanobut.hawk.Hawk;
import com.p2p.P2PClass;
import com.whl.quickjs.android.QuickJSLoader;
import com.github.catvod.crawler.JsLoader;

import org.conscrypt.Conscrypt;

import java.security.Security;

import me.jessyan.autosize.AutoSizeConfig;
import me.jessyan.autosize.unit.Subunits;

/**
 * @author pj567
 * @date :2020/12/17
 * @description:
 */
public class App extends MultiDexApplication {
    private static App instance;

    private static P2PClass p;
    public static String burl;
    private static String dashData;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        DeviceProfile.init(this);
        initSecurity();
        initParams();
        // OKGo
        OkGoHelper.init(); //台标获取
        EpgUtil.init();
        // 初始化Web服务器
        ControlManager.init(this);
        //初始化数据库
        AppDataManager.init();
        LoadSir.beginBuilder()
                .addCallback(new EmptyCallback())
                .addCallback(new LoadingCallback())
                .commit();
        AutoSizeConfig.getInstance().setCustomFragment(true).getUnitsManager()
                .setSupportDP(false)
                .setSupportSP(false)
                .setSupportSubunits(Subunits.MM);
        PlayerHelper.init();
        initQuickJs();
        FileUtils.cleanPlayerCache();
    }

    private void initQuickJs() {
        // libquickjs-android-wrapper.so declares DT_NEEDED libquickjs_compat.so, which
        // provides __strchr_chk (missing from bionic before API 18). Android 4.2's
        // linker resolves transitive dependencies by soname on the system search path,
        // so preload the shim from the app's nativeLibraryDir; the wrapper then links
        // against the already-loaded library.
        try {
            System.loadLibrary("quickjs_compat");
        } catch (Throwable th) {
            LOG.i("echo-quickjs-compat-skip:" + th.getClass().getSimpleName());
        }
        try {
            QuickJSLoader.init();
        } catch (Throwable th) {
            // Never let the JS engine take the whole app down on old ROMs.
            LOG.e("echo-quickjs-init-failed:" + th.getMessage());
        }
    }

    private void initParams() {
        // Hawk
        Hawk.init(this).build();
        Hawk.put(HawkConfig.DEBUG_OPEN, false);
        Hawk.put(HawkConfig.PLAYER_IS_LIVE, false);
        Hawk.put(HawkConfig.PLAY_TYPE, 2);
        Hawk.put(HawkConfig.LIVE_PLAY_TYPE, 2);
        Hawk.put(HawkConfig.PLAY_RENDER, 1);
    }

    private void initSecurity() {
        try {
            Security.insertProviderAt(Conscrypt.newProvider(), 1);
        } catch (Throwable ignored) {
            // Keep the platform provider as a last-resort fallback on unusual vendor ROMs.
        }
        CookieSyncManager.createInstance(this);
    }

    public static App getInstance() {
        return instance;
    }

    @Override
    public void onTerminate() {
        super.onTerminate();
        JsLoader.destroy();
    }


    private VodInfo vodInfo;
    public void setVodInfo(VodInfo vodinfo){
        this.vodInfo = vodinfo;
    }
    public VodInfo getVodInfo(){
        return this.vodInfo;
    }

    public static P2PClass getp2p() {
        try {
            if (p == null) {
                p = new P2PClass(FileUtils.getExternalCachePath());
            }
            return p;
        } catch (Exception e) {
            LOG.e(e.toString());
            return null;
        }
    }

    public Activity getCurrentActivity() {
        return AppManager.getInstance().currentActivity();
    }

    public void setDashData(String data) {
        dashData = data;
    }
    public String getDashData() {
        return dashData;
    }
}

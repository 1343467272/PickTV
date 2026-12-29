# PickTV Legacy TV

`legacy-tv/` 是独立的 Android TV 工程，面向 Android 4.2-6.0（API 17-23）和
`armeabi-v7a` 盒子。包名为 `com.fongmi.android.tv.legacy`，应用名为
`PickTV Legacy`，可与主版本并装。

## 功能范围

- 保留点播、直播、搜索、收藏、历史、字幕、弹幕和 DLNA 投屏。
- 保留 CatVod Java、Chaquopy Python 3.8 和 QuickJS/drpy 站点。
- 使用 ExoPlayer 2.18.7、`SurfaceView` 和设备 MediaCodec；支持 MP4、HLS、TS、DASH、RTSP 和 RTMP。
- 支持与当前 PickTV 字节兼容的 `.ptvbackup` 格式 2，使用 scrypt 和 AES-256-GCM；Legacy 导出不包含 `watchParty`，导入会忽略该字段。
- 不包含 LiveKit、一起看入口、服务、邀请深链、麦克风权限或相关前台服务。
- 最低支持 Android 4.2（API 17）。QuickJS 的 `wrapper-android:2.1.0` 上游包声明 minSdk 18，
  且其 `.so` 在 API 17 上缺少 `__strchr_chk` 与 `log2`；仓库内置补丁版 AAR
  `app/libs/wrapper-android-2.1.0-api17.aar`，加入 `libquickjs_compat.so` 提供这两个符号
  并把清单 minSdk 降到 17，可用 `tools/patch-quickjs-wrapper.sh` 重新生成。
- API 17 兼容：TLS 启用套件会按当前 socket 实际支持的列表过滤，避免旧 Conscrypt 抛
  `IllegalArgumentException` 终止 OkHttp 请求线程。
- Gson 固定 `2.9.1`：2.10+ 的 `ReflectionHelper` 引用 `java.lang.reflect.Executable`（API 26），
  在 API 17 上加载该类会抛 `VerifyError`（在保存配置地址/收藏等列表到 Hawk 时触发）。

该版本只打包 `armeabi-v7a`。H.264/AAC 720p 和 1080p 的实际流畅度取决于盒子
VPU 与厂商 MediaCodec 固件；不承诺 HEVC、AV1、新版 Widevine DRM 或现代
WebView 功能，也不会在 Cortex-A7 上强制使用 1080p 软件视频解码。

## 本地构建

需要 JDK 11、Android SDK Platform 33、Build Tools 33.0.2，以及可供 Chaquopy
调用的 Python 3.8：

```bash
JAVA_HOME=/absolute/path/to/jdk-11 \
ANDROID_HOME=/absolute/path/to/android-sdk \
PICKTV_LEGACY_BUILD_PYTHON=/absolute/path/to/python3.8 \
legacy-tv/tools/build.sh test lint assembleDebug assembleRelease
```

也可以直接调用 Gradle（脚本只是补齐 `local.properties` 并透传参数）：

```bash
cd legacy-tv
export PICKTV_LEGACY_BUILD_PYTHON=/absolute/path/to/python3.8
./gradlew test lint assembleDebug assembleRelease
```

> **为什么固定 Python 3.8**：支持 minSdk 19 的最后一个 Chaquopy 版本是 12.x，
> 而 Chaquopy 12 只支持 Python 3.8；Python 3.9/3.10 需要 Chaquopy 13+，其最低
> API 为 21。因此 `pyramid/build.gradle` 不能声明 `python { version "3.10" }`，
> 构建机必须提供 3.8 解释器。

调试及发布 APK 位于 `app/build/outputs/apk/legacy/`，文件名均为
`picktv-legacy-tv-armeabi-v7a.apk`。

发布签名可写入不提交的 `legacy-tv/local.properties`：

```properties
legacyStoreFile=/absolute/path/to/legacy-release.jks
legacyStorePassword=...
legacyKeyAlias=...
legacyKeyPassword=...
```

也可通过同名 Gradle `-P` 参数传入。GitHub Actions 使用
`LEGACY_KEYSTORE_BASE64`、`LEGACY_STORE_PASSWORD`、`LEGACY_KEY_ALIAS` 和
`LEGACY_KEY_PASSWORD` secrets，验证签名、SDK 范围和 APK ABI 后只上传构建产物，
不会自动创建 GitHub Release。

## 安装与迁移

Android 4.2 可直接安装 APK；从未知来源安装需要在系统设置中允许。设置页的
备份入口在 Android 4.4+（API 19）可通过 SAF 导入或导出加密 `.ptvbackup` 文件；
Android 4.2 没有 SAF，会自动回退到“旧版目录备份”。部分缺少系统文件选择器的
Android 4.4 电视 ROM 也可继续使用该方式，它依赖外部存储权限且不加密，
只应在可信存储设备上使用。

首次安装后的首次启动需要在盒子上做 MultiDex 解压与 dexopt，可能停留数十秒；
之后启动会明显变快。

迁移密码至少 8 个字符，不会保存在应用中且无法找回。独立包名之间不会共享应用
私有目录，只能通过迁移文件交换配置、收藏、历史、偏好、插件缓存和 Cookie。

## 蜘蛛兼容性（重要）

- 新版 CatVod 的 **native 加密蜘蛛包**（含 `wexguard*.so` / `*.guard` / `libDexNative`）在 Android 5.0 以下的
  Dalvik 上会 JNI 空指针 `SIGSEGV`；本版已识别并在 API < 21 时直接跳过，**不会再把 App 打挂**（对应片源不可用）。
- 新版加密 Java 蜘蛛还依赖 `java.util.Objects`（API 19）、`java.nio.file` / `java.time`（API 26）等；
  运行时加载的 dex 无法脱糖、App 也不能自定义 `java.*`，所以这类配置在 Android 4.2 上**无法运行**。
  4.2 盒子请使用 JS/drpy、Python 或旧式 Java 蜘蛛的配置。

## 局域网被动历史同步

- 提供 `GET /device`：手机版扫描局域网 `:9978` 时通过它发现本机（返回 `Device` JSON）。
- 实现手机版同款 `POST /action?do=sync&type=history&mode={0|1|2}`：两端配置源一致时合并历史条目
  （片名/线路/集数/封面/时间）；`device` 存在且 `mode` 为 0/2 时把本机历史回传。方向由手机端
  的 `mode` 决定，本机不主动发起。
- 只合并历史条目，**不同步播放进度**；两端配置源不一致时提示且不合并。
- 只有本机已存在该站点（或 `push_agent`）时才导入新记录，避免出现点不开的历史。

## 低配适配（1GB / 四核 Cortex-A7）

启动时 `DeviceProfile` 读取 `ActivityManager` 的 `totalMem` / `memoryClass` 与
CPU 核数（`totalMem <= 1.5GB` 或 `memoryClass <= 128MB`，或核数 `<= 4` 即判定
为低配），并在低配时：

- Glide 使用 `MemoryCategory.LOW`，缩小位图池与内存缓存；
- 弹幕默认关闭（用户手动开启后仍生效），最大同屏行数收紧到 6；
- ExoPlayer 前向缓冲降到 10s/20s，目标缓冲字节上限 16MB，关闭 back buffer；
- 非低配设备保持原有 Glide/弹幕/ExoPlayer 行为不变。

`player/build.gradle` 不打包 IJK/P2P/迅雷 `.so`，因此 Legacy 版**不支持**磁力/
迅雷/ed2k 链接：`Thunder.isSupportUrl()` 直接返回 false 并给出提示，不再抛出
`UnsatisfiedLinkError`。可用 `unzip -Z1` 确认 APK 内只剩 `lib/armeabi-v7a/`。

## 发布验收

CI 覆盖 JVM 单元测试、Lint（含 `NewApi` 硬门槛，防止在 API 17 上调用更高版本
API）、签名验证、minSdk/targetSdk 和 ABI 静态检查。API 17 模拟器，以及
Cortex-A7/Mali-450 实机的遥控器焦点、720p/1080p H.264 硬解、弹幕开/关、
连续 30 分钟播放不 OOM、PSS 峰值低于约 180MB，仍必须在发布前人工验收。

本目录基于 TVBox/FongMi 的旧版 ExoPlayer 技术栈，许可条款见 [LICENSE](LICENSE)。

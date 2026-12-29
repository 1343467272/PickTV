# Waydroid (waydroid-nvidia / NVK) — 10-bit HEVC 视频导致 SurfaceFlinger abort 与 App 段错误

> 报障草稿。适用于 Shiro836/waydroid-extra（vendor OTA v0.4.0）、`nvidia_driver_mode = nvidia-prolapse`、
> `nvidia_native_gl = off`、`ro.hardware.egl = angle`、`ro.hardware.vulkan = nvidia`、`ro.hardware.gralloc = gbm` 的安装。

## 摘要

播放 **HEVC 10-bit（HDR）3840×1920** 的流时：

- SurfaceView（画面交由 SurfaceFlinger 合成）→ `surfaceflinger` 在 RenderEngine 中 `LOG_ALWAYS_FATAL` 并 abort，
  整个 Android 会话软重启；
- TextureView（画面由 App 的 HWUI/Skia 采样）→ App 进程 `RenderThread` SIGSEGV。

8-bit SDR 的 1080p 及以下流全部正常，说明合成/采样路径本身可用，失败与 **10-bit 多平面 YUV buffer** 的导入有关。

## 环境

```
NVRM: NVIDIA UNIX Open Kernel Module 620.85.02
nvidia_drm.modeset=Y
waydroid.cfg: nvidia_driver_mode = nvidia-prolapse
              nvidia_native_gl  = off
              nvidia_prolapse_install = vendor-image
waydroid.prop: ro.hardware.egl=angle   ro.hardware.vulkan=nvidia   ro.hardware.gralloc=gbm
               debug.stagefright.ccodec=4   debug.hwui.renderer=skiavk
               debug.renderengine.backend=skiaglthreaded
vendor OTA:    Shiro836/waydroid-nvidia v0.4.0（vendor.img 2026-12-06 构建）
```

## 复现

1. `waydroid session start`，安装任意使用 MediaCodec → Surface 的播放器（本例 com.fongmi.android.tv）。
2. 播放 HEVC **10-bit**、3840×1920、HDR 的流。
3. Surface 渲染方式：约 1 帧内 `surfaceflinger` abort；Texture 渲染方式：App `RenderThread` SIGSEGV。

8-bit SDR 同源低清晰度：正常。

## 证据 1：SurfaceFlinger abort

```
Abort message: 'Unable to generate SkImage. isTextureValid:0 dataspace:0'
#03 AutoBackendTexture::makeImage(Dataspace, SkAlphaType, GrDirectContext*)
#04 SkiaGLRenderEngine::drawLayersInternal(...)
#06 RenderEngineThreaded::threadMain(...)
```

（`/system/bin/surfaceflinger`，线程名 `RenderEngine`；崩溃后 init 重启 SF，`Android with user 0 is ready`。）

## 证据 2：App（HWUI Vulkan）段错误

```
signal 11 (SIGSEGV), RenderThread
#00 vk_image_view_init                        /vendor/lib64/libvulkan_nouveau.so
#01 nvk_image_view_init
#02 nvk_CreateImageView
#03 vulkan.nvidia.so  imgxlate::xl_create_image_view
#04 libhwui.so  GrVkImageView::Make(..., GrVkYcbcrConversionInfo const&)
#05 libhwui.so  make_views(GrVkGpu*, GrVkImageInfo const&, ...)
#06 libhwui.so  GrVkImage::MakeWrapped(...)
#07 libhwui.so  GrVkGpu::setBackendSurfaceState(...)
#08 libhwui.so  GrVkGpu::setBackendTextureState(...)
#10 libhwui.so  AutoBackendTextureRelease::releaseQueueOwnership(...)
```

寄存器 `rcx=0 rdx=0` —— 在 NVK 创建 YCbCr image view 时解引用空指针。
另一变体崩在 `GrBackendTexture::getMutableState()`（backend texture 从未成功创建）。

## 证据 3：驱动自身的条件分支

`vulkan.nvidia.so` 内含：

- `multi-planar formats are imported LINEAR only (the driver lists only DRM_FORMAT_MOD_LINEAR for them); <fmt> -> VK_ERROR_INVALID_EXTERNAL_HANDLE`
- `VK_ANDROID_external_memory_android_hardware_buffer is not offered: <reason>. ANGLE then cannot import GraphicBuffers
  (EGL_NATIVE_BUFFER_ANDROID) and HWUI's Vulkan renderer cannot wrap window buffers. Remedy: libnativewindow.so (LLNDK)
  must be reachable from the sphal namespace`

## 推测

10-bit HEVC 解码输出为 10-bit 多平面 YUV（P010 类）。NVK 的 YCbCr conversion / multi-plane image view 这条路径
在该构建里未完整实现（或对非 LINEAR modifier 直接失败），于是：

- 走 ANGLE 的 EGLImage 导入 → 纹理无效 → AOSP 13 的 `AutoBackendTexture` 走 `LOG_ALWAYS_FATAL`；
- 走 Skia Vulkan 直接包裹 → `nvk_CreateImageView` 空指针。

## 已排除

- `ro.hardware.gralloc = minigbm_gbm_mesa`（改用镜像自带分配器 + `allocator@4.0-service.minigbm_gbm_mesa`）：同样崩溃，
  已回退到 `gbm`。
- `nvidia_native_gl` 仍为 off；`ro.hardware.vulkan`/`ro.hardware.egl` 是 mode-derived，无法用 `[properties]` 覆盖来试 lavapipe。

## 希望得到

1. 该构建下 10-bit / 多平面 YUV 的 AHB 导入是否本就不支持？如果是，是否有推荐的规避（如强制 LINEAR、8-bit 输出）；
2. `nvk_CreateImageView`（YCbCr + 10-bit）空指针是否为已知问题、是否已在更新版 NVK 修复；
3. 若需要，我可提供完整 tombstone 与 coredump。

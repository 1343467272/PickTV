#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#if defined(PICKTV_HAS_LIBASS)
#include <unistd.h>
#include <ass/ass.h>
#include "picktv_libass_config.h"
#endif

namespace {
constexpr size_t kMaxScriptBytes = 16u * 1024u * 1024u;
constexpr size_t kMaxSampleBytes = 1u * 1024u * 1024u;
constexpr size_t kMaxTrackIdBytes = 256u;
constexpr size_t kMaxFontPathBytes = 4096u;
constexpr int kMaxDimension = 8192;
constexpr int64_t kMaxPixels = 16ll * 1024ll * 1024ll;
// renderInto results. Every composed frame is described by a dirty rectangle
// so the Java overlay only pushes and repaints the pixels that changed.
constexpr jint kRenderFailed = -1;
constexpr jint kRenderUnchanged = 0;
constexpr jint kRenderUpdated = 1;
// The pass only erased the previous rectangle: libass produced no image.
constexpr jint kRenderCleared = 2;

/** Bounds of the pixels one render pass touches. Empty when right <= left. */
struct Rect {
  int left = 0;
  int top = 0;
  int right = 0;
  int bottom = 0;
};

bool isEmpty(const Rect& rect) { return rect.right <= rect.left || rect.bottom <= rect.top; }

struct Renderer {
  int width = 0, height = 0;
  std::vector<uint8_t> script;
  // Scratch ARGB pixels (Bitmap.setPixels semantics) for the dirty rectangle
  // of the current pass. Reused across frames, so a steady state render never
  // allocates and never copies a full frame.
  std::vector<uint32_t> frame;
  std::string track_id = "default";
  std::mutex mutex;
  // Rectangle written by the previous pass plus whether the Java overlay still
  // holds exactly that content. libass reports whether a frame differs from the
  // previous one, so an unchanged frame returns before touching any pixel.
  Rect dirty;
  bool composed = false;
#if defined(PICKTV_HAS_LIBASS)
  ASS_Library* library = nullptr;
  ASS_Renderer* ass_renderer = nullptr;
  ASS_Track* track = nullptr;
#endif
};
Renderer* fromHandle(jlong handle) { return reinterpret_cast<Renderer*>(static_cast<uintptr_t>(handle)); }
bool validSize(jint width, jint height) {
  return width > 0 && height > 0 && width <= kMaxDimension && height <= kMaxDimension &&
      static_cast<int64_t>(width) * height <= kMaxPixels;
}
#if defined(PICKTV_HAS_LIBASS)
const char* androidDefaultFont() {
  constexpr const char* candidates[] = {
      "/system/fonts/NotoSansCJK-Regular.ttc",
      "/system/fonts/NotoSans-Regular.ttf",
      "/system/fonts/Roboto-Regular.ttf",
  };
  for (const auto* candidate : candidates) {
    if (access(candidate, R_OK) == 0) return candidate;
  }
  return nullptr;
}

/**
 * Grow the dirty rectangle so it covers one rendered ASS_Image. Returns true
 * when the image has at least one pixel inside the frame.
 */
bool includeImage(Rect& rect, const ASS_Image* image, int width, int height) {
  const int left = std::max(0, image->dst_x);
  const int top = std::max(0, image->dst_y);
  const int right = std::min(width, image->dst_x + image->w);
  const int bottom = std::min(height, image->dst_y + image->h);
  if (right <= left || bottom <= top) return false;
  if (isEmpty(rect)) {
    rect = Rect{left, top, right, bottom};
    return true;
  }
  rect.left = std::min(rect.left, left);
  rect.top = std::min(rect.top, top);
  rect.right = std::max(rect.right, right);
  rect.bottom = std::max(rect.bottom, bottom);
  return true;
}

/**
 * Composite every libass image over a transparent scratch of exactly the dirty
 * rectangle. Alpha stays straight because Bitmap.setPixels takes straight ARGB
 * colors, and blending in the scratch instead of in the previous frame keeps
 * the result identical to the old full frame pass.
 */
void compositeInto(uint32_t* frame, const Rect& rect, const ASS_Image* image) {
  const int row_width = rect.right - rect.left;
  for (; image; image = image->next) {
    // ASS_Image stores RGB in the high three bytes and inverse alpha in the
    // low byte. Composite each image instead of overwriting previous layers
    // (outline, shadow and glyph images commonly overlap).
    const uint32_t source_r = static_cast<uint32_t>((image->color >> 24) & 0xFF);
    const uint32_t source_g = static_cast<uint32_t>((image->color >> 16) & 0xFF);
    const uint32_t source_b = static_cast<uint32_t>((image->color >> 8) & 0xFF);
    const uint32_t source_alpha = static_cast<uint32_t>(255 - (image->color & 0xFF));
    const int first_x = std::max(rect.left, std::max(0, image->dst_x));
    const int last_x = std::min(rect.right, image->dst_x + image->w);
    if (last_x <= first_x) continue;
    const int first_source_x = first_x - image->dst_x;
    const int last_source_x = last_x - image->dst_x;
    for (int y = 0; y < image->h; ++y) {
      const int dst_y = image->dst_y + y;
      if (dst_y < rect.top || dst_y >= rect.bottom) continue;
      uint32_t* row = frame + static_cast<size_t>(dst_y - rect.top) * row_width;
      const uint8_t* source_row = image->bitmap + static_cast<size_t>(y) * image->stride;
      for (int x = first_source_x; x < last_source_x; ++x) {
        const uint8_t coverage = source_row[x];
        const uint32_t source_a = source_alpha * coverage / 255u;
        if (source_a == 0) continue;
        uint32_t& pixel = row[image->dst_x + x - rect.left];
        const uint32_t dst_a = pixel >> 24;
        const uint32_t out_a = source_a + (dst_a * (255u - source_a) + 127u) / 255u;
        if (out_a == 0) continue;
        const uint32_t inv = 255u - source_a;
        const uint32_t dst_r = (pixel >> 16) & 0xFF;
        const uint32_t dst_g = (pixel >> 8) & 0xFF;
        const uint32_t dst_b = pixel & 0xFF;
        const uint32_t out_r = (source_r * source_a + dst_r * dst_a * inv / 255u) / out_a;
        const uint32_t out_g = (source_g * source_a + dst_g * dst_a * inv / 255u) / out_a;
        const uint32_t out_b = (source_b * source_a + dst_b * dst_a * inv / 255u) / out_a;
        pixel = (out_a << 24) | (out_r << 16) | (out_g << 8) | out_b;
      }
    }
  }
}
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeHasLibass(
    JNIEnv*, jclass) {
#if defined(PICKTV_HAS_LIBASS)
  return JNI_TRUE;
#else
  return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeCreate(
    JNIEnv* env, jclass, jint width, jint height, jstring font_directories) {
  if (!validSize(width, height)) return 0;
  if (font_directories &&
      static_cast<size_t>(env->GetStringUTFLength(font_directories)) >
          kMaxFontPathBytes) return 0;
  try {
    auto* renderer = new Renderer();
    renderer->width = width;
    renderer->height = height;
#if defined(PICKTV_HAS_LIBASS)
    renderer->library = ass_library_init();
    if (!renderer->library) { delete renderer; return 0; }
    renderer->ass_renderer = ass_renderer_init(renderer->library);
    if (!renderer->ass_renderer) { ass_library_done(renderer->library); delete renderer; return 0; }
    ass_set_frame_size(renderer->ass_renderer, width, height);
    ass_set_storage_size(renderer->ass_renderer, width, height);
    const char* fonts = font_directories ? env->GetStringUTFChars(font_directories, nullptr) : nullptr;
    if (fonts && *fonts) ass_set_fonts_dir(renderer->library, fonts);
    ass_set_fonts(renderer->ass_renderer, androidDefaultFont(), "sans-serif",
                  ASS_FONTPROVIDER_NONE, nullptr, 1);
    ass_set_cache_limits(renderer->ass_renderer, 10000, 64);
    if (fonts) env->ReleaseStringUTFChars(font_directories, fonts);
#endif
    return static_cast<jlong>(reinterpret_cast<uintptr_t>(renderer));
  } catch (...) { return 0; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeReloadFonts(
    JNIEnv* env, jclass, jlong handle, jstring font_directories) {
  auto* renderer = fromHandle(handle);
  if (!renderer || !font_directories) return JNI_FALSE;
  if (static_cast<size_t>(env->GetStringUTFLength(font_directories)) >
      kMaxFontPathBytes) return JNI_FALSE;
  const char* fonts = env->GetStringUTFChars(font_directories, nullptr);
  if (!fonts) return JNI_FALSE;
  std::lock_guard lock(renderer->mutex);
#if defined(PICKTV_HAS_LIBASS)
  if (!renderer->library || !renderer->ass_renderer) {
    env->ReleaseStringUTFChars(font_directories, fonts);
    return JNI_FALSE;
  }
  if (*fonts) ass_set_fonts_dir(renderer->library, fonts);
  ass_set_fonts(renderer->ass_renderer, androidDefaultFont(), "sans-serif",
                ASS_FONTPROVIDER_NONE, nullptr, 1);
  // A freshly scanned font directory can resolve glyphs differently.
  renderer->composed = false;
  env->ReleaseStringUTFChars(font_directories, fonts);
  return JNI_TRUE;
#else
  env->ReleaseStringUTFChars(font_directories, fonts);
  return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeSetScript(
    JNIEnv* env, jclass, jlong handle, jbyteArray script) {
  auto* renderer = fromHandle(handle);
  if (!renderer || !script) return JNI_FALSE;
  const jsize length = env->GetArrayLength(script);
  if (length <= 0 || static_cast<size_t>(length) > kMaxScriptBytes) return JNI_FALSE;
  std::lock_guard lock(renderer->mutex);
  renderer->composed = false;
  renderer->script.resize(static_cast<size_t>(length));
  env->GetByteArrayRegion(script, 0, length, reinterpret_cast<jbyte*>(renderer->script.data()));
#if defined(PICKTV_HAS_LIBASS)
  if (renderer->track) ass_free_track(renderer->track);
  renderer->track = ass_read_memory(renderer->library,
                                    reinterpret_cast<char*>(renderer->script.data()),
                                    renderer->script.size(), nullptr);
  if (!renderer->track) return JNI_FALSE;
#endif
  return env->ExceptionCheck() ? JNI_FALSE : JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeAppendTextEvent(
    JNIEnv* env, jclass, jlong handle, jlong start_us, jlong end_us, jbyteArray chunk) {
  auto* renderer = fromHandle(handle);
  if (!renderer || !chunk) return JNI_FALSE;
  const jsize length = env->GetArrayLength(chunk);
  if (length <= 0 || static_cast<size_t>(length) > kMaxSampleBytes) return JNI_FALSE;
#if defined(PICKTV_HAS_LIBASS)
  std::vector<uint8_t> bytes(static_cast<size_t>(length));
  env->GetByteArrayRegion(chunk, 0, length, reinterpret_cast<jbyte*>(bytes.data()));
  if (env->ExceptionCheck()) return JNI_FALSE;
  std::lock_guard lock(renderer->mutex);
  if (!renderer->track) return JNI_FALSE;
  renderer->composed = false;
  // libass stores Duration = duration_argument - Start, so the END time is passed here.
  ass_process_chunk(renderer->track, reinterpret_cast<char*>(bytes.data()), bytes.size(),
                    std::max<jlong>(0, start_us / 1000), std::max<jlong>(0, end_us / 1000));
#endif
  return env->ExceptionCheck() ? JNI_FALSE : JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeSetSubtitleTrack(
    JNIEnv* env, jclass, jlong handle, jstring track_id, jbyteArray script) {
  auto* renderer = fromHandle(handle);
  if (!renderer || !track_id || !script) return JNI_FALSE;
  if (static_cast<size_t>(env->GetStringUTFLength(track_id)) >
      kMaxTrackIdBytes) return JNI_FALSE;
  const jsize length = env->GetArrayLength(script);
  if (length <= 0 || static_cast<size_t>(length) > kMaxScriptBytes) return JNI_FALSE;
  const char* chars = env->GetStringUTFChars(track_id, nullptr);
  if (!chars) return JNI_FALSE;
  std::lock_guard lock(renderer->mutex);
  renderer->composed = false;
  renderer->track_id.assign(chars);
  env->ReleaseStringUTFChars(track_id, chars);
  renderer->script.resize(static_cast<size_t>(length));
  env->GetByteArrayRegion(script, 0, length, reinterpret_cast<jbyte*>(renderer->script.data()));
#if defined(PICKTV_HAS_LIBASS)
  if (renderer->track) {
    ass_free_track(renderer->track);
    renderer->track = nullptr;
  }
  renderer->track = ass_read_memory(renderer->library,
                                    reinterpret_cast<char*>(renderer->script.data()),
                                    renderer->script.size(), nullptr);
  if (!renderer->track) return JNI_FALSE;
#endif
  return env->ExceptionCheck() ? JNI_FALSE : JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeAppendSample(
    JNIEnv* env, jclass, jlong handle, jlong time_us, jlong duration_us, jbyteArray sample) {
  auto* renderer = fromHandle(handle);
  if (!renderer || !sample) return JNI_FALSE;
  const jsize length = env->GetArrayLength(sample);
  if (length <= 0 || static_cast<size_t>(length) > kMaxSampleBytes) return JNI_FALSE;
#if defined(PICKTV_HAS_LIBASS)
  std::vector<uint8_t> bytes(static_cast<size_t>(length));
  env->GetByteArrayRegion(sample, 0, length, reinterpret_cast<jbyte*>(bytes.data()));
  if (env->ExceptionCheck()) return JNI_FALSE;
  std::lock_guard lock(renderer->mutex);
  if (!renderer->track) return JNI_FALSE;
  renderer->composed = false;
  ass_process_chunk(renderer->track, reinterpret_cast<char*>(bytes.data()), bytes.size(),
                    std::max<jlong>(0, time_us / 1000),
                    std::max<jlong>(0, duration_us / 1000));
#endif
  return env->ExceptionCheck() ? JNI_FALSE : JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeSetFontAttachment(
    JNIEnv* env, jclass, jlong handle, jstring name, jbyteArray bytes) {
  auto* renderer = fromHandle(handle);
  if (!renderer || !name || !bytes) return JNI_FALSE;
  if (static_cast<size_t>(env->GetStringUTFLength(name)) >
      kMaxTrackIdBytes) return JNI_FALSE;
  const jsize length = env->GetArrayLength(bytes);
  if (length <= 0 || static_cast<size_t>(length) > kMaxScriptBytes) return JNI_FALSE;
#if defined(PICKTV_HAS_LIBASS)
  const char* font_name = env->GetStringUTFChars(name, nullptr);
  if (!font_name) return JNI_FALSE;
  std::vector<uint8_t> data(static_cast<size_t>(length));
  env->GetByteArrayRegion(bytes, 0, length,
                          reinterpret_cast<jbyte*>(data.data()));
  if (env->ExceptionCheck()) {
    env->ReleaseStringUTFChars(name, font_name);
    return JNI_FALSE;
  }
  {
    std::lock_guard lock(renderer->mutex);
    if (!renderer->library) {
      env->ReleaseStringUTFChars(name, font_name);
      return JNI_FALSE;
    }
    ass_add_font(renderer->library, font_name,
                 reinterpret_cast<const char*>(data.data()), data.size());
  }
  env->ReleaseStringUTFChars(name, font_name);
  if (env->ExceptionCheck()) return JNI_FALSE;
#endif
  // In dependency-neutral builds the payload is validated but not retained.
  return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeRenderInto(
    JNIEnv* env, jclass, jlong handle, jlong time_us, jint width, jint height,
    jintArray pixels, jintArray bounds, jboolean force) {
  auto* renderer = fromHandle(handle);
  if (!renderer || !pixels || !bounds || !validSize(width, height) ||
      env->GetArrayLength(bounds) < 4) return kRenderFailed;
  std::lock_guard lock(renderer->mutex);
  try {
    bool repaint = force == JNI_TRUE;
    if (renderer->width != width || renderer->height != height) {
      renderer->width = width;
      renderer->height = height;
      repaint = true;
#if defined(PICKTV_HAS_LIBASS)
      if (renderer->ass_renderer) {
        ass_set_frame_size(renderer->ass_renderer, width, height);
        ass_set_storage_size(renderer->ass_renderer, width, height);
      }
#endif
    }
    // ass_render_frame has to run on every frame: it advances animations and
    // reports how the produced images differ from the previous frame
    // (0 identical, 1 moved, 2 changed). Only 0 may skip all pixel work.
    int changed = 1;
#if defined(PICKTV_HAS_LIBASS)
    ASS_Image* image = nullptr;
    if (renderer->track && renderer->ass_renderer) {
      image = ass_render_frame(renderer->ass_renderer, renderer->track,
                               static_cast<long long>(time_us / 1000), &changed);
    }
#endif
    if (!repaint && changed == 0 && renderer->composed) return kRenderUnchanged;
    // A repaint starts from an empty rectangle: the caller just created a blank
    // overlay bitmap, so nothing has to be erased before drawing.
    Rect target = repaint ? Rect{} : renderer->dirty;
    if (target.right > width) target.right = width;
    if (target.bottom > height) target.bottom = height;
    bool has_images = false;
#if defined(PICKTV_HAS_LIBASS)
    for (ASS_Image* it = image; it; it = it->next) {
      if (includeImage(target, it, width, height)) has_images = true;
    }
#else
    (void) changed;
#endif
    if (isEmpty(target)) {
      renderer->dirty = Rect{};
      renderer->composed = true;
      return kRenderUnchanged;
    }
    const size_t count = static_cast<size_t>(target.right - target.left) *
                         static_cast<size_t>(target.bottom - target.top);
    if (count > static_cast<size_t>(env->GetArrayLength(pixels))) return kRenderFailed;
    // assign() keeps the existing capacity, so steady state renders reuse the
    // scratch and only zero the pixels of the dirty rectangle.
    renderer->frame.assign(count, 0u);
#if defined(PICKTV_HAS_LIBASS)
    compositeInto(renderer->frame.data(), target, image);
#endif
    env->SetIntArrayRegion(pixels, 0, static_cast<jsize>(count),
                           reinterpret_cast<const jint*>(renderer->frame.data()));
    if (env->ExceptionCheck()) return kRenderFailed;
    const jint rect[4] = {target.left, target.top, target.right, target.bottom};
    env->SetIntArrayRegion(bounds, 0, 4, rect);
    if (env->ExceptionCheck()) return kRenderFailed;
    // With no images left the pass only erased the previous rectangle, which
    // is now transparent: remember that so later frames can short circuit.
    renderer->dirty = has_images ? target : Rect{};
    renderer->composed = true;
    return has_images ? kRenderUpdated : kRenderCleared;
  } catch (...) { return kRenderFailed; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeSetStyle(
    JNIEnv*, jclass, jlong handle, jfloat scale, jfloat bottom_fraction) {
  auto* renderer = fromHandle(handle);
  if (!renderer || !std::isfinite(scale) || !std::isfinite(bottom_fraction) ||
      scale < 0.25f || scale > 4.0f || bottom_fraction < 0.0f ||
      bottom_fraction > 1.0f) return JNI_FALSE;
  std::lock_guard lock(renderer->mutex);
  // Scale and line position change every glyph, so force a full recomposite.
  renderer->composed = false;
#if defined(PICKTV_HAS_LIBASS)
  if (!renderer->ass_renderer) return JNI_FALSE;
  ass_set_font_scale(renderer->ass_renderer, scale);
  // libass defines 0 as the bottom and 100 as the top. The Java API stores
  // the distance from the bottom as a normalized fraction.
  ass_set_line_position(renderer->ass_renderer,
                        static_cast<double>(bottom_fraction) * 100.0);
#endif
  return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeReset(
    JNIEnv*, jclass, jlong handle) {
  if (auto* renderer = fromHandle(handle)) {
    // The previous frame is still on screen, so keep the remembered dirty
    // rectangle: the next pass erases it and repaints whatever is left.
    std::lock_guard lock(renderer->mutex);
    renderer->composed = false;
    renderer->script.clear();
#if defined(PICKTV_HAS_LIBASS)
    // Reset timed events while retaining the parsed track and library-level
    // font/glyph caches. A subsequent setTrack replaces the track when the
    // subtitle source actually changes.
    if (renderer->track) ass_flush_events(renderer->track);
#endif
  }
}

extern "C" JNIEXPORT void JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeFlushEvents(
    JNIEnv*, jclass, jlong handle) {
  if (auto* renderer = fromHandle(handle)) {
    std::lock_guard lock(renderer->mutex);
    renderer->composed = false;
#if defined(PICKTV_HAS_LIBASS)
    if (renderer->track) ass_flush_events(renderer->track);
#endif
  }
}

extern "C" JNIEXPORT void JNICALL
Java_com_fongmi_android_tv_player_subtitle_LibassBridge_nativeRelease(
    JNIEnv*, jclass, jlong handle) {
  auto* renderer = fromHandle(handle);
  if (!renderer) return;
  // Keep the mutex alive until all native state has been detached. Deleting
  // the object while lock_guard is still in scope would make its destructor
  // touch a freed mutex and race concurrent render/reset calls.
  {
    std::lock_guard lock(renderer->mutex);
#if defined(PICKTV_HAS_LIBASS)
    if (renderer->track) {
      ass_free_track(renderer->track);
      renderer->track = nullptr;
    }
    if (renderer->ass_renderer) {
      ass_renderer_done(renderer->ass_renderer);
      renderer->ass_renderer = nullptr;
    }
    if (renderer->library) {
      ass_library_done(renderer->library);
      renderer->library = nullptr;
    }
#endif
  }
  delete renderer;
}

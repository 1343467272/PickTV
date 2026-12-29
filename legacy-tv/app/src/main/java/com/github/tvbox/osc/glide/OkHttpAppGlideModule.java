package com.github.tvbox.osc.glide;

import android.content.Context;

import androidx.annotation.NonNull;

import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.Registry;
import com.bumptech.glide.annotation.GlideModule;
import com.bumptech.glide.load.engine.cache.MemorySizeCalculator;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.module.AppGlideModule;
import com.github.tvbox.osc.util.DeviceProfile;

import java.io.InputStream;

@GlideModule
public class OkHttpAppGlideModule extends AppGlideModule {
    @Override
    public void registerComponents(@NonNull Context context, @NonNull Glide glide, @NonNull Registry registry) {
        registry.replace(GlideUrl.class, InputStream.class, new OkHttpUrlLoader.Factory(com.github.catvod.net.OkHttp.client()));
    }

    @Override
    public void applyOptions(@NonNull Context context, @NonNull GlideBuilder builder) {
        if (DeviceProfile.isLowEnd()) {
            // Low-RAM boxes: shrink Glide's bitmap pool and memory cache instead of
            // trusting the memory-class defaults, which are too generous for 1GB.
            builder.setMemorySizeCalculator(new MemorySizeCalculator.Builder(context)
                    .setMemoryCacheScreens(1.5f)
                    .setBitmapPoolScreens(1.5f)
                    .setMaxSizeMultiplier(0.25f)
                    .setLowMemoryMaxSizeMultiplier(0.2f));
        }
    }

    @Override
    public boolean isManifestParsingEnabled() {
        return false;
    }
}

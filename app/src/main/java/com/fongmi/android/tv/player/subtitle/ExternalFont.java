package com.fongmi.android.tv.player.subtitle;

import android.content.Context;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.TextUtils;
import android.util.LruCache;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.utils.FileUtil;
import com.github.catvod.utils.Path;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * External subtitle fonts stored in the directory that is handed to libass.
 *
 * <p>For ASS/SSA tracks libass scans the directory itself (including each
 * font's internal family name), so no font parsing is required here. For the
 * Media3 text renderer the {@link Typeface} is applied through
 * {@code CaptionStyleCompat}.</p>
 */
public final class ExternalFont {

    private static final String TEMP_PREFIX = ".external-font-";
    private static final String TEMP_SUFFIX = ".tmp";
    private static final int COPY_BUFFER_SIZE = 64 * 1024;
    private static final long MAX_FILE_BYTES = 32L * 1024 * 1024;
    private static final int MAX_FILE_NAME_CODE_POINTS = 48;
    private static final int TYPEFACE_CACHE_SIZE = 12;
    private static final Object LOCK = new Object();
    private static final LruCache<String, Typeface> TYPEFACE_CACHE = new LruCache<>(TYPEFACE_CACHE_SIZE);

    private ExternalFont() {
    }

    public static File getDirectory() {
        return App.get().getDir("fonts", Context.MODE_PRIVATE);
    }

    public static List<Item> getAll() {
        File[] files = getDirectory().listFiles(ExternalFont::isSupportedFile);
        if (files == null) return List.of();
        Arrays.sort(files, (first, second) -> first.getName().compareToIgnoreCase(second.getName()));
        List<Item> items = new ArrayList<>(files.length);
        for (File file : files) items.add(getItem(file));
        return items;
    }

    @Nullable
    public static Item find(String fileName) {
        if (TextUtils.isEmpty(fileName) || !fileName.equals(new File(fileName).getName())) return null;
        File file = new File(getDirectory(), fileName);
        return isSupportedFile(file) ? getItem(file) : null;
    }

    @Nullable
    public static Typeface getTypeface(@Nullable Item item) {
        if (item == null) return null;
        synchronized (LOCK) {
            String key = item.cacheKey();
            Typeface typeface = TYPEFACE_CACHE.get(key);
            if (typeface == null) {
                typeface = createTypeface(new File(getDirectory(), item.fileName()));
                if (typeface != null) TYPEFACE_CACHE.put(key, typeface);
            }
            return typeface;
        }
    }

    public static Item importFrom(Uri uri) throws IOException {
        File directory = getDirectory();
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) throw new IOException("Font directory is unavailable");
        File temporary = File.createTempFile(TEMP_PREFIX, TEMP_SUFFIX, directory);
        try {
            copyWithLimit(uri, temporary);
            Typeface typeface = createTypeface(temporary);
            if (typeface == null) throw new IOException("Unsupported font file");
            File target = nextAvailableFile(directory, sanitizeFileName(FileUtil.getDisplayName(uri, "font.ttf")));
            if (!temporary.renameTo(target) && !moveTo(temporary, target)) throw new IOException("Unable to store font");
            synchronized (LOCK) {
                TYPEFACE_CACHE.put(getItem(target).cacheKey(), typeface);
            }
            return getItem(target);
        } finally {
            Path.clear(temporary);
        }
    }

    public static void delete(Item item) {
        if (item == null) return;
        Path.clear(new File(getDirectory(), item.fileName()));
        synchronized (LOCK) {
            TYPEFACE_CACHE.remove(item.cacheKey());
        }
    }

    private static boolean moveTo(File source, File target) {
        try (InputStream input = new java.io.FileInputStream(source); FileOutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[COPY_BUFFER_SIZE];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static Item getItem(File file) {
        return new Item(file.getName(), revision(file));
    }

    private static long revision(File file) {
        long revision = 31L * file.getName().hashCode() + file.length();
        return 31L * revision + file.lastModified();
    }

    private static void copyWithLimit(Uri uri, File target) throws IOException {
        try (InputStream input = App.get().getContentResolver().openInputStream(uri); FileOutputStream output = new FileOutputStream(target)) {
            if (input == null) throw new IOException("Unable to open font file");
            byte[] buffer = new byte[COPY_BUFFER_SIZE];
            long total = 0L;
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Canceled");
                total += read;
                if (total > MAX_FILE_BYTES) throw new IOException("Font file is too large");
                output.write(buffer, 0, read);
            }
            output.flush();
        }
    }

    @Nullable
    private static Typeface createTypeface(File file) {
        if (!isSupportedFile(file)) return null;
        try {
            return Typeface.createFromFile(file);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static File nextAvailableFile(File directory, String fileName) {
        File target = new File(directory, fileName);
        if (!target.exists()) return target;
        String baseName = fileName;
        String extension = "";
        int dot = fileName.lastIndexOf('.');
        if (dot > 0) {
            baseName = fileName.substring(0, dot);
            extension = fileName.substring(dot);
        }
        for (int suffix = 2; ; suffix++) {
            target = new File(directory, baseName + " (" + suffix + ")" + extension);
            if (!target.exists()) return target;
        }
    }

    private static String sanitizeFileName(String displayName) {
        String name = new File(displayName).getName();
        int dot = name.lastIndexOf('.');
        String extension = getExtension(dot > 0 ? name : displayName);
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String sanitized = stem.codePoints()
                .limit(MAX_FILE_NAME_CODE_POINTS)
                .map(ExternalFont::sanitizeCodePoint)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString()
                .trim();
        return (sanitized.isEmpty() ? "font" : sanitized) + extension;
    }

    private static int sanitizeCodePoint(int codePoint) {
        boolean invalid = Character.isISOControl(codePoint) || "<>:/\\|?*".indexOf(codePoint) >= 0;
        return invalid ? '_' : codePoint;
    }

    private static String getExtension(String displayName) {
        String name = displayName == null ? "" : displayName.toLowerCase(Locale.US);
        if (name.endsWith(".otf")) return ".otf";
        if (name.endsWith(".ttc")) return ".ttc";
        return ".ttf";
    }

    private static boolean isSupportedFile(File file) {
        if (file == null || !file.isFile() || file.length() <= 0 || file.length() > MAX_FILE_BYTES) return false;
        String name = file.getName().toLowerCase(Locale.US);
        return name.endsWith(".ttf") || name.endsWith(".otf") || name.endsWith(".ttc");
    }

    public record Item(String fileName, long revision) {

        public String displayName() {
            return fileName;
        }

        private String cacheKey() {
            return fileName + ':' + revision;
        }
    }
}

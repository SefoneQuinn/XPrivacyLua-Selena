package eu.faircode.xlua.x.ui.core;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.util.LruCache;

/**
 * Icon cache for the app list.
 *
 * Why this exists: the list used to hand every icon to Glide with
 * {@code diskCacheStrategy(NONE)} + {@code skipMemoryCache(true)}, i.e. a fresh decode on every
 * bind. On Android 10+ that path goes through {@code ImageDecoder}, which logs
 * {@code Failed to create image decoder with message 'unimplemented'} for a number of resources
 * (and on top of that, decoding per row is what made scrolling stutter).
 *
 * This loader never uses ImageDecoder: it asks the package manager for the drawable and renders it
 * into a bitmap with a plain {@link Canvas}, which works with legacy icons, adaptive icons and
 * vector icons alike, on any API level, with or without a hardware/OpenGL-backed canvas (software
 * canvas is used, so devices without GPU acceleration just work - that is the fallback).
 *
 * Failures are swallowed and return {@code null}; callers show the default system icon instead.
 */
public final class AppIconCache {
    private static final String TAG = "XLua.AppIconCache";

    /**
     * LruCache counts in {@link #sizeOf} units, and sizeOf() here returns KILOBYTES - so this budget
     * is 12 MB, not "12 entries". It used to be 192, which at ~64 KB per icon held barely three
     * icons: every rebind was a miss, the placeholder was painted again and the icon visibly
     * flickered between the system default and the real one.
     */
    private static final int MAX_SIZE_KB = 12 * 1024;

    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(MAX_SIZE_KB) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getByteCount() / 1024);
        }
    };

    private AppIconCache() { }

    public static String key(String packageName, int iconRes, int sizePx) {
        return (packageName == null ? "?" : packageName) + "#" + iconRes + "#" + sizePx;
    }

    public static Bitmap get(String key) {
        try {
            return key == null ? null : CACHE.get(key);
        } catch (Throwable e) {
            return null;
        }
    }

    public static void put(String key, Bitmap bitmap) {
        if (key == null || bitmap == null)
            return;
        try {
            CACHE.put(key, bitmap);
        } catch (Throwable ignored) { }
    }

    /** Drop everything - used when the icon size or the app set changes. */
    public static void clear() {
        try {
            CACHE.evictAll();
        } catch (Throwable ignored) { }
    }

    /**
     * Decode an app icon into a bitmap at {@code sizePx}. Blocking: call it from a worker thread
     * ({@code XTaskEngine}) and cache the result.
     */
    public static Bitmap load(Context context, String packageName, int iconRes, int sizePx) {
        String key = key(packageName, iconRes, sizePx);
        Bitmap cached = get(key);
        if (cached != null)
            return cached;

        Bitmap bitmap = null;
        try {
            Drawable drawable = resolveDrawable(context, packageName, iconRes);
            bitmap = toBitmap(drawable, sizePx);
        } catch (Throwable e) {
            // no ImageDecoder, no crash: log once per package and let the caller fall back
            Log.w(TAG, "icon load failed for " + packageName + ": " + e);
        }

        if (bitmap != null)
            put(key, bitmap);
        return bitmap;
    }

    private static Drawable resolveDrawable(Context context, String packageName, int iconRes) {
        if (context == null || packageName == null)
            return null;

        PackageManager pm = context.getPackageManager();

        // 1. the exact resource the list database recorded
        if (iconRes != 0) {
            try {
                Drawable d = pm.getResourcesForApplication(packageName).getDrawable(iconRes);
                if (d != null)
                    return d;
            } catch (Throwable ignored) { }
        }

        // 2. whatever the launcher would show
        try {
            return pm.getApplicationIcon(packageName);
        } catch (Throwable ignored) { }

        return null;
    }

    /**
     * Render any drawable into a square bitmap using a software canvas, so adaptive icons,
     * vectors and legacy bitmaps all take the same path.
     */
    private static Bitmap toBitmap(Drawable drawable, int sizePx) {
        if (drawable == null || sizePx <= 0)
            return null;

        int size = Math.max(1, sizePx);

        if (drawable instanceof BitmapDrawable) {
            Bitmap src = ((BitmapDrawable) drawable).getBitmap();
            if (src != null && src.getWidth() == size && src.getHeight() == size)
                return src;
        }

        Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        } catch (Throwable e) {
            Log.w(TAG, "bitmap allocation failed: " + e);
            return null;
        }

        Canvas canvas = new Canvas(bitmap);
        canvas.setDensity(contextDensity());
        drawable.setBounds(0, 0, size, size);
        drawable.draw(canvas);
        return bitmap;
    }

    private static int contextDensity() {
        try {
            return android.content.res.Resources.getSystem().getDisplayMetrics().densityDpi;
        } catch (Throwable e) {
            return android.graphics.Bitmap.DENSITY_NONE;
        }
    }
}

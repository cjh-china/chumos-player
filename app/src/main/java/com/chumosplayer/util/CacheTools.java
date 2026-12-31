package com.chumosplayer.util;

import android.content.Context;

import java.io.File;

/** 缓存清理（APlayer 的 Clear cache）：只清应用自己的 cache 目录，不碰用户数据 */
public final class CacheTools {

    private CacheTools() {}

    public static long cacheSize(Context ctx) {
        if (ctx == null) return 0;
        long total = 0;
        total += dirSize(ctx.getCacheDir());
        try {
            File ext = ctx.getExternalCacheDir();
            if (ext != null) total += dirSize(ext);
        } catch (Exception ignore) { }
        return total;
    }

    public static void clear(Context ctx) {
        if (ctx == null) return;
        deleteChildren(ctx.getCacheDir());
        try {
            File ext = ctx.getExternalCacheDir();
            if (ext != null) deleteChildren(ext);
        } catch (Exception ignore) { }
        try { CoverLoader.clearCache(); } catch (Exception ignore) { }
    }

    private static long dirSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long s = 0;
        File[] files = f.listFiles();
        if (files != null) for (File c : files) s += dirSize(c);
        return s;
    }

    private static void deleteChildren(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                deleteChildren(f);
                f.delete();
            } else {
                f.delete();
            }
        }
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(java.util.Locale.CHINA, "%.1f KB", bytes / 1024f);
        return String.format(java.util.Locale.CHINA, "%.1f MB", bytes / 1048576f);
    }
}

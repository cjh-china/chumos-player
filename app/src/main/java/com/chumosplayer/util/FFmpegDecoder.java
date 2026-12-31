package com.chumosplayer.util;

import android.content.Context;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.ReturnCode;

import java.io.File;
import java.security.MessageDigest;

/**
 * FFmpeg 解码桥接（APlayer 的音频解码方式 = FFmpeg）：
 * 当前播放器基于系统 MediaPlayer，不能直接挂 FFmpeg 解码器；
 * 这里用 ffmpeg-kit-audio 在本地把 MediaPlayer 不一定支持的音频
 * （APE / WMA / 特殊封装等）统一转成 FLAC 缓存，再交给 MediaPlayer 播放。
 */
public final class FFmpegDecoder {

    private static final String CACHE_SUBDIR = "ffmpeg_cache";
    private static final int MAX_CACHE_FILES = 40;

    private FFmpegDecoder() {}

    /** 缓存文件路径（不执行转换）：同一文件同一修改时间约定同一个缓存名 */
    public static File cachedFile(Context ctx, String inputPath) {
        if (ctx == null || inputPath == null || inputPath.isEmpty()) return null;
        File in = new File(inputPath);
        if (!in.exists()) return null;
        String name = md5(inputPath + ":" + in.length() + ":" + in.lastModified()) + ".flac";
        File dir = new File(ctx.getCacheDir(), CACHE_SUBDIR);
        return new File(dir, name);
    }

    /** 是否已有可用的转换缓存 */
    public static boolean hasCache(Context ctx, String inputPath) {
        File f = cachedFile(ctx, inputPath);
        return f != null && f.exists() && f.length() > 0;
    }

    /**
     * 用 FFmpeg 把输入音频转成 FLAC 并缓存（阻塞调用，请放在子线程）。
     * 成功返回缓存文件，失败返回 null（调用方应回退到原文件）。
     */
    public static File decodeToCache(Context ctx, String inputPath) {
        if (ctx == null || inputPath == null || inputPath.isEmpty()) return null;
        File in = new File(inputPath);
        if (!in.exists()) return null;
        File out = cachedFile(ctx, inputPath);
        if (out == null) return null;
        if (out.exists() && out.length() > 0) return out; // 已有缓存
        File dir = out.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();
        File tmp = new File(dir, out.getName() + ".part");
        if (tmp.exists()) tmp.delete();
        try {
            String[] args = new String[]{
                    "-y", "-hide_banner", "-loglevel", "error",
                    "-i", in.getAbsolutePath(),
                    "-vn", "-sn", "-dn", "-map_metadata", "-1",
                    "-c:a", "flac", "-compression_level", "4",
                    "-f", "flac",
                    tmp.getAbsolutePath()
            };
            FFmpegSession session = FFmpegKit.executeWithArguments(args);
            if (session == null) return null;
            ReturnCode rc = session.getReturnCode();
            if (!ReturnCode.isSuccess(rc)) {
                tmp.delete();
                return null;
            }
            if (!tmp.exists() || tmp.length() <= 0) {
                android.util.Log.e("FFmpegDecoder", "empty output for " + in.getName());
                tmp.delete();
                return null;
            }
            if (out.exists()) out.delete();
            if (!tmp.renameTo(out)) {
                tmp.delete();
                return null;
            }
            android.util.Log.i("FFmpegDecoder",
                    "decoded " + in.getName() + " -> " + out.getName() + " (" + out.length() + " bytes)");
            pruneCache(dir);
            return out;
        } catch (Throwable t) {
            try { tmp.delete(); } catch (Exception ignore) { }
            return null;
        }
    }

    /** 清理过旧缓存，避免越转越多占用空间 */
    private static void pruneCache(File dir) {
        try {
            File[] files = dir.listFiles();
            if (files == null || files.length <= MAX_CACHE_FILES) return;
            java.util.Arrays.sort(files, new java.util.Comparator<File>() {
                @Override public int compare(File a, File b) {
                    return Long.compare(a.lastModified(), b.lastModified());
                }
            });
            int remove = files.length - MAX_CACHE_FILES;
            for (int i = 0; i < remove; i++) {
                try { files[i].delete(); } catch (Exception ignore) { }
            }
        } catch (Exception ignore) { }
    }

    private static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }
}

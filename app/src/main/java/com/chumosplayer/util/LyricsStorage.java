package com.chumosplayer.util;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import com.chumosplayer.model.Song;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 网络歌词自动保存到 Downloads/ChumoPlayer/Lyrics（移植自 APlayer 的 LyricStorage）。
 *
 * - Android 10+ 走 MediaStore.Downloads（无需存储权限），MIME 用 application/octet-stream
 *   避免 MediaProvider 给 .lrc 自动追加 .txt；
 * - Android 10 以下写公共 Downloads 目录（需要写权限，失败静默忽略）；
 * - 同名文件已存在则跳过，不覆盖用户可能已改过的歌词。
 */
public final class LyricsStorage {

    private static final String SUB_DIR = "ChumoPlayer/Lyrics";
    private static final String RELATIVE_PATH = Environment.DIRECTORY_DOWNLOADS + "/" + SUB_DIR + "/";

    private LyricsStorage() {}

    /** 尽力把拉取到的网络歌词落盘一份到下载目录，失败不影响播放 */
    public static void saveIfNeeded(Context ctx, Song song, String lrc) {
        if (ctx == null || song == null || lrc == null || lrc.trim().isEmpty()) return;
        final Context app = ctx.getApplicationContext();
        try {
            String fileName = buildFileName(song);
            if (Build.VERSION.SDK_INT >= 29) {
                saveViaMediaStore(app, fileName, lrc);
            } else {
                saveLegacy(fileName, lrc);
            }
        } catch (Exception ignore) { }
    }

    /** 本地歌用音频文件同名；在线歌用「歌手 - 歌名」 */
    static String buildFileName(Song song) {
        String base = null;
        if (song.path != null && !song.path.isEmpty()) {
            String name = new File(song.path).getName();
            int dot = name.lastIndexOf('.');
            base = dot > 0 ? name.substring(0, dot) : name;
        }
        if (base == null || base.trim().isEmpty()) {
            String artist = song.artist == null ? "" : song.artist.trim();
            String title = song.title == null ? "" : song.title.trim();
            base = artist.isEmpty() ? title : artist + " - " + title;
        }
        base = sanitize(base.trim());
        if (base.length() > 120) base = base.substring(0, 120);
        base = base.replaceAll("^[ .]+|[ .]+$", "");
        if (base.isEmpty()) base = "lyric";
        return base + ".lrc";
    }

    private static String sanitize(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean bad = c < 0x20 || c == 0x7f || "\"*/:<>?\\|".indexOf(c) >= 0;
            sb.append(bad ? '_' : c);
        }
        return sb.toString();
    }

    private static void saveViaMediaStore(Context ctx, String fileName, String content) throws Exception {
        Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        Uri existing = null;
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(collection,
                    new String[]{MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.RELATIVE_PATH + "=? AND "
                            + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                    new String[]{RELATIVE_PATH, fileName}, null);
            if (c != null && c.moveToFirst()) {
                existing = ContentUris.withAppendedId(collection, c.getLong(0));
            }
        } finally {
            if (c != null) c.close();
        }
        if (existing != null) return; // 已存在：不覆盖

        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_PATH);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = ctx.getContentResolver().insert(collection, values);
        if (uri == null) return;
        try {
            java.io.OutputStream out = ctx.getContentResolver().openOutputStream(uri, "wt");
            if (out == null) throw new java.io.IOException("无法打开输出流");
            try {
                out.write(content.getBytes(StandardCharsets.UTF_8));
            } finally {
                out.close();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            ctx.getContentResolver().update(uri, done, null, null);
        } catch (Exception e) {
            try { ctx.getContentResolver().delete(uri, null, null); } catch (Exception ignore) { }
            throw e;
        }
    }

    @SuppressWarnings("deprecation")
    private static void saveLegacy(String fileName, String content) throws Exception {
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), SUB_DIR);
        if (!dir.exists() && !dir.mkdirs()) return;
        File f = new File(dir, fileName);
        if (f.exists()) return;
        FileOutputStream fos = new FileOutputStream(f);
        try {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        } finally {
            fos.close();
        }
    }
}

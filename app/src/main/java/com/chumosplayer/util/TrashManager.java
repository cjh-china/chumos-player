package com.chumosplayer.util;

import android.content.Context;
import android.os.Environment;

import com.chumosplayer.model.Song;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

/**
 * 回收站（APlayer 的「恢复已删除歌曲」）：删除歌曲时不直接物理删除，
 * 而是把音频与同名歌词/封面移动到 Music/.ChumoTrash，并记录原始路径；
 * 设置里「恢复误删歌曲」可按原路径搬回。
 */
public final class TrashManager {

    private static final String DIR_NAME = ".ChumoTrash";
    private static final String INDEX_FILE = "index.json";

    private TrashManager() {}

    public static final class Entry {
        public String trashed;
        public String original;
    }

    public static File trashDir() {
        return new File(Environment.getExternalStorageDirectory(), "Music/" + DIR_NAME);
    }

    /** 把一首歌的音频与同名侧车文件（歌词 / 封面）移入回收站；成功返回 true */
    public static boolean moveToTrash(Context ctx, Song song) {
        if (song == null || song.path == null) return false;
        File audio = new File(song.path);
        if (!audio.exists() || !audio.isFile()) return false;
        File dir = audio.getParentFile();
        String name = audio.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        File trash = trashDir();
        if (!trash.exists() && !trash.mkdirs()) {
            // 无法创建回收站目录（没有存储权限）时，退化为直接删除
            return deletePermanently(ctx, song);
        }
        String prefix = System.currentTimeMillis() + "_";
        List<Entry> entries = loadIndex();
        boolean audioOk = moveOne(audio, new File(trash, prefix + audio.getName()), entries);
        if (!audioOk) return deletePermanently(ctx, song);
        if (dir != null) {
            for (String ext : new String[]{".lrc", ".LRC", ".jpg", ".jpeg", ".png", ".webp"}) {
                File side = new File(dir, base + ext);
                if (side.exists()) {
                    moveOne(side, new File(trash, prefix + side.getName()), entries);
                }
            }
        }
        saveIndex(entries);
        removeReferences(ctx, song);
        return true;
    }

    private static boolean moveOne(File src, File dst, List<Entry> entries) {
        try {
            if (src.renameTo(dst)) {
                Entry e = new Entry();
                e.trashed = dst.getAbsolutePath();
                e.original = src.getAbsolutePath();
                entries.add(e);
                return true;
            }
            // 跨分区：复制后删除源文件
            copy(src, dst);
            if (src.delete()) {
                Entry e = new Entry();
                e.trashed = dst.getAbsolutePath();
                e.original = src.getAbsolutePath();
                entries.add(e);
                return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static void copy(File src, File dst) throws Exception {
        InputStream in = new FileInputStream(src);
        OutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            try { in.close(); } catch (Exception ignore) { }
            try { out.close(); } catch (Exception ignore) { }
        }
    }

    private static void removeReferences(Context ctx, Song song) {
        if (ctx == null) return;
        try {
            PlaylistStore.removeFromAll(ctx, song);
            Favorites.remove(ctx, song);
            PlayHistory.remove(ctx, song);
        } catch (Exception ignore) { }
    }

    private static boolean deletePermanently(Context ctx, Song song) {
        File f = new File(song.path == null ? "" : song.path);
        removeReferences(ctx, song);
        return f.delete();
    }

    /** 回收站内是否有可恢复文件 */
    public static int trashCount() {
        try {
            List<Entry> list = loadIndex();
            int n = 0;
            for (Entry e : list) {
                if (e != null && e.trashed != null && new File(e.trashed).exists()) n++;
            }
            return n;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 把回收站里的文件按原路径搬回；返回成功恢复的条目数 */
    public static int restoreAll(Context ctx) {
        List<Entry> entries = loadIndex();
        if (entries.isEmpty()) return 0;
        int restored = 0;
        List<Entry> remain = new ArrayList<>();
        for (Entry e : entries) {
            if (e == null || e.trashed == null || e.original == null) continue;
            File src = new File(e.trashed);
            if (!src.exists()) continue;
            File dst = new File(e.original);
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            if (dst.exists()) {
                dst = new File(parent, "restored_" + System.currentTimeMillis() + "_" + dst.getName());
            }
            boolean ok = src.renameTo(dst);
            if (!ok) {
                try {
                    copy(src, dst);
                    ok = src.delete();
                } catch (Exception ignore) { }
            }
            if (ok) restored++;
            else remain.add(e);
        }
        // 保留未成功的条目
        saveIndex(remain);
        // 扫描恢复出来的文件让媒体库重新收录
        if (ctx != null && restored > 0) {
            try {
                List<String> paths = new ArrayList<>();
                for (Entry e : entries) {
                    if (e != null && e.original != null && new File(e.original).exists()) {
                        String n = new File(e.original).getName().toLowerCase();
                        if (n.endsWith(".mp3") || n.endsWith(".m4a") || n.endsWith(".flac")
                                || n.endsWith(".wav") || n.endsWith(".ogg") || n.endsWith(".aac")
                                || n.endsWith(".opus") || n.endsWith(".ape") || n.endsWith(".wma")) {
                            paths.add(e.original);
                        }
                    }
                }
                if (!paths.isEmpty()) {
                    android.media.MediaScannerConnection.scanFile(ctx,
                            paths.toArray(new String[0]), null, null);
                }
            } catch (Exception ignore) { }
        }
        return restored;
    }

    private static List<Entry> loadIndex() {
        List<Entry> list = new ArrayList<>();
        try {
            File f = new File(trashDir(), INDEX_FILE);
            if (!f.exists()) return list;
            FileInputStream in = new FileInputStream(f);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            Type type = new TypeToken<List<Entry>>() { }.getType();
            List<Entry> parsed = new Gson().fromJson(bos.toString("UTF-8"), type);
            if (parsed != null) list.addAll(parsed);
        } catch (Exception ignore) { }
        return list;
    }

    private static void saveIndex(List<Entry> entries) {
        try {
            File dir = trashDir();
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, INDEX_FILE);
            FileOutputStream out = new FileOutputStream(f);
            out.write(new Gson().toJson(entries).getBytes("UTF-8"));
            out.close();
        } catch (Exception ignore) { }
    }
}

package com.chumosplayer.util;

import android.os.Environment;

import com.chumosplayer.model.Song;

import java.io.File;

/** 本地歌词文件（.lrc）查找与读取，UTF-8 优先、回退 GBK */
public final class LocalLrcLoader {

    private LocalLrcLoader() {}

    /** 读取与歌曲同名（同目录 / 默认下载目录）的 .lrc 内容，找不到返回 null */
    public static String load(Song song) {
        if (song.online || song.path == null) return null; // 在线歌词来自搜索结果
        String base = stripExt(new File(song.path).getName());
        // 1) 与音频同目录（大小写两种扩展名都试）
        File dir = new File(song.path).getParentFile();
        if (dir != null) {
            for (String ext : new String[]{".lrc", ".LRC"}) {
                File f = new File(dir, base + ext);
                if (f.exists()) return readFile(f);
            }
        }
        // 2) 默认下载目录 Music/MyFreeMP3
        File dl = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_MUSIC), "MyFreeMP3");
        for (String ext : new String[]{".lrc", ".LRC"}) {
            File f = new File(dl, base + ext);
            if (f.exists()) return readFile(f);
        }
        return null;
    }

    private static String stripExt(String name) {
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(0, i) : name;
    }

    static String readFile(File f) {
        try {
            java.io.FileInputStream fis = new java.io.FileInputStream(f);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            fis.close();
            return decode(bos.toByteArray()).trim();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 字节解码：严格 UTF-8 校验通过就按 UTF-8（emoji 也不会误判成 GBK），
     * 否则回退 GBK；同时去掉 UTF-8 BOM，避免首行歌词被当成未知标签丢掉。
     */
    static String decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        // UTF-16 BOM
        if (bytes.length >= 2) {
            int b0 = bytes[0] & 0xff, b1 = bytes[1] & 0xff;
            if ((b0 == 0xFF && b1 == 0xFE) || (b0 == 0xFE && b1 == 0xFF)) {
                try {
                    return new String(bytes, b0 == 0xFF ? "UTF-16LE" : "UTF-16BE");
                } catch (Exception ignore) { }
            }
        }
        String text;
        if (isStrictUtf8(bytes)) {
            text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        } else {
            try {
                text = new String(bytes, "GBK");
            } catch (Exception e) {
                text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            }
        }
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
        return text;
    }

    private static boolean isStrictUtf8(byte[] data) {
        try {
            java.nio.charset.CharsetDecoder dec = java.nio.charset.StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
            dec.decode(java.nio.ByteBuffer.wrap(data));
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}

package com.chumosplayer.net;

import android.content.Context;
import android.content.SharedPreferences;

import com.chumosplayer.model.Song;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 网易云直链解析 + 缓存。
 *
 * - 解析：走 {@link NeteaseClient#resolve(long)}（eapi song/enhance/player/url/v1），
 *   拿到带时效的 CDN 直链；VIP 歌曲会拿到 45 秒试听直链。
 * - 缓存：内存 + SharedPreferences 双层，带 10 分钟有效期（官方直链约 20 分钟失效）。
 * - 已下载过的歌曲（Music/MyFreeMP3 下的音频文件）直接返回本地路径，零流量。
 */
public class NeteaseCache {

    private static final String PREFS = "netease_cache";
    private static final String KEY_PREFIX = "url_";
    private static final String EXPIRE_PREFIX = "exp_";
    /** 直链有效期约 20 分钟，保守缓存 10 分钟，避免拿到刚过期的地址 */
    private static final long TTL_MS = 10 * 60 * 1000L;

    private static final Map<Long, Entry> MEM = new ConcurrentHashMap<>();

    private static final class Entry {
        final String url;
        final long expireAt;

        Entry(String url, long expireAt) {
            this.url = url;
            this.expireAt = expireAt;
        }
    }

    /** 解析结果：本地文件优先 */
    public static class Resolved {
        public final String playUrl;   // 本地路径或 http 直链
        public final boolean isLocal;
        public final boolean trial;    // 是否为 VIP 试听片段

        public Resolved(String playUrl, boolean isLocal, boolean trial) {
            this.playUrl = playUrl;
            this.isLocal = isLocal;
            this.trial = trial;
        }

        public Resolved(String playUrl, boolean isLocal) {
            this(playUrl, isLocal, false);
        }
    }

    /**
     * 获取可播放地址：本地已下载文件 > 有效缓存直链 > 现场解析并缓存。
     * 需在子线程调用。
     */
    public static Resolved resolve(Context ctx, Song s) throws IOException {
        return resolve(ctx, s, true);
    }

    /**
     * 获取可下载/播放的 http 直链：跳过本地文件判断，始终返回网络地址。
     * 需在子线程调用。
     */
    public static String resolveDirect(Context ctx, Song s) throws IOException {
        return resolve(ctx, s, false).playUrl;
    }

    /** 为下载解析网络直链（不返回本地文件），结果带试听标记 */
    public static Resolved resolveForDownload(Context ctx, Song s) throws IOException {
        return resolve(ctx, s, false);
    }

    private static Resolved resolve(Context ctx, Song s, boolean allowLocal) throws IOException {
        if (s == null || s.id <= 0) throw new IOException("无效的网易云歌曲");
        // 1) 已下载过 → 直接用本地文件
        if (allowLocal) {
            File local = localFileFor(s);
            if (local != null && local.exists() && local.length() > 0) {
                return new Resolved(local.getAbsolutePath(), true, false);
            }
        }
        // 2) 未过期的缓存直链
        String cached = cachedUrl(ctx, s.id);
        if (cached != null) {
            return new Resolved(cached, false, false);
        }
        // 3) 现场解析并缓存
        NeteaseClient.ResolvedUrl r = NeteaseClient.resolve(s.id);
        if (r == null || r.url == null || r.url.isEmpty()) {
            throw new IOException("网易云直链解析失败");
        }
        remember(ctx, s.id, r.url);
        return new Resolved(r.url, false, r.trial);
    }

    /** 取仍有效的缓存直链；没有或已过期返回 null（可安全在主线程调用，SharedPreferences 已加载） */
    public static String cachedUrl(Context ctx, long id) {
        if (id <= 0) return null;
        long now = System.currentTimeMillis();
        Entry e = MEM.get(id);
        if (e != null) {
            if (e.expireAt > now) return e.url;
            MEM.remove(id);
        }
        if (ctx == null) return null;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String url = sp.getString(KEY_PREFIX + id, null);
            long exp = sp.getLong(EXPIRE_PREFIX + id, 0L);
            if (url != null && !url.isEmpty() && exp > now) {
                MEM.put(id, new Entry(url, exp));
                return url;
            }
        } catch (Exception ignore) {
        }
        return null;
    }

    private static void remember(Context ctx, long id, String url) {
        long exp = System.currentTimeMillis() + TTL_MS;
        MEM.put(id, new Entry(url, exp));
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_PREFIX + id, url)
                    .putLong(EXPIRE_PREFIX + id, exp)
                    .apply();
        } catch (Exception ignore) {
        }
    }

    /** 让某首歌的缓存失效（播放失败 / 直链过期时调用） */
    public static void invalidate(Context ctx, long id) {
        if (id <= 0) return;
        MEM.remove(id);
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .remove(KEY_PREFIX + id)
                    .remove(EXPIRE_PREFIX + id)
                    .apply();
        } catch (Exception ignore) {
        }
    }

    /** 推断直链文件后缀（默认 mp3），用于下载命名 */
    public static String extOf(String url) {
        if (url == null) return "mp3";
        String lower = url.toLowerCase();
        String[] exts = {".mp3", ".m4a", ".flac", ".aac", ".wav"};
        for (String e : exts) {
            int idx = lower.indexOf(e);
            if (idx >= 0 && idx + e.length() <= lower.length()
                    && (idx + e.length() == lower.length()
                        || !Character.isLetterOrDigit(lower.charAt(idx + e.length())))) {
                return e.substring(1);
            }
        }
        return "mp3";
    }

    /** 与 DownloadUtil 相同规则的本地目标文件（用于已下载判断，兼容新旧两种目录结构） */
    public static File localFileFor(Song s) {
        String filename = (s.artist == null || s.artist.isEmpty())
                ? s.title : s.artist + " - " + s.title;
        if (filename == null) return null;
        String safe = filename.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (safe.trim().isEmpty()) return null;
        File root = new File(android.os.Environment
                .getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MUSIC),
                "MyFreeMP3");
        // 旧结构：Music/MyFreeMP3/<歌手> - <歌名>.mp3
        File flat = new File(root, safe.endsWith(".mp3") ? safe : safe + ".mp3");
        if (flat.exists() && flat.length() > 0) return flat;
        // 新结构：Music/MyFreeMP3/<歌名或歌手 - 歌名>/<同名>.mp3
        String base = safe.replaceAll("\\.(mp3|m4a|flac|aac|wav|ogg)$", "");
        File dir = new File(root, base);
        for (String ext : new String[]{".mp3", ".flac", ".m4a", ".aac", ".wav"}) {
            File f = new File(dir, base + ext);
            if (f.exists() && f.length() > 0) return f;
        }
        return flat;
    }

    /** 清空直链缓存（下载地址失效时可调用重新解析） */
    public static void clear(Context ctx) {
        MEM.clear();
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
        } catch (Exception ignore) {
        }
    }
}

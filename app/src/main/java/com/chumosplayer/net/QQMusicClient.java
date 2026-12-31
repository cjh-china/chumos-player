package com.chumosplayer.net;

import com.chumosplayer.model.Song;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * QQ 音乐音源（搜索 + 歌词 + 翻译），接口与排序策略对齐 APlayer 的 QQClient / QQProvider。
 * 搜索走 client_search_cp，歌词走 fcg_query_lyric_new（nobase64 直接拿 LRC 文本）。
 */
public final class QQMusicClient {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0 Safari/537.36";
    private static final String REFERER_SEARCH = "https://y.qq.com/";
    private static final String REFERER_LYRIC = "https://y.qq.com/portal/player.html";
    private static final String SEARCH_URL = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp";
    private static final String LYRIC_URL = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg";

    private QQMusicClient() {}

    public static final class LyricResult {
        public String lrc;
        public String translation;
    }

    /** QQ 歌曲占位地址（仅标识来源，不作为可播放 URL） */
    public static String placeholderUrl(String mid) {
        return "qqmusic://" + (mid == null ? "" : mid);
    }

    public static boolean isQQSong(Song s) {
        if (s == null) return false;
        String u = s.sourceUrl != null && !s.sourceUrl.isEmpty() ? s.sourceUrl : s.url;
        return u != null && u.startsWith("qqmusic://");
    }

    public static String midOf(Song s) {
        if (s == null) return "";
        String u = s.sourceUrl != null && !s.sourceUrl.isEmpty() ? s.sourceUrl : s.url;
        if (u != null && u.startsWith("qqmusic://")) return u.substring("qqmusic://".length());
        return "";
    }

    /** 搜索歌曲（最多 limit 条） */
    public static List<Song> search(String keyword, int limit) throws IOException {
        List<Song> out = new ArrayList<>();
        if (keyword == null || keyword.trim().isEmpty()) return out;
        int n = Math.max(1, Math.min(limit, 30));
        String url = SEARCH_URL + "?p=1&n=" + n + "&w="
                + URLEncoder.encode(keyword.trim(), "UTF-8") + "&format=json";
        String body = httpGet(url, REFERER_SEARCH);
        JsonObject root = parseObject(body);
        if (root == null) return out;
        JsonObject data = obj(root, "data");
        JsonObject songObj = obj(data, "song");
        JsonArray list = arr(songObj, "list");
        if (list == null) return out;
        for (JsonElement e : list) {
            if (!e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            Song s = new Song();
            s.id = optLong(o, "songid", 0);
            s.title = clean(optStr(o, "songname"));
            String mid = optStr(o, "songmid");
            s.artist = joinSingers(o);
            s.album = clean(optStr(o, "albumname"));
            s.duration = optLong(o, "interval", 0) * 1000L;
            s.online = true;
            s.url = placeholderUrl(mid);
            s.sourceUrl = s.url;
            String albumMid = optStr(o, "albummid");
            if (!albumMid.isEmpty()) {
                s.pic = "https://y.gtimg.cn/music/photo_new/T002R500x500M000"
                        + albumMid + ".jpg";
            }
            if (!s.title.isEmpty()) out.add(s);
        }
        return out;
    }

    /**
     * 按歌名/歌手/时长搜索并取歌词与翻译（对齐 APlayer QQProvider 的候选打分）：
     * 搜索 → 打分排序 → 依次尝试前 3 个候选的歌词接口。
     */
    public static LyricResult fetchLyrics(String rawTitle, String artist, long durationMs) {
        if (rawTitle == null || rawTitle.trim().isEmpty()) return null;
        String title = rawTitle.trim();
        String art = artist == null ? "" : artist.trim();
        // 本地文件标题可能形如 "歌手 - 歌名"
        if (title.contains(" - ")) {
            String[] parts = title.split(" - ", 2);
            String maybeArtist = parts[0].trim();
            String maybeTitle = parts[1].trim();
            if (!maybeTitle.isEmpty()) {
                if (art.isEmpty() || "未知歌手".equals(art) || "<unknown>".equals(art)) {
                    art = maybeArtist;
                }
                title = maybeTitle;
            }
        }
        String[] keywords = {title, art.isEmpty() ? title : art + " " + title, rawTitle};
        for (String kw : keywords) {
            if (kw == null || kw.trim().isEmpty()) continue;
            LyricResult r = searchBestLyric(kw.trim(), title, art, durationMs);
            if (r != null) return r;
        }
        return null;
    }

    private static LyricResult searchBestLyric(String keyword, final String title,
                                               final String artist, final long durationMs) {
        List<Song> list;
        try {
            list = search(keyword, 20);
        } catch (Exception e) {
            return null;
        }
        if (list.isEmpty()) return null;
        List<Song> ranked = new ArrayList<>(list);
        Collections.sort(ranked, new Comparator<Song>() {
            @Override public int compare(Song a, Song b) {
                return score(b, title, artist, durationMs) - score(a, title, artist, durationMs);
            }
        });
        int tried = 0;
        for (Song s : ranked) {
            if (score(s, title, artist, durationMs) < 45) break;
            String mid = midOf(s);
            if (mid.isEmpty()) continue;
            LyricResult r = fetchByMid(mid);
            if (r != null && r.lrc != null && !r.lrc.trim().isEmpty()) return r;
            if (++tried >= 3) break;
        }
        return null;
    }

    /** 按歌曲 mid 取歌词与翻译 */
    public static LyricResult fetchByMid(String mid) {
        if (mid == null || mid.trim().isEmpty()) return null;
        try {
            String url = LYRIC_URL + "?songmid=" + URLEncoder.encode(mid.trim(), "UTF-8")
                    + "&format=json&nobase64=1&g_tk=5381";
            String body = httpGet(url, REFERER_LYRIC);
            JsonObject root = parseObject(body);
            if (root == null) return null;
            int code = optInt(root, "code", optInt(root, "retcode", -1));
            if (code != 0) return null;
            String lrc = unescape(optStr(root, "lyric"));
            String trans = unescape(optStr(root, "trans"));
            if (lrc != null) lrc = lrc.replace("\r\n", "\n").trim();
            if (trans != null) trans = trans.replace("\r\n", "\n").trim();
            if ((lrc == null || lrc.isEmpty()) && (trans == null || trans.isEmpty())) return null;
            LyricResult r = new LyricResult();
            r.lrc = lrc;
            r.translation = trans;
            return r;
        } catch (Exception e) {
            return null;
        }
    }

    // ---- 打分（对齐 NeteaseClient 的相似度思路）----

    private static int score(Song s, String title, String artist, long durationMs) {
        if (s == null) return -1;
        int sc = similarity(title, s.title);
        String a = artist == null ? "" : artist.trim().toLowerCase(Locale.ROOT);
        String sa = s.artist == null ? "" : s.artist.toLowerCase(Locale.ROOT);
        if (!a.isEmpty() && !"未知歌手".equals(a) && sa.contains(a)) sc += 45;
        if (durationMs > 0 && s.duration > 0) {
            long diff = Math.abs(durationMs - s.duration);
            if (diff <= 2500) sc += 25;
            else if (diff <= 6000) sc += 10;
        }
        return sc;
    }

    private static int similarity(String want, String got) {
        String a = norm(want), b = norm(got);
        if (a.isEmpty() || b.isEmpty()) return 0;
        if (a.equals(b)) return 100;
        if (b.contains(a) || a.contains(b)) return 75;
        int common = 0;
        for (int i = 0; i < a.length(); i++) {
            if (b.indexOf(a.charAt(i)) >= 0) common++;
        }
        return (int) (60.0 * common / Math.max(a.length(), b.length()));
    }

    private static String norm(String s) {
        if (s == null) return "";
        String v = s.toLowerCase(Locale.ROOT)
                .replaceAll("(?i)(feat|ft)\\..*", "")
                .replaceAll("[\\s\\-_\\(\\)\\[\\]（）【】,，.。!！?？'\"“”]", "");
        return v;
    }

    // ---- 工具 ----

    private static String httpGet(String url, String referer) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Referer", referer);
        conn.setRequestProperty("Accept", "*/*");
        int code = conn.getResponseCode();
        if (code != 200) {
            conn.disconnect();
            throw new IOException("HTTP " + code);
        }
        InputStream in = conn.getInputStream();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        try {
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        } finally {
            try { in.close(); } catch (Exception ignore) { }
            conn.disconnect();
        }
        return bos.toString("UTF-8");
    }

    private static JsonObject parseObject(String body) {
        if (body == null) return null;
        String t = body.trim();
        // 少数接口会包一层 JSONP 回调
        if (!t.startsWith("{")) {
            int i = t.indexOf('{');
            int j = t.lastIndexOf('}');
            if (i >= 0 && j > i) t = t.substring(i, j + 1);
        }
        try {
            JsonElement e = JsonParser.parseString(t);
            return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String joinSingers(JsonObject song) {
        JsonArray singers = arr(song, "singer");
        if (singers == null) return "未知歌手";
        StringBuilder sb = new StringBuilder();
        for (JsonElement se : singers) {
            if (!se.isJsonObject()) continue;
            String name = clean(optStr(se.getAsJsonObject(), "name"));
            if (name.isEmpty()) continue;
            if (sb.length() > 0) sb.append("/");
            sb.append(name);
        }
        return sb.length() == 0 ? "未知歌手" : sb.toString();
    }

    private static String clean(String s) {
        if (s == null) return "";
        return unescape(s.replaceAll("(?i)</?em>", "")).trim();
    }

    private static String unescape(String s) {
        if (s == null) return "";
        return s.replace("&#58;", ":").replace("&#10;", "\n")
                .replace("&#13;", "\r").replace("&#39;", "'")
                .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&apos;", "'").replace("&nbsp;", " ")
                .replace("&amp;", "&");
    }

    private static JsonObject obj(JsonObject parent, String key) {
        if (parent == null || !parent.has(key) || parent.get(key).isJsonNull()) return null;
        JsonElement e = parent.get(key);
        return e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static JsonArray arr(JsonObject parent, String key) {
        if (parent == null || !parent.has(key) || parent.get(key).isJsonNull()) return null;
        JsonElement e = parent.get(key);
        return e.isJsonArray() ? e.getAsJsonArray() : null;
    }

    private static String optStr(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return "";
        try {
            return o.get(key).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static long optLong(JsonObject o, String key, long def) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return def;
        try {
            return o.get(key).getAsLong();
        } catch (Exception e) {
            return def;
        }
    }

    private static int optInt(JsonObject o, String key, int def) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return def;
        try {
            return o.get(key).getAsInt();
        } catch (Exception e) {
            return def;
        }
    }
}

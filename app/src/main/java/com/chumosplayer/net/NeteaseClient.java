package com.chumosplayer.net;

import com.chumosplayer.model.Song;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * 网易云音乐客户端：协议移植自 GitHub 上的逆向项目
 * <b>NeteaseCloudMusicApiEnhanced / api-enhanced</b>
 * （npm 包 {@code @neteasecloudmusicapienhanced/api}，NeteaseCloudMusicApi 的持续维护分支）。
 *
 * 该项目把网易云 PC/Web 客户端在用的私有接口还原成了 HTTP API，核心是 eapi 加密：
 *   1) 搜索：POST /api/cloudsearch/pc（表单明文，接口本身不加密）；
 *   2) 取流：POST /eapi/song/enhance/player/url/v1（eapi 加密，AES-128-ECB + MD5 校验）；
 *   3) 歌词：GET  /api/song/lyric?id=&lv=1&kv=1&tv=-1。
 *
 * 这里用纯 Java 重写请求格式、PC Cookie 与 eapi 算法，安卓端可直接调用，不必自建 Node 服务。
 * 与原 MyFreeMP3 抓取方案相比：不依赖第三方站点，搜索直接拿网易云自己的曲库，
 * 取流能拿到 320kbps 完整音轨，VIP 歌曲会返回 45 秒试听（freeTrialInfo）而不是 404。
 */
public final class NeteaseClient {

    private static final String API_HOST = "https://music.163.com";
    private static final String EAPI_HOST = "https://interfacepc.music.163.com";
    private static final String EAPI_HOST_FALLBACK = "https://music.163.com";
    private static final String EAPI_KEY = "e82ckenh8dichen8";
    private static final String UA_PC =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    /** 默认取流音质：先高品 320k，再标准 128k 兜底 */
    private static final String[] LEVELS = {"exhigh", "standard"};
    private static final Gson GSON = new Gson();

    private NeteaseClient() {}

    /** 解析结果：直链 + 码率 + 是否为 VIP 试听片段 */
    public static final class ResolvedUrl {
        public final long id;
        public final String url;
        public final int br;
        public final String type;
        public final boolean trial;

        ResolvedUrl(long id, String url, int br, String type, boolean trial) {
            this.id = id;
            this.url = url;
            this.br = br;
            this.type = type;
            this.trial = trial;
        }
    }

    // ---- 对外接口 ----

    /**
     * 搜索单曲（对应 api-enhanced 的 cloudsearch）。
     * 同步调用，需在子线程执行。
     */
    public static List<Song> search(String keyword, int page) throws IOException {
        if (keyword == null || keyword.trim().isEmpty()) return new ArrayList<>();
        int limit = 30;
        int offset = Math.max(0, page - 1) * limit;
        String form = "s=" + enc(keyword.trim())
                + "&type=1&limit=" + limit + "&offset=" + offset + "&total=true";
        String json = postForm(API_HOST + "/api/cloudsearch/pc", form, cookie());
        JsonObject root = GSON.fromJson(json, JsonObject.class);
        if (root == null) throw new IOException("网易云搜索返回为空");
        int code = optInt(root, "code");
        if (code != 200) {
            String msg = optStr(root, "msg");
            if (msg.isEmpty()) msg = optStr(root, "message");
            throw new IOException("网易云搜索失败 code=" + code + (msg.isEmpty() ? "" : " " + msg));
        }
        return parseSearch(json);
    }

    static List<Song> parseSearch(String json) {
        List<Song> list = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return list;
        JsonObject root;
        try {
            root = GSON.fromJson(json, JsonObject.class);
        } catch (Exception e) {
            return list;
        }
        if (root == null || !root.has("result") || root.get("result").isJsonNull()) return list;
        JsonObject result = root.getAsJsonObject("result");
        if (result == null || !result.has("songs") || !result.get("songs").isJsonArray()) return list;
        JsonArray arr = result.getAsJsonArray("songs");
        for (JsonElement e : arr) {
            if (!e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            long id = optLong(o, "id");
            if (id <= 0) continue;
            Song s = new Song();
            s.online = true;
            s.id = id;
            s.title = stripHtml(optStr(o, "name"));
            s.artist = joinArtists(o);
            s.album = albumOf(o);
            s.pic = thumbPic(httpsUrl(picOf(o)));
            s.duration = optLong(o, "dt");
            if (s.duration <= 0) s.duration = optLong(o, "duration");
            if (s.duration < 0) s.duration = 0;
            // 源地址用外链占位：只含歌曲 id，存歌单不会过期；真正播放/下载前再换直链
            s.url = outerUrl(id);
            s.sourceUrl = s.url;
            if (!s.title.isEmpty()) list.add(s);
        }
        return list;
    }

    /**
     * 解析歌曲直链（eapi song/enhance/player/url/v1）。
     * 先高品后标准；VIP 歌曲两者都只有试听时返回试听直链并标记 trial；
     * eapi 不可用时降级走 xeapi（新版安卓协议，{@link NeteaseXeapi}）兜底，
     * 两者都失败再退回外链 302（免费歌曲仍可播）。
     */
    public static ResolvedUrl resolve(long id) throws IOException {
        if (id <= 0) throw new IOException("无效的网易云歌曲 ID");
        IOException last = null;
        ResolvedUrl trialFallback = null;
        // 1) 默认协议：eapi
        for (String level : LEVELS) {
            try {
                ResolvedUrl r = resolveByEapi(id, level);
                if (r == null || r.url == null || r.url.isEmpty()) continue;
                if (!r.trial) return r;
                if (trialFallback == null) trialFallback = r;
            } catch (EapiUnavailable e) {
                // eapi 整体不可达（超时/连接失败），不用再试下一档，直接降级 xeapi
                last = e;
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (trialFallback != null) return trialFallback;
        // 2) eapi 失效兜底：xeapi（公钥注册 + X25519/AES-GCM 动态密钥）
        for (String level : LEVELS) {
            try {
                ResolvedUrl r = resolveByXeapi(id, level);
                if (r == null || r.url == null || r.url.isEmpty()) continue;
                if (!r.trial) return r;
                if (trialFallback == null) trialFallback = r;
            } catch (IOException e) {
                if (last != null) e.addSuppressed(last);
                last = e;
            }
        }
        if (trialFallback != null) return trialFallback;
        // 3) 最后回退：外链 302
        String direct = resolveOuter(id);
        if (direct != null && !direct.isEmpty()) {
            return new ResolvedUrl(id, direct, 0, "mp3", false);
        }
        if (last != null) throw last;
        throw new IOException("网易云直链解析失败（歌曲可能已下架或仅限 VIP）");
    }

    private static ResolvedUrl resolveByEapi(long id, String level) throws IOException {
        final String uri = "/api/song/enhance/player/url/v1";
        String ck = cookie();
        JsonObject data = new JsonObject();
        data.addProperty("ids", "[" + id + "]");
        data.addProperty("level", level);
        data.addProperty("encodeType", "mp3");
        data.addProperty("header", ck);
        String form = "params=" + enc(eapiEncrypt(uri, data.toString()));

        IOException last = null;
        boolean networkFailure = true;
        for (String host : new String[]{EAPI_HOST, EAPI_HOST_FALLBACK}) {
            try {
                String json = postForm(host + "/eapi" + uri.substring(4), form, ck);
                networkFailure = false; // 服务器有响应（哪怕业务码异常，也算 eapi 在线）
                ResolvedUrl r = parseResolveJson(json, id, "eapi");
                if (r != null) return r;
            } catch (IOException e) {
                if (!isNetworkError(e)) networkFailure = false;
                last = e;
            } catch (Exception e) {
                networkFailure = false;
                last = new IOException("网易云取流异常：" + e.getMessage());
            }
        }
        if (last != null) {
            if (networkFailure) {
                throw new EapiUnavailable("eapi 不可达：" + last.getMessage(), last);
            }
            throw last;
        }
        return null;
    }

    /** eapi 网络层整体不可达（连接失败/超时），应立刻降级到 xeapi */
    private static final class EapiUnavailable extends IOException {
        EapiUnavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static boolean isNetworkError(IOException e) {
        return e instanceof java.net.SocketTimeoutException
                || e instanceof java.net.ConnectException
                || e instanceof java.net.UnknownHostException
                || e instanceof java.net.NoRouteToHostException
                || e instanceof java.net.SocketException
                || e instanceof java.io.InterruptedIOException;
    }

    /** xeapi 兜底取流：与 eapi 同一接口路径，只是加密握手换成新版安卓协议 */
    private static ResolvedUrl resolveByXeapi(long id, String level) throws IOException {
        final String uri = "/api/song/enhance/player/url/v1";
        JsonObject data = new JsonObject();
        data.addProperty("ids", "[" + id + "]");
        data.addProperty("level", level);
        data.addProperty("encodeType", "mp3");
        String json = NeteaseXeapi.call(uri, data.toString());
        return parseResolveJson(json, id, "xeapi");
    }

    /** 解析取流接口的返回（eapi / xeapi 结构相同）；无可用 url 返回 null */
    private static ResolvedUrl parseResolveJson(String json, long id, String proto) throws IOException {
        if (json == null || json.trim().isEmpty()) return null;
        JsonObject root;
        try {
            root = GSON.fromJson(json, JsonObject.class);
        } catch (Exception e) {
            return null;
        }
        if (root == null) return null;
        int code = optInt(root, "code");
        if (code != 200) {
            String msg = optStr(root, "msg");
            if (msg.isEmpty()) msg = optStr(root, "message");
            throw new IOException("网易云取流失败(" + proto + ") code=" + code
                    + (msg.isEmpty() ? "" : " " + msg));
        }
        if (!root.has("data") || !root.get("data").isJsonArray()) return null;
        JsonArray arr = root.getAsJsonArray("data");
        if (arr.size() == 0 || !arr.get(0).isJsonObject()) return null;
        JsonObject d = arr.get(0).getAsJsonObject();
        String url = optStr(d, "url");
        if (url.isEmpty()) return null;
        long rid = optLong(d, "id");
        int br = optInt(d, "br");
        String type = optStr(d, "type");
        return new ResolvedUrl(rid > 0 ? rid : id, url, br,
                type.isEmpty() ? "mp3" : type, isTrial(d));
    }

    /** freeTrialInfo：VIP 歌曲返回 {start,end} 对象；非试听为 null / "null" / 空串 */
    private static boolean isTrial(JsonObject d) {
        if (d == null || !d.has("freeTrialInfo")) return false;
        JsonElement e = d.get("freeTrialInfo");
        if (e == null || e.isJsonNull()) return false;
        if (e.isJsonObject()) return true;
        if (e.isJsonPrimitive()) {
            String t = e.getAsString();
            return t != null && !t.trim().isEmpty() && !"null".equalsIgnoreCase(t.trim());
        }
        return false;
    }

    /** 回退方案：老的外链 302；VIP / 下架歌曲会被导向 /404 */
    private static String resolveOuter(long id) {
        HttpURLConnection conn = null;
        try {
            conn = HttpUtil.open(outerUrl(id));
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307) {
                String loc = conn.getHeaderField("Location");
                if (loc != null && !loc.contains("/404")) return loc;
            }
        } catch (Exception ignore) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    /**
     * 按「歌名 + 歌手」搜歌并取歌词（为本地歌曲 / 没有网易云 id 的在线歌曲补歌词）。
     * 命中不了或无歌词返回 null。
     */
    public static String fetchLyrics(String rawTitle, String artist) throws IOException {
        if (rawTitle == null || rawTitle.trim().isEmpty()) return null;
        String title = rawTitle.trim();
        String art = artist == null ? "" : artist.trim();
        // 标题可能形如 "艺术家 - 歌名"（下载时命名），拆开更易命中
        if (title.contains(" - ")) {
            String[] parts = title.split(" - ", 2);
            String maybeArtist = parts[0].trim();
            String maybeTitle = parts[1].trim();
            if (!maybeTitle.isEmpty()) {
                if (art.isEmpty() || "未知歌手".equals(art) || "<unknown>".equals(art)) art = maybeArtist;
                title = maybeTitle;
            }
        }
        String[] keywords = {title, art.isEmpty() ? title : art + " " + title, rawTitle};
        for (String kw : keywords) {
            if (kw == null || kw.trim().isEmpty()) continue;
            String lrc = searchBestLyric(kw.trim(), title, art);
            android.util.Log.d("LrcFetch", "netease kw=" + kw + " -> "
                    + (lrc == null ? "null" : lrc.length() + " chars"));
            if (lrc != null) return lrc;
        }
        return null;
    }

    private static String searchBestLyric(String keyword, String title, String artist) {
        List<Song> list;
        try {
            list = search(keyword, 1);
        } catch (Exception e) {
            android.util.Log.d("LrcFetch", "netease search error: " + e.getMessage());
            return null;
        }
        if (list.isEmpty()) return null;
        final String wantTitle = title;
        final String wantArtist = artist;
        List<Song> ranked = new ArrayList<>(list);
        Collections.sort(ranked, new Comparator<Song>() {
            @Override public int compare(Song a, Song b) {
                return score(b, wantTitle, wantArtist) - score(a, wantTitle, wantArtist);
            }
        });
        // 最多看前 3 个候选，避免误配同时又不漏掉同名不同版本
        int tried = 0;
        for (Song s : ranked) {
            if (score(s, title, artist) < 40) break;
            if (s.id <= 0) continue;
            String lrc = NeteaseLyricClient.fetch(s.id);
            if (lrc != null && !lrc.trim().isEmpty()) return lrc;
            if (++tried >= 3) break;
        }
        return null;
    }

    /**
     * 按「歌名 + 歌手」云端搜索并取翻译歌词（tlyric），供歌词翻译显示。
     * 命中不了或无翻译返回 null。
     */
    public static String fetchTranslation(String rawTitle, String artist) throws IOException {
        if (rawTitle == null || rawTitle.trim().isEmpty()) return null;
        String title = rawTitle.trim();
        String art = artist == null ? "" : artist.trim();
        if (title.contains(" - ")) {
            String[] parts = title.split(" - ", 2);
            String maybeArtist = parts[0].trim();
            String maybeTitle = parts[1].trim();
            if (!maybeTitle.isEmpty()) {
                if (art.isEmpty() || "未知歌手".equals(art) || "<unknown>".equals(art)) art = maybeArtist;
                title = maybeTitle;
            }
        }
        String[] keywords = {title, art.isEmpty() ? title : art + " " + title, rawTitle};
        for (String kw : keywords) {
            if (kw == null || kw.trim().isEmpty()) continue;
            String tr = searchBestTranslation(kw.trim(), title, art);
            if (tr != null) return tr;
        }
        return null;
    }

    private static String searchBestTranslation(String keyword, String title, String artist) {
        List<Song> list;
        try {
            list = search(keyword, 1);
        } catch (Exception e) {
            return null;
        }
        if (list.isEmpty()) return null;
        final String wantTitle = title;
        final String wantArtist = artist;
        List<Song> ranked = new ArrayList<>(list);
        Collections.sort(ranked, new Comparator<Song>() {
            @Override public int compare(Song a, Song b) {
                return score(b, wantTitle, wantArtist) - score(a, wantTitle, wantArtist);
            }
        });
        int tried = 0;
        for (Song s : ranked) {
            if (score(s, title, artist) < 40) break;
            if (s.id <= 0) continue;
            String tr = NeteaseLyricClient.fetchTranslation(s.id);
            if (tr != null && !tr.trim().isEmpty()) return tr;
            if (++tried >= 3) break;
        }
        return null;
    }

    private static int score(Song s, String title, String artist) {
        if (s == null) return -1;
        int sc = similarity(title, s.title);
        if (artist != null && !artist.isEmpty() && s.artist != null
                && s.artist.toLowerCase(Locale.ROOT).contains(artist.toLowerCase(Locale.ROOT))) {
            sc += 50;
        }
        return sc;
    }

    private static String norm(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT)
                .replaceAll("(?i)(feat|ft)\\..*", "")
                .replaceAll("[\\s\\-_\\(\\)\\[\\]（）【】]", "");
    }

    private static int similarity(String a, String b) {
        String na = norm(a), nb = norm(b);
        if (na.isEmpty() || nb.isEmpty()) return 0;
        if (na.equals(nb)) return 100;
        if (na.contains(nb) || nb.contains(na)) return 70;
        int common = 0;
        for (int i = 0; i < na.length(); i++) {
            if (nb.indexOf(na.charAt(i)) >= 0) common++;
        }
        return common * 50 / Math.max(na.length(), nb.length());
    }

    // ---- 供其它层判断 / 拼接 ----

    /** 歌曲是否还需要解析：url 为空、是占位、或还是外链（外链对 VIP 无效且非最高音质） */
    public static boolean needsResolve(Song s) {
        if (s == null || !s.online || s.id <= 0) return false;
        String u = s.url;
        if (u == null || u.trim().isEmpty()) return true;
        if (u.startsWith("netease://")) return true;
        return u.contains("music.163.com/song/media/outer");
    }

    /** 是否为网易云歌曲（占位 / 外链 / 已解析直链都算） */
    public static boolean isNeteaseSong(Song s) {
        if (s == null || !s.online || s.id <= 0) return false;
        return needsResolve(s) || isNeteaseHost(s.url);
    }

    /** 网易云歌曲的外链占位地址（只依赖歌曲 id，永久有效） */
    public static String outerUrl(long id) {
        return API_HOST + "/song/media/outer/url?id=" + id + ".mp3";
    }

    /** URL 是否指向网易云自己的域名（旧版逻辑判断用） */
    public static boolean isNeteaseHost(String url) {
        if (url == null) return false;
        String u = url.toLowerCase(Locale.ROOT);
        return u.contains("music.163.com") || u.contains("music.126.net");
    }

    // ---- eapi 加密（与 api-enhanced 的 util/crypto.js 一致） ----

    /**
     * eapi：data 为 JSON 字符串，
     * message = "nobody" + uri + "use" + data + "md5forencrypt"，
     * 明文 = uri + "-36cd479b6b5-" + data + "-36cd479b6b5-" + md5(message)，
     * 再 AES-128-ECB/PKCS7 加密并转大写十六进制。
     */
    static String eapiEncrypt(String uri, String dataJson) {
        String message = "nobody" + uri + "use" + dataJson + "md5forencrypt";
        String digest = md5Hex(message);
        String plain = uri + "-36cd479b6b5-" + dataJson + "-36cd479b6b5-" + digest;
        return aesEcbHex(plain, EAPI_KEY);
    }

    private static String md5Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            return hexLower(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("MD5 不可用", e);
        }
    }

    private static String aesEcbHex(String text, String key) {
        try {
            Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES"));
            return hexUpper(cipher.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("AES 加密失败", e);
        }
    }

    private static String hexLower(byte[] data) {
        char[] map = "0123456789abcdef".toCharArray();
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xff;
            out[i * 2] = map[v >>> 4];
            out[i * 2 + 1] = map[v & 0x0f];
        }
        return new String(out);
    }

    private static String hexUpper(byte[] data) {
        char[] map = "0123456789ABCDEF".toCharArray();
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xff;
            out[i * 2] = map[v >>> 4];
            out[i * 2 + 1] = map[v & 0x0f];
        }
        return new String(out);
    }

    // ---- 请求层 ----

    /** PC 客户端同款 Cookie：eapi 取流时后端按 os/appver 等字段识别客户端 */
    static String cookie() {
        return "osver=Microsoft-Windows-10-Professional-build-19045-64bit"
                + "; deviceId=abcdefghijklmnop"
                + "; os=pc"
                + "; appver=3.1.17.204416"
                + "; versioncode=140"
                + "; mobilename="
                + "; buildver=" + (System.currentTimeMillis() / 1000L)
                + "; resolution=1920x1080"
                + "; __csrf="
                + "; channel=netease";
    }

    private static String postForm(String url, String form, String cookie) throws IOException {
        HttpURLConnection conn = HttpUtil.open(url);
        try {
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            conn.setRequestProperty("User-Agent", UA_PC);
            conn.setRequestProperty("Referer", "https://music.163.com/");
            conn.setRequestProperty("Origin", "https://music.163.com");
            if (cookie != null && !cookie.isEmpty()) conn.setRequestProperty("Cookie", cookie);
            byte[] body = form.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(body.length);
            OutputStream os = conn.getOutputStream();
            try {
                os.write(body);
            } finally {
                os.close();
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
            String text = readAll(in);
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code + (text.isEmpty() ? "" : "：" + snippet(text)));
            }
            return text;
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        try {
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        } finally {
            in.close();
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String snippet(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 120 ? t.substring(0, 120) + "…" : t;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    // ---- JSON 小工具 ----

    static String optStr(JsonObject o, String key) {
        if (o == null || !o.has(key)) return "";
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) return "";
        try {
            return e.getAsString();
        } catch (Exception ex) {
            return "";
        }
    }

    private static long optLong(JsonObject o, String key) {
        if (o == null || !o.has(key)) return 0;
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return 0;
        try {
            return e.getAsLong();
        } catch (Exception ex) {
            return 0;
        }
    }

    private static int optInt(JsonObject o, String key) {
        return (int) optLong(o, key);
    }

    private static String joinArtists(JsonObject o) {
        if (o == null || !o.has("ar") || !o.get("ar").isJsonArray()) return "";
        StringBuilder sb = new StringBuilder();
        for (JsonElement e : o.getAsJsonArray("ar")) {
            if (!e.isJsonObject()) continue;
            String name = optStr(e.getAsJsonObject(), "name");
            if (name.isEmpty()) continue;
            if (sb.length() > 0) sb.append("/");
            sb.append(name);
        }
        return sb.toString();
    }

    private static String albumOf(JsonObject o) {
        if (o == null || !o.has("al") || !o.get("al").isJsonObject()) return "";
        return optStr(o.getAsJsonObject("al"), "name");
    }

    private static String picOf(JsonObject o) {
        if (o == null || !o.has("al") || !o.get("al").isJsonObject()) return "";
        return optStr(o.getAsJsonObject("al"), "picUrl");
    }

    /** 补全协议并把 http 图床升级为 https（安卓 9+ 默认禁止明文 HTTP） */
    private static String httpsUrl(String u) {
        if (u == null) return "";
        String s = u.trim();
        if (s.isEmpty()) return "";
        if (s.startsWith("//")) s = "https:" + s;
        else if (s.startsWith("http://")) s = "https://" + s.substring("http://".length());
        return s;
    }

    /** 网易云封面图床缩略图：列表/播放页只需 ~500px，比原图（近 1MB）省流量也省电 */
    private static String thumbPic(String url) {
        if (url == null || url.isEmpty()) return url;
        if (url.contains("music.126.net") && !url.contains("?") && !url.contains("&")
                && (url.endsWith(".jpg") || url.endsWith(".jpeg") || url.endsWith(".png"))) {
            return url + "?param=500y500";
        }
        return url;
    }

    private static long lastCoverSearchAt = 0L;

    /** 封面搜索限速，快速滑动列表时避免触发网易云 405 限流 */
    private static synchronized void throttleCoverSearch() {
        long wait = lastCoverSearchAt + 400L - System.currentTimeMillis();
        if (wait > 0) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        lastCoverSearchAt = System.currentTimeMillis();
    }

    /**
     * 按「歌名 + 歌手」搜封面（移植自 APlayer 的 NetEaseCoverProvider 思路）：
     * 不再无脑取第一条，而是按标题/歌手相似度挑最匹配的候选。
     */
    public static String searchCover(String rawTitle, String artist) {
        if (rawTitle == null || rawTitle.trim().isEmpty()) return null;
        String title = rawTitle.trim();
        String art = artist == null ? "" : artist.trim();
        if ("未知歌手".equals(art) || "<unknown>".equalsIgnoreCase(art)) art = "";
        if (title.contains(" - ")) {
            String[] parts = title.split(" - ", 2);
            if (art.isEmpty() && !parts[0].trim().isEmpty()) art = parts[0].trim();
            if (!parts[1].trim().isEmpty()) title = parts[1].trim();
        }
        String kw = art.isEmpty() ? title : art + " " + title;
        throttleCoverSearch();
        List<Song> list;
        try {
            list = search(kw, 1);
        } catch (Exception e) {
            return null;
        }
        Song best = null;
        int bestScore = -1;
        String lowerArt = art.toLowerCase(Locale.ROOT);
        for (Song s : list) {
            if (s == null || s.pic == null || s.pic.isEmpty()) continue;
            int sc = similarity(title, s.title);
            if (!lowerArt.isEmpty() && s.artist != null
                    && s.artist.toLowerCase(Locale.ROOT).contains(lowerArt)) {
                sc += 50;
            }
            if (sc > bestScore) {
                bestScore = sc;
                best = s;
            }
        }
        return (best != null && bestScore >= 40) ? best.pic : null;
    }

    /** 去掉搜索结果里的高亮标签、还原 HTML 实体 */
    static String stripHtml(String s) {
        if (s == null) return "";
        String t = s.replaceAll("<[^>]+>", "");
        return t.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&nbsp;", " ")
                .trim();
    }
}

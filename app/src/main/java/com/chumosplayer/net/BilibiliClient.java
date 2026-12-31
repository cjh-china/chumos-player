package com.chumosplayer.net;

import com.chumosplayer.model.Song;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bilibili 备用音源客户端（myfreemp3 无法搜索或结果为空时自动切换）。
 *
 * 接口行为以 bilibili-API-collect 文档为准：
 * 1. 设备凭证：先 GET https://www.bilibili.com/ 从 Set-Cookie 取 buvid3 / b_nut
 *    （见 docs/misc/buvid3_4.md），失败再退回 /x/frontend/finger/spi 取 b_3 / b_4。
 * 2. 搜索：GET /x/web-interface/wbi/search/type，需 WBI 签名（w_rid + wts）
 *    且 Cookie 带 buvid3（见 docs/search/search_request.md、docs/misc/sign/wbi.md）。
 * 3. 取 cid：GET /x/web-interface/wbi/view（见 docs/video/info.md）。
 * 4. 取流：GET /x/player/wbi/playurl，fnval=16 要求 DASH 流，
 *    从 dash.audio 中挑音质最好的音轨（30280 192K > 30232 132K > 30216 64K），
 *    见 docs/video/videostream_url.md。
 * 5. 风控（HTTP 412 / code -412、-352 等）或 WBI 校验失败（返回 v_voucher）时，
 *    刷新 Cookie 与 WBI 密钥重试一次；直链与 cid 做短期内存缓存，减少重复请求。
 */
public class BilibiliClient {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    private static final String HOME = "https://www.bilibili.com/";
    private static final String SEARCH_REFERER = "https://search.bilibili.com/";

    // 旧接口 x/web-interface/search/type、x/player/playurl 已被 WBI 版替代
    private static final String SEARCH_API = "https://api.bilibili.com/x/web-interface/wbi/search/type";
    private static final String VIEW_API = "https://api.bilibili.com/x/web-interface/wbi/view";
    private static final String PLAY_API = "https://api.bilibili.com/x/player/wbi/playurl";
    private static final String NAV_API = "https://api.bilibili.com/x/web-interface/nav";
    private static final String SPI_API = "https://api.bilibili.com/x/frontend/finger/spi";

    private static final String BILI_PLACEHOLDER = "bilibili://";

    /** WBI mixin_key 重排映射表（docs/misc/sign/wbi.md） */
    private static final int[] MIXIN_KEY_ENC_TAB = {
            46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49,
            33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13, 37, 48, 7, 16, 24, 55, 40,
            61, 26, 17, 0, 1, 60, 51, 30, 4, 22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11,
            36, 20, 34, 44, 52
    };
    private static final char[] HEX_LOWER = "0123456789abcdef".toCharArray();

    /** WBI 密钥每日更替，这里按 12 小时刷新一次 */
    private static final long WBI_TTL_MS = 12L * 3600 * 1000;
    /** 播放直链有效期 120 分钟，缓存 30 分钟留足余量 */
    private static final long STREAM_TTL_MS = 30L * 60 * 1000;
    private static final int MAX_CACHE = 200;

    // ---- 设备凭证（等价于浏览器 Cookie，全进程共享一份） ----
    private static volatile String buvid3;
    private static volatile String buvid4;
    private static volatile long bNut;

    // ---- WBI 签名密钥（mixin_key） ----
    private static volatile String mixinKey;
    private static volatile long mixinFetchedAt;

    // ---- 轻量缓存：bvid -> cid/时长/封面；bvid -> 直链 ----
    private static final Map<String, VideoInfo> INFO_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, CachedStream> STREAM_CACHE = new ConcurrentHashMap<>();

    private BilibiliClient() { }

    // =====================================================================
    // 对外 API
    // =====================================================================

    /**
     * 搜索视频（同步，需在子线程调用）。
     * 使用 WBI 签名的分类搜索接口，返回 result[] 视频（bvid / title / author）。
     */
    public static List<Song> search(String keyword) throws IOException {
        List<Song> list = new ArrayList<>();
        if (keyword == null || keyword.trim().isEmpty()) return list;

        Map<String, String> params = new LinkedHashMap<>();
        params.put("search_type", "video");
        params.put("keyword", keyword.trim());
        params.put("page", "1");
        params.put("order", "totalrank");

        JsonObject root = getSigned("B站搜索", SEARCH_API, params, SEARCH_REFERER);
        JsonObject data = root.has("data") && root.get("data").isJsonObject()
                ? root.getAsJsonObject("data") : null;
        if (data == null || !data.has("result") || !data.get("result").isJsonArray()) {
            return list;
        }

        JsonArray arr = data.getAsJsonArray("result");
        for (JsonElement e : arr) {
            if (!e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            String bvid = optStr(o, "bvid");
            String title = cleanTitle(optStr(o, "title"));
            if (bvid.isEmpty() || title.isEmpty()) continue;

            Song s = new Song();
            s.online = true;
            s.title = title;
            s.artist = optStr(o, "author");
            s.album = "bilibili";
            s.lrc = ""; // B站音源无歌词
            s.pic = normalizePic(optStr(o, "pic"));
            s.url = BILI_PLACEHOLDER + bvid; // 占位标记，播放/下载前再解析直链
            s.id = 0;
            // B站搜索结果里的 duration 形如 "3:45"；播放器取不到时长时进度条靠它定标尺
            try {
                s.duration = HttpUtil.toDurationMs(optStr(o, "duration"));
            } catch (Exception ignore) { }
            list.add(s);
        }
        return list;
    }

    /** 解析 bvid -> 直链（DASH 音频 m4s），播放或下载前调用 */
    public static String resolveStreamUrl(String bvid) throws IOException {
        if (bvid == null || bvid.trim().isEmpty()) throw new IOException("无效的 bvid");
        final String id = bvid.trim();

        CachedStream cached = STREAM_CACHE.get(id);
        if (cached != null && !cached.expired()) return cached.url;

        VideoInfo info = fetchVideoInfo(id);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("bvid", id);
        params.put("cid", String.valueOf(info.cid));
        params.put("qn", "64");
        params.put("fnval", "16"); // 16 = DASH 格式
        params.put("fnver", "0");
        params.put("fourk", "1");

        JsonObject root = getSigned("获取播放地址", PLAY_API, params, HOME);
        JsonObject data = root.has("data") && root.get("data").isJsonObject()
                ? root.getAsJsonObject("data") : null;
        if (data == null) throw new IOException("获取播放地址失败：无 data 字段");

        List<String> candidates = pickAudioCandidates(data);
        if (candidates.isEmpty()) throw new IOException("该视频没有可用的音频流");

        // 依次验证候选地址（跟随镜像 302，Range 探测真能取到数据），避免选到已失效的 P2P 节点
        long deadline = System.currentTimeMillis() + 20000;
        int tried = 0;
        for (String raw : candidates) {
            if (tried > 0 && System.currentTimeMillis() > deadline) break;
            tried++;
            String ok = probeStreamUrl(raw);
            if (ok != null) {
                putBounded(STREAM_CACHE, id, new CachedStream(ok));
                return ok;
            }
        }
        throw new IOException("B站音频直链均不可用（已尝试 " + tried + " 个线路）");
    }

    /** 探测单个候选地址：跟随重定向，带 Range 读 1 字节，能读到东西就返回最终地址 */
    private static String probeStreamUrl(String url) {
        String cur = url;
        try {
            for (int hop = 0; hop < 4; hop++) {
                HttpURLConnection conn = HttpUtil.open(cur);
                try {
                    conn.setConnectTimeout(5000);
                    conn.setReadTimeout(5000);
                    conn.setRequestProperty("Referer", HOME);
                    conn.setRequestProperty("Origin", "https://www.bilibili.com");
                    conn.setRequestProperty("Range", "bytes=0-1");
                    int code = conn.getResponseCode();
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        String loc = conn.getHeaderField("Location");
                        if (loc == null || loc.isEmpty()) return null;
                        cur = new URL(new URL(cur), loc).toString();
                        continue;
                    }
                    if (code != 200 && code != 206) return null;
                    InputStream in = conn.getInputStream();
                    try {
                        return in.read() >= 0 ? cur : null;
                    } finally {
                        in.close();
                    }
                } finally {
                    conn.disconnect();
                }
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 缓存失效（播放失败时调用）：清掉直链缓存，并把 url 还原成 bvid 占位以便下次重新解析 */
    public static void invalidateCache(Song s) {
        String bvid = extractBvid(s);
        if (bvid != null) STREAM_CACHE.remove(bvid);
        if (s != null && s.sourceUrl != null && s.sourceUrl.startsWith(BILI_PLACEHOLDER)) {
            s.url = s.sourceUrl;
        }
    }

    private static String extractBvid(Song s) {
        if (s == null) return null;
        for (String u : new String[]{s.sourceUrl, s.url}) {
            if (u == null) continue;
            if (u.startsWith(BILI_PLACEHOLDER)) {
                String b = u.substring(BILI_PLACEHOLDER.length()).trim();
                int q = b.indexOf('?');
                if (q >= 0) b = b.substring(0, q);
                if (!b.isEmpty()) return b;
            }
        }
        return null;
    }

    /** Song.url 为 bilibili://bvid 占位时解析为真实直链，并顺带补齐时长/封面 */
    public static String ensureResolved(Song s) throws IOException {
        if (s == null) throw new IOException("歌曲为空");
        if (s.url != null && s.url.startsWith(BILI_PLACEHOLDER)) {
            if (s.sourceUrl == null || s.sourceUrl.isEmpty()) s.sourceUrl = s.url; // 存歌单用占位
            String bvid = s.url.substring(BILI_PLACEHOLDER.length()).trim();
            int q = bvid.indexOf('?');
            if (q >= 0) bvid = bvid.substring(0, q);
            s.url = resolveStreamUrl(bvid);

            VideoInfo info = INFO_CACHE.get(bvid);
            if (info != null) {
                if (s.duration <= 0 && info.durationMs > 0) s.duration = info.durationMs;
                if ((s.pic == null || s.pic.isEmpty()) && !info.pic.isEmpty()) s.pic = info.pic;
            }
        }
        return s.url;
    }

    /** 下载（跟随 302），复用 HttpUtil 的实现；B站 CDN 会由 open() 自动补 Referer */
    public static long download(String url, OutputStream out) throws IOException {
        return HttpUtil.download(url, out);
    }

    /**
     * 是否为 B站 音视频 CDN 地址。播放器/下载器对这类地址应带上 Referer 与浏览器 UA。
     */
    public static boolean isBilibiliCdn(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            String host = new URL(url).getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            return host.endsWith("bilivideo.com") || host.endsWith("bilivideo.cn")
                    || host.endsWith("hdslb.com") || host.endsWith("biliapi.net")
                    || host.endsWith("akamaized.net")
                    || host.endsWith("mountaintoys.cn")
                    || host.endsWith("nexitech.cn");
        } catch (Exception e) {
            return false;
        }
    }

    /** B站 CDN 需要的请求头；非 B站 地址返回 null */
    public static Map<String, String> cdnHeaders(String url) {
        if (!isBilibiliCdn(url)) return null;
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", HOME);
        h.put("Origin", "https://www.bilibili.com");
        h.put("User-Agent", UA);
        return h;
    }

    // =====================================================================
    // 获取视频信息（view 接口）
    // =====================================================================

    private static VideoInfo fetchVideoInfo(String bvid) throws IOException {
        VideoInfo cached = INFO_CACHE.get(bvid);
        if (cached != null && cached.cid > 0) return cached;

        Map<String, String> params = new LinkedHashMap<>();
        params.put("bvid", bvid);
        JsonObject root = getSigned("获取视频信息", VIEW_API, params, HOME);
        JsonObject data = root.has("data") && root.get("data").isJsonObject()
                ? root.getAsJsonObject("data") : null;
        if (data == null) throw new IOException("获取视频信息失败：无 data 字段");

        VideoInfo info = new VideoInfo();
        info.cid = optLong(data, "cid");
        if (info.cid <= 0 && data.has("pages") && data.get("pages").isJsonArray()) {
            JsonArray pages = data.getAsJsonArray("pages");
            if (pages.size() > 0 && pages.get(0).isJsonObject()) {
                info.cid = optLong(pages.get(0).getAsJsonObject(), "cid");
            }
        }
        if (info.cid <= 0) throw new IOException("获取视频信息失败：缺少 cid");

        long dur = optLong(data, "duration");
        if (dur > 0) info.durationMs = dur * 1000;
        info.pic = normalizePic(optStr(data, "pic"));
        info.title = cleanTitle(optStr(data, "title"));
        putBounded(INFO_CACHE, bvid, info);
        return info;
    }

    // =====================================================================
    // 音轨挑选
    // =====================================================================

    /**
     * 收集所有候选音频地址（按优先级排好）：
     * - 音轨按音质 30280 > 30232 > 30216 排序；
     * - 同一音轨内优先普通 CDN（upos 镜像等），mcdn / mountaintoys 这类 P2P 节点排后面兜底；
     * - dash 没有音频流时回退 durl（MP4 直链，自带音轨）。
     */
    private static List<String> pickAudioCandidates(JsonObject data) {
        List<String> cdn = new ArrayList<>();
        List<String> p2p = new ArrayList<>();
        if (data.has("dash") && data.get("dash").isJsonObject()) {
            JsonObject dash = data.getAsJsonObject("dash");
            if (dash.has("audio") && dash.get("audio").isJsonArray()) {
                List<JsonObject> tracks = new ArrayList<>();
                for (JsonElement e : dash.getAsJsonArray("audio")) {
                    if (!e.isJsonObject()) continue;
                    JsonObject a = e.getAsJsonObject();
                    if (urlsOf(a).isEmpty()) continue;
                    tracks.add(a);
                }
                // 音质从高到低
                java.util.Collections.sort(tracks, new java.util.Comparator<JsonObject>() {
                    @Override public int compare(JsonObject a, JsonObject b) {
                        long sa = audioRank(optLong(a, "id")) * 1_000_000_000L + optLong(a, "bandwidth");
                        long sb = audioRank(optLong(b, "id")) * 1_000_000_000L + optLong(b, "bandwidth");
                        return Long.compare(sb, sa);
                    }
                });
                for (JsonObject a : tracks) {
                    for (String u : urlsOf(a)) {
                        if (isP2pHost(u)) addUrl(p2p, u);
                        else addUrl(cdn, u);
                    }
                }
            }
        }
        // 普通 CDN 全不可用时再用 P2P 节点
        for (String u : p2p) addUrl(cdn, u);
        if (!cdn.isEmpty()) return cdn;

        // 回退 durl（MP4 直链，自带音轨）
        if (data.has("durl") && data.get("durl").isJsonArray()) {
            for (JsonElement e : data.getAsJsonArray("durl")) {
                if (!e.isJsonObject()) continue;
                for (String u : urlsOf(e.getAsJsonObject())) addUrl(cdn, u);
            }
        }
        return cdn;
    }

    /** 是否 P2P / 边缘节点（mcdn、mountaintoys 等），稳定性和速度通常不如普通 CDN */
    private static boolean isP2pHost(String url) {
        try {
            String h = new URL(url).getHost();
            if (h == null) return false;
            h = h.toLowerCase(Locale.ROOT);
            return h.contains("mcdn.") || h.contains("mountaintoys")
                    || h.contains("pcdn") || h.contains("szbdyd");
        } catch (Exception e) {
            return false;
        }
    }

    /** 音质代码排序：30280(192K) > 30232(132K) > 30216(64K) > 其他 */
    private static int audioRank(long id) {
        if (id == 30280) return 4;
        if (id == 30232) return 3;
        if (id == 30216) return 2;
        if (id == 30250 || id == 30251) return 5; // 杜比 / Hi-Res（需要大会员，出现则优先）
        return 1;
    }

    /** 收集一条流的主地址与备用地址（兼容驼峰/下划线两种字段名） */
    private static List<String> urlsOf(JsonObject stream) {
        List<String> urls = new ArrayList<>();
        addUrl(urls, optStr(stream, "baseUrl"));
        addUrl(urls, optStr(stream, "base_url"));
        addUrl(urls, optStr(stream, "url"));
        for (String key : new String[]{"backupUrl", "backup_url"}) {
            if (stream.has(key) && stream.get(key).isJsonArray()) {
                for (JsonElement el : stream.getAsJsonArray(key)) {
                    if (el != null && el.isJsonPrimitive()) addUrl(urls, el.getAsString());
                }
            }
        }
        return urls;
    }

    private static void addUrl(List<String> urls, String u) {
        if (u != null && !u.isEmpty() && !urls.contains(u)) urls.add(u);
    }

    // =====================================================================
    // 请求与签名
    // =====================================================================

    /**
     * 发送带 WBI 签名的 GET 请求并校验业务码。
     * 风控（HTTP 412 / code -412、-352 等）或 WBI 校验失败（v_voucher）时，
     * 刷新设备凭证与 WBI 密钥后重试一次。
     */
    private static JsonObject getSigned(String scene, String baseUrl,
                                        Map<String, String> params, String referer) throws IOException {
        IOException lastRisk = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            if (attempt > 0) {
                resetSession(); // 换一套 buvid + WBI 密钥再试
                sleepQuietly(350);
            }
            ensureCookies();
            String mixin = ensureMixinKey();
            String url = baseUrl + "?" + signParams(params, mixin);

            JsonObject obj;
            try {
                obj = rawGetJson(url, referer);
            } catch (HttpStatusException hse) {
                if (isRiskCode(hse.status)) {
                    lastRisk = new IOException("B站" + scene + "被风控拦截（HTTP " + hse.status + "）");
                    continue;
                }
                throw new IOException(scene + "失败：HTTP " + hse.status
                        + (hse.detail.isEmpty() ? "" : "（" + hse.detail + "）"));
            }

            int biz = optInt(obj, "code");
            if (isRiskCode(biz)) {
                lastRisk = new IOException("B站风控：" + bizMessage(obj, "code " + biz));
                continue;
            }
            if (isVoucherOnly(obj)) {
                lastRisk = new IOException("B站风控：WBI 签名校验未通过");
                continue;
            }
            if (biz != 0) {
                throw new IOException(scene + "失败（code " + biz + "）：" + bizMessage(obj, "未知错误"));
            }
            return obj;
        }
        throw lastRisk != null ? lastRisk : new IOException("B站" + scene + "请求失败");
    }

    /**
     * 按 docs/misc/sign/wbi.md 生成签名参数字符串：
     * 1. 加入 wts 并按 key 升序排序；
     * 2. 过滤 value 中的 "!'()*" 字符，做 encodeURIComponent 编码（空格为 %20）；
     * 3. w_rid = md5(排序后的 query + mixin_key)。
     */
    private static String signParams(Map<String, String> params, String mixin) throws IOException {
        TreeMap<String, String> sorted = new TreeMap<>();
        if (params != null) {
            for (Map.Entry<String, String> e : params.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) sorted.put(e.getKey(), e.getValue());
            }
        }
        sorted.put("wts", String.valueOf(System.currentTimeMillis() / 1000));

        StringBuilder query = new StringBuilder();
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            if (query.length() > 0) query.append('&');
            query.append(encodeURIComponent(e.getKey()))
                    .append('=')
                    .append(encodeURIComponent(filterWbiValue(e.getValue())));
        }
        String base = query.toString();
        return base + "&w_rid=" + md5Hex(base + mixin);
    }

    private static String filterWbiValue(String v) {
        if (v == null) return "";
        StringBuilder sb = new StringBuilder(v.length());
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c != '!' && c != '\'' && c != '(' && c != ')' && c != '*') sb.append(c);
        }
        return sb.toString();
    }

    /** 等价于 JS encodeURIComponent：除 A-Za-z0-9-_.~ 外全部 UTF-8 百分号编码（大写十六进制） */
    private static String encodeURIComponent(String s) {
        if (s == null || s.isEmpty()) return "";
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length * 3);
        for (byte b : bytes) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append((char) c);
            } else {
                sb.append('%');
                sb.append(Character.toUpperCase(Character.forDigit((c >> 4) & 0xF, 16)));
                sb.append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
            }
        }
        return sb.toString();
    }

    private static String md5Hex(String s) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
            char[] out = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                out[i * 2] = HEX_LOWER[v >>> 4];
                out[i * 2 + 1] = HEX_LOWER[v & 0xF];
            }
            return new String(out);
        } catch (Exception e) {
            throw new IOException("MD5 算法不可用");
        }
    }

    // =====================================================================
    // WBI 密钥与设备凭证
    // =====================================================================

    private static String ensureMixinKey() throws IOException {
        String key = mixinKey;
        if (key != null && System.currentTimeMillis() - mixinFetchedAt < WBI_TTL_MS) return key;
        synchronized (BilibiliClient.class) {
            if (mixinKey != null && System.currentTimeMillis() - mixinFetchedAt < WBI_TTL_MS) {
                return mixinKey;
            }
            JsonObject nav = rawGetJson(NAV_API, HOME); // 未登录时 code=-101，但 data.wbi_img 照常返回
            JsonObject data = nav.has("data") && nav.get("data").isJsonObject()
                    ? nav.getAsJsonObject("data") : null;
            JsonObject wbiImg = data != null && data.has("wbi_img") && data.get("wbi_img").isJsonObject()
                    ? data.getAsJsonObject("wbi_img") : null;
            if (wbiImg == null) {
                throw new IOException("获取 WBI 签名密钥失败：" + bizMessage(nav, "响应缺少 wbi_img"));
            }
            String imgKey = fileNameKey(optStr(wbiImg, "img_url"));
            String subKey = fileNameKey(optStr(wbiImg, "sub_url"));
            if (imgKey.isEmpty() || subKey.isEmpty()) {
                throw new IOException("获取 WBI 签名密钥失败：密钥为空");
            }
            mixinKey = buildMixinKey(imgKey + subKey);
            mixinFetchedAt = System.currentTimeMillis();
            return mixinKey;
        }
    }

    /** 从 wbi 图片 URL 截取文件名作为 key，如 .../7cd0...77c.png -> 7cd0...77c */
    private static String fileNameKey(String url) {
        if (url == null) return "";
        int slash = url.lastIndexOf('/');
        String name = slash >= 0 ? url.substring(slash + 1) : url;
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        return name;
    }

    private static String buildMixinKey(String raw) throws IOException {
        if (raw == null || raw.length() < 64) throw new IOException("WBI 密钥长度异常");
        StringBuilder sb = new StringBuilder(32);
        for (int i = 0; i < 32; i++) sb.append(raw.charAt(MIXIN_KEY_ENC_TAB[i]));
        return sb.toString();
    }

    /**
     * 准备设备凭证：优先 GET 首页从 Set-Cookie 拿（文档推荐做法），
     * 失败退回 /x/frontend/finger/spi，再失败才本地生成兜底。
     */
    private static void ensureCookies() {
        if (buvid3 != null) return;
        synchronized (BilibiliClient.class) {
            if (buvid3 != null) return;

            if (fetchHomeCookie()) return;
            if (fetchSpiCookie()) return;

            // 兜底：本地生成（格式与真实 buvid3 接近，风控概率略高但可用）
            buvid3 = UUID.randomUUID().toString().toUpperCase(Locale.ROOT).replace("-", "") + "infoc";
            bNut = System.currentTimeMillis() / 1000;
        }
    }

    private static boolean fetchHomeCookie() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(HOME).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", UA); // 不能含 curl/python 等敏感子串
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            conn.getResponseCode();
            Map<String, List<String>> hf = conn.getHeaderFields();
            String b3 = null, b4 = null;
            long nut = 0;
            if (hf != null) {
                for (Map.Entry<String, List<String>> en : hf.entrySet()) {
                    if (en.getKey() == null || en.getValue() == null) continue;
                    if (!"set-cookie".equalsIgnoreCase(en.getKey())) continue;
                    for (String sc : en.getValue()) {
                        if (sc == null) continue;
                        String pair = sc.split(";", 2)[0].trim();
                        int eq = pair.indexOf('=');
                        if (eq <= 0) continue;
                        String k = pair.substring(0, eq).trim();
                        String v = pair.substring(eq + 1).trim();
                        if (v.isEmpty()) continue;
                        if ("buvid3".equals(k)) b3 = v;
                        else if ("buvid4".equals(k)) b4 = v;
                        else if ("b_nut".equals(k)) {
                            try { nut = Long.parseLong(v); } catch (Exception ignore) { }
                        }
                    }
                }
            }
            if (b3 == null || b3.isEmpty()) return false;
            buvid3 = b3;
            if (b4 != null && !b4.isEmpty()) buvid4 = b4;
            bNut = nut > 0 ? nut : System.currentTimeMillis() / 1000;
            return true;
        } catch (Exception ignore) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean fetchSpiCookie() {
        try {
            JsonObject root = rawGetJson(SPI_API, HOME);
            JsonObject data = root.has("data") && root.get("data").isJsonObject()
                    ? root.getAsJsonObject("data") : null;
            if (data == null) return false;
            String b3 = optStr(data, "b_3");
            String b4 = optStr(data, "b_4");
            if (b3.isEmpty()) return false;
            buvid3 = b3;
            if (!b4.isEmpty()) buvid4 = b4;
            bNut = System.currentTimeMillis() / 1000;
            return true;
        } catch (Exception ignore) {
            return false;
        }
    }

    private static void resetSession() {
        synchronized (BilibiliClient.class) {
            buvid3 = null;
            buvid4 = null;
            bNut = 0;
            mixinKey = null;
            mixinFetchedAt = 0;
        }
    }

    private static String cookieHeader() {
        StringBuilder sb = new StringBuilder();
        String b3 = buvid3;
        String b4 = buvid4;
        long nut = bNut;
        if (b3 != null) sb.append("buvid3=").append(b3);
        if (b4 != null) {
            if (sb.length() > 0) sb.append("; ");
            sb.append("buvid4=").append(b4);
        }
        if (nut > 0) {
            if (sb.length() > 0) sb.append("; ");
            sb.append("b_nut=").append(nut);
        }
        return sb.toString();
    }

    // =====================================================================
    // HTTP 底层
    // =====================================================================

    /** 普通 JSON GET（不校验业务码，供 nav / spi 等场景使用） */
    private static JsonObject rawGetJson(String url, String referer) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Referer", referer != null ? referer : HOME);
            conn.setRequestProperty("Origin", "https://www.bilibili.com");
            conn.setRequestProperty("Accept", "application/json, text/plain, */*");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            conn.setRequestProperty("Sec-Fetch-Site", "same-site");
            conn.setRequestProperty("Sec-Fetch-Mode", "cors");
            conn.setRequestProperty("Sec-Fetch-Dest", "empty");
            String cookie = cookieHeader();
            if (!cookie.isEmpty()) conn.setRequestProperty("Cookie", cookie);

            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String body = readAll(in);
            if (code != 200) {
                String detail = "";
                try {
                    detail = bizMessage(JsonParser.parseString(body).getAsJsonObject(), "");
                } catch (Exception ignore) { }
                throw new HttpStatusException(code, detail);
            }
            try {
                return JsonParser.parseString(body).getAsJsonObject();
            } catch (Exception parse) {
                throw new IOException("B站返回数据无法解析");
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try {
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        } finally {
            try { in.close(); } catch (Exception ignore) { }
        }
        return bos.toString("UTF-8");
    }

    private static final class HttpStatusException extends IOException {
        final int status;
        final String detail;

        HttpStatusException(int status, String detail) {
            super("HTTP " + status);
            this.status = status;
            this.detail = detail == null ? "" : detail;
        }
    }

    // =====================================================================
    // 工具方法
    // =====================================================================

    /** 去掉标题里的高亮标签与常见 HTML 实体 */
    static String cleanTitle(String t) {
        if (t == null) return "";
        String s = t.replaceAll("<[^>]+>", "");
        s = s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&nbsp;", " ");
        return s.trim();
    }

    /** 搜索结果的封面是 //i0.hdslb.com/... 协议相对地址，统一补成 https */
    private static String normalizePic(String p) {
        if (p == null) return "";
        String s = p.trim();
        if (s.isEmpty()) return "";
        if (s.startsWith("//")) return "https:" + s;
        if (s.startsWith("http://")) return "https://" + s.substring(7);
        return s;
    }

    /** 风控相关的 HTTP 状态码 / 业务码：刷新会话后重试一次 */
    private static boolean isRiskCode(int v) {
        return v == 412 || v == 403 || v == 429 || v == 509
                || v == -412 || v == -352 || v == -403 || v == -504 || v == -509;
    }

    /** WBI 签名失败时接口会返回 code=0 但 data 只有 v_voucher */
    private static boolean isVoucherOnly(JsonObject obj) {
        if (obj == null || !obj.has("data") || !obj.get("data").isJsonObject()) return false;
        JsonObject d = obj.getAsJsonObject("data");
        return d.has("v_voucher")
                && !d.has("result") && !d.has("dash") && !d.has("cid") && !d.has("bvid");
    }

    private static String bizMessage(JsonObject o, String fallback) {
        if (o != null) {
            String m = optStr(o, "message");
            if (!m.isEmpty() && !"0".equals(m)) return m;
        }
        return fallback;
    }

    private static String optStr(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull() || !o.get(key).isJsonPrimitive()) {
            return "";
        }
        try {
            return o.get(key).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static int optInt(JsonObject o, String key) {
        long v = optLong(o, key);
        return (int) v;
    }

    private static long optLong(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull() || !o.get(key).isJsonPrimitive()) {
            return 0;
        }
        try {
            return o.get(key).getAsLong();
        } catch (Exception e) {
            return 0;
        }
    }

    private static void sleepQuietly(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static <V> void putBounded(Map<String, V> map, String key, V value) {
        if (map.size() >= MAX_CACHE && !map.containsKey(key)) map.clear();
        map.put(key, value);
    }

    private static final class VideoInfo {
        long cid;
        long durationMs;
        String pic = "";
        String title = "";
    }

    private static final class CachedStream {
        final String url;
        final long at;

        CachedStream(String url) {
            this.url = url;
            this.at = System.currentTimeMillis();
        }

        boolean expired() {
            return System.currentTimeMillis() - at > STREAM_TTL_MS;
        }
    }
}

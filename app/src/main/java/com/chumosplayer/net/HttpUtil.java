package com.chumosplayer.net;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 公共 HTTP 工具：在线音源的下载连接与时长解析。
 * （原 MyFreeMP3Client 里的通用部分，网易云逻辑已迁到 {@link NeteaseClient}）
 */
public final class HttpUtil {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    private HttpUtil() {}

    /**
     * 下载到输出流：跟随 302（跳转后仍保留 B 站防盗链头）、按 Content-Length 校验完整性、
     * 断线/短包时用 Range 断点续传（最多重试 3 次）。全部收齐才关闭 out 并返回字节数，
     * 多次重试仍不完整则抛异常，避免把半截文件当成功产物。
     */
    public static long download(String url, OutputStream out) throws IOException {
        if (url == null || url.trim().isEmpty()) throw new IOException("下载地址为空");
        long written = 0;
        long expected = -1;
        String base = url;
        IOException last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            if (attempt > 0) sleepQuietly(400L * attempt);
            HttpURLConnection conn = null;
            try {
                String target = base;
                boolean bili = BilibiliClient.isBilibiliCdn(target);
                int code = 0;
                // 跟随重定向（最多 5 跳）
                for (int hop = 0; hop < 5; hop++) {
                    conn = openFor(target, bili || BilibiliClient.isBilibiliCdn(target));
                    if (written > 0) conn.setRequestProperty("Range", "bytes=" + written + "-");
                    code = conn.getResponseCode();
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        String loc = conn.getHeaderField("Location");
                        conn.disconnect();
                        conn = null;
                        if (loc == null || loc.isEmpty()) throw new IOException("重定向地址为空");
                        target = new URL(new URL(target), loc).toString();
                        continue;
                    }
                    break;
                }
                if (conn == null) throw new IOException("重定向次数过多");
                base = target;
                if (code == 416 && written > 0) {
                    conn.disconnect();
                    conn = null;
                    if (expected > 0 && written >= expected) break;
                    throw new IOException("HTTP 416");
                }
                if (code != 200 && code != 206) {
                    String detail = readErrorSnippet(conn);
                    conn.disconnect();
                    conn = null;
                    throw new IOException("HTTP " + code + (detail.isEmpty() ? "" : "：" + detail));
                }
                // 总长度：200 直接看 Content-Length；206 看 Content-Range 的 total
                if (code == 206) {
                    long total = parseContentRangeTotal(conn.getHeaderField("Content-Range"));
                    if (total > 0) expected = total;
                } else if (written == 0) {
                    expected = parseLong(conn.getHeaderField("Content-Length"), -1);
                }
                InputStream in = conn.getInputStream();
                try {
                    byte[] buf = new byte[8192];
                    // 服务器无视 Range 返回 200 时，跳过已写入的字节继续追加
                    long skip = (code == 200 && written > 0) ? written : 0;
                    while (skip > 0) {
                        int n = in.read(buf, 0, (int) Math.min(buf.length, skip));
                        if (n <= 0) break;
                        skip -= n;
                    }
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        written += n;
                    }
                } finally {
                    try { in.close(); } catch (Exception ignore) { }
                    try { conn.disconnect(); } catch (Exception ignore) { }
                    conn = null;
                }
                if (expected <= 0 || written >= expected) break; // 无长度信息或已收齐
                last = new IOException("连接提前结束（已下载 " + written + "/" + expected + " 字节）");
            } catch (IOException e) {
                last = e;
                // HTTP 4xx 之类的硬错误不浪费时间重试
                String m = e.getMessage();
                boolean hard = m != null && m.startsWith("HTTP ") && !m.startsWith("HTTP 5")
                        && !m.startsWith("HTTP 429");
                if (hard) throw e;
            } finally {
                if (conn != null) {
                    try { conn.disconnect(); } catch (Exception ignore) { }
                }
            }
        }
        if (expected > 0 && written < expected) {
            throw last != null ? last : new IOException("下载不完整（" + written + "/" + expected + "）");
        }
        try { out.close(); } catch (Exception ignore) { }
        return written;
    }

    /** 构造带统一 UA 的连接；B站 CDN 自动补 Referer；不自动跟随跳转 */
    public static HttpURLConnection open(String url) throws IOException {
        return openFor(url, BilibiliClient.isBilibiliCdn(url));
    }

    private static HttpURLConnection openFor(String url, boolean biliHeaders) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", UA);
        // B站 CDN（含跳转后的镜像域名）校验 Referer，补上浏览器同款请求头
        if (biliHeaders) {
            conn.setRequestProperty("Referer", "https://www.bilibili.com/");
            conn.setRequestProperty("Origin", "https://www.bilibili.com");
        }
        conn.setInstanceFollowRedirects(false); // 手动跟随，兼容旧版本
        return conn;
    }

    private static String readErrorSnippet(HttpURLConnection conn) {
        try {
            InputStream es = conn.getErrorStream();
            if (es == null) return "";
            try {
                byte[] buf = new byte[256];
                int n = es.read(buf);
                if (n <= 0) return "";
                String s = new String(buf, 0, n, "UTF-8").replace('\n', ' ').replace('\r', ' ').trim();
                return s.length() > 120 ? s.substring(0, 120) + "…" : s;
            } finally {
                es.close();
            }
        } catch (Exception e) {
            return "";
        }
    }

    private static long parseLong(String v, long def) {
        if (v == null) return def;
        try {
            return Long.parseLong(v.trim());
        } catch (Exception e) {
            return def;
        }
    }

    /** "bytes 0-1/7302192" -> 7302192 */
    private static long parseContentRangeTotal(String cr) {
        if (cr == null) return -1;
        int slash = cr.lastIndexOf('/');
        if (slash < 0) return -1;
        String t = cr.substring(slash + 1).trim();
        if ("*".equals(t)) return -1;
        return parseLong(t, -1);
    }

    private static void sleepQuietly(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignore) { Thread.currentThread().interrupt(); }
    }

    private static final String[] DURATION_KEYS =
            {"duration", "time", "interval", "length", "dt", "timelen", "songDuration"};

    /**
     * 尽力从接口条目里取时长（毫秒）。
     * 不同源字段名不统一，值也可能是毫秒、秒或 "mm:ss"；解析不出或明显不合理则返回 0。
     */
    public static long parseDurationMs(JsonObject o) {
        if (o == null) return 0;
        for (String k : DURATION_KEYS) {
            if (!o.has(k) || o.get(k).isJsonNull() || !o.get(k).isJsonPrimitive()) continue;
            long ms = toDurationMs(o.get(k).getAsString());
            if (ms > 0) return ms;
        }
        return 0;
    }

    /** 毫秒/秒数字或 "mm:ss"（hh:mm:ss）字符串 -> 毫秒；不合理（<5s 或 >6h）返回 0 */
    public static long toDurationMs(String raw) {
        if (raw == null) return 0;
        String v = raw.trim();
        if (v.isEmpty()) return 0;
        try {
            long ms;
            if (v.contains(":")) {
                String[] parts = v.split(":");
                long sec = 0;
                for (String p : parts) sec = sec * 60 + Long.parseLong(p.trim());
                ms = sec * 1000;
            } else {
                double num = Double.parseDouble(v);
                // 数值偏小按秒处理（正常歌曲不会只有几百毫秒）
                ms = (long) (num < 10000 ? num * 1000 : num);
            }
            return (ms >= 5000 && ms <= 6L * 3600 * 1000) ? ms : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}

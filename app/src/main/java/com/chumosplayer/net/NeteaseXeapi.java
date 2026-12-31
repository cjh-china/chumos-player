package com.chumosplayer.net;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 网易云 xeapi（新版安卓客户端协议）—— eapi 失效时的兜底通道。
 *
 * 移植自 cria（alpaca-herd/cria，crates.io cria-api）与 NeteaseCloudMusicApi Enhanced 的 xeapi 实现：
 * 1. 公钥注册：POST https://interface.music.163.com/api/bsr/sk/get
 *    表单带 appVersion=9.5.61 / deviceId / nonce / signature（HMAC-SHA256(timestamp+nonce)）等；
 *    回包 encryptedData 用静态 AES-256-ECB 密钥解开得到 {version, publicKey, sk}，并校验回包签名。
 * 2. 请求加密：
 *    - plaintext = JSON({content: 排序后的表单串, queryString: "e_r=true"})
 *    - C = AES(动态密钥, midTransform(AES(静态密钥, plaintext)))
 *    - S = X25519 临时公钥(32) || GCM nonce(12) || AES-128-GCM(动态密钥 base64 | android | sk) || tag(16)
 *    - R = AES(静态密钥, "version|sessionId")
 *    服务端若在响应头下发 x-encr-ssid / x-encr-sskey，后续请求复用该会话动态密钥。
 * 3. 回包：AES-128-ECB(eapi 密钥) 解密，gzip 魔数开头再解压。
 *
 * X25519 / Base64 全部用纯 Java 实现，不依赖 Android API 版本与系统 Provider。
 */
final class NeteaseXeapi {

    private static final String API_DOMAIN = "https://interface.music.163.com";
    private static final String XEAPI_DOMAIN = "https://interface3.music.163.com";
    private static final String UA_ANDROID =
            "NeteaseMusic/9.5.61.260802021928(9005061);Dalvik/2.1.0 (Linux; U; Android 12; HBN-AL00 Build/cd737a2.0)";
    private static final String APPVER = "9.1.65";
    private static final String OSVER = "16";
    private static final String REGISTER_APPVER = "9.5.61";
    /** xeapi 静态 AES-256-ECB 密钥（上游 xeapiStaticKey） */
    private static final byte[] STATIC_KEY = hex("ab1d5a430f6bb04a3f01e81ddd72bd916d5ce591248ac128714806d7f8fb1b84");
    /** 注册签名 HMAC 密钥：直接用这段 base64 文本的字节作 key */
    private static final String SIGN_KEY = "mUHCwVNWJbunMqAHf5MImuirT6plvs6VSFW62MGHstFQxhBGdEoIhLItH3djc4+FB/OKty3+lL2rGeoFBpVe5g==";
    private static final byte[] EAPI_KEY = "e82ckenh8dichen8".getBytes(StandardCharsets.UTF_8);

    private static final Gson GSON = new Gson();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Object LOCK = new Object();

    /** 每个进程生成一个 52 位十六进制设备号（api-enhanced generateDeviceId 格式） */
    private static final String DEVICE_ID = genDeviceId();

    private static final class KeyState {
        final byte[] publicKey;
        final String version;
        final String sk;

        KeyState(byte[] publicKey, String version, String sk) {
            this.publicKey = publicKey;
            this.version = version;
            this.sk = sk;
        }
    }

    private static volatile KeyState keyState;
    private static String sessionId = "";
    private static String sessionKey = "";

    private NeteaseXeapi() {}

    /**
     * 向 xeapi 网关发送请求，返回解密后的 JSON 文本。
     *
     * @param uri      接口路径，如 /api/song/enhance/player/url/v1
     * @param dataJson 请求参数 JSON，如 {"ids":"[123]","level":"exhigh","encodeType":"mp3"}
     */
    static String call(String uri, String dataJson) throws IOException {
        if (uri == null || !uri.startsWith("/api/")) throw new IOException("xeapi 接口路径非法");
        synchronized (LOCK) {
            IOException last = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    return doCall(uri, dataJson);
                } catch (IOException e) {
                    last = e;
                    // 公钥/会话可能过期：清掉状态重试一次
                    if (attempt == 0) {
                        keyState = null;
                        sessionId = "";
                        sessionKey = "";
                    }
                }
            }
            throw last != null ? last : new IOException("xeapi 请求失败");
        }
    }

    private static String doCall(String uri, String dataJson) throws IOException {
        ensureKey();
        KeyState ks = keyState;
        String useSessionKey = sessionKey;
        String useSessionId = sessionId;
        byte[] dynamicKey;
        if (useSessionKey != null && (useSessionKey.length() == 16
                || useSessionKey.length() == 24 || useSessionKey.length() == 32)) {
            dynamicKey = useSessionKey.getBytes(StandardCharsets.UTF_8);
            useSessionId = useSessionId == null ? "" : useSessionId;
        } else {
            dynamicKey = randomBytes(16);
            useSessionId = "";
        }

        String plaintext = buildPlaintext(dataJson);
        byte[] inner = aesEcbEncrypt(STATIC_KEY, plaintext.getBytes(StandardCharsets.UTF_8));
        byte[] c = aesEcbEncrypt(dynamicKey, midTransform(inner, randomBytes(16)));
        byte[] s = encryptS(dynamicKey, ks);
        byte[] r = aesEcbEncrypt(STATIC_KEY,
                (ks.version + "|" + useSessionId).getBytes(StandardCharsets.UTF_8));

        String form = "C=" + enc(base64(c, true, false))
                + "&S=" + enc(base64(s, false, true))
                + "&R=" + enc(base64(r, false, true));

        String buildver = String.valueOf(System.currentTimeMillis() / 1000L);
        HttpURLConnection conn = (HttpURLConnection) new URL(
                XEAPI_DOMAIN + "/xeapi" + uri.substring(4)).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", UA_ANDROID);
            conn.setRequestProperty("X-Client-Enc-State", "ENCRYPTED");
            conn.setRequestProperty("x-aeapi", "true");
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=utf-8");
            conn.setRequestProperty("x-deviceid", DEVICE_ID);
            conn.setRequestProperty("x-os", "android");
            conn.setRequestProperty("x-osver", OSVER);
            conn.setRequestProperty("x-appver", APPVER);
            conn.setRequestProperty("x-sdeviceid", DEVICE_ID);
            conn.setRequestProperty("x-buildver", buildver);
            conn.setRequestProperty("Cookie", "os=android; osver=" + OSVER + "; appver=" + APPVER
                    + "; buildver=" + buildver + "; deviceId=" + DEVICE_ID
                    + "; sDeviceId=" + DEVICE_ID);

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
            byte[] raw = readAll(in);
            String ssid = conn.getHeaderField("x-encr-ssid");
            String sskey = conn.getHeaderField("x-encr-sskey");
            if (code < 200 || code >= 300) {
                throw new IOException("xeapi HTTP " + code);
            }
            String json = decodeResponse(raw);
            if (ssid != null && !ssid.isEmpty() && sskey != null && !sskey.isEmpty()) {
                sessionId = ssid;
                sessionKey = sskey;
            }
            return json;
        } finally {
            conn.disconnect();
        }
    }

    // ---- 公钥注册 ----

    private static void ensureKey() throws IOException {
        if (keyState != null) return;
        String nonce = randomDigits(16);
        String timestamp = String.valueOf(System.currentTimeMillis());
        String signature = sign(timestamp, nonce);
        String form = "appVersion=" + enc(REGISTER_APPVER)
                + "&currentKeyVersion=&deviceId=" + enc(DEVICE_ID)
                + "&nonce=" + nonce
                + "&os=android&requestType=active"
                + "&signature=" + enc(signature)
                + "&t1=&t2=&timestamp=" + timestamp + "&uid=";

        HttpURLConnection conn = (HttpURLConnection) new URL(
                API_DOMAIN + "/api/bsr/sk/get").openConnection();
        String text;
        try {
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", UA_ANDROID);
            conn.setRequestProperty("Referer", "https://music.163.com/");
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            conn.setRequestProperty("Cookie", "deviceId=" + enc(DEVICE_ID));
            byte[] body = form.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(body.length);
            OutputStream os = conn.getOutputStream();
            try {
                os.write(body);
            } finally {
                os.close();
            }
            int code = conn.getResponseCode();
            byte[] raw = readAll(code >= 200 && code < 400
                    ? conn.getInputStream() : conn.getErrorStream());
            if (code < 200 || code >= 300) throw new IOException("xeapi 公钥注册 HTTP " + code);
            text = new String(raw, StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }

        JsonObject root = GSON.fromJson(text, JsonObject.class);
        if (root == null) throw new IOException("xeapi 公钥注册返回为空");
        int code = optInt(root, "code");
        if (code != 200) throw new IOException("xeapi 公钥注册失败 code=" + code);
        if (!root.has("data") || !root.get("data").isJsonObject()) {
            throw new IOException("xeapi 公钥注册缺少 data");
        }
        JsonObject data = root.getAsJsonObject("data");
        String encrypted = optStr(data, "encryptedData");
        String respSig = optStr(data, "signature");
        String respTs = optStr(data, "timestamp");
        if (encrypted.isEmpty()) throw new IOException("xeapi 公钥注册缺少 encryptedData");
        if (!sign(respTs, nonce).equals(respSig)) {
            throw new IOException("xeapi 公钥回包签名校验失败");
        }
        byte[] plain = aesEcbDecrypt(STATIC_KEY, b64Decode(encrypted));
        JsonObject state = GSON.fromJson(new String(plain, StandardCharsets.UTF_8), JsonObject.class);
        if (state == null) throw new IOException("xeapi 公钥内容解析失败");
        byte[] pub = b64Decode(optStr(state, "publicKey"));
        if (pub.length != 32) throw new IOException("xeapi 公钥长度异常");
        String version = optStr(state, "version");
        String sk = optStr(state, "sk");
        if (sk.isEmpty()) throw new IOException("xeapi 公钥缺少 sk");
        keyState = new KeyState(pub, version, sk);
    }

    // ---- 明文与加密 ----

    /** 上游 buildXeapiPlaintext：表单体放 content，固定追加 e_r=true */
    private static String buildPlaintext(String dataJson) {
        JsonObject obj = GSON.fromJson(dataJson, JsonObject.class);
        TreeMap<String, String> sorted = new TreeMap<>();
        if (obj != null) {
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                if ("e_r".equals(e.getKey())) continue;
                JsonElement v = e.getValue();
                String val;
                if (v == null || v.isJsonNull()) val = "";
                else if (v.isJsonPrimitive()) val = v.getAsString();
                else val = v.toString();
                sorted.put(e.getKey(), val);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        JsonObject fields = new JsonObject();
        if (sb.length() > 0) fields.addProperty("content", sb.toString());
        fields.addProperty("queryString", "e_r=true");
        return fields.toString();
    }

    /** C 段的中间变换：随机 16 字节掩码异或密文并循环左移，掩码前置 */
    private static byte[] midTransform(byte[] ciphertext, byte[] mask) {
        byte[] xored = new byte[ciphertext.length];
        for (int i = 0; i < ciphertext.length; i++) {
            xored[i] = (byte) (ciphertext[i] ^ mask[i & 0x0f]);
        }
        int rot = xored.length == 0 ? 0 : (mask[0] & 0x0f) % xored.length;
        byte[] out = new byte[16 + xored.length];
        System.arraycopy(mask, 0, out, 0, 16);
        System.arraycopy(xored, rot, out, 16, xored.length - rot);
        System.arraycopy(xored, 0, out, 16 + xored.length - rot, rot);
        return out;
    }

    /** S 段：临时 X25519 公钥(32) ‖ nonce(12) ‖ AES-128-GCM(动态密钥base64|android|sk) ‖ tag(16) */
    private static byte[] encryptS(byte[] dynamicKey, KeyState ks) throws IOException {
        byte[] ephemeralPriv = randomBytes(32);
        byte[] ephemeralPub = x25519(ephemeralPriv, basePoint());
        byte[] shared = x25519(ephemeralPriv, ks.publicKey);
        byte[] aesKey = deriveAesKey(shared, ephemeralPub);
        byte[] iv = randomBytes(12);
        String plain = base64(dynamicKey, false, true) + "|android|" + ks.sk;
        try {
            Cipher gcm = Cipher.getInstance("AES/GCM/NoPadding");
            gcm.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"),
                    new GCMParameterSpec(128, iv));
            byte[] sealed = gcm.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[32 + 12 + sealed.length];
            System.arraycopy(ephemeralPub, 0, out, 0, 32);
            System.arraycopy(iv, 0, out, 32, 12);
            System.arraycopy(sealed, 0, out, 44, sealed.length);
            return out;
        } catch (Exception e) {
            throw new IOException("xeapi AES-GCM 加密失败：" + e.getMessage());
        }
    }

    /** HKDF-SHA256（全零 salt）取前 16 字节作 AES-128-GCM 密钥 */
    private static byte[] deriveAesKey(byte[] sharedSecret, byte[] ephemeralPub) throws IOException {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
            byte[] prk = mac.doFinal(sharedSecret == null || sharedSecret.length == 0
                    ? new byte[32] : sharedSecret);
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            mac.update(ephemeralPub);
            mac.update((byte) 1);
            byte[] okm = mac.doFinal();
            return Arrays.copyOf(okm, 16);
        } catch (Exception e) {
            throw new IOException("xeapi 派生密钥失败：" + e.getMessage());
        }
    }

    // ---- 响应解密 ----

    private static String decodeResponse(byte[] raw) throws IOException {
        try {
            byte[] plain = aesEcbDecrypt(EAPI_KEY, raw);
            if (plain.length >= 2 && (plain[0] & 0xff) == 0x1f && (plain[1] & 0xff) == 0x8b) {
                plain = gunzip(plain);
            }
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            // 某些错误响应可能没有加密，原文就是 JSON
            String txt = new String(raw, StandardCharsets.UTF_8).trim();
            if (txt.startsWith("{")) return txt;
            throw new IOException("xeapi 回包解析失败：" + e.getMessage());
        }
    }

    private static byte[] gunzip(byte[] data) throws IOException {
        GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(data));
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = gz.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            gz.close();
        }
    }

    // ---- 基础密码学 ----

    /** xeapi 签名：HMAC-SHA256(timestamp + nonce)，输出标准 base64 */
    static String sign(String timestamp, String nonce) throws IOException {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SIGN_KEY.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + nonce).getBytes(StandardCharsets.UTF_8));
            return base64(mac.doFinal(), false, true);
        } catch (Exception e) {
            throw new IOException("xeapi 签名失败：" + e.getMessage());
        }
    }

    /** 按密钥长度自动选择 AES-128/192/256-ECB（PKCS#5/PKCS#7 填充） */
    private static byte[] aesEcbEncrypt(byte[] key, byte[] plain) throws IOException {
        try {
            Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            return c.doFinal(plain);
        } catch (Exception e) {
            throw new IOException("xeapi AES 加密失败：" + e.getMessage());
        }
    }

    private static byte[] aesEcbDecrypt(byte[] key, byte[] cipherText) throws IOException {
        try {
            Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
            return c.doFinal(cipherText);
        } catch (Exception e) {
            throw new IOException("xeapi AES 解密失败：" + e.getMessage());
        }
    }

    /**
     * X25519（RFC 7748 Montgomery ladder）纯 Java 实现。
     * scalar 会自动 clamp，u 的最高位会被屏蔽；返回 32 字节小端结果。
     */
    static byte[] x25519(byte[] scalar, byte[] uBytes) {
        if (scalar == null || scalar.length < 32 || uBytes == null || uBytes.length < 32) {
            throw new IllegalArgumentException("X25519 输入长度必须为 32 字节");
        }
        byte[] k = Arrays.copyOf(scalar, 32);
        k[0] &= (byte) 248;
        k[31] &= 127;
        k[31] |= 64;
        byte[] ub = Arrays.copyOf(uBytes, 32);
        ub[31] &= 127;

        BigInteger p = P;
        BigInteger x1 = fromLittleEndian(ub).mod(p);
        BigInteger x2 = BigInteger.ONE;
        BigInteger z2 = BigInteger.ZERO;
        BigInteger x3 = x1;
        BigInteger z3 = BigInteger.ONE;
        int swap = 0;
        for (int t = 254; t >= 0; t--) {
            int kt = (k[t >> 3] >> (t & 7)) & 1;
            swap ^= kt;
            if (swap != 0) {
                BigInteger tmp = x2; x2 = x3; x3 = tmp;
                tmp = z2; z2 = z3; z3 = tmp;
            }
            swap = kt;
            BigInteger a = x2.add(z2).mod(p);
            BigInteger aa = a.multiply(a).mod(p);
            BigInteger b = x2.subtract(z2).mod(p);
            BigInteger bb = b.multiply(b).mod(p);
            BigInteger e = aa.subtract(bb).mod(p);
            BigInteger c = x3.add(z3).mod(p);
            BigInteger d = x3.subtract(z3).mod(p);
            BigInteger da = d.multiply(a).mod(p);
            BigInteger cb = c.multiply(b).mod(p);
            BigInteger sum = da.add(cb).mod(p);
            BigInteger diff = da.subtract(cb).mod(p);
            x3 = sum.multiply(sum).mod(p);
            z3 = x1.multiply(diff.multiply(diff).mod(p)).mod(p);
            x2 = aa.multiply(bb).mod(p);
            z2 = e.multiply(aa.add(A24.multiply(e)).mod(p)).mod(p);
        }
        if (swap != 0) {
            BigInteger tmp = x2; x2 = x3; x3 = tmp;
            tmp = z2; z2 = z3; z3 = tmp;
        }
        BigInteger res = x2.multiply(z2.modPow(p.subtract(BigInteger.TWO), p)).mod(p);
        return toLittleEndian32(res);
    }

    private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger A24 = BigInteger.valueOf(121665);

    private static byte[] basePoint() {
        byte[] b = new byte[32];
        b[0] = 9;
        return b;
    }

    private static BigInteger fromLittleEndian(byte[] b) {
        byte[] rev = new byte[b.length];
        for (int i = 0; i < b.length; i++) rev[i] = b[b.length - 1 - i];
        return new BigInteger(1, rev);
    }

    private static byte[] toLittleEndian32(BigInteger v) {
        byte[] be = v.toByteArray();
        byte[] out = new byte[32];
        for (int i = 0; i < 32; i++) {
            int src = be.length - 1 - i;
            out[i] = src >= 0 ? be[src] : 0;
        }
        return out;
    }

    // ---- Base64（纯 Java，兼容 Android 5.0 与 JVM 测试） ----

    private static final char[] B64 =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
    private static final char[] B64_URL =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();

    static String base64(byte[] data, boolean urlSafe, boolean pad) {
        char[] tbl = urlSafe ? B64_URL : B64;
        int len = data == null ? 0 : data.length;
        StringBuilder sb = new StringBuilder((len + 2) / 3 * 4);
        for (int i = 0; i < len; i += 3) {
            int b0 = data[i] & 0xff;
            int b1 = i + 1 < len ? data[i + 1] & 0xff : 0;
            int b2 = i + 2 < len ? data[i + 2] & 0xff : 0;
            sb.append(tbl[b0 >> 2]);
            sb.append(tbl[((b0 & 3) << 4) | (b1 >> 4)]);
            if (i + 1 < len) sb.append(tbl[((b1 & 15) << 2) | (b2 >> 6)]);
            else if (pad) sb.append('=');
            if (i + 2 < len) sb.append(tbl[b2 & 63]);
            else if (pad) sb.append('=');
        }
        return sb.toString();
    }

    static byte[] b64Decode(String s) throws IOException {
        if (s == null) return new byte[0];
        int[] map = new int[128];
        Arrays.fill(map, -1);
        for (int i = 0; i < 64; i++) map[B64[i]] = i;
        map['-'] = 62;
        map['_'] = 63;
        byte[] out = new byte[s.length() * 3 / 4 + 3];
        int len = 0, acc = 0, bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '=' || ch == '\n' || ch == '\r' || ch == ' ' || ch == '\t') continue;
            int v = ch < 128 ? map[ch] : -1;
            if (v < 0) throw new IOException("非法 base64 字符");
            acc = (acc << 6) | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out[len++] = (byte) ((acc >> bits) & 0xff);
            }
        }
        return Arrays.copyOf(out, len);
    }

    // ---- 小工具 ----

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    private static String randomDigits(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append((char) ('0' + RANDOM.nextInt(10)));
        return sb.toString();
    }

    private static String genDeviceId() {
        char[] hex = "0123456789ABCDEF".toCharArray();
        char[] out = new char[52];
        for (int i = 0; i < out.length; i++) out[i] = hex[RANDOM.nextInt(16)];
        return new String(out);
    }

    private static byte[] hex(String s) {
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }

    private static String optStr(JsonObject o, String key) {
        if (o == null || !o.has(key)) return "";
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) return "";
        try {
            return e.getAsString();
        } catch (Exception ex) {
            return "";
        }
    }

    private static int optInt(JsonObject o, String key) {
        if (o == null || !o.has(key)) return 0;
        try {
            return o.get(key).getAsInt();
        } catch (Exception e) {
            return 0;
        }
    }
}

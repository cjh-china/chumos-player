package com.chumosplayer.util;

import java.io.File;
import java.util.Iterator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ReplayGain 标签读取（移植自 APlayer 的 ReplayGainController / ReplayGain 模型）。
 * 读取标准 REPLAYGAIN_TRACK_GAIN / ALBUM_GAIN / TRACK_PEAK / ALBUM_PEAK 标签
 * （ID3v2 TXXX、Vorbis Comment、APE 标签），用于播放时按增益调整音量。
 */
public final class ReplayGainReader {

    private static final Pattern GAIN_PATTERN =
            Pattern.compile("([-+]?\\d+(?:\\.\\d+)?)\\s*(?:dB)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern PEAK_PATTERN =
            Pattern.compile("([-+]?\\d+(?:\\.\\d+)?)");

    private ReplayGainReader() {}

    public static final class Gain {
        public Float trackGainDb;
        public Float albumGainDb;
        public Float trackPeak;
        public Float albumPeak;

        public boolean hasGain() {
            return trackGainDb != null || albumGainDb != null;
        }

        /** 按模式（单曲 / 专辑）与预放大、峰值保护计算线性增益倍数 */
        public float factor(int mode, int preampDb, boolean peakProtection) {
            boolean album = mode == SettingsManager.RG_ALBUM
                    || (mode == SettingsManager.RG_TRACK && trackGainDb == null && albumGainDb != null);
            Float g = album ? albumGainDb : trackGainDb;
            if (g == null) return 1f;
            Float peak = album ? albumPeak : trackPeak;
            double db = g + preampDb;
            float f = (float) Math.pow(10.0, db / 20.0);
            if (peakProtection && peak != null && peak > 0f && f * peak > 1f) {
                f = 1f / peak;
            }
            if (f < 0.05f) f = 0.05f;
            if (f > 4f) f = 4f;
            return f;
        }
    }

    /** 读取本地音频文件的 ReplayGain；读取失败或无标签返回 null */
    public static Gain read(File file) {
        if (file == null || !file.exists()) return null;
        try {
            org.jaudiotagger.audio.AudioFile af =
                    org.jaudiotagger.audio.AudioFileIO.read(file);
            if (af == null) return null;
            org.jaudiotagger.tag.Tag tag = af.getTag();
            if (tag == null) return null;
            Gain g = new Gain();
            tryDirect(tag, g);
            Iterator<org.jaudiotagger.tag.TagField> it = tag.getFields();
            while (it != null && it.hasNext()) {
                org.jaudiotagger.tag.TagField f = it.next();
                if (f == null) continue;
                String id = f.getId();
                String text = null;
                try { text = f.toString(); } catch (Exception ignore) { }
                String blob = upper(id) + "|" + upper(text);
                if (!blob.contains("REPLAYGAIN")) continue;
                if (g.trackGainDb == null) g.trackGainDb = pickGain(id, text, "REPLAYGAIN_TRACK_GAIN");
                if (g.albumGainDb == null) g.albumGainDb = pickGain(id, text, "REPLAYGAIN_ALBUM_GAIN");
                if (g.trackPeak == null) g.trackPeak = pickPeak(id, text, "REPLAYGAIN_TRACK_PEAK");
                if (g.albumPeak == null) g.albumPeak = pickPeak(id, text, "REPLAYGAIN_ALBUM_PEAK");
            }
            return g.hasGain() ? g : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static void tryDirect(org.jaudiotagger.tag.Tag tag, Gain g) {
        try {
            if (g.trackGainDb == null) g.trackGainDb = parseGain(tag.getFirst("REPLAYGAIN_TRACK_GAIN"));
        } catch (Exception ignore) { }
        try {
            if (g.albumGainDb == null) g.albumGainDb = parseGain(tag.getFirst("REPLAYGAIN_ALBUM_GAIN"));
        } catch (Exception ignore) { }
        try {
            if (g.trackPeak == null) g.trackPeak = parsePeak(tag.getFirst("REPLAYGAIN_TRACK_PEAK"));
        } catch (Exception ignore) { }
        try {
            if (g.albumPeak == null) g.albumPeak = parsePeak(tag.getFirst("REPLAYGAIN_ALBUM_PEAK"));
        } catch (Exception ignore) { }
    }

    private static String upper(String s) {
        return s == null ? "" : s.toUpperCase(java.util.Locale.ROOT);
    }

    private static Float pickGain(String id, String text, String key) {
        String uId = upper(id), uText = upper(text);
        if (uId.contains(key)) {
            Float v = parseGain(extractValue(uId, key));
            if (v != null) return v;
        }
        if (uText.contains(key)) {
            Float v = parseGain(extractValue(uText, key));
            if (v != null) return v;
        }
        return null;
    }

    private static Float pickPeak(String id, String text, String key) {
        String uId = upper(id), uText = upper(text);
        if (uId.contains(key)) {
            Float v = parsePeak(extractValue(uId, key));
            if (v != null) return v;
        }
        if (uText.contains(key)) {
            Float v = parsePeak(extractValue(uText, key));
            if (v != null) return v;
        }
        return null;
    }

    /** 从 "…REPLAYGAIN_TRACK_GAIN… -7.5 dB" 里取 key 之后的内容 */
    private static String extractValue(String s, String key) {
        int i = s.indexOf(key);
        if (i < 0) return s;
        String rest = s.substring(i + key.length());
        // 去掉可能的分隔符（= : | 等），保留数字与正负号
        return rest;
    }

    private static Float parseGain(String s) {
        if (s == null) return null;
        Matcher m = GAIN_PATTERN.matcher(s);
        if (m.find()) {
            try { return Float.parseFloat(m.group(1)); } catch (Exception ignore) { }
        }
        return null;
    }

    private static Float parsePeak(String s) {
        if (s == null) return null;
        Matcher m = PEAK_PATTERN.matcher(s);
        if (m.find()) {
            try { return Float.parseFloat(m.group(1)); } catch (Exception ignore) { }
        }
        return null;
    }
}

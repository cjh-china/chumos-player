package com.chumosplayer.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** LRC 歌词解析：把带 [mm:ss.xx] 时间标签的文本解析为按时间升序的歌词行 */
public final class LrcParser {

    private LrcParser() {}

    /** 一行歌词：时间（毫秒）+ 文本（可能为空，表示间奏） */
    public static class Line implements Comparable<Line> {
        public final long timeMs;
        public final String text;
        /** 逐字歌词（增强型 LRC，形如 <00:12.50>词）；普通歌词为空列表 */
        public final List<Word> words;

        public Line(long timeMs, String text) {
            this(timeMs, text, null);
        }

        public Line(long timeMs, String text, List<Word> words) {
            this.timeMs = timeMs;
            this.text = text;
            this.words = words == null ? Collections.<Word>emptyList() : words;
        }

        /** 是否带逐字时间（可用于逐字高亮） */
        public boolean hasWords() {
            return !words.isEmpty();
        }

        @Override
        public int compareTo(Line o) {
            return Long.compare(timeMs, o.timeMs);
        }
    }

    /** 逐字歌词里的一个词 */
    public static class Word {
        public final long startMs;
        public final String text;

        public Word(long startMs, String text) {
            this.startMs = startMs;
            this.text = text;
        }
    }

    /** 匹配 [mm:ss]、[mm:ss.xx]、[mm:ss:xx]、[mm:ss,xx] 形式的时间标签 */
    private static final Pattern TIME_TAG =
            Pattern.compile("\\[(\\d{1,2}):(\\d{1,2})(?:[.:,](\\d{1,3}))?\\]");

    /** 匹配增强型 LRC 的逐字标签 <mm:ss.xx> / <mm:ss,xx> / <mm:ss> */
    private static final Pattern WORD_TAG =
            Pattern.compile("<(\\d{1,3}):(\\d{1,2})(?:[.:,](\\d{1,3}))?>");

    /** 整首歌词格式化上限（媒体会话元数据太大可能被系统截断/拒绝） */
    public static final int MAX_WHOLE_LRC_LENGTH = 64 * 1024;

    /**
     * 解析 LRC 文本，返回按时间升序的歌词行；无时间标签的行被忽略。
     * 支持行首 BOM、全局 [offset:±ms] 标签（正值让歌词提前，与 APlayer 一致）。
     */
    public static List<Line> parse(String lrc) {
        List<Line> lines = new ArrayList<>();
        if (lrc == null || lrc.isEmpty()) return lines;
        if (lrc.charAt(0) == '\uFEFF') lrc = lrc.substring(1);
        long offset = 0L;
        for (String raw : lrc.split("\\r?\\n")) {
            if (raw.indexOf('\uFEFF') >= 0) raw = raw.replace("\uFEFF", "");
            if (raw.trim().isEmpty()) continue;
            String trimmed = raw.trim();
            // [offset:±ms] 全局时间偏移
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                String tag = trimmed.substring(1, trimmed.length() - 1).trim();
                if (tag.toLowerCase(java.util.Locale.ROOT).startsWith("offset:")) {
                    try {
                        offset = Long.parseLong(tag.substring(7).trim());
                    } catch (Exception ignore) { }
                    continue;
                }
            }
            Matcher m = TIME_TAG.matcher(raw);
            List<Long> times = new ArrayList<>();
            int lastEnd = 0;
            while (m.find()) {
                long t = toMs(m.group(1), m.group(2), m.group(3)) - offset;
                times.add(Math.max(0L, t));
                lastEnd = m.end();
            }
            if (times.isEmpty()) continue;
            String body = raw.substring(lastEnd);
            for (long t : times) {
                List<Word> words = parseWords(body, t);
                String text = stripWordTags(body);
                lines.add(new Line(t, words.isEmpty() ? text : joinWords(words), words));
            }
        }
        Collections.sort(lines);
        return lines;
    }

    /**
     * 把解析后的歌词重新格式化为整首 LRC 文本（供车机/蓝牙媒体会话读取）。
     * offsetMs 正值表示让歌词提前（行时间 = 原时间 - offsetMs）。
     */
    public static String format(List<Line> lines, long offsetMs, int maxLength) {
        if (lines == null || lines.isEmpty() || maxLength <= 0) return null;
        StringBuilder sb = new StringBuilder();
        for (Line line : lines) {
            if (line == null) continue;
            String text = line.text == null ? "" : line.text.replace('\r', ' ').replace('\n', ' ').trim();
            if (text.isEmpty()) continue;
            long t = Math.max(0L, line.timeMs - offsetMs);
            String tag = String.format(java.util.Locale.ROOT, "[%02d:%02d.%02d]",
                    t / 60000, (t / 1000) % 60, (t % 1000) / 10);
            int need = tag.length() + text.length() + (sb.length() > 0 ? 1 : 0);
            if (sb.length() + need > maxLength) break;
            if (sb.length() > 0) sb.append('\n');
            sb.append(tag).append(text);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** 解析一行里的逐字标签：标签之间的文字归上一个标签的时间点 */
    private static List<Word> parseWords(String body, long lineTime) {
        List<Word> words = new ArrayList<>();
        Matcher m = WORD_TAG.matcher(body);
        int lastEnd = 0;
        long lastTime = -1;
        while (m.find()) {
            if (lastTime >= 0) {
                String seg = body.substring(lastEnd, m.start());
                if (!seg.isEmpty()) words.add(new Word(lastTime, seg));
            } else {
                // 第一个逐字标签之前的前缀，归到整行开始时间
                String prefix = body.substring(0, m.start());
                if (!prefix.trim().isEmpty()) words.add(new Word(lineTime, prefix));
            }
            long tagTime = toMs(m.group(1), m.group(2), m.group(3));
            // 同一行内时间必须单调不减，脏数据不把高亮时间拉回过去
            if (tagTime < lastTime) tagTime = lastTime;
            lastTime = tagTime;
            lastEnd = m.end();
        }
        if (lastTime >= 0) {
            String seg = body.substring(lastEnd);
            if (!seg.isEmpty()) words.add(new Word(lastTime, seg));
        }
        return words;
    }

    /** 去掉逐字标签，得到可直接显示的整行文本 */
    private static String stripWordTags(String body) {
        return WORD_TAG.matcher(body).replaceAll("").trim();
    }

    private static String joinWords(List<Word> words) {
        StringBuilder sb = new StringBuilder();
        for (Word w : words) sb.append(w.text);
        return sb.toString().trim();
    }

    /** 分段时间（毫秒）；frac 可为 1~3 位（0.1s / 0.01s / 1ms） */
    private static long toMs(String min, String sec, String frac) {
        long m = Long.parseLong(min);
        long s = Long.parseLong(sec);
        long ms = 0;
        if (frac != null && !frac.isEmpty()) {
            ms = Long.parseLong(frac);
            if (frac.length() == 1) ms *= 100;
            else if (frac.length() == 2) ms *= 10;
        }
        return m * 60000 + s * 1000 + ms;
    }
}

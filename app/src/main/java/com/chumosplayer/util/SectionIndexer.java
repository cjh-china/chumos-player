package com.chumosplayer.util;

import android.icu.text.AlphabeticIndex;
import android.os.Build;

import java.text.Collator;
import java.util.Locale;

/**
 * 列表首字母分组（移植自 APlayer 的 SectionIndexer）：
 * API 24+ 用 ICU AlphabeticIndex 得到中文/拼音的字母分组，低版本退化为首字母 A-Z / #；
 * 排序用 Collator（中文按拼音），保证列表顺序与索引字母一致。
 */
public final class SectionIndexer {

    public static final String[] LABELS = {
            "#", "A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K", "L", "M",
            "N", "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X", "Y", "Z"
    };

    private static AlphabeticIndex.ImmutableIndex icuIndex;
    private static Locale icuLocale;
    private static final Collator COLLATOR = Collator.getInstance(Locale.CHINA);

    private SectionIndexer() {}

    /** 取文本所属的分组字母（A-Z 或 #） */
    public static String label(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return "#";
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                AlphabeticIndex.ImmutableIndex idx = getIndex();
                int bi = idx.getBucketIndex(t);
                AlphabeticIndex.Bucket bucket = idx.getBucket(bi);
                String l = bucket == null ? null : bucket.getLabel();
                if (l != null && l.length() == 1) {
                    char c = Character.toUpperCase(l.charAt(0));
                    if (c >= 'A' && c <= 'Z') return String.valueOf(c);
                }
                return "#";
            } catch (Exception ignore) { }
        }
        char c = Character.toUpperCase(t.charAt(0));
        return (c >= 'A' && c <= 'Z') ? String.valueOf(c) : "#";
    }

    private static synchronized AlphabeticIndex.ImmutableIndex getIndex() {
        Locale loc = Locale.getDefault();
        if (icuIndex == null || !loc.equals(icuLocale)) {
            AlphabeticIndex<Object> ai = new AlphabeticIndex<>(loc)
                    .setUnderflowLabel("#")
                    .setOverflowLabel("#")
                    .setInflowLabel("#");
            icuIndex = ai.buildImmutableIndex();
            icuLocale = loc;
        }
        return icuIndex;
    }

    /** 按语言习惯比较（中文按拼音）；相同再忽略大小写兜底，保证排序稳定 */
    public static int compare(String a, String b) {
        String x = a == null ? "" : a;
        String y = b == null ? "" : b;
        synchronized (COLLATOR) {
            int r = COLLATOR.compare(x, y);
            return r != 0 ? r : x.compareToIgnoreCase(y);
        }
    }

    /** 标签在 LABELS 中的序号（找不到返回 LABELS.length） */
    public static int labelOrder(String label) {
        for (int i = 0; i < LABELS.length; i++) {
            if (LABELS[i].equals(label)) return i;
        }
        return LABELS.length;
    }
}

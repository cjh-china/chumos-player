package com.chumosplayer.util;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.appcompat.app.AppCompatDelegate;

import com.chumosplayer.R;

/**
 * 应用设置：深色模式、播放速度、最近添加天数等偏好。
 */
public final class SettingsManager {

    private static final String PREFS = "app_settings";
    private static final String KEY_DARK_MODE = "dark_mode";       // 0 跟随系统 1 浅色 2 深色 3 纯黑
    private static final String KEY_SPEED = "play_speed";          // 播放速度倍数
    private static final String KEY_RECENT_DAYS = "recent_days";   // 最近添加窗口（天）
    private static final String KEY_GREETING_DELAY = "greeting_delay_ms"; // 问候语弹出延迟（毫秒）
    private static final String KEY_ACCENT = "accent_index";       // 主题色

    public static final int DARK_FOLLOW = 0;
    public static final int DARK_LIGHT = 1;
    public static final int DARK_DARK = 2;
    /** AMOLED 纯黑：夜间模式 + 背景全黑 */
    public static final int DARK_AMOLED = 3;

    /** 主题色数量：0 靛蓝(默认) 1 樱粉 2 薄荷 3 紫罗兰 4 琥珀 5 翠绿 */
    public static final int ACCENT_COUNT = 6;

    /** 在线歌词音源优先级 */
    public static final int LYRIC_SRC_NETEASE = 0;
    public static final int LYRIC_SRC_KUGOU = 1;
    public static final int LYRIC_SRC_QQ = 2;
    public static final int LYRIC_SRC_COUNT = 3;
    private static final String KEY_LYRIC_SOURCE = "lyric_source";

    /** 音频解码方式（APlayer 的 Decoder mode）：0 系统默认 / 1 FFmpeg 兼容解码 */
    public static final int DECODER_SYSTEM = 0;
    public static final int DECODER_FFMPEG = 1;
    private static final String KEY_DECODER_MODE = "decoder_mode";

    public static int getDecoderMode(Context c) {
        try {
            int v = sp(c).getInt(KEY_DECODER_MODE, DECODER_SYSTEM);
            return v == DECODER_FFMPEG ? DECODER_FFMPEG : DECODER_SYSTEM;
        } catch (Exception e) {
            return DECODER_SYSTEM;
        }
    }

    public static void setDecoderMode(Context c, int mode) {
        sp(c).edit().putInt(KEY_DECODER_MODE,
                mode == DECODER_FFMPEG ? DECODER_FFMPEG : DECODER_SYSTEM).apply();
    }
    private static final String KEY_SCAN_DIRS = "manual_scan_dirs";
    private static final String KEY_COVER_FETCH = "cover_fetch";
    private static final String KEY_HOME_TABS = "home_tabs";
    private static final String KEY_WD_URL = "webdav_url";
    private static final String KEY_WD_USER = "webdav_user";
    private static final String KEY_WD_PASS = "webdav_pass";
    private static final String KEY_SMB_HOST = "smb_host";
    private static final String KEY_SMB_PORT = "smb_port";
    private static final String KEY_SMB_SHARE = "smb_share";
    private static final String KEY_SMB_ROOT = "smb_root";
    private static final String KEY_SMB_USER = "smb_user";
    private static final String KEY_SMB_PASS = "smb_pass";

    // v2.1：播放习惯与歌词校准
    private static final String KEY_SHAKE_LEVEL = "shake_level";
    private static final String KEY_PAUSE_UNPLUG = "pause_on_unplug";
    private static final String KEY_LYRIC_OFFSET = "lyric_offset_ms";
    /** 车载蓝牙歌词：连上蓝牙音频设备时把当前歌词行写进媒体会话元数据 */
    private static final String KEY_BT_LYRIC = "bluetooth_lyric";

    // v2.2：文本转音频的语音参数（0.5 ~ 2.0）
    private static final String KEY_TTS_RATE = "tts_rate";
    private static final String KEY_TTS_PITCH = "tts_pitch";

    /** 首页「本地音乐」的分类 key，顺序即标签顺序 */
    public static final String[] TAB_KEYS = {"song", "artist", "album", "folder", "recent", "genre"};

    // ---- APlayer 完整功能移植：播放 / 显示 / 歌词 / 曲库 ----
    private static final String KEY_IGNORE_FOCUS = "ignore_audio_focus";
    private static final String KEY_REMEMBER_POS = "remember_position";
    private static final String KEY_AUTO_PLAY = "auto_play_mode";
    private static final String KEY_SKIP_INTRO_OUTRO = "skip_intro_outro";
    private static final String KEY_SKIP_INTRO_SEC = "skip_intro_sec";
    private static final String KEY_SKIP_OUTRO_SEC = "skip_outro_sec";
    private static final String KEY_RG_MODE = "replaygain_mode";     // 0 关 1 单曲 2 专辑
    private static final String KEY_RG_PREAMP = "replaygain_preamp"; // dB
    private static final String KEY_RG_PEAK = "replaygain_peak";     // 峰值保护
    private static final String KEY_KEEP_SCREEN_ON = "keep_screen_on";
    private static final String KEY_FONT_SCALE = "ui_font_scale";     // 0..3
    private static final String KEY_LYRIC_TRANS = "lyric_translation";
    private static final String KEY_SCAN_MIN_SEC = "scan_min_duration_sec";
    private static final String KEY_SHOW_FILE_NAME = "show_file_name";

    /** 自动播放：关闭 / 插入耳机 / 启动应用 */
    public static final int AUTO_PLAY_NONE = 0;
    public static final int AUTO_PLAY_HEADSET = 1;
    public static final int AUTO_PLAY_APP_OPEN = 2;

    /** ReplayGain 模式：关闭 / 单曲增益 / 专辑增益 */
    public static final int RG_OFF = 0;
    public static final int RG_TRACK = 1;
    public static final int RG_ALBUM = 2;

    /** 界面字号档位对应的缩放倍数 */
    public static final float[] FONT_SCALES = {0.85f, 1.0f, 1.15f, 1.3f};

    /** 忽略音频焦点：其他应用播放声音时不暂停 */
    public static boolean isIgnoreAudioFocus(Context c) {
        return sp(c).getBoolean(KEY_IGNORE_FOCUS, false);
    }

    public static void setIgnoreAudioFocus(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_IGNORE_FOCUS, on).apply();
    }

    /** 断点续播：退出后下次启动恢复上次队列与进度 */
    public static boolean isRememberPosition(Context c) {
        return sp(c).getBoolean(KEY_REMEMBER_POS, true);
    }

    public static void setRememberPosition(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_REMEMBER_POS, on).apply();
    }

    public static int getAutoPlay(Context c) {
        return sp(c).getInt(KEY_AUTO_PLAY, AUTO_PLAY_NONE);
    }

    public static void setAutoPlay(Context c, int mode) {
        sp(c).edit().putInt(KEY_AUTO_PLAY, Math.max(0, Math.min(2, mode))).apply();
    }

    /** 跳过片头片尾总开关 */
    public static boolean isSkipIntroOutro(Context c) {
        return sp(c).getBoolean(KEY_SKIP_INTRO_OUTRO, false);
    }

    public static void setSkipIntroOutro(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_SKIP_INTRO_OUTRO, on).apply();
    }

    public static int getSkipIntroSec(Context c) {
        return sp(c).getInt(KEY_SKIP_INTRO_SEC, 5);
    }

    public static void setSkipIntroSec(Context c, int sec) {
        sp(c).edit().putInt(KEY_SKIP_INTRO_SEC, Math.max(0, Math.min(60, sec))).apply();
    }

    public static int getSkipOutroSec(Context c) {
        return sp(c).getInt(KEY_SKIP_OUTRO_SEC, 5);
    }

    public static void setSkipOutroSec(Context c, int sec) {
        sp(c).edit().putInt(KEY_SKIP_OUTRO_SEC, Math.max(0, Math.min(60, sec))).apply();
    }

    public static int getReplayGainMode(Context c) {
        return sp(c).getInt(KEY_RG_MODE, RG_OFF);
    }

    public static void setReplayGainMode(Context c, int mode) {
        sp(c).edit().putInt(KEY_RG_MODE, Math.max(0, Math.min(2, mode))).apply();
    }

    public static int getReplayGainPreamp(Context c) {
        return sp(c).getInt(KEY_RG_PREAMP, 0);
    }

    public static void setReplayGainPreamp(Context c, int db) {
        sp(c).edit().putInt(KEY_RG_PREAMP, Math.max(-15, Math.min(15, db))).apply();
    }

    public static boolean isReplayGainPeakProtection(Context c) {
        return sp(c).getBoolean(KEY_RG_PEAK, true);
    }

    public static void setReplayGainPeakProtection(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_RG_PEAK, on).apply();
    }

    /** 播放页保持屏幕常亮 */
    public static boolean isKeepScreenOn(Context c) {
        return sp(c).getBoolean(KEY_KEEP_SCREEN_ON, true);
    }

    public static void setKeepScreenOn(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_KEEP_SCREEN_ON, on).apply();
    }

    /** 界面字号档位 0..3 */
    public static int getFontScaleIndex(Context c) {
        return Math.max(0, Math.min(FONT_SCALES.length - 1, sp(c).getInt(KEY_FONT_SCALE, 1)));
    }

    public static void setFontScaleIndex(Context c, int idx) {
        sp(c).edit().putInt(KEY_FONT_SCALE, Math.max(0, Math.min(FONT_SCALES.length - 1, idx))).apply();
    }

    public static float getFontScale(Context c) {
        return FONT_SCALES[getFontScaleIndex(c)];
    }

    /** 歌词翻译开关 */
    public static boolean isLyricTranslation(Context c) {
        return sp(c).getBoolean(KEY_LYRIC_TRANS, false);
    }

    public static void setLyricTranslation(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_LYRIC_TRANS, on).apply();
    }

    /** 曲库过滤：短于该秒数的音频不收录（0 = 不过滤） */
    public static int getScanMinDurationSec(Context c) {
        return Math.max(0, sp(c).getInt(KEY_SCAN_MIN_SEC, 30));
    }

    public static void setScanMinDurationSec(Context c, int sec) {
        sp(c).edit().putInt(KEY_SCAN_MIN_SEC, Math.max(0, Math.min(300, sec))).apply();
    }

    /** 列表里显示文件名而不是标签标题 */
    public static boolean isShowFileName(Context c) {
        return sp(c).getBoolean(KEY_SHOW_FILE_NAME, false);
    }

    public static void setShowFileName(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_SHOW_FILE_NAME, on).apply();
    }

    /** 问候语"不弹出"的哨兵值 */
    public static final int GREETING_NEVER = -1;
    /** 问候语默认延迟：等界面稳定后再弹 */
    public static final int GREETING_DEFAULT_MS = 800;

    private SettingsManager() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- 深色模式 ----

    public static int getDarkMode(Context c) {
        return sp(c).getInt(KEY_DARK_MODE, DARK_FOLLOW);
    }

    public static void setDarkMode(Context c, int mode) {
        sp(c).edit().putInt(KEY_DARK_MODE, mode).apply();
        applyDarkMode(mode);
    }

    /** 把设置应用到 AppCompatDelegate（全局生效） */
    public static void applyDarkMode(int mode) {
        switch (mode) {
            case DARK_LIGHT:
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO);
                break;
            case DARK_DARK:
            case DARK_AMOLED:   // 纯黑 = 夜间模式 + 黑色背景主题
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES);
                break;
            default:
                AppCompatDelegate.setDefaultNightMode(
                        AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        }
    }

    /** 当前是否为 AMOLED 纯黑模式 */
    public static boolean isAmoled(Context c) {
        return getDarkMode(c) == DARK_AMOLED;
    }

    // ---- 主题色 ----

    /** 当前主题色索引（0 = 默认靛蓝） */
    public static int getAccent(Context c) {
        try {
            return sp(c).getInt(KEY_ACCENT, 0);
        } catch (ClassCastException e) {
            return 0;
        }
    }

    public static void setAccent(Context c, int index) {
        if (index < 0 || index >= ACCENT_COUNT) index = 0;
        sp(c).edit().putInt(KEY_ACCENT, index).apply();
    }

    // ---- 在线歌词音源优先级 ----

    /** 优先尝试的在线歌词音源（失败仍会自动落到备选音源） */
    public static int getLyricSource(Context c) {
        try {
            int v = sp(c).getInt(KEY_LYRIC_SOURCE, LYRIC_SRC_NETEASE);
            return (v >= 0 && v < LYRIC_SRC_COUNT) ? v : LYRIC_SRC_NETEASE;
        } catch (ClassCastException e) {
            return LYRIC_SRC_NETEASE;
        }
    }

    public static void setLyricSource(Context c, int src) {
        if (src < 0 || src >= LYRIC_SRC_COUNT) src = LYRIC_SRC_NETEASE;
        sp(c).edit().putInt(KEY_LYRIC_SOURCE, src).apply();
    }

    // ---- 手动扫描目录（APlayer 的「手动扫描目录」）----

    /** 手动添加的扫描目录（canonical path 集合） */
    public static java.util.Set<String> getScanDirs(Context c) {
        try {
            java.util.Set<String> s = sp(c).getStringSet(KEY_SCAN_DIRS, null);
            return s == null ? new java.util.HashSet<String>()
                    : new java.util.HashSet<>(s);
        } catch (Exception e) {
            return new java.util.HashSet<>();
        }
    }

    public static void addScanDir(Context c, String dir) {
        if (dir == null || dir.trim().isEmpty()) return;
        java.util.Set<String> set = getScanDirs(c);
        set.add(canonicalPath(dir));
        sp(c).edit().putStringSet(KEY_SCAN_DIRS, new java.util.HashSet<>(set)).apply();
    }

    public static void removeScanDir(Context c, String dir) {
        java.util.Set<String> set = getScanDirs(c);
        set.remove(canonicalPath(dir));
        sp(c).edit().putStringSet(KEY_SCAN_DIRS, new java.util.HashSet<>(set)).apply();
    }

    private static String canonicalPath(String p) {
        try {
            return new java.io.File(p).getCanonicalPath();
        } catch (Exception e) {
            return p;
        }
    }

    // ---- 联网补全封面（APlayer 的 auto download artwork）----

    /** 本地歌没有封面时是否联网按「歌手+歌名」补一张（默认开） */
    public static boolean isCoverFetch(Context c) {
        try {
            return sp(c).getBoolean(KEY_COVER_FETCH, true);
        } catch (Exception e) {
            return true;
        }
    }

    public static void setCoverFetch(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_COVER_FETCH, on).apply();
    }

    // ---- 首页分类标签（APlayer 的 Home Tabs 可配置）----

    /** 启用的分类 key 集合；未设置或为空时全部启用 */
    public static java.util.Set<String> getHomeTabs(Context c) {
        try {
            java.util.Set<String> s = sp(c).getStringSet(KEY_HOME_TABS, null);
            if (s == null || s.isEmpty()) {
                return new java.util.HashSet<>(java.util.Arrays.asList(TAB_KEYS));
            }
            return new java.util.HashSet<>(s);
        } catch (Exception e) {
            return new java.util.HashSet<>(java.util.Arrays.asList(TAB_KEYS));
        }
    }

    /** 保存启用的分类；空集合视为"全不显示"由调用方拦截（至少保留一个） */
    public static void setHomeTabs(Context c, java.util.Set<String> tabs) {
        if (tabs == null || tabs.isEmpty()) return;
        sp(c).edit().putStringSet(KEY_HOME_TABS, new java.util.HashSet<>(tabs)).apply();
    }

    // ---- WebDAV 远程音乐 ----

    public static String getWebDavUrl(Context c) {
        try {
            return sp(c).getString(KEY_WD_URL, "");
        } catch (Exception e) {
            return "";
        }
    }

    public static String getWebDavUser(Context c) {
        try {
            return sp(c).getString(KEY_WD_USER, "");
        } catch (Exception e) {
            return "";
        }
    }

    public static String getWebDavPass(Context c) {
        try {
            return sp(c).getString(KEY_WD_PASS, "");
        } catch (Exception e) {
            return "";
        }
    }

    /** 保存 WebDAV 连接信息（随设置备份一起导出） */
    public static void setWebDav(Context c, String url, String user, String pass) {
        sp(c).edit()
                .putString(KEY_WD_URL, url == null ? "" : url.trim())
                .putString(KEY_WD_USER, user == null ? "" : user.trim())
                .putString(KEY_WD_PASS, pass == null ? "" : pass)
                .apply();
    }

    /** 是否已配置 WebDAV（至少要有服务器地址） */
    public static boolean isWebDavConfigured(Context c) {
        String u = getWebDavUrl(c);
        return u != null && u.trim().startsWith("http");
    }

    // ---- SMB 远程音乐 ----

    /** 主机名规范化：允许用户直接粘贴 smb://host/，统一存成不带协议头的主机名 */
    private static String normalizeSmbHost(String host) {
        String h = host == null ? "" : host.trim();
        while (h.regionMatches(true, 0, "smb://", 0, 6)) h = h.substring(6).trim();
        while (h.endsWith("/")) h = h.substring(0, h.length() - 1).trim();
        return h;
    }

    private static String stripSlashes(String s) {
        String v = s == null ? "" : s.trim();
        while (v.startsWith("/") || v.startsWith("\\")) v = v.substring(1);
        while (v.endsWith("/") || v.endsWith("\\")) v = v.substring(0, v.length() - 1);
        return v;
    }

    public static String getSmbHost(Context c) {
        return normalizeSmbHost(str(c, KEY_SMB_HOST));
    }

    public static int getSmbPort(Context c) {
        try {
            int p = sp(c).getInt(KEY_SMB_PORT, 445);
            return p > 0 ? p : 445;
        } catch (Exception e) {
            return 445;
        }
    }

    public static String getSmbShare(Context c) {
        return str(c, KEY_SMB_SHARE);
    }

    /** 共享内根路径（可空，形如 Music） */
    public static String getSmbRoot(Context c) {
        return str(c, KEY_SMB_ROOT);
    }

    public static String getSmbUser(Context c) {
        return str(c, KEY_SMB_USER);
    }

    public static String getSmbPass(Context c) {
        return str(c, KEY_SMB_PASS);
    }

    public static void setSmb(Context c, String host, int port, String share,
                              String root, String user, String pass) {
        sp(c).edit()
                .putString(KEY_SMB_HOST, normalizeSmbHost(host))
                .putInt(KEY_SMB_PORT, port > 0 ? port : 445)
                .putString(KEY_SMB_SHARE, stripSlashes(share))
                .putString(KEY_SMB_ROOT, stripSlashes(root))
                .putString(KEY_SMB_USER, user == null ? "" : user.trim())
                .putString(KEY_SMB_PASS, pass == null ? "" : pass)
                .apply();
    }

    /** 已配置：主机与共享名都填了才算 */
    public static boolean isSmbConfigured(Context c) {
        String h = getSmbHost(c);
        String s = getSmbShare(c);
        return h != null && !h.isEmpty() && s != null && !s.isEmpty();
    }

    private static String str(Context c, String key) {
        try {
            return sp(c).getString(key, "");
        } catch (Exception e) {
            return "";
        }
    }

    /** 「深浅/纯黑 + 主题色」组合出的主题资源 id */    public static int themeRes(Context c) {
        int accent = getAccent(c);
        if (accent < 0 || accent >= ACCENT_THEMES.length) accent = 0;
        return isAmoled(c) ? ACCENT_AMOLED_THEMES[accent] : ACCENT_THEMES[accent];
    }

    /**
     * 在 super.onCreate 之前调用：布局里的 ?attr/appBg|appAccent|appCard
     * 都从这里选定的主题取值，换主题即换色。
     */
    public static void applyTheme(android.app.Activity a) {
        if (a == null) return;
        try {
            a.setTheme(themeRes(a));
        } catch (Exception ignore) { }
        // 界面字体缩放（APlayer 的 UI font scale）：只影响本 Activity，不改变系统设置
        try {
            float scale = getFontScale(a);
            android.content.res.Resources res = a.getResources();
            android.content.res.Configuration cfg =
                    new android.content.res.Configuration(res.getConfiguration());
            if (Math.abs(cfg.fontScale - scale) > 0.001f) {
                cfg.fontScale = scale;
                res.updateConfiguration(cfg, res.getDisplayMetrics());
            }
        } catch (Exception ignore) { }
    }

    // ---- 播放模式（列表循环 / 随机 / 单曲循环）----

    public static final int MODE_LOOP = 0;
    public static final int MODE_SHUFFLE = 1;
    public static final int MODE_SINGLE = 2;
    public static final int MODE_COUNT = 3;
    private static final String KEY_PLAY_MODE = "play_mode";

    public static int getPlayMode(Context c) {
        try {
            int v = sp(c).getInt(KEY_PLAY_MODE, MODE_LOOP);
            return (v >= 0 && v < MODE_COUNT) ? v : MODE_LOOP;
        } catch (Exception e) {
            return MODE_LOOP;
        }
    }

    public static void setPlayMode(Context c, int mode) {
        if (mode < 0 || mode >= MODE_COUNT) mode = MODE_LOOP;
        sp(c).edit().putInt(KEY_PLAY_MODE, mode).apply();
    }

    // ---- 本地列表排序（0 歌名 A-Z / 1 歌手 / 2 时长 / 3 歌名 Z-A） ----

    public static int getSortMode(Context c) {
        try {
            int v = sp(c).getInt("local_sort_mode", 0);
            return (v >= 0 && v <= 5) ? v : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    public static void setSortMode(Context c, int mode) {
        sp(c).edit().putInt("local_sort_mode", mode).apply();
    }

    // ---- 播放速度 ----

    public static float getSpeed(Context c) {
        // 迁移/脏数据兜底：只接受 0.5x ~ 2.0x，否则回到 1.0x（对应 APlayer 重启后倍速恢复修复）
        float v = sp(c).getFloat(KEY_SPEED, 1.0f);
        if (Float.isNaN(v) || v < 0.5f || v > 2.0f) return 1.0f;
        return v;
    }

    public static void setSpeed(Context c, float speed) {
        if (Float.isNaN(speed) || speed < 0.5f || speed > 2.0f) speed = 1.0f;
        sp(c).edit().putFloat(KEY_SPEED, speed).apply();
    }

    /** 车载蓝牙歌词开关（默认关闭） */
    public static boolean isBluetoothLyricEnabled(Context c) {
        return sp(c).getBoolean(KEY_BT_LYRIC, false);
    }

    public static void setBluetoothLyricEnabled(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_BT_LYRIC, on).apply();
    }

    // ---- 标签编辑器（jaudiotagger）----

    /** 是否启用标签编辑器；默认启用 */
    public static boolean isTagEditorEnabled(Context c) {
        return sp(c).getBoolean("tag_editor_enabled", true);
    }

    public static void setTagEditorEnabled(Context c, boolean on) {
        sp(c).edit().putBoolean("tag_editor_enabled", on).apply();
    }

    // ---- 桌面悬浮歌词 ----

    public static boolean isFloatLyric(Context c) {
        return sp(c).getBoolean("float_lyric", false);
    }

    public static void setFloatLyric(Context c, boolean on) {
        sp(c).edit().putBoolean("float_lyric", on).apply();
    }

    // ---- 均衡器 ----

    public static boolean isEqEnabled(Context c) {
        return sp(c).getBoolean("eq_enabled", false);
    }

    public static void setEqEnabled(Context c, boolean on) {
        sp(c).edit().putBoolean("eq_enabled", on).apply();
    }

    public static int getEqPreset(Context c) {
        return sp(c).getInt("eq_preset", 0);
    }

    public static void setEqPreset(Context c, int preset) {
        sp(c).edit().putInt("eq_preset", preset).apply();
    }

    public static boolean isBassBoost(Context c) {
        return sp(c).getBoolean("bass_boost", false);
    }

    public static void setBassBoost(Context c, boolean on) {
        sp(c).edit().putBoolean("bass_boost", on).apply();
    }

    public static boolean isVirtualizer(Context c) {
        return sp(c).getBoolean("virtualizer", false);
    }

    public static void setVirtualizer(Context c, boolean on) {
        sp(c).edit().putBoolean("virtualizer", on).apply();
    }

    // ---- 最近添加窗口 ----

    public static int getRecentDays(Context c) {
        return sp(c).getInt(KEY_RECENT_DAYS, 7);
    }

    public static void setRecentDays(Context c, int days) {
        sp(c).edit().putInt(KEY_RECENT_DAYS, days).apply();
    }

    // ---- 问候语弹出时间 ----

    /**
     * 启动问候语的弹出延迟（毫秒）；{@link #GREETING_NEVER} 表示不弹。
     * 用 Int 而非 Long：备份/恢复链路（BackupManager）对数字按 int 还原，
     * 存 Long 会导致恢复后 getLong 读到 int 而崩溃。
     */
    public static int getGreetingDelayMs(Context c) {
        try {
            return sp(c).getInt(KEY_GREETING_DELAY, GREETING_DEFAULT_MS);
        } catch (ClassCastException e) {
            return GREETING_DEFAULT_MS; // 旧备份里类型不一致时兜底
        }
    }

    public static void setGreetingDelayMs(Context c, int ms) {
        sp(c).edit().putInt(KEY_GREETING_DELAY, ms).apply();
    }

    // ---- 播放习惯（v2.1 新增）----

    /** 摇一摇切歌：0 关闭 / 1 灵敏 / 2 标准 / 3 迟钝 */
    public static final int SHAKE_OFF = 0;
    public static final int SHAKE_SENSITIVE = 1;
    public static final int SHAKE_NORMAL = 2;
    public static final int SHAKE_HARD = 3;

    public static int getShakeLevel(Context c) {
        return sp(c).getInt(KEY_SHAKE_LEVEL, SHAKE_OFF);
    }

    public static void setShakeLevel(Context c, int level) {
        sp(c).edit().putInt(KEY_SHAKE_LEVEL, Math.max(0, Math.min(3, level))).apply();
    }

    /** 触发摇一摇的加速度阈值（g 值）；关闭档返回一个不可能达到的大数 */
    public static float shakeThreshold(int level) {
        switch (level) {
            case SHAKE_SENSITIVE: return 1.7f;
            case SHAKE_NORMAL:    return 2.1f;
            case SHAKE_HARD:      return 2.6f;
            default:              return Float.MAX_VALUE;
        }
    }

    /** 耳机 / 蓝牙断开（AUDIO_BECOMING_NOISY）时自动暂停，默认开启 */
    public static boolean isPauseOnUnplug(Context c) {
        return sp(c).getBoolean(KEY_PAUSE_UNPLUG, true);
    }

    public static void setPauseOnUnplug(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_PAUSE_UNPLUG, on).apply();
    }

    /** 歌词时间校准（毫秒）：正值表示歌词提前，负值表示歌词延后 */
    public static int getLyricOffsetMs(Context c) {
        return sp(c).getInt(KEY_LYRIC_OFFSET, 0);
    }

    public static void setLyricOffsetMs(Context c, int ms) {
        sp(c).edit().putInt(KEY_LYRIC_OFFSET, Math.max(-10000, Math.min(10000, ms))).apply();
    }

    // ---- v2.2：文本转音频 ----

    public static float getTtsRate(Context c) {
        return clampVoice(sp(c).getFloat(KEY_TTS_RATE, 1.0f));
    }

    public static void setTtsRate(Context c, float v) {
        sp(c).edit().putFloat(KEY_TTS_RATE, clampVoice(v)).apply();
    }

    public static float getTtsPitch(Context c) {
        return clampVoice(sp(c).getFloat(KEY_TTS_PITCH, 1.0f));
    }

    public static void setTtsPitch(Context c, float v) {
        sp(c).edit().putFloat(KEY_TTS_PITCH, clampVoice(v)).apply();
    }

    private static float clampVoice(float v) {
        return Math.max(0.5f, Math.min(2.0f, v));
    }

    // ---- 主题资源映射（与 styles.xml 中的样式一一对应）----

    /** 普通背景 + 各主题色 */
    private static final int[] ACCENT_THEMES = {
            R.style.Theme_SimpleMusic,
            R.style.Theme_SimpleMusic_Accent_Rose,
            R.style.Theme_SimpleMusic_Accent_Mint,
            R.style.Theme_SimpleMusic_Accent_Violet,
            R.style.Theme_SimpleMusic_Accent_Amber,
            R.style.Theme_SimpleMusic_Accent_Green,
    };

    /** AMOLED 纯黑背景 + 各主题色 */
    private static final int[] ACCENT_AMOLED_THEMES = {
            R.style.Theme_SimpleMusic_Amoled,
            R.style.Theme_SimpleMusic_Accent_Rose_Amoled,
            R.style.Theme_SimpleMusic_Accent_Mint_Amoled,
            R.style.Theme_SimpleMusic_Accent_Violet_Amoled,
            R.style.Theme_SimpleMusic_Accent_Amber_Amoled,
            R.style.Theme_SimpleMusic_Accent_Green_Amoled,
    };
}

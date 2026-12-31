package com.chumosplayer;

import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.chumosplayer.util.SettingsManager;

/** 设置页：深色模式、播放速度、最近添加窗口等 */
public class SettingsActivity extends AppCompatActivity {

    private static final String[] DARK_LABELS = {"跟随系统", "浅色", "深色", "纯黑 (AMOLED)"};
    private static final String[] ACCENT_LABELS = {"靛蓝（默认）", "樱粉", "薄荷", "紫罗兰", "琥珀", "翠绿"};
    private static final float[] SPEEDS = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final String[] SPEED_LABELS = {"0.75x", "1.0x", "1.25x", "1.5x", "2.0x"};
    private static final int[] RECENT_DAYS = {3, 7, 14, 30};
    private static final String[] RECENT_LABELS = {"3 天", "7 天", "14 天", "30 天"};
    /** 问候语弹出时间：值为毫秒延迟，-1 表示不弹出（与 SettingsManager.GREETING_NEVER 一致） */
    private static final int[] GREETING_DELAYS = {800, 3000, 10000, 30000, 60000, -1};
    private static final String[] GREETING_LABELS =
            {"启动后立即", "3 秒后", "10 秒后", "30 秒后", "1 分钟后", "不弹出"};

    /** 睡眠定时选项：分钟数，-1 表示"本首歌结束" */
    private static final int[] SLEEP_MINUTES = {0, 15, 30, 60, -1};
    private static final String[] SLEEP_LABELS = {"关闭", "15 分钟", "30 分钟", "60 分钟", "本首歌结束"};

    /** 在线歌词音源优先级选项 */
    private static final String[] LYRIC_SRC_LABELS = {"网易云（默认）", "酷狗", "QQ 音乐"};

    /** 摇一摇切歌档位（与 SettingsManager.SHAKE_* 顺序一致） */
    private static final String[] SHAKE_LABELS = {"关闭", "灵敏", "标准", "迟钝"};

    /** 首页分类标签（与 SettingsManager.TAB_KEYS 顺序一致） */
    private static final String[] TAB_LABELS = {"歌曲", "艺术家", "专辑", "文件夹", "最近", "流派"};

    private TextView tvDark, tvSpeed, tvRecent, tvEq, tvBass, tvVirtual, tvFloat, tvTagEditor;
    private TextView tvGreeting;
    private TextView tvAccent;
    private TextView tvSleep;
    private TextView tvLyricSrc;
    private TextView tvCoverFetch;
    private TextView tvScanAdd;
    private TextView tvScanList;
    private TextView tvHomeTabs;
    private TextView tvWebdav;
    private TextView tvSmb;
    private TextView tvGrantStatus;
    private TextView tvSystemApp;
    /** v2.1：播放习惯 */
    private TextView tvShake, tvUnplug, tvLyricOffset, tvBtLyric;
    /** APlayer 完整功能移植：字号 / 翻译 / 焦点 / 断点 / 自动播放 / 跳过片头 / RG / 常亮 / 过滤 / 文件名 / 恢复 / 缓存 */
    private TextView tvFontScale, tvLyricTrans, tvFocus, tvBreakpoint, tvAutoPlay,
            tvSkip, tvRg, tvKeepScreen, tvScanFilter, tvShowFilename, tvRestoreDeleted,
            tvClearCache, tvDecoder;
    private static final String[] DECODER_LABELS =
            {"系统默认 (MediaPlayer)", "FFmpeg 解码（兼容 APE / WMA 等）"};
    /** 运行时权限请求码 */
    private static final int REQ_ALL_PERMS = 100;
    private com.chumosplayer.playback.PlayService playService;
    private boolean bound = false;

    /** 睡眠定时倒计时刷新（仅在本页可见时跑） */
    private final android.os.Handler sleepUiHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable sleepUiTick = new Runnable() {
        @Override
        public void run() {
            if (tvSleep != null) {
                String now = sleepLabel();
                if (!now.contentEquals(tvSleep.getText())) tvSleep.setText(now);
            }
            sleepUiHandler.postDelayed(this, 1000);
        }
    };

    private final android.content.ServiceConnection conn =
            new android.content.ServiceConnection() {
        @Override
        public void onServiceConnected(android.content.ComponentName name,
                                       android.os.IBinder service) {
            playService = ((com.chumosplayer.playback.PlayService.PlayBinder) service)
                    .getService();
            bound = true;
        }

        @Override
        public void onServiceDisconnected(android.content.ComponentName name) {
            bound = false;
            playService = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        com.chumosplayer.util.SettingsManager.applyTheme(this); // 纯黑/主题色
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        androidx.appcompat.widget.Toolbar tb = findViewById(R.id.settings_toolbar);
        setSupportActionBar(tb);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle("设置");
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        tb.setNavigationOnClickListener(v -> finish());

        tvDark = findViewById(R.id.tv_dark_value);
        tvAccent = findViewById(R.id.tv_accent_value);
        tvSpeed = findViewById(R.id.tv_speed_value);
        tvRecent = findViewById(R.id.tv_recent_value);
        tvEq = findViewById(R.id.tv_eq_value);
        tvBass = findViewById(R.id.tv_bass_value);
        tvVirtual = findViewById(R.id.tv_virtual_value);
        tvFloat = findViewById(R.id.tv_float_value);
        tvTagEditor = findViewById(R.id.tv_tag_editor_value);
        tvGreeting = findViewById(R.id.tv_greeting_value);
        tvSleep = findViewById(R.id.tv_sleep_value);
        tvLyricSrc = findViewById(R.id.tv_lyric_src_value);
        tvCoverFetch = findViewById(R.id.tv_cover_fetch_value);
        tvScanAdd = findViewById(R.id.tv_scan_add_value);
        tvScanList = findViewById(R.id.tv_scan_list_value);
        tvHomeTabs = findViewById(R.id.tv_home_tabs_value);
        tvWebdav = findViewById(R.id.tv_webdav_value);
        tvSmb = findViewById(R.id.tv_smb_value);
        tvGrantStatus = findViewById(R.id.tv_grant_status);
        tvSystemApp = findViewById(R.id.tv_system_app_value);
        tvShake = findViewById(R.id.tv_shake_value);
        tvUnplug = findViewById(R.id.tv_unplug_value);
        tvLyricOffset = findViewById(R.id.tv_lyric_offset_value);
        tvBtLyric = findViewById(R.id.tv_bt_lyric_value);
        tvFontScale = findViewById(R.id.tv_font_scale_value);
        tvLyricTrans = findViewById(R.id.tv_lyric_translation_value);
        tvFocus = findViewById(R.id.tv_focus_value);
        tvBreakpoint = findViewById(R.id.tv_breakpoint_value);
        tvAutoPlay = findViewById(R.id.tv_autoplay_value);
        tvSkip = findViewById(R.id.tv_skip_value);
        tvRg = findViewById(R.id.tv_rg_value);
        tvKeepScreen = findViewById(R.id.tv_keep_screen_value);
        tvScanFilter = findViewById(R.id.tv_scan_filter_value);
        tvShowFilename = findViewById(R.id.tv_show_filename_value);
        tvRestoreDeleted = findViewById(R.id.tv_restore_deleted_value);
        tvClearCache = findViewById(R.id.tv_clear_cache_value);
        tvDecoder = findViewById(R.id.tv_decoder_value);

        refreshValues();

        findViewById(R.id.row_dark_mode).setOnClickListener(v -> pickDarkMode());
        findViewById(R.id.row_accent).setOnClickListener(v -> pickAccent());
        findViewById(R.id.row_greeting).setOnClickListener(v -> pickGreeting());
        findViewById(R.id.row_sleep).setOnClickListener(v -> pickSleep());
        findViewById(R.id.row_lyric_src).setOnClickListener(v -> pickLyricSource());
        findViewById(R.id.row_cover_fetch).setOnClickListener(v -> toggleCoverFetch());
        findViewById(R.id.row_scan_add).setOnClickListener(v -> addScanDir());
        findViewById(R.id.row_scan_list).setOnClickListener(v -> showScanDirs());
        findViewById(R.id.row_home_tabs).setOnClickListener(v -> pickHomeTabs());
        findViewById(R.id.row_webdav).setOnClickListener(v ->
                startActivity(new android.content.Intent(this, RemoteMusicActivity.class)));
        findViewById(R.id.row_smb).setOnClickListener(v ->
                startActivity(new android.content.Intent(this, SmbActivity.class)));
        findViewById(R.id.row_speed).setOnClickListener(v -> pickSpeed());
        findViewById(R.id.row_recent).setOnClickListener(v -> pickRecent());
        findViewById(R.id.row_eq).setOnClickListener(v -> pickEqPreset());
        findViewById(R.id.row_bass).setOnClickListener(v -> toggleBass());
        findViewById(R.id.row_virtual).setOnClickListener(v -> toggleVirtual());
        findViewById(R.id.row_float_lyric).setOnClickListener(v -> toggleFloatLyric());
        findViewById(R.id.row_tag_editor).setOnClickListener(v -> toggleTagEditor());
        findViewById(R.id.row_grant_all).setOnClickListener(v -> grantAllPermissions());
        findViewById(R.id.row_system_app).setOnClickListener(v -> installAsSystemApp());
        findViewById(R.id.row_backup).setOnClickListener(v -> doBackup());
        findViewById(R.id.row_restore).setOnClickListener(v -> doRestore());
        findViewById(R.id.row_shake).setOnClickListener(v -> pickShakeLevel());
        findViewById(R.id.row_unplug).setOnClickListener(v -> toggleUnplug());
        findViewById(R.id.row_bt_lyric).setOnClickListener(v -> toggleBluetoothLyric());
        findViewById(R.id.row_lyric_offset).setOnClickListener(v ->
                com.chumosplayer.util.LyricOffsetDialog.show(this));
        findViewById(R.id.row_m3u_export).setOnClickListener(v -> doM3uExport());
        findViewById(R.id.row_m3u_import).setOnClickListener(v -> doM3uImport());
        // ---- APlayer 完整功能移植 ----
        findViewById(R.id.row_font_scale).setOnClickListener(v -> pickFontScale());
        findViewById(R.id.row_lyric_translation).setOnClickListener(v -> toggleLyricTranslation());
        findViewById(R.id.row_focus).setOnClickListener(v -> toggleIgnoreFocus());
        findViewById(R.id.row_breakpoint).setOnClickListener(v -> toggleBreakpoint());
        findViewById(R.id.row_autoplay).setOnClickListener(v -> pickAutoPlay());
        findViewById(R.id.row_skip).setOnClickListener(v -> pickSkipIntroOutro());
        findViewById(R.id.row_rg).setOnClickListener(v -> pickReplayGain());
        findViewById(R.id.row_keep_screen).setOnClickListener(v -> toggleKeepScreen());
        findViewById(R.id.row_scan_filter).setOnClickListener(v -> pickScanFilter());
        findViewById(R.id.row_show_filename).setOnClickListener(v -> toggleShowFileName());
        findViewById(R.id.row_restore_deleted).setOnClickListener(v -> restoreDeletedSongs());
        findViewById(R.id.row_clear_cache).setOnClickListener(v -> clearCache());
        findViewById(R.id.row_decoder).setOnClickListener(v -> pickDecoderMode());

        bindService(new android.content.Intent(this,
                com.chumosplayer.playback.PlayService.class), conn,
                android.content.Context.BIND_AUTO_CREATE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateGrantStatus();
        sleepUiHandler.removeCallbacks(sleepUiTick);
        sleepUiHandler.post(sleepUiTick);
    }

    @Override
    protected void onPause() {
        sleepUiHandler.removeCallbacks(sleepUiTick);
        super.onPause();
    }

    /** 显示当前权限授予概况 */
    private void updateGrantStatus() {
        if (tvGrantStatus == null) return;
        boolean ok = true;
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            // Android 13+ 检查 READ_MEDIA_AUDIO（或「所有文件访问」），旧版检查 READ_EXTERNAL_STORAGE
            if (!com.chumosplayer.util.Permissions.hasAudioRead(this)) ok = false;
            // Android 11+ 写公共目录靠「所有文件访问」，旧版靠 WRITE_EXTERNAL_STORAGE
            if (!com.chumosplayer.util.Permissions.canWritePublicStorage(this)) ok = false;
            if (!android.provider.Settings.canDrawOverlays(this)) ok = false;
        }
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) ok = false;
        tvGrantStatus.setText(ok ? "已全部授予" : "点击申请");
    }

    @Override
    protected void onDestroy() {
        if (bound) {
            unbindService(conn);
            bound = false;
        }
        super.onDestroy();
    }

    private static final int REQ_BACKUP = 201;
    private static final int REQ_RESTORE = 202;
    /** M3U 歌单导入 / 导出（SAF 文件选择器） */
    private static final int REQ_M3U_EXPORT = 203;
    private static final int REQ_M3U_IMPORT = 204;

    // ---- v2.1：播放习惯 ----

    private void pickShakeLevel() {
        final String[] labels = {"关闭", "灵敏（轻摇即切）", "标准（推荐）", "迟钝（用力才切）"};
        int cur = SettingsManager.getShakeLevel(this);
        new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.settings_shake)
                .setMessage("摇动手机即可切到下一首。关闭后不再占用加速度传感器，也不会额外耗电。")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    SettingsManager.setShakeLevel(this, which);
                    com.chumosplayer.playback.PlayService.refreshShakeSensorGlobal();
                    refreshValues();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void toggleUnplug() {
        SettingsManager.setPauseOnUnplug(this,
                !SettingsManager.isPauseOnUnplug(this));
        refreshValues();
    }

    private void toggleBluetoothLyric() {
        SettingsManager.setBluetoothLyricEnabled(this,
                !SettingsManager.isBluetoothLyricEnabled(this));
        com.chumosplayer.playback.PlayService.refreshBluetoothLyricGlobal();
        refreshValues();
    }

    private String lyricOffsetLabel() {
        int ms = SettingsManager.getLyricOffsetMs(this);
        if (ms == 0) return "不偏移";
        return (ms > 0 ? "提前 " : "延后 ")
                + String.format(java.util.Locale.CHINA, "%.1f", Math.abs(ms) / 1000f) + " 秒";
    }

    // ---- v2.1：M3U / M3U8 歌单导入导出 ----

    private void doM3uExport() {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.content.Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            i.setType("application/octet-stream");
            i.putExtra(android.content.Intent.EXTRA_TITLE,
                    "chumo_library_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmm",
                            java.util.Locale.getDefault()).format(new java.util.Date()) + ".m3u8");
            startActivityForResult(i, REQ_M3U_EXPORT);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void doM3uImport() {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.content.Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_M3U_IMPORT);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    /** 把当前本地曲库写成标准 M3U8（绝对路径），后台读媒体库、主线程写文件 */
    private void exportM3u(android.net.Uri uri) {
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            java.util.List<com.chumosplayer.model.Song> songs;
            try {
                songs = com.chumosplayer.util.MusicLoader.loadLocal(app);
            } catch (Exception e) {
                songs = new java.util.ArrayList<>();
            }
            final java.util.List<com.chumosplayer.model.Song> result = songs;
            runOnUiThread(() -> {
                if (result.isEmpty()) {
                    Toast.makeText(this, R.string.m3u_export_empty, Toast.LENGTH_SHORT).show();
                    return;
                }
                try {
                    java.io.OutputStream os = getContentResolver().openOutputStream(uri);
                    if (os == null) throw new java.io.IOException("无法写入所选位置");
                    java.io.Writer w = new java.io.OutputStreamWriter(os, "UTF-8");
                    w.write("#EXTM3U\n");
                    for (com.chumosplayer.model.Song s : result) {
                        String name = (s.artist == null ? "" : s.artist + " - ")
                                + (s.title == null ? "未知歌曲" : s.title);
                        w.write("#EXTINF:" + (s.duration / 1000L) + "," + name + "\n");
                        String src = s.path != null ? s.path : (s.url == null ? "" : s.url);
                        w.write(src + "\n");
                    }
                    w.flush();
                    w.close();
                    Toast.makeText(this,
                            getString(R.string.m3u_export_ok, result.size()),
                            Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(this, "导出失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }, "m3u-export").start();
    }

    /** 读 M3U 里的每行路径 / 文件名，匹配本地曲库后加入播放队列（不动磁盘文件） */
    private void importM3u(android.net.Uri uri) {
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            final java.util.List<String> lines = new java.util.ArrayList<>();
            try {
                java.io.InputStream is = getContentResolver().openInputStream(uri);
                if (is == null) throw new java.io.IOException("无法读取所选文件");
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(is, "UTF-8"));
                String line;
                while ((line = r.readLine()) != null) {
                    String t = line.trim();
                    if (!t.isEmpty() && !t.startsWith("#")) lines.add(t);
                }
                r.close();
            } catch (Exception ignore) { }
            java.util.List<com.chumosplayer.model.Song> lib;
            try {
                lib = com.chumosplayer.util.MusicLoader.loadLocal(app);
            } catch (Exception e) {
                lib = new java.util.ArrayList<>();
            }
            java.util.Map<String, com.chumosplayer.model.Song> byKey = new java.util.HashMap<>();
            for (com.chumosplayer.model.Song s : lib) {
                if (s.path == null) continue;
                byKey.put(s.path, s);
                byKey.put(s.path.toLowerCase(java.util.Locale.ROOT), s);
                byKey.put(new java.io.File(s.path).getName()
                        .toLowerCase(java.util.Locale.ROOT), s);
            }
            java.util.List<com.chumosplayer.model.Song> matched = new java.util.ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (String p : lines) {
                com.chumosplayer.model.Song s = byKey.get(p);
                if (s == null) s = byKey.get(p.toLowerCase(java.util.Locale.ROOT));
                if (s == null) s = byKey.get(new java.io.File(p).getName()
                        .toLowerCase(java.util.Locale.ROOT));
                if (s != null && seen.add(s.path)) matched.add(s);
            }
            final java.util.List<com.chumosplayer.model.Song> result = matched;
            runOnUiThread(() -> {
                if (result.isEmpty()) {
                    Toast.makeText(this, R.string.m3u_import_empty, Toast.LENGTH_SHORT).show();
                    return;
                }
                if (!com.chumosplayer.playback.PlayService.isReady()) {
                    Toast.makeText(this, "播放服务还没就绪", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (com.chumosplayer.playback.PlayService.queueGlobal().isEmpty()) {
                    com.chumosplayer.playback.PlayService.playQueueGlobal(result, 0);
                } else {
                    for (com.chumosplayer.model.Song s : result) {
                        com.chumosplayer.playback.PlayService.enqueueLastGlobal(s);
                    }
                }
                Toast.makeText(this, getString(R.string.m3u_import_ok, result.size()),
                        Toast.LENGTH_LONG).show();
            });
        }, "m3u-import").start();
    }

    /** 备份：让用户选保存位置，写入 JSON */
    private void doBackup() {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.content.Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            i.putExtra(android.content.Intent.EXTRA_TITLE,
                    "chumo_backup_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmm",
                            java.util.Locale.getDefault()).format(new java.util.Date()) + ".json");
            startActivityForResult(i, REQ_BACKUP);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    /** 恢复：让用户选 JSON 文件，还原设置 */
    private void doRestore() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("恢复设置")
                .setMessage("将从所选文件还原设置、播放历史、黑名单等。\n\n当前设置会被覆盖，确定继续吗？")
                .setPositiveButton("选择文件", (d, w) -> {
                    try {
                        android.content.Intent i = new android.content.Intent(
                                android.content.Intent.ACTION_OPEN_DOCUMENT);
                        i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
                        i.setType("*/*");
                        startActivityForResult(i, REQ_RESTORE);
                    } catch (Exception e) {
                        Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        android.net.Uri uri = data.getData();
        try {
            if (requestCode == REQ_BACKUP) {
                java.io.OutputStream os = getContentResolver().openOutputStream(uri);
                com.chumosplayer.util.BackupManager.backup(this, os);
                if (os != null) os.close();
                Toast.makeText(this, "备份成功", Toast.LENGTH_SHORT).show();
            } else if (requestCode == REQ_RESTORE) {
                java.io.InputStream is = getContentResolver().openInputStream(uri);
                boolean ok = com.chumosplayer.util.BackupManager.restore(this, is);
                if (is != null) is.close();
                Toast.makeText(this, ok ? "恢复成功，部分设置重启后生效" : "恢复失败：文件格式不正确",
                        Toast.LENGTH_LONG).show();
                // 备份里可能恢复了摇一摇档位，让传感器注册状态立刻跟上
                com.chumosplayer.playback.PlayService.refreshShakeSensorGlobal();
                refreshValues();
            } else if (requestCode == REQ_M3U_EXPORT) {
                exportM3u(uri);
            } else if (requestCode == REQ_M3U_IMPORT) {
                importM3u(uri);
            }
        } catch (Exception e) {
            Toast.makeText(this, "操作失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 一键申请所有所需权限 */
    private void grantAllPermissions() {
        StringBuilder missing = new StringBuilder();
        java.util.List<String> req = new java.util.ArrayList<>();
        boolean audioOk = true;
        boolean writeOk = true;
        boolean notifOk = true;

        // 1) 运行时权限：
        //    - 读取本地音乐：Android 13+ 是 READ_MEDIA_AUDIO（音乐和音频），旧版是 READ_EXTERNAL_STORAGE
        //    - 写公共目录（下载）：Android 11+ 由「所有文件访问」承担，仅 Android 10 及以下申请 WRITE_EXTERNAL_STORAGE
        //    - 通知（Android 13+ 的通知栏播放控制）
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            audioOk = com.chumosplayer.util.Permissions.hasAudioRead(this);
            if (!audioOk) {
                for (String p : com.chumosplayer.util.Permissions.audioReadRequest()) {
                    if (checkSelfPermission(p)
                            != android.content.pm.PackageManager.PERMISSION_GRANTED
                            && !req.contains(p)) {
                        req.add(p);
                    }
                }
                missing.append(android.os.Build.VERSION.SDK_INT >= 33
                        ? "· 音乐和音频（读取本地音乐）：未授予\n"
                        : "· 存储读取（读取本地音乐）：未授予\n");
            }
            if (android.os.Build.VERSION.SDK_INT < 30) {
                writeOk = com.chumosplayer.util.Permissions.canWritePublicStorage(this);
                if (!writeOk) {
                    for (String p : com.chumosplayer.util.Permissions.writePublicRequest()) {
                        if (checkSelfPermission(p)
                                != android.content.pm.PackageManager.PERMISSION_GRANTED
                                && !req.contains(p)) {
                            req.add(p);
                        }
                    }
                    missing.append("· 存储写入（下载到本地）：未授予\n");
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                notifOk = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        == android.content.pm.PackageManager.PERMISSION_GRANTED;
                if (!notifOk) {
                    if (!req.contains(android.Manifest.permission.POST_NOTIFICATIONS)) {
                        req.add(android.Manifest.permission.POST_NOTIFICATIONS);
                    }
                    missing.append("· 通知（通知栏播放控制）：未授予\n");
                }
            }
            if (!req.isEmpty()) {
                requestPermissions(req.toArray(new String[0]), REQ_ALL_PERMS);
            } else if (audioOk && writeOk && notifOk) {
                missing.append("· 音乐 / 存储与通知：已授予\n");
            }
        }

        // 2) 悬浮窗权限（桌面歌词）
        if (android.os.Build.VERSION.SDK_INT >= 23
                && !android.provider.Settings.canDrawOverlays(this)) {
            missing.append("· 悬浮窗（桌面歌词）：未授予\n");
        }

        // 3) 所有文件访问（Android 11+，用于读取全部音频 / 写入外置存储）
        if (android.os.Build.VERSION.SDK_INT >= 30
                && !android.os.Environment.isExternalStorageManager()) {
            missing.append("· 所有文件访问（Android 11+ 读取本地音乐 / 下载到公共目录）：未授予\n");
        }

        // 逐项引导：先运行时权限弹窗，再依次跳系统设置
        if (missing.length() > 0) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("申请权限")
                    .setMessage("以下权限尚未授予：\n\n" + missing
                            + "\n将依次引导你到系统设置授予。")
                    .setPositiveButton("继续", (d, w) -> guideSystemPermissions())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } else {
            Toast.makeText(this, "所需权限均已授予 🎉", Toast.LENGTH_SHORT).show();
        }
    }

    /** 引导授予系统级权限（悬浮窗、所有文件访问） */
    private void guideSystemPermissions() {
        // 所有文件访问（Android 11+）
        if (android.os.Build.VERSION.SDK_INT >= 30
                && !android.os.Environment.isExternalStorageManager()) {
            try {
                startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        android.net.Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                try {
                    startActivity(new android.content.Intent(
                            android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Exception ignore) { }
            }
            return;
        }
        // 悬浮窗（Android 6+）
        if (android.os.Build.VERSION.SDK_INT >= 23
                && !android.provider.Settings.canDrawOverlays(this)) {
            try {
                startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:" + getPackageName())));
            } catch (Exception ignore) { }
            return;
        }
        Toast.makeText(this, "权限申请完成", Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_ALL_PERMS) {
            // 运行时权限弹窗结束后，继续引导系统级权限
            guideSystemPermissions();
        }
    }

    /** 开关标签编辑器：禁用会弹警告，说明受影响的功能 */
    private void toggleTagEditor() {
        boolean on = SettingsManager.isTagEditorEnabled(this);
        if (on) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("禁用标签编辑器？")
                    .setMessage("标签编辑器由第三方库 jaudiotagger 提供。\n\n"
                            + "禁用后将无法编辑歌曲标签（标题 / 艺术家 / 专辑）；"
                            + "长按本地歌曲时只会显示「屏蔽所在文件夹」。\n\n"
                            + "已保存的歌曲不受影响，可随时重新启用。\n\n确定禁用吗？")
                    .setPositiveButton("禁用", (d, w) -> {
                        SettingsManager.setTagEditorEnabled(this, false);
                        refreshValues();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } else {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("启用标签编辑器")
                    .setMessage("标签编辑器可修改音频文件的标题 / 艺术家 / 专辑（直接写入文件）。\n\n"
                            + "它基于第三方库 jaudiotagger，为纯 Java 实现；"
                            + "部分音频格式可能改写失败——失败时不会损坏原文件，只会提示保存失败。\n\n确定启用吗？")
                    .setPositiveButton("启用", (d, w) -> {
                        SettingsManager.setTagEditorEnabled(this, true);
                        refreshValues();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }
    }

    /** 开关桌面悬浮歌词（需悬浮窗权限） */
    private void toggleFloatLyric() {
        boolean on = com.chumosplayer.util.SettingsManager.isFloatLyric(this);
        if (!on) {
            // 开启前先检查悬浮窗权限
            if (android.os.Build.VERSION.SDK_INT >= 23
                    && !android.provider.Settings.canDrawOverlays(this)) {
                new android.app.AlertDialog.Builder(this)
                        .setTitle("需要悬浮窗权限")
                        .setMessage("桌面悬浮歌词需要在其他应用上方显示，请授予悬浮窗权限。")
                        .setPositiveButton("去授权", (d, w) -> {
                            try {
                                startActivity(new android.content.Intent(
                                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        android.net.Uri.parse("package:" + getPackageName())));
                            } catch (Exception ignore) { }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                return;
            }
            com.chumosplayer.util.SettingsManager.setFloatLyric(this, true);
            startService(new android.content.Intent(this,
                    com.chumosplayer.FloatingLyricsService.class));
        } else {
            com.chumosplayer.util.SettingsManager.setFloatLyric(this, false);
            stopService(new android.content.Intent(this,
                    com.chumosplayer.FloatingLyricsService.class));
        }
        refreshValues();
    }

    private void toggleBass() {
        boolean on = !SettingsManager.isBassBoost(this);
        SettingsManager.setBassBoost(this, on);
        if (bound && playService != null) playService.setBassBoost(on);
        refreshValues();
    }

    private void toggleVirtual() {
        boolean on = !SettingsManager.isVirtualizer(this);
        SettingsManager.setVirtualizer(this, on);
        if (bound && playService != null) playService.setVirtualizer(on);
        refreshValues();
    }

    /** 均衡器预设选择（含总开关） */
    private void pickEqPreset() {
        String[] presets = (bound && playService != null)
                ? playService.getEqPresetNames() : new String[0];
        if (presets.length == 0) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("均衡器")
                    .setMessage("均衡器需在开始播放后可用。\n\n开始播放一首歌后再进入此页即可调节。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        boolean enabled = SettingsManager.isEqEnabled(this);
        final String[] items = new String[presets.length + 1];
        items[0] = enabled ? "✔ 已开启均衡器" : "开启均衡器";
        System.arraycopy(presets, 0, items, 1, presets.length);
        int checked = enabled ? SettingsManager.getEqPreset(this) + 1 : 0;
        new android.app.AlertDialog.Builder(this)
                .setTitle("均衡器")
                .setSingleChoiceItems(items, checked, (d, which) -> {
                    if (which == 0) {
                        boolean newState = !SettingsManager.isEqEnabled(this);
                        SettingsManager.setEqEnabled(this, newState);
                        if (bound && playService != null) playService.setEqEnabled(newState);
                    } else {
                        SettingsManager.setEqEnabled(this, true);
                        SettingsManager.setEqPreset(this, which - 1);
                        if (bound && playService != null) {
                            playService.setEqEnabled(true);
                            playService.setEqPreset(which - 1);
                        }
                    }
                    refreshValues();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ---- APlayer 完整功能移植：设置项 ----

    private static final String[] FONT_LABELS = {"小 (85%)", "标准 (100%)", "大 (115%)", "特大 (130%)"};
    private static final String[] AUTO_PLAY_LABELS = {"关闭", "插入耳机时", "启动应用时"};
    private static final String[] RG_MODE_LABELS = {"关闭", "单曲增益 (Track)", "专辑增益 (Album)"};

    // ---- FFmpeg 解码方式（APlayer 的 Decoder mode）----
    private void pickDecoderMode() {
        int cur = SettingsManager.getDecoderMode(this);
        new android.app.AlertDialog.Builder(this)
                .setTitle("音频解码方式")
                .setSingleChoiceItems(DECODER_LABELS, cur, (d, which) -> {
                    SettingsManager.setDecoderMode(this, which);
                    refreshValues();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickFontScale() {
        int cur = SettingsManager.getFontScaleIndex(this);
        new android.app.AlertDialog.Builder(this)
                .setTitle("界面字体大小")
                .setSingleChoiceItems(FONT_LABELS, cur, (d, which) -> {
                    SettingsManager.setFontScaleIndex(this, which);
                    d.dismiss();
                    recreate(); // 让新字号立即生效
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void toggleLyricTranslation() {
        SettingsManager.setLyricTranslation(this, !SettingsManager.isLyricTranslation(this));
        refreshValues();
    }

    private void toggleIgnoreFocus() {
        SettingsManager.setIgnoreAudioFocus(this, !SettingsManager.isIgnoreAudioFocus(this));
        refreshValues();
    }

    private void toggleBreakpoint() {
        SettingsManager.setRememberPosition(this, !SettingsManager.isRememberPosition(this));
        if (!SettingsManager.isRememberPosition(this)) {
            com.chumosplayer.util.PlayStateStore.clear(this);
        }
        refreshValues();
    }

    private void pickAutoPlay() {
        int cur = SettingsManager.getAutoPlay(this);
        new android.app.AlertDialog.Builder(this)
                .setTitle("自动播放")
                .setSingleChoiceItems(AUTO_PLAY_LABELS, cur, (d, which) -> {
                    SettingsManager.setAutoPlay(this, which);
                    refreshValues();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickSkipIntroOutro() {
        final boolean on = SettingsManager.isSkipIntroOutro(this);
        String cur = on ? ("已开启 · 片头 " + SettingsManager.getSkipIntroSec(this)
                + " 秒 / 片尾 " + SettingsManager.getSkipOutroSec(this) + " 秒") : "已关闭";
        String[] items = {"关闭", "开启…"};
        new android.app.AlertDialog.Builder(this)
                .setTitle("跳过片头片尾 · 当前：" + cur)
                .setSingleChoiceItems(items, on ? 1 : 0, (d, which) -> {
                    if (which == 0) {
                        SettingsManager.setSkipIntroOutro(this, false);
                        refreshValues();
                        d.dismiss();
                    } else {
                        SettingsManager.setSkipIntroOutro(this, true);
                        d.dismiss();
                        pickSkipSeconds(true);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickSkipSeconds(final boolean intro) {
        final int[] opts = {0, 3, 5, 10, 15, 30, 60};
        String[] labels = new String[opts.length];
        for (int i = 0; i < opts.length; i++) labels[i] = opts[i] == 0 ? "不跳过" : opts[i] + " 秒";
        int curSec = intro ? SettingsManager.getSkipIntroSec(this) : SettingsManager.getSkipOutroSec(this);
        int checked = 0;
        for (int i = 0; i < opts.length; i++) if (opts[i] == curSec) checked = i;
        new android.app.AlertDialog.Builder(this)
                .setTitle(intro ? "片头跳过秒数" : "片尾跳过秒数")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    if (intro) SettingsManager.setSkipIntroSec(this, opts[which]);
                    else SettingsManager.setSkipOutroSec(this, opts[which]);
                    d.dismiss();
                    if (intro) pickSkipSeconds(false);
                    else refreshValues();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickReplayGain() {
        final int mode = SettingsManager.getReplayGainMode(this);
        final int preamp = SettingsManager.getReplayGainPreamp(this);
        final boolean peak = SettingsManager.isReplayGainPeakProtection(this);
        final String[] items = {
                "关闭",
                "单曲增益 (Track)",
                "专辑增益 (Album)",
                "预放大：" + (preamp > 0 ? "+" : "") + preamp + " dB…",
                "峰值保护：" + (peak ? "开" : "关")
        };
        new android.app.AlertDialog.Builder(this)
                .setTitle("ReplayGain 音量平衡")
                .setItems(items, (d, which) -> {
                    if (which <= 2) {
                        SettingsManager.setReplayGainMode(this, which);
                        refreshValues();
                    } else if (which == 3) {
                        pickReplayGainPreamp();
                    } else {
                        SettingsManager.setReplayGainPeakProtection(this, !peak);
                        refreshValues();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickReplayGainPreamp() {
        final int[] opts = {-6, -3, 0, 3, 6, 9, 12};
        String[] labels = new String[opts.length];
        for (int i = 0; i < opts.length; i++) {
            labels[i] = (opts[i] > 0 ? "+" : "") + opts[i] + " dB";
        }
        int cur = SettingsManager.getReplayGainPreamp(this);
        int checked = 2;
        for (int i = 0; i < opts.length; i++) if (opts[i] == cur) checked = i;
        new android.app.AlertDialog.Builder(this)
                .setTitle("ReplayGain 预放大")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    SettingsManager.setReplayGainPreamp(this, opts[which]);
                    d.dismiss();
                    refreshValues();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void toggleKeepScreen() {
        SettingsManager.setKeepScreenOn(this, !SettingsManager.isKeepScreenOn(this));
        refreshValues();
    }

    private void pickScanFilter() {
        final int[] opts = {0, 10, 30, 60};
        String[] labels = {"不过滤", "10 秒", "30 秒（默认）", "60 秒"};
        int cur = SettingsManager.getScanMinDurationSec(this);
        int checked = 2;
        for (int i = 0; i < opts.length; i++) if (opts[i] == cur) checked = i;
        new android.app.AlertDialog.Builder(this)
                .setTitle("过滤短音频")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    SettingsManager.setScanMinDurationSec(this, opts[which]);
                    refreshValues();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void toggleShowFileName() {
        SettingsManager.setShowFileName(this, !SettingsManager.isShowFileName(this));
        refreshValues();
    }

    private void restoreDeletedSongs() {
        final int n = com.chumosplayer.util.TrashManager.trashCount();
        if (n <= 0) {
            Toast.makeText(this, "回收站里没有可恢复的歌曲", Toast.LENGTH_SHORT).show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("恢复误删歌曲")
                .setMessage("回收站里有 " + n + " 个文件，将按原路径恢复并重新扫描。")
                .setPositiveButton("恢复", (d, w) -> {
                    final android.content.Context app = getApplicationContext();
                    new Thread(() -> {
                        int count = com.chumosplayer.util.TrashManager.restoreAll(app);
                        runOnUiThread(() -> {
                            Toast.makeText(SettingsActivity.this,
                                    count > 0 ? "已恢复 " + count + " 个文件" : "恢复失败",
                                    Toast.LENGTH_SHORT).show();
                            refreshValues();
                        });
                    }, "restore-trash").start();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void clearCache() {
        final long size = com.chumosplayer.util.CacheTools.cacheSize(this);
        new android.app.AlertDialog.Builder(this)
                .setTitle("清除缓存")
                .setMessage("当前缓存占用：" + com.chumosplayer.util.CacheTools.formatSize(size)
                        + "\n\n只清理封面解码 / 临时文件等缓存，不会删除歌曲、歌单和设置。")
                .setPositiveButton("清除", (d, w) -> {
                    com.chumosplayer.util.CacheTools.clear(this);
                    Toast.makeText(this, "缓存已清除", Toast.LENGTH_SHORT).show();
                    refreshValues();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void refreshValues() {
        int dm = SettingsManager.getDarkMode(this);
        tvDark.setText(dm >= 0 && dm < DARK_LABELS.length ? DARK_LABELS[dm] : DARK_LABELS[0]);
        int ac = SettingsManager.getAccent(this);
        tvAccent.setText(ac >= 0 && ac < ACCENT_LABELS.length ? ACCENT_LABELS[ac] : ACCENT_LABELS[0]);
        tvSpeed.setText(speedLabel(SettingsManager.getSpeed(this)));
        tvRecent.setText(SettingsManager.getRecentDays(this) + " 天");
        tvEq.setText(SettingsManager.isEqEnabled(this) ? "已开启" : "关闭");
        tvBass.setText(SettingsManager.isBassBoost(this) ? "已开启" : "关闭");
        tvVirtual.setText(SettingsManager.isVirtualizer(this) ? "已开启" : "关闭");
        tvFloat.setText(SettingsManager.isFloatLyric(this) ? "已开启" : "关闭");
        tvTagEditor.setText(SettingsManager.isTagEditorEnabled(this) ? "已启用" : "已禁用");
        tvGreeting.setText(greetingLabel(SettingsManager.getGreetingDelayMs(this)));
        tvSleep.setText(sleepLabel());
        int ls = SettingsManager.getLyricSource(this);
        tvLyricSrc.setText(ls >= 0 && ls < LYRIC_SRC_LABELS.length
                ? LYRIC_SRC_LABELS[ls] : LYRIC_SRC_LABELS[0]);
        tvCoverFetch.setText(SettingsManager.isCoverFetch(this) ? "已开启" : "已关闭");
        int scanN = SettingsManager.getScanDirs(this).size();
        tvScanList.setText(scanN == 0 ? "未添加" : "已添加 " + scanN + " 个");
        tvHomeTabs.setText(SettingsManager.getHomeTabs(this).size() + " 项");
        tvWebdav.setText(SettingsManager.isWebDavConfigured(this) ? "已配置" : "未配置");
        tvSmb.setText(SettingsManager.isSmbConfigured(this) ? "已配置" : "未配置");
        int shake = SettingsManager.getShakeLevel(this);
        tvShake.setText(shake >= 0 && shake < SHAKE_LABELS.length
                ? SHAKE_LABELS[shake] : SHAKE_LABELS[0]);
        tvUnplug.setText(SettingsManager.isPauseOnUnplug(this) ? "已开启" : "已关闭");
        tvLyricOffset.setText(lyricOffsetLabel());
        if (tvBtLyric != null) {
            tvBtLyric.setText(SettingsManager.isBluetoothLyricEnabled(this)
                    ? "已开启" : "已关闭");
        }
        int fs = SettingsManager.getFontScaleIndex(this);
        if (tvFontScale != null) {
            tvFontScale.setText(FONT_LABELS[Math.max(0, Math.min(fs, FONT_LABELS.length - 1))]);
        }
        if (tvLyricTrans != null) {
            tvLyricTrans.setText(SettingsManager.isLyricTranslation(this) ? "已开启" : "已关闭");
        }
        if (tvFocus != null) {
            tvFocus.setText(SettingsManager.isIgnoreAudioFocus(this) ? "已忽略" : "跟随系统");
        }
        if (tvBreakpoint != null) {
            tvBreakpoint.setText(SettingsManager.isRememberPosition(this) ? "已开启" : "已关闭");
        }
        if (tvAutoPlay != null) {
            int ap = SettingsManager.getAutoPlay(this);
            tvAutoPlay.setText(AUTO_PLAY_LABELS[Math.max(0, Math.min(ap, 2))]);
        }
        if (tvSkip != null) {
            tvSkip.setText(SettingsManager.isSkipIntroOutro(this)
                    ? "片头 " + SettingsManager.getSkipIntroSec(this) + "s / 片尾 "
                    + SettingsManager.getSkipOutroSec(this) + "s"
                    : "已关闭");
        }
        if (tvRg != null) {
            int rg = SettingsManager.getReplayGainMode(this);
            tvRg.setText(rg <= 0 ? "关闭"
                    : (RG_MODE_LABELS[Math.min(rg, 2)] + (rg > 0
                    ? " (" + (SettingsManager.getReplayGainPreamp(this) >= 0 ? "+" : "")
                    + SettingsManager.getReplayGainPreamp(this) + "dB)" : "")));
        }
        if (tvKeepScreen != null) {
            tvKeepScreen.setText(SettingsManager.isKeepScreenOn(this) ? "已开启" : "已关闭");
        }
        if (tvScanFilter != null) {
            int sec = SettingsManager.getScanMinDurationSec(this);
            tvScanFilter.setText(sec == 0 ? "不过滤" : sec + " 秒");
        }
        if (tvShowFilename != null) {
            tvShowFilename.setText(SettingsManager.isShowFileName(this) ? "已开启" : "已关闭");
        }
        if (tvRestoreDeleted != null) {
            int tn = com.chumosplayer.util.TrashManager.trashCount();
            tvRestoreDeleted.setText(tn > 0 ? "可恢复 " + tn + " 个" : "回收站为空");
        }
        if (tvClearCache != null) {
            tvClearCache.setText(com.chumosplayer.util.CacheTools.formatSize(
                    com.chumosplayer.util.CacheTools.cacheSize(this)));
        }
        if (tvDecoder != null) {
            int dmode = SettingsManager.getDecoderMode(this);
            tvDecoder.setText(DECODER_LABELS[Math.max(0, Math.min(dmode, DECODER_LABELS.length - 1))]);
        }
        tvSystemApp.setText(com.chumosplayer.util.SystemAppInstaller.isSystemApp(this)
                ? "已是系统应用" : "未安装（需 Root）");
        updateGrantStatus();
    }

    /** 安装为系统应用：把本应用 APK 写入 /system/framework（需要 Root，重启后生效） */
    private void installAsSystemApp() {
        if (com.chumosplayer.util.SystemAppInstaller.isSystemApp(this)) {
            Toast.makeText(this, "当前已经是系统应用，无需重复安装", Toast.LENGTH_SHORT).show();
            return;
        }
        // 第一步：先主动申请 Root 权限（触发 Magisk / KernelSU 授权弹窗）
        final java.util.concurrent.atomic.AtomicBoolean cancelled =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final android.app.AlertDialog asking = new android.app.AlertDialog.Builder(this)
                .setTitle("申请 Root 权限")
                .setMessage("安装为系统应用需要 Root 权限。\n\n"
                        + "即将触发 Root 管理器的授权弹窗，请选择「允许」。")
                .setPositiveButton(null, null)
                .setNegativeButton(android.R.string.cancel,
                        (d, w) -> cancelled.set(true))
                .setOnCancelListener(d -> cancelled.set(true))
                .create();
        asking.show();
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            final com.chumosplayer.util.SystemAppInstaller.Result root =
                    com.chumosplayer.util.SystemAppInstaller.requestRoot();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || cancelled.get()) return;
                try { asking.dismiss(); } catch (Exception ignore) { }
                if (!root.ok) {
                    new android.app.AlertDialog.Builder(this)
                            .setTitle("未获得 Root 权限")
                            .setMessage(root.message)
                            .setPositiveButton("重试", (d, w) -> installAsSystemApp())
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                    return;
                }
                showSystemAppConfirmDialog();
            });
        }, "root-request").start();
    }

    /** Root 已授权后的安装确认弹窗 */
    private void showSystemAppConfirmDialog() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("安装为系统应用（已获得 Root 权限）")
                .setMessage("将把当前版本的安装包写入系统分区：\n\n"
                        + "· 目标位置：" + com.chumosplayer.util.SystemAppInstaller.TARGET_PATH + "\n"
                        + "· 若系统分区只读（Magisk / KernelSU 等环境），会自动改用同名系统模块，"
                        + "重启后挂载到上述位置\n\n"
                        + "重启后本应用会成为系统自带的软件（恢复出厂 / 卸载更新都无法移除），"
                        + "安装过程中请不要中断。\n\n确定开始安装吗？")
                .setPositiveButton("开始安装", (d, w) -> runSystemAppInstall())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void runSystemAppInstall() {
        final android.app.AlertDialog progress = new android.app.AlertDialog.Builder(this)
                .setTitle("正在安装为系统应用")
                .setMessage("正在写入系统分区，请稍候…\n安装过程中请不要中断。")
                .setCancelable(false)
                .create();
        progress.show();
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            final com.chumosplayer.util.SystemAppInstaller.Result result =
                    com.chumosplayer.util.SystemAppInstaller.install(app);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                try { progress.dismiss(); } catch (Exception ignore) { }
                refreshValues();
                if (result.ok) {
                    new android.app.AlertDialog.Builder(this)
                            .setTitle("安装成功")
                            .setMessage(result.message + "\n\n重启设备后生效，现在重启吗？")
                            .setPositiveButton("立即重启", (dd, ww) -> new Thread(() -> {
                                boolean rebooted =
                                        com.chumosplayer.util.SystemAppInstaller.reboot();
                                if (!rebooted) {
                                    runOnUiThread(() -> Toast.makeText(this,
                                            "重启命令发送失败，请手动重启设备",
                                            Toast.LENGTH_LONG).show());
                                }
                            }, "system-app-reboot").start())
                            .setNegativeButton("稍后手动重启", null)
                            .show();
                } else {
                    new android.app.AlertDialog.Builder(this)
                            .setTitle("安装失败")
                            .setMessage(result.message)
                            .setPositiveButton("知道了", null)
                            .show();
                }
            });
        }, "system-app-install").start();
    }

    private String greetingLabel(int delayMs) {
        for (int i = 0; i < GREETING_DELAYS.length; i++) {
            if (GREETING_DELAYS[i] == delayMs) return GREETING_LABELS[i];
        }
        return delayMs < 0 ? "不弹出" : (delayMs / 1000.0) + " 秒后";
    }

    private String speedLabel(float s) {
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - s) < 0.001f) return SPEED_LABELS[i];
        }
        return s + "x";
    }

    private void pickDarkMode() {
        int cur = SettingsManager.getDarkMode(this);
        new android.app.AlertDialog.Builder(this)
                .setTitle("深色模式")
                .setSingleChoiceItems(DARK_LABELS, cur, (d, which) -> {
                    SettingsManager.setDarkMode(this, which);
                    refreshValues();
                    d.dismiss();
                    recreate(); // 主题可能换了（深色 ↔ 纯黑），重新 inflate
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 主题色：顶栏 / 标签栏 / 高亮色，与深浅、纯黑可自由组合 */
    private void pickAccent() {
        int cur = SettingsManager.getAccent(this);
        new android.app.AlertDialog.Builder(this)
                .setTitle("主题色")
                .setMessage("影响顶栏、标签栏与强调色；与深色 / 纯黑模式可自由组合。")
                .setSingleChoiceItems(ACCENT_LABELS, cur, (d, which) -> {
                    SettingsManager.setAccent(this, which);
                    refreshValues();
                    d.dismiss();
                    recreate(); // 重新 inflate 才会套上新主题
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickSpeed() {
        float cur = SettingsManager.getSpeed(this);
        int sel = 1;
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - cur) < 0.001f) sel = i;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("播放速度")
                .setSingleChoiceItems(SPEED_LABELS, sel, (d, which) -> {
                    SettingsManager.setSpeed(this, SPEEDS[which]);
                    refreshValues();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickRecent() {
        int cur = SettingsManager.getRecentDays(this);
        int sel = 1;
        for (int i = 0; i < RECENT_DAYS.length; i++) {
            if (RECENT_DAYS[i] == cur) sel = i;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("最近添加窗口")
                .setSingleChoiceItems(RECENT_LABELS, sel, (d, which) -> {
                    SettingsManager.setRecentDays(this, RECENT_DAYS[which]);
                    refreshValues();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 问候语弹出时间：下次启动生效 */
    private void pickGreeting() {
        int cur = SettingsManager.getGreetingDelayMs(this);
        int sel = 0;
        for (int i = 0; i < GREETING_DELAYS.length; i++) {
            if (GREETING_DELAYS[i] == cur) sel = i;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("问候语弹出时间")
                .setMessage("控制每次启动时顶部问候语（欢迎语 / 时段问候）弹出的时机。"
                        + "\n暖心小提示另有节奏，不受此项影响。")
                .setSingleChoiceItems(GREETING_LABELS, sel, (d, which) -> {
                    SettingsManager.setGreetingDelayMs(this, GREETING_DELAYS[which]);
                    refreshValues();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 睡眠定时：到点自动暂停，或本首歌结束后暂停 */
    private void pickSleep() {
        if (!bound || playService == null) {
            Toast.makeText(this, "播放服务还没就绪，稍后再试", Toast.LENGTH_SHORT).show();
            return;
        }
        int sel = 0;
        if (playService.isSleepOnSongEnd()) {
            sel = SLEEP_LABELS.length - 1;
        } else if (playService.sleepRemainingMs() > 0) {
            long min = playService.sleepRemainingMs() / 60000L + 1; // 向上取整便于回显
            for (int i = 0; i < SLEEP_MINUTES.length; i++) {
                if (SLEEP_MINUTES[i] > 0 && Math.abs(SLEEP_MINUTES[i] - min) <= 5) sel = i;
            }
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("睡眠定时")
                .setMessage("到点自动暂停播放；选「本首歌结束」则在当前歌曲播完后暂停。"
                        + "\n（定时为运行时状态，重启 app 后回到关闭）")
                .setSingleChoiceItems(SLEEP_LABELS, sel, (d, which) -> {
                    int v = SLEEP_MINUTES[which];
                    if (v < 0) {
                        playService.setSleepMinutes(0);
                        playService.setSleepOnSongEnd(true);
                    } else {
                        playService.setSleepOnSongEnd(false);
                        playService.setSleepMinutes(v);
                    }
                    refreshValues();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 手动扫描：选目录 → 记录并触发媒体扫描，本地音乐列表即可看到其中的歌 */
    private void addScanDir() {
        com.chumosplayer.util.DirPickerDialog.show(this,
                android.os.Environment.getExternalStorageDirectory(), dir -> {
                    if (dir == null) return;
                    com.chumosplayer.util.SettingsManager.addScanDir(this,
                            dir.getAbsolutePath());
                    com.chumosplayer.util.MusicLoader.scanDirectory(this, dir);
                    refreshValues();
                    Toast.makeText(this, "已添加并开始扫描：" + dir.getName(),
                            Toast.LENGTH_SHORT).show();
                });
    }

    /** 查看/移除已添加的扫描目录 */
    private void showScanDirs() {
        final java.util.List<String> dirs = new java.util.ArrayList<>(
                SettingsManager.getScanDirs(this));
        if (dirs.isEmpty()) {
            Toast.makeText(this, "还没有手动添加的扫描目录", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] items = dirs.toArray(new String[0]);
        new android.app.AlertDialog.Builder(this)
                .setTitle("已添加的扫描目录")
                .setItems(items, (d, which) -> {
                    final String pick = items[which];
                    new android.app.AlertDialog.Builder(SettingsActivity.this)
                            .setTitle("移除扫描目录")
                            .setMessage("移除后，该目录下未被媒体库收录的歌将不再出现在本地列表：\n\n" + pick)
                            .setPositiveButton("移除", (dd, ww) -> {
                                SettingsManager.removeScanDir(SettingsActivity.this, pick);
                                refreshValues();
                                Toast.makeText(SettingsActivity.this, "已移除",
                                        Toast.LENGTH_SHORT).show();
                            })
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /** 开关「联网补全封面」 */
    private void toggleCoverFetch() {
        SettingsManager.setCoverFetch(this, !SettingsManager.isCoverFetch(this));
        refreshValues();
    }

    /** 首页本地音乐的分类标签：多选，至少保留一个 */
    private void pickHomeTabs() {
        final java.util.Set<String> cur = SettingsManager.getHomeTabs(this);
        final boolean[] checked = new boolean[SettingsManager.TAB_KEYS.length];
        for (int i = 0; i < checked.length; i++) {
            checked[i] = cur.contains(SettingsManager.TAB_KEYS[i]);
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("本地音乐分类标签")
                .setMessage("勾选首页「本地音乐」下要显示的分类，可只留常用的几个。")
                .setMultiChoiceItems(TAB_LABELS, checked,
                        (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("保存", (d, w) -> {
                    java.util.Set<String> sel = new java.util.HashSet<>();
                    for (int i = 0; i < checked.length; i++) {
                        if (checked[i]) sel.add(SettingsManager.TAB_KEYS[i]);
                    }
                    if (sel.isEmpty()) {
                        Toast.makeText(SettingsActivity.this, "至少保留一个分类",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    SettingsManager.setHomeTabs(SettingsActivity.this, sel);
                    refreshValues();
                    Toast.makeText(SettingsActivity.this,
                            "已更新，重新进入本地音乐页生效", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 在线歌词音源优先级：先试所选源，取不到自动落备选源 */
    private void pickLyricSource() {
        int cur = SettingsManager.getLyricSource(this);
        new android.app.AlertDialog.Builder(this)
                .setTitle("在线歌词音源（失败自动换源）")
                .setSingleChoiceItems(LYRIC_SRC_LABELS, cur, (d, which) -> {
                    SettingsManager.setLyricSource(this, which);
                    refreshValues();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private String sleepLabel() {        if (bound && playService != null) {
            if (playService.isSleepOnSongEnd()) return "本首歌结束";
            long remain = playService.sleepRemainingMs();
            if (remain > 0) {
                long sec = remain / 1000;
                return String.format(java.util.Locale.CHINA, "剩余 %d:%02d",
                        sec / 60, sec % 60);
            }
        }
        return "关闭";
    }
}

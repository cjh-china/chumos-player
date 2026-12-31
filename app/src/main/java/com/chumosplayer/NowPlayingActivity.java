package com.chumosplayer;

import android.animation.ObjectAnimator;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.chumosplayer.model.Song;
import com.chumosplayer.playback.PlayService;
import com.chumosplayer.util.CoverLoader;
import com.chumosplayer.util.LrcParser;

import java.util.ArrayList;
import java.util.List;

/** APlayer 风格全屏播放页：大封面 + 进度 + 歌词 */
public class NowPlayingActivity extends AppCompatActivity implements PlayService.Listener {

    public static final String EXTRA_SHOW_LYRICS = "show_lyrics";

    private ImageView ivCover;
    private android.view.View coverContainer;
    private TextView tvTitle, tvSubtitle, tvCur, tvTotal;
    /** 下一首预告（随机模式下隐藏） */
    private TextView tvNpNext;
    private SeekBar seekBar;
    private ImageButton btnPlay;
    /** 播放模式按钮（列表循环/随机/单曲循环） */
    private ImageButton btnMode;
    /** 队列按钮 */
    private ImageButton btnQueue;
    /** 收藏按钮 */
    private ImageButton btnLike;
    /** 播放页快捷工具：倍速 / 定时标签 */
    private TextView tvSpeedValue, tvTimerValue, tvAbValue;
    private boolean userSeeking = false;
    private boolean bound = false;
    private PlayService playService;

    /** 当前已知的总时长（播放器实测值优先，取不到时用歌曲元数据兜底） */
    private int knownDuration;
    /** 当前绑定的歌曲；换歌时重置时长与 seek 缓存 */
    private Song boundSong;
    /** 松手后希望到达的位置：播放器真正跳过去之前先显示它，避免进度条"弹回原位" */
    private int seekTargetMs = -1;
    private long seekTargetAt;
    /** 等待播放器跟上 seek 目标的最长时间 */
    private static final long SEEK_SETTLE_MS = 2500;

    // 歌词区（随播放高亮并滚动）
    private ScrollView scrollLyrics;
    private LinearLayout llLyrics;
    private final List<LrcParser.Line> lyricsLines = new ArrayList<>();
    private final List<TextView> lyricViews = new ArrayList<>();
    /** 歌词翻译（APlayer 歌词翻译）：每行歌词下方的译文小字，可为 null */
    private final List<TextView> translationViews = new ArrayList<>();
    private final List<LrcParser.Line> translationLines = new ArrayList<>();
    private boolean translationOnBind = false;
    private String boundTranslation = null;
    private int activeLyric = -1;
    private String boundLrc;
    private static final android.util.LruCache<String, String> TRANSLATION_CACHE =
            new android.util.LruCache<>(64);
    /** 当前高亮行的逐字信息（普通歌词为空），用于逐字高亮 */
    private List<LrcParser.Word> activeWords = java.util.Collections.emptyList();
    private int activeWord = -1;

    /** 封面黑胶缓慢旋转动画（仅无真实封面时的占位黑胶才转） */
    private ObjectAnimator coverSpin;
    /** 当前歌曲是否有真实封面；有则不旋转 */
    private boolean hasRealCover = true;
    /** 最近一次的播放状态，供封面加载回调后重算旋转 */
    private boolean isPlayingNow = false;
    /** 当前歌曲是否有歌词；有则允许在封面/歌词间切换 */
    private boolean hasLyrics = false;
    /** 当前是否显示歌词视图（有歌词时可切换） */
    private boolean showingLyrics = true;

    /** 进度驱动：PlayService 不主动回调 onProgress，这里自行定时读取并刷新进度与歌词 */
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private int toolTick;
    /** 界面是否可见：不可见时停掉 300ms 进度轮询，避免后台空耗电 */
    private boolean uiVisible = false;
    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            if (uiVisible && bound && playService != null) {
                applyProgress(playService.position(), playService.duration());
                // 定时倒计时每 3 秒刷新一次即可，不必每帧 setText
                if (++toolTick % 10 == 0) refreshTools();
            }
            if (uiVisible) uiHandler.postDelayed(this, 300);
        }
    };

    /**
     * 统一刷新进度：确定总时长、处理刚拖动的 seek 目标、更新进度条与时间文本。
     * 总时长恒定优先取播放器实测值，其次歌曲元数据，最后沿用上次已知值——
     * 任何时候都不能让进度条停留在默认的 0~100 范围（那样拖动只会 seek 到几十毫秒内，等于无法快进）。
     */
    private void applyProgress(int curMs, int totalMs) {
        if (totalMs > 0) {
            knownDuration = totalMs;
        } else if (knownDuration <= 0 && playService != null) {
            Song s = playService.currentSong();
            if (s != null && s.duration > 0) knownDuration = (int) s.duration;
        }

        if (userSeeking) {
            updateLyricsHighlight(lyricTime(curMs));
            return;
        }

        if (knownDuration > 0 && seekBar.getMax() != knownDuration) {
            seekBar.setMax(knownDuration);
            tvTotal.setText(MainActivity.formatMs(knownDuration));
        }

        int shown = curMs;
        if (seekTargetMs >= 0) {
            boolean arrived = Math.abs(curMs - seekTargetMs) < 700;
            boolean timeout = android.os.SystemClock.uptimeMillis() - seekTargetAt > SEEK_SETTLE_MS;
            if (arrived || timeout) {
                seekTargetMs = -1; // 已经跳过去（或超时放弃），交还给真实播放进度
            } else {
                shown = seekTargetMs; // 播放器还在跳，先把进度条钉在目标位置
            }
        }
        if (knownDuration > 0) {
            seekBar.setProgress(shown);
        }
        tvCur.setText(MainActivity.formatMs(shown));
        updateLyricsHighlight(lyricTime(shown));
    }

    /** 歌词时间校准：正值让歌词提前，负值延后；只影响高亮，不改变播放进度 */
    private int lyricTime(int curMs) {
        return Math.max(0, curMs
                + com.chumosplayer.util.SettingsManager.getLyricOffsetMs(this));
    }

    private final android.content.ServiceConnection conn = new android.content.ServiceConnection() {
        @Override
        public void onServiceConnected(android.content.ComponentName name, android.os.IBinder service) {
            playService = ((PlayService.PlayBinder) service).getService();
            bound = true;
            playService.addListener(NowPlayingActivity.this);
            refreshAll();
            if (uiVisible) {
                uiHandler.removeCallbacks(progressTick);
                uiHandler.post(progressTick);
            }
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
        setContentView(R.layout.activity_now_playing);
        // 播放页保持屏幕常亮（APlayer 的 Keep screen on）
        try {
            if (com.chumosplayer.util.SettingsManager.isKeepScreenOn(this)) {
                getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        } catch (Exception ignore) { }

        ivCover = findViewById(R.id.iv_np_cover);
        coverContainer = findViewById(R.id.cover_container);
        // 矮屏适配：封面宽高取「容器可用宽高较小值」且不超过原来的 280dp，避免被父容器裁切
        coverContainer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l;
            int h = b - t;
            if (w <= 0 || h <= 0) return;
            int maxSize = Math.round(280f * getResources().getDisplayMetrics().density);
            int size = Math.min(maxSize, Math.min(w, h));
            if (size <= 0) return;
            android.view.ViewGroup.LayoutParams lp = ivCover.getLayoutParams();
            if (lp.width != size || lp.height != size) {
                lp.width = size;
                lp.height = size;
                ivCover.setLayoutParams(lp);
            }
        });
        tvTitle = findViewById(R.id.tv_np_title);
        tvSubtitle = findViewById(R.id.tv_np_subtitle);
        tvNpNext = findViewById(R.id.tv_np_next);
        tvCur = findViewById(R.id.tv_np_cur);
        tvTotal = findViewById(R.id.tv_np_total);
        seekBar = findViewById(R.id.seek_np);
        btnPlay = findViewById(R.id.btn_np_play);
        btnMode = findViewById(R.id.btn_np_mode);
        btnQueue = findViewById(R.id.btn_np_queue);
        btnLike = findViewById(R.id.btn_np_like);
        scrollLyrics = findViewById(R.id.scroll_lyrics);
        llLyrics = findViewById(R.id.ll_lyrics);
        tvSpeedValue = findViewById(R.id.tv_speed_value);
        tvTimerValue = findViewById(R.id.tv_timer_value);
        tvAbValue = findViewById(R.id.tv_ab_value);

        // 播放现场快捷工具：把原本埋在设置页的操作提到一屏之内
        findViewById(R.id.tool_speed).setOnClickListener(v -> pickSpeed());
        findViewById(R.id.tool_timer).setOnClickListener(v -> pickSleep());
        findViewById(R.id.tool_eq).setOnClickListener(v -> pickEq());
        findViewById(R.id.tool_ab).setOnClickListener(v -> showAbDialog());
        findViewById(R.id.tool_more).setOnClickListener(v -> showMore());

        // 封面 / 歌词 互相切换（仅当歌曲有歌词时）
        coverContainer.setOnClickListener(v -> {
            if (hasLyrics) toggleLyricsCover();
        });
        scrollLyrics.setOnClickListener(v -> {
            if (hasLyrics) toggleLyricsCover();
        });

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        btnPlay.setOnClickListener(v -> {
            if (playService != null) playService.togglePlay();
        });
        findViewById(R.id.btn_np_next).setOnClickListener(v -> {
            if (playService != null) playService.next();
        });
        findViewById(R.id.btn_np_prev).setOnClickListener(v -> {
            if (playService != null) playService.prev();
        });
        findViewById(R.id.btn_np_mode).setOnClickListener(v -> {
            if (playService == null) {
                android.widget.Toast.makeText(this, "播放服务还没就绪",
                        android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            int m = playService.cyclePlayMode();
            android.widget.Toast.makeText(this,
                    com.chumosplayer.playback.PlayService.modeName(m),
                    android.widget.Toast.LENGTH_SHORT).show();
        });
        btnQueue.setOnClickListener(v -> showQueue());
        btnLike.setOnClickListener(v -> {
            Song cur = playService != null ? playService.currentSong() : null;
            if (cur == null) {
                android.widget.Toast.makeText(this, "还没有正在播放的歌曲",
                        android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            boolean now = com.chumosplayer.util.Favorites.toggle(this, cur);
            btnLike.setImageResource(now ? R.drawable.ic_favorite : R.drawable.ic_favorite_border);
            android.widget.Toast.makeText(this,
                    now ? "已加入我的收藏 ♥" : "已取消收藏",
                    android.widget.Toast.LENGTH_SHORT).show();
        });
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) tvCur.setText(MainActivity.formatMs(progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) { userSeeking = true; }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                userSeeking = false;
                // 总时长未知时进度条量程不可信（默认只有 0~100），seek 只会跳到开头，直接忽略
                if (knownDuration <= 0) return;
                int target = sb.getProgress();
                // 先把 UI 钉在目标位置，等播放器真的跳过去再交还给实时进度，避免"松手弹回"
                seekTargetMs = target;
                seekTargetAt = android.os.SystemClock.uptimeMillis();
                tvCur.setText(MainActivity.formatMs(target));
                if (playService != null) playService.seekTo(target);
            }
        });

        bindService(new Intent(this, PlayService.class), conn, android.content.Context.BIND_AUTO_CREATE);
    }

    /** 播放队列：交给底部弹层，可切歌 / 排序 / 移除 / 清空 */
    private void showQueue() {
        com.chumosplayer.util.QueueSheet.show(this);
    }

    // ---- 播放现场快捷工具 ----

    /** 状态可见：工具行实时显示当前倍速与睡眠定时剩余 */
    private void refreshTools() {
        if (tvSpeedValue != null) {
            tvSpeedValue.setText(String.valueOf(
                    com.chumosplayer.util.SettingsManager.getSpeed(this)) + "x");
        }
        if (tvAbValue != null) {
            if (playService != null && playService.isAbActive()) {
                tvAbValue.setText(R.string.ab_on);
                tvAbValue.setTextColor(com.chumosplayer.util.QueueSheet.accent(this));
            } else if (playService != null && playService.abStart() >= 0) {
                tvAbValue.setText("A ·");
                tvAbValue.setTextColor(com.chumosplayer.util.QueueSheet.accent(this));
            } else {
                tvAbValue.setText(R.string.ab_off);
                tvAbValue.setTextColor(getResources().getColor(R.color.text_secondary));
            }
        }
        if (tvTimerValue == null) return;
        if (playService == null) {
            tvTimerValue.setText(R.string.tool_timer);
            return;
        }
        if (playService.isSleepOnSongEnd()) {
            tvTimerValue.setText("本首结束");
        } else {
            long remain = playService.sleepRemainingMs();
            tvTimerValue.setText(remain > 0
                    ? "剩 " + (remain / 60000L + 1) + " 分"
                    : getString(R.string.tool_timer));
        }
    }

    private void pickSpeed() {
        final float[] speeds = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
        final String[] labels = {"0.75x", "1.0x", "1.25x", "1.5x", "2.0x"};
        float cur = com.chumosplayer.util.SettingsManager.getSpeed(this);
        int sel = 1;
        for (int i = 0; i < speeds.length; i++) {
            if (Math.abs(speeds[i] - cur) < 0.001f) sel = i;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("播放速度")
                .setMessage("Android 6.0 及以上支持变速播放（不影响音调）。")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    com.chumosplayer.util.SettingsManager.setSpeed(this, speeds[which]);
                    if (playService != null) playService.setSpeed(speeds[which]);
                    refreshTools();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickSleep() {
        if (playService == null) {
            android.widget.Toast.makeText(this, "播放服务还没就绪",
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] labels = {"关闭", "15 分钟", "30 分钟", "60 分钟", "本首歌结束"};
        final int[] minutes = {0, 15, 30, 60, -1};
        new android.app.AlertDialog.Builder(this)
                .setTitle("睡眠定时")
                .setSingleChoiceItems(labels, 0, (d, which) -> {
                    int v = minutes[which];
                    if (v < 0) {
                        playService.setSleepMinutes(0);
                        playService.setSleepOnSongEnd(true);
                    } else {
                        playService.setSleepOnSongEnd(false);
                        playService.setSleepMinutes(v);
                    }
                    refreshTools();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickEq() {
        String[] presets = playService == null
                ? new String[0] : playService.getEqPresetNames();
        if (presets.length == 0) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("音效")
                    .setMessage("开始播放一首歌后即可调节均衡器 / 重低音 / 环绕声。")
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        boolean enabled = com.chumosplayer.util.SettingsManager.isEqEnabled(this);
        String[] items = new String[presets.length + 1];
        items[0] = "关闭音效";
        System.arraycopy(presets, 0, items, 1, presets.length);
        int checked = enabled
                ? com.chumosplayer.util.SettingsManager.getEqPreset(this) + 1 : 0;
        new android.app.AlertDialog.Builder(this)
                .setTitle("均衡器")
                .setSingleChoiceItems(items, checked, (d, which) -> {
                    if (which == 0) {
                        com.chumosplayer.util.SettingsManager.setEqEnabled(this, false);
                        if (playService != null) playService.setEqEnabled(false);
                    } else {
                        com.chumosplayer.util.SettingsManager.setEqEnabled(this, true);
                        com.chumosplayer.util.SettingsManager.setEqPreset(this, which - 1);
                        if (playService != null) {
                            playService.setEqEnabled(true);
                            playService.setEqPreset(which - 1);
                        }
                    }
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ---- A-B 片段复读 / 歌词时间校准（v2.1 新增）----

    private void showAbDialog() {
        if (playService == null) {
            android.widget.Toast.makeText(this, "播放服务还没就绪",
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        final int pos = playService.position();
        final int a = playService.abStart();
        final int b = playService.abEnd();
        String unset = getString(R.string.ab_unset);
        String msg = getString(R.string.ab_hint) + "\n\n"
                + "A  " + (a >= 0 ? MainActivity.formatMs(a) : unset)
                + "      B  " + (b >= 0 ? MainActivity.formatMs(b) : unset)
                + "\n当前进度  " + MainActivity.formatMs(pos);
        final String[] items = {
                getString(R.string.ab_set_a) + "  " + MainActivity.formatMs(pos),
                getString(R.string.ab_set_b) + "  " + MainActivity.formatMs(pos),
                getString(R.string.ab_clear)
        };
        new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.ab_title)
                .setMessage(msg)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        playService.setAbStart(pos);
                        android.widget.Toast.makeText(this, R.string.ab_a_set,
                                android.widget.Toast.LENGTH_SHORT).show();
                    } else if (which == 1) {
                        if (a < 0) {
                            android.widget.Toast.makeText(this, R.string.ab_need_a,
                                    android.widget.Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (pos <= a + 500) {
                            android.widget.Toast.makeText(this, R.string.ab_too_short,
                                    android.widget.Toast.LENGTH_SHORT).show();
                            return;
                        }
                        playService.setAbEnd(pos);
                        android.widget.Toast.makeText(this, R.string.ab_b_set,
                                android.widget.Toast.LENGTH_SHORT).show();
                    } else {
                        playService.clearAbRepeat();
                        android.widget.Toast.makeText(this, R.string.ab_cleared,
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                    refreshTools();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 歌词与声音不同步时用 ±5 秒偏移校准，偏好会持久化 */
    private void showLyricOffsetDialog() {
        com.chumosplayer.util.LyricOffsetDialog.show(this);
    }

    private void showMore() {
        final Song cur = playService != null ? playService.currentSong() : null;
        final String[] items = {"切换封面 / 歌词", "加入歌单", "歌曲信息",
                "桌面悬浮歌词", "歌词时间校准", "设置"};
        new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.tool_more)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            if (hasLyrics) toggleLyricsCover();
                            else android.widget.Toast.makeText(this, "这首歌还没有歌词",
                                    android.widget.Toast.LENGTH_SHORT).show();
                            break;
                        case 1:
                            if (cur != null) {
                                com.chumosplayer.util.PlaylistPicker.show(this, cur);
                            }
                            break;
                        case 2:
                            showSongInfo(cur);
                            break;
                        case 3:
                            toggleFloatLyric();
                            break;
                        case 4:
                            showLyricOffsetDialog();
                            break;
                        default:
                            startActivity(new android.content.Intent(this,
                                    com.chumosplayer.SettingsActivity.class));
                            break;
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showSongInfo(Song s) {
        if (s == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("标题：").append(s.title == null ? "未知歌曲" : s.title).append('\n');
        sb.append("歌手：").append(s.artist == null ? "未知歌手" : s.artist).append('\n');
        sb.append("专辑：").append(s.album == null ? "未知专辑" : s.album).append('\n');
        sb.append("来源：").append(s.online ? "在线" : "本地文件");
        new android.app.AlertDialog.Builder(this)
                .setTitle("歌曲信息")
                .setMessage(sb.toString())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void toggleFloatLyric() {
        boolean on = com.chumosplayer.util.SettingsManager.isFloatLyric(this);
        if (!on && android.os.Build.VERSION.SDK_INT >= 23
                && !android.provider.Settings.canDrawOverlays(this)) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("需要悬浮窗权限")
                    .setMessage("桌面悬浮歌词需要「在其他应用上层显示」权限。")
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
        com.chumosplayer.util.SettingsManager.setFloatLyric(this, !on);
        android.content.Intent i = new android.content.Intent(this,
                com.chumosplayer.FloatingLyricsService.class);
        if (on) stopService(i);
        else startService(i);
        android.widget.Toast.makeText(this, on ? "已关闭桌面歌词" : "已开启桌面歌词",
                android.widget.Toast.LENGTH_SHORT).show();
    }

    private void refreshAll() {
        if (!bound || playService == null) return;
        Song s = playService.currentSong();
        onPlayingChanged(s, playService.isPlaying());
        onProgress(playService.position(), playService.duration());
        refreshTools();
    }

    @Override
    public void onPlayingChanged(Song song, boolean playing) {
        runOnUiThread(() -> {
            btnPlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
            // 播放模式图标（切换模式时 PlayService 也会走这里刷新）
            if (btnMode != null) {
                int mode = playService != null ? playService.playMode()
                        : com.chumosplayer.util.SettingsManager.MODE_LOOP;
                btnMode.setImageResource(com.chumosplayer.playback.PlayService.modeIcon(mode));
            }
            // 收藏状态（换歌/外部改动后同步红心）
            if (btnLike != null) {
                boolean fav = song != null
                        && com.chumosplayer.util.Favorites.isFavorite(this, song);
                btnLike.setImageResource(fav ? R.drawable.ic_favorite
                        : R.drawable.ic_favorite_border);
            }
            isPlayingNow = playing;
            if (song != boundSong) {
                // 换歌：重置时长缓存与 seek 目标，并先用歌曲元数据把进度条量程设对
                boundSong = song;
                seekTargetMs = -1;
                knownDuration = (song != null && song.duration > 0) ? (int) song.duration : 0;
                if (knownDuration > 0) {
                    seekBar.setMax(knownDuration);
                    tvTotal.setText(MainActivity.formatMs(knownDuration));
                }
            }
            if (song != null) {
                tvTitle.setText(song.title);
                tvSubtitle.setText(song.subtitle());
                updateNextHint(song);
                // 加载前先当作"有封面"（不转），等结果回来再决定是否旋转占位黑胶
                hasRealCover = true;
                CoverLoader.load(ivCover, song, has -> runOnUiThread(() -> {
                    hasRealCover = has;
                    updateCoverSpin(isPlayingNow);
                    // 封面就绪后再取主色，避免拿到占位黑胶的灰
                    applyCoverBackdrop();
                }));
                bindLyrics(song);
            } else if (tvNpNext != null) {
                tvNpNext.setVisibility(View.GONE);
            }
            updateCoverSpin(playing);
            refreshTools();
        });
    }

    /** 只有"无真实封面的占位黑胶"在播放时才旋转；真实专辑封面保持正立 */
    private void updateCoverSpin(boolean playing) {
        if (coverSpin == null) {
            coverSpin = ObjectAnimator.ofFloat(ivCover, "rotation", 0f, 360f);
            coverSpin.setDuration(20000);          // 20 秒一圈
            coverSpin.setInterpolator(new LinearInterpolator());
            coverSpin.setRepeatCount(ObjectAnimator.INFINITE);
        }
        boolean shouldSpin = playing && !hasRealCover;
        if (shouldSpin) {
            if (coverSpin.isPaused()) coverSpin.resume();
            if (!coverSpin.isStarted()) coverSpin.start();
        } else {
            if (coverSpin.isStarted() && !coverSpin.isPaused()) coverSpin.pause();
            // 真实封面：转正，避免残留角度
            if (hasRealCover) ivCover.setRotation(0f);
        }
    }

    /** 下一首预告：随机模式无法预告、没有下一首时隐藏，不给用户看假的确定性 */
    private void updateNextHint(Song cur) {
        if (tvNpNext == null) return;
        Song next = playService != null ? playService.nextSong() : null;
        if (next == null || next == cur) {
            tvNpNext.setVisibility(View.GONE);
            return;
        }
        String t = next.title == null ? "未知歌曲" : next.title;
        String a = next.artist == null ? "" : next.artist.trim();
        tvNpNext.setText("下一首 · " + t + (a.isEmpty() ? "" : " — " + a));
        tvNpNext.setVisibility(View.VISIBLE);
    }

    /**
     * 用当前封面主色给整页铺一层极淡的上下渐变，让播放页带上"这张专辑的氛围"，
     * 同时不牺牲可读性：饱和度压到 0.22 以内、亮度固定在背景侧，
     * 正文用的仍是 text_primary，对比度不受封面明暗影响。
     */
    private void applyCoverBackdrop() {
        android.view.ViewGroup content = findViewById(android.R.id.content);
        if (content == null || content.getChildCount() == 0) return;
        View root = content.getChildAt(0);
        if (root == null) return;

        boolean night = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;

        int bg = resolveThemeColor(R.attr.appBg, R.color.app_bg);
        int top = coverTint(night);
        if (top == 0) {
            top = resolveThemeColor(R.attr.appAccentSoft, R.color.soft_indigo);
        }
        root.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, bg}));
    }

    /** 取封面缩略平均色并压成柔和背景色；无真实封面时返回 0 表示不可用 */
    private int coverTint(boolean night) {
        if (!hasRealCover) return 0;   // 占位黑胶的灰不要参与配色
        android.graphics.drawable.Drawable d = ivCover == null ? null : ivCover.getDrawable();
        if (!(d instanceof android.graphics.drawable.BitmapDrawable)) return 0;
        android.graphics.Bitmap src =
                ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
        if (src == null || src.isRecycled()) return 0;
        final int n = 8;
        android.graphics.Bitmap small =
                android.graphics.Bitmap.createScaledBitmap(src, n, n, true);
        long r = 0, g = 0, b = 0;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                int p = small.getPixel(x, y);
                r += (p >> 16) & 0xFF;
                g += (p >> 8) & 0xFF;
                b += p & 0xFF;
            }
        }
        if (small != src) small.recycle();
        int count = n * n;
        return soften((int) (r / count), (int) (g / count), (int) (b / count), night);
    }

    /** 平均色 → 低饱和、固定亮度的背景色 */
    private static int soften(int r, int g, int b, boolean night) {
        float[] hsv = new float[3];
        android.graphics.Color.RGBToHSV(r, g, b, hsv);
        hsv[1] = Math.min(hsv[1], 0.22f);
        hsv[2] = night ? 0.16f : 0.94f;
        return android.graphics.Color.HSVToColor(hsv);
    }

    private int resolveThemeColor(int attr, int fallbackRes) {
        android.util.TypedValue tv = new android.util.TypedValue();
        if (getTheme().resolveAttribute(attr, tv, true) && tv.data != 0) return tv.data;
        return getResources().getColor(fallbackRes);
    }

    @Override
    public void onError(String message) {
        runOnUiThread(() -> android.widget.Toast.makeText(this, message,
                android.widget.Toast.LENGTH_LONG).show());
    }

    @Override
    public void onProgress(int curMs, int totalMs) {
        runOnUiThread(() -> applyProgress(curMs, totalMs));
    }

    /** 加载并渲染歌词：优先歌曲自带 lrc，其次本地同名 .lrc；无歌词则隐藏歌词区 */
    private void bindLyrics(Song s) {
        String lrc = (s.lrc != null && !s.lrc.isEmpty())
                ? s.lrc : com.chumosplayer.util.LocalLrcLoader.load(s);
        if (lrc == null) lrc = "";
        if (lrc.equals(boundLrc)) return; // 同一首歌，避免重复构建
        boundLrc = lrc;
        lyricsLines.clear();
        lyricViews.clear();
        translationViews.clear();
        translationLines.clear();
        boundTranslation = null;
        translationOnBind = com.chumosplayer.util.SettingsManager.isLyricTranslation(this);
        llLyrics.removeAllViews();
        activeLyric = -1;
        activeWords = java.util.Collections.emptyList();
        activeWord = -1;
        if (!lrc.isEmpty()) lyricsLines.addAll(LrcParser.parse(lrc));

        if (lyricsLines.isEmpty()) {
            // 无歌词：只能显示封面，不可切换；尝试联网抓取
            hasLyrics = false;
            applyViewMode();
            tryFetchLyrics(s);
            return;
        }
        // 有歌词：默认显示歌词，点击可切到封面
        hasLyrics = true;
        showingLyrics = true;
        for (LrcParser.Line line : lyricsLines) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView tv = new TextView(this);
            tv.setText(line.text.isEmpty() ? " " : line.text);
            tv.setTextSize(16);
            tv.setTextColor(getResources().getColor(R.color.lyric_normal));
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(8), 0, translationOnBind ? dp(1) : dp(8));
            row.addView(tv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            TextView tr = null;
            if (translationOnBind) {
                tr = new TextView(this);
                tr.setTextSize(13);
                tr.setTextColor(getResources().getColor(R.color.lyric_normal));
                tr.setAlpha(0.72f);
                tr.setGravity(Gravity.CENTER);
                tr.setPadding(0, 0, 0, dp(6));
                tr.setVisibility(View.GONE);
                row.addView(tr, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            // 点击任意歌词行也可切回封面
            final boolean hasTrans = tr != null;
            row.setOnClickListener(v -> toggleLyricsCover());
            tv.setOnClickListener(v -> toggleLyricsCover());
            llLyrics.addView(row);
            lyricViews.add(tv);
            translationViews.add(tr);
            if (hasTrans) tr.setOnClickListener(v -> toggleLyricsCover());
        }
        applyViewMode();
        if (translationOnBind) {
            tryFetchTranslation(s);
        }
    }

    /** 获取并显示歌词翻译（仅网易云 tlyric）；失败不打扰用户 */
    private void tryFetchTranslation(final Song s) {
        if (s == null || !translationOnBind) return;
        final String key = s.online ? ("u:" + s.url + "#" + s.id) : ("p:" + s.path);
        String cached = TRANSLATION_CACHE.get(key);
        if (cached != null) {
            applyTranslation(cached);
            return;
        }
        new Thread(() -> {
            String tr = null;
            try {
                tr = com.chumosplayer.util.LrcFetcher.fetchTranslationBlocking(s);
            } catch (Exception ignore) { }
            final String result = tr;
            if (result == null || result.trim().isEmpty()) return;
            TRANSLATION_CACHE.put(key, result);
            runOnUiThread(() -> {
                if (!bound || playService == null || !translationOnBind) return;
                Song cur = playService.currentSong();
                if (cur == null || !key.equals(cur.online
                        ? ("u:" + cur.url + "#" + cur.id) : ("p:" + cur.path))) return;
                applyTranslation(result);
            });
        }, "lrc-translation").start();
    }

    /** 把翻译歌词按时间对到每行歌词下方 */
    private void applyTranslation(String tr) {
        if (tr == null || tr.equals(boundTranslation)) return;
        boundTranslation = tr;
        translationLines.clear();
        translationLines.addAll(LrcParser.parse(tr));
        if (translationLines.isEmpty()) return;
        for (int i = 0; i < lyricViews.size() && i < translationViews.size(); i++) {
            TextView tv = translationViews.get(i);
            if (tv == null) continue;
            long time = lyricsLines.get(i).timeMs;
            String text = null;
            for (LrcParser.Line l : translationLines) {
                if (Math.abs(l.timeMs - time) <= 250) { text = l.text; break; }
            }
            if (text != null && !text.trim().isEmpty()) {
                tv.setText(text);
                tv.setVisibility(View.VISIBLE);
            } else {
                tv.setVisibility(View.GONE);
            }
        }
    }

    /** 缺歌词时联网抓取（按设置的音源优先级）；成功后重绑歌词 */
    private void tryFetchLyrics(final Song s) {
        if (s == null) return;
        if (!s.online && s.path == null) return;
        final String key = s.online ? ("u:" + s.url) : s.path;
        com.chumosplayer.util.LrcFetcher.fetch(this, s, lrc -> {
            if (!bound || playService == null) return;
            Song cur = playService.currentSong();
            // 确认还在播放同一首歌
            if (cur == null || key == null) return;
            String curKey = cur.online ? ("u:" + cur.url) : cur.path;
            if (!key.equals(curKey)) return;
            s.lrc = lrc;
            boundLrc = null; // 允许重新绑定
            bindLyrics(s);
        });
    }

    /** 封面与歌词互相切换（仅当歌曲有歌词时可用） */
    private void toggleLyricsCover() {
        if (!hasLyrics) return;
        showingLyrics = !showingLyrics;
        applyViewMode();
    }

    /** 按当前状态应用封面 / 歌词的可见性 */
    private void applyViewMode() {
        if (!hasLyrics) {
            // 无歌词：始终显示封面
            scrollLyrics.setVisibility(View.GONE);
            coverContainer.setVisibility(View.VISIBLE);
            return;
        }
        if (showingLyrics) {
            scrollLyrics.setVisibility(View.VISIBLE);
            coverContainer.setVisibility(View.GONE);
        } else {
            scrollLyrics.setVisibility(View.GONE);
            coverContainer.setVisibility(View.VISIBLE);
        }
    }

    /** 按当前播放进度高亮对应歌词行并滚动到中间；带逐字时间时再逐词高亮 */
    private void updateLyricsHighlight(int curMs) {
        if (lyricsLines.isEmpty()) return;
        int idx = -1;
        for (int i = 0; i < lyricsLines.size(); i++) {
            if (lyricsLines.get(i).timeMs <= curMs) idx = i;
            else break;
        }
        if (idx == activeLyric) {
            updateWordHighlight(curMs); // 同一行内逐字推进
            return;
        }
        if (activeLyric >= 0 && activeLyric < lyricViews.size()) {
            TextView old = lyricViews.get(activeLyric);
            old.setTextColor(getResources().getColor(R.color.lyric_normal));
            old.setTextSize(16);
            // 还原成纯文本，去掉上一次的逐字 span
            String oldText = lyricsLines.get(activeLyric).text;
            old.setText(oldText.isEmpty() ? " " : oldText);
        }
        activeLyric = idx;
        activeWords = (idx >= 0 && idx < lyricsLines.size())
                ? lyricsLines.get(idx).words : java.util.Collections.<LrcParser.Word>emptyList();
        activeWord = -1;
        if (idx >= 0 && idx < lyricViews.size()) {
            TextView cur = lyricViews.get(idx);
            cur.setTextSize(18);
            if (activeWords.isEmpty()) {
                cur.setTextColor(getResources().getColor(R.color.lyric_highlight));
            } else {
                // 逐字行：整行用普通色，只让当前词高亮
                cur.setTextColor(getResources().getColor(R.color.lyric_normal));
                updateWordHighlight(curMs);
            }
            // 让高亮行中心对齐歌词区中心（行高变化时也居中，避免错位）
            View rowView = (View) cur.getParent();
            int target = rowView.getTop() + rowView.getHeight() / 2 - scrollLyrics.getHeight() / 2;
            scrollLyrics.smoothScrollTo(0, Math.max(0, target));
        }
    }

    /** 逐字高亮：只在当前词变化时重建 span，避免每帧重排 */
    private void updateWordHighlight(int curMs) {
        if (activeWords.isEmpty()) return;
        if (activeLyric < 0 || activeLyric >= lyricViews.size()) return;
        int i = com.chumosplayer.util.LyricWord.indexAt(activeWords, curMs);
        if (i == activeWord) return;
        activeWord = i;
        TextView tv = lyricViews.get(activeLyric);
        tv.setText(com.chumosplayer.util.LyricWord.render(activeWords, curMs,
                getResources().getColor(R.color.lyric_normal),
                getResources().getColor(R.color.lyric_highlight)));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onStart() {
        super.onStart();
        uiVisible = true;
        // 从设置页改了「歌词翻译」后返回：重新绑定歌词以显示/隐藏译文
        if (bound && playService != null) {
            Song cur = playService.currentSong();
            boolean nowTrans = com.chumosplayer.util.SettingsManager.isLyricTranslation(this);
            if (cur != null && nowTrans != translationOnBind) {
                boundLrc = null;
                bindLyrics(cur);
            }
            uiHandler.removeCallbacks(progressTick);
            uiHandler.post(progressTick);
        }
    }

    @Override
    protected void onStop() {
        uiVisible = false;
        uiHandler.removeCallbacks(progressTick);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        uiVisible = false;
        uiHandler.removeCallbacks(progressTick);
        if (coverSpin != null) {
            coverSpin.cancel();
            coverSpin = null;
        }
        if (bound && playService != null) {
            playService.removeListener(this);
            unbindService(conn);
            bound = false;
        }
        super.onDestroy();
    }
}

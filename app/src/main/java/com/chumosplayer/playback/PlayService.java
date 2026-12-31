package com.chumosplayer.playback;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Binder;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.Nullable;

import com.chumosplayer.model.Song;
import com.chumosplayer.util.PlayStateStore;
import com.chumosplayer.util.ReplayGainReader;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 播放服务：MediaPlayer + 前台常驻。
 * 支持本地文件与在线 URL（网易云 / B站 在线音源），自动切下一首。
 */
public class PlayService extends Service implements
        MediaPlayer.OnCompletionListener,
        MediaPlayer.OnPreparedListener,
        MediaPlayer.OnErrorListener {

    public class PlayBinder extends Binder {
        public PlayService getService() { return PlayService.this; }
    }

    private final IBinder binder = new PlayBinder();
    private MediaPlayer player;
    /** 音效：均衡器 / 重低音 / 环绕声（绑定到当前音频会话） */
    private android.media.audiofx.Equalizer equalizer;
    private android.media.audiofx.BassBoost bassBoost;
    private android.media.audiofx.Virtualizer virtualizer;
    /** 媒体会话：接收耳机线控按键，并提供锁屏控制 */
    private android.media.session.MediaSession mediaSession;
    private List<Song> queue = new ArrayList<>();
    private int index = -1;
    private final List<Listener> listeners = new ArrayList<>();
    /** 网易云直链解析的序号：切歌/重新播放后旧的解析结果作废 */
    private int resolveToken = 0;
    private final android.os.Handler resolveHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());

    // ---- APlayer 移植：音频焦点 / 断点续播 / 自动播放 / 跳过片头片尾 / ReplayGain ----
    private android.media.AudioManager amAudio;
    private Object focusRequest; // API 26+ AudioFocusRequest
    private boolean focusHeld = false;
    private boolean resumeOnFocusGain = false;
    private float duckFactor = 1f;
    private float baseVolume = 1f;
    private float rgFactor = 1f;
    private int rgToken = 0;
    /** 断点恢复的目标进度：onPrepared 后跳到该位置（按歌曲 key 校验，换歌不误用） */
    private int resumeSeekMs = -1;
    private String resumeKey = null;
    private boolean outroHandled = false;
    private final android.os.Handler skipHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable outroTick = new Runnable() {
        @Override public void run() {
            try {
                if (!isPlaying() || !prepared) return;
                handleOutroIfNeeded();
            } catch (Exception ignore) { }
            skipHandler.postDelayed(this, 500L);
        }
    };
    private final android.content.BroadcastReceiver headsetPlugReceiver =
            new android.content.BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    try {
                        if (intent == null) return;
                        int state = intent.getIntExtra("state", -1);
                        if (state == 1) { // 插入耳机
                            if (com.chumosplayer.util.SettingsManager.getAutoPlay(PlayService.this)
                                    == com.chumosplayer.util.SettingsManager.AUTO_PLAY_HEADSET) {
                                autoPlayFromRestored();
                            }
                        }
                    } catch (Exception ignore) { }
                }
            };
    private final android.media.AudioManager.OnAudioFocusChangeListener focusListener =
            new android.media.AudioManager.OnAudioFocusChangeListener() {
                @Override public void onAudioFocusChange(int change) {
                    handleFocusChange(change);
                }
            };

    /** 随机播放顺序（队列下标排列）：一轮内每首只播一次，播完重新洗牌（移植自 APlayer 随机优化） */
    private final java.util.List<Integer> shuffleOrder = new java.util.ArrayList<>();

    /** 跟随范围（自动追加新扫描歌曲）："" 不跟随；"*" 全部歌曲；其它为文件夹绝对路径 */
    private String followScope = "";

    // ---- 车载蓝牙歌词（移植自 APlayer：媒体会话元数据 + UCar 车机键） ----
    private static final String META_UCAR_TITLE = "ucar.media.metadata.UCAR_TITLE";
    private static final String META_UCAR_ARTIST = "ucar.media.metadata.UCAR_ARTIST";
    private static final String META_UCAR_LYRICS_WHOLE = "ucar.media.metadata.LYRICS_WHOLE";
    private volatile java.util.List<com.chumosplayer.util.LrcParser.Line> lyricLines =
            java.util.Collections.emptyList();
    private volatile String wholeLyric = null;
    private volatile String activeLyricLine = null;
    private volatile int lyricFormatOffset = Integer.MIN_VALUE;
    private Song lyricSong = null;
    private Song lyricLoadedFor = null;
    /** 上一首用于判断是否切歌的引用（与 lyricSong 区分：即使没开蓝牙歌词也要重置） */
    private Song lastTrackForLyric = null;
    private boolean lyricLoading = false;
    private int lyricLoadToken = 0;
    private boolean btTickerRunning = false;
    private android.media.AudioDeviceCallback audioDeviceCallback;
    private final android.os.Handler btLyricHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable btLyricTick = new Runnable() {
        @Override public void run() {
            if (!isBluetoothLyricActive()) {
                stopBtLyricTicker();
                return;
            }
            refreshBtLyricLine();
            btLyricHandler.postDelayed(this, 250);
        }
    };

    /** 是否已 prepare 完成；未完成时 start()/seekTo() 会被忽略或抛 IllegalStateException */
    private boolean prepared = false;
    /** 缓冲期间收到的 seek 请求，onPrepared 后补跳，避免"拖完没反应" */
    private int pendingSeekMs = -1;
    /** 是否给播放器设置过非 1.0x 倍速（没设过就完全不碰 PlaybackParams） */
    private boolean nonDefaultSpeedApplied = false;

    // ---- 睡眠定时 ----
    /** 定时截止点（elapsedRealtime 毫秒）；0 表示未设置 */
    private long sleepDeadline = 0;
    /** 本首歌结束后暂停 */
    private boolean sleepOnSongEnd = false;

    /** 听歌统计心跳：仅在「正在播放」时每 30 秒累加一次，暂停 / 切歌不计时 */
    private final android.os.Handler statsHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable statsTick = new Runnable() {
        @Override
        public void run() {
            try {
                if (isPlaying()) {
                    com.chumosplayer.util.ListenStats.addListeningMs(PlayService.this, 30000L);
                    savePlaybackState();
                }
            } catch (Exception ignore) { }
            statsHandler.postDelayed(this, 30000L);
        }
    };

    private final android.os.Handler sleepHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable sleepTask = new Runnable() {
        @Override
        public void run() {
            if (sleepDeadline <= 0) return;          // 已被取消
            long remain = sleepRemainingMs();
            if (remain > 0) {                        // 系统休眠唤醒后可能提前醒来，重新对齐
                sleepHandler.postDelayed(this, remain);
                return;
            }
            fireSleep("睡眠定时到啦，已暂停播放 🌙");
        }
    };

    /** 睡眠定时最后 30 秒开始渐弱，避免"啪一下静音"的突兀（不足 40 秒的定时不启用） */
    private final Runnable sleepFadeTask = new Runnable() {
        @Override public void run() {
            if (sleepDeadline <= 0) return;
            fadeOutForSleep(30000L);
        }
    };

    // ---- 音量淡入 / 渐弱 ----

    private final android.os.Handler volHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable fadeRunnable;

    /** 约 350ms 内把音量从 0 线性升到 1，消除起播与切歌时的突变感 */
    private void fadeIn() {
        cancelFade();
        if (!prepared) return;
        final int steps = 12;
        final long stepMs = 28L;
        try { player.setVolume(0f, 0f); } catch (Exception ignore) { }
        fadeRunnable = new Runnable() {
            private int i = 0;
            @Override public void run() {
                if (!prepared) return;
                i++;
                float v = Math.min(1f, (float) i / steps);
                applyOutputVolume(v);
                if (i < steps) volHandler.postDelayed(this, stepMs);
            }
        };
        volHandler.postDelayed(fadeRunnable, stepMs);
    }

    /** 在 durationMs 内线性降到 0（睡眠定时收尾用） */
    private void fadeOutForSleep(long durationMs) {
        cancelFade();
        if (!prepared) return;
        final int steps = 30;
        final long stepMs = Math.max(150L, durationMs / steps);
        fadeRunnable = new Runnable() {
            private int i = 0;
            @Override public void run() {
                if (!prepared) return;
                i++;
                float v = Math.max(0f, 1f - (float) i / steps);
                applyOutputVolume(v);
                if (i < steps) volHandler.postDelayed(this, stepMs);
            }
        };
        volHandler.postDelayed(fadeRunnable, stepMs);
    }

    private void cancelFade() {
        if (fadeRunnable != null) {
            volHandler.removeCallbacks(fadeRunnable);
            fadeRunnable = null;
        }
    }

    /** 统一输出音量：基础音量 × ReplayGain 增益 × 焦点闪避系数（线性限制在 0..1） */
    private void applyOutputVolume(float base) {
        baseVolume = Math.max(0f, Math.min(1f, base));
        float v = baseVolume * rgFactor * duckFactor;
        if (v < 0f) v = 0f;
        if (v > 1f) v = 1f;
        try { player.setVolume(v, v); } catch (Exception ignore) { }
    }

    // ---- 音频焦点（忽略音频焦点时完全不申请）----

    private boolean requestAudioFocus() {
        if (com.chumosplayer.util.SettingsManager.isIgnoreAudioFocus(this)) return true;
        if (focusHeld) return true;
        try {
            if (amAudio == null) {
                amAudio = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
            }
            if (amAudio == null) return true;
            int r;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                if (focusRequest == null) {
                    android.media.AudioAttributes attrs =
                            new android.media.AudioAttributes.Builder()
                                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                                    .build();
                    focusRequest = new android.media.AudioFocusRequest.Builder(
                            android.media.AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(attrs)
                            .setWillPauseWhenDucked(false)
                            .setOnAudioFocusChangeListener(focusListener)
                            .build();
                }
                r = amAudio.requestAudioFocus(
                        (android.media.AudioFocusRequest) focusRequest);
            } else {
                r = amAudio.requestAudioFocus(focusListener,
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.AUDIOFOCUS_GAIN);
            }
            focusHeld = r == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        } catch (Exception ignore) {
            focusHeld = false;
        }
        return focusHeld;
    }

    private void abandonAudioFocus() {
        try {
            if (amAudio != null) {
                if (android.os.Build.VERSION.SDK_INT >= 26 && focusRequest != null) {
                    amAudio.abandonAudioFocusRequest(
                            (android.media.AudioFocusRequest) focusRequest);
                } else {
                    amAudio.abandonAudioFocus(focusListener);
                }
            }
        } catch (Exception ignore) { }
        focusHeld = false;
        duckFactor = 1f;
    }

    private void handleFocusChange(int change) {
        try {
            if (change == android.media.AudioManager.AUDIOFOCUS_LOSS) {
                resumeOnFocusGain = false;
                if (isPlaying()) {
                    player.pause();
                    notifyState(false);
                }
            } else if (change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                if (isPlaying()) {
                    resumeOnFocusGain = true;
                    player.pause();
                    notifyState(false);
                }
            } else if (change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                duckFactor = 0.3f;
                applyOutputVolume(baseVolume);
            } else if (change == android.media.AudioManager.AUDIOFOCUS_GAIN) {
                duckFactor = 1f;
                applyOutputVolume(baseVolume);
                if (resumeOnFocusGain && !isPlaying() && prepared) {
                    resumeOnFocusGain = false;
                    requestAudioFocus();
                    player.start();
                    notifyState(true);
                }
            }
        } catch (Exception ignore) { }
    }

    // ---- 自动播放 / 断点 ----

    /** 断点恢复 / 插入耳机自动播放：队列已恢复但还没 prepare 时从这里起播 */
    private void autoPlayFromRestored() {
        if (isPlaying()) return;
        if (queue.isEmpty()) return;
        try {
            if (index < 0 || index >= queue.size()) index = 0;
        } catch (Exception ignore) { return; }
        if (!prepared) {
            playAtInternal(index, false);
        } else {
            requestAudioFocus();
            player.start();
            notifyState(true);
        }
    }

    private void restorePlaybackState() {
        try {
            if (!com.chumosplayer.util.SettingsManager.isRememberPosition(this)) return;
            PlayStateStore.State st = PlayStateStore.load(this);
            if (!st.isValid()) return;
            queue = new ArrayList<>(st.queue);
            index = st.index;
            resumeSeekMs = st.positionMs;
            resumeKey = keyOf(queue.get(index));
            widgetSong = queue.get(index);
            widgetPlaying = false;
            publishMetadata(false);
        } catch (Exception ignore) { }
    }

    private void savePlaybackState() {
        try {
            if (index >= 0 && index < queue.size()) {
                int pos = prepared ? position() : Math.max(0, resumeSeekMs);
                PlayStateStore.save(this, queue, index, pos);
            }
        } catch (Exception ignore) { }
    }

    // ---- 跳过片头片尾（APlayer 的 Skip intro / outro）----

    private void handleIntroSkip() {
        try {
            if (!com.chumosplayer.util.SettingsManager.isSkipIntroOutro(this)) return;
            int sec = com.chumosplayer.util.SettingsManager.getSkipIntroSec(this);
            if (sec <= 0) return;
            int dur = duration();
            int ms = sec * 1000;
            if (dur > 0 && ms >= dur - 3000) return; // 歌太短就别跳了
            if (position() < 1500) seekTo(ms);
        } catch (Exception ignore) { }
    }

    private void handleOutroIfNeeded() {
        if (outroHandled) return;
        if (!com.chumosplayer.util.SettingsManager.isSkipIntroOutro(this)) return;
        int sec = com.chumosplayer.util.SettingsManager.getSkipOutroSec(this);
        if (sec <= 0) return;
        int dur = duration();
        if (dur <= 0) return;
        int outroMs = sec * 1000;
        if (outroMs >= dur - 3000) return;
        int pos = position();
        if (pos <= 0) return;
        if (pos >= dur - outroMs) {
            outroHandled = true;
            if (playMode == com.chumosplayer.util.SettingsManager.MODE_SINGLE) {
                try {
                    player.seekTo(0);
                    player.start();
                } catch (Exception ignore) { }
            } else {
                next();
            }
        }
    }

    private void startOutroTicker() {
        skipHandler.removeCallbacks(outroTick);
        if (com.chumosplayer.util.SettingsManager.isSkipIntroOutro(this)) {
            skipHandler.postDelayed(outroTick, 500L);
        }
    }

    private void stopOutroTicker() {
        skipHandler.removeCallbacks(outroTick);
    }

    // ---- ReplayGain ----

    private static final java.util.Map<String, Float> RG_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private void applyReplayGainAsync(final Song s, final int token) {
        try {
            if (s == null || s.online || s.path == null) {
                rgFactor = 1f;
                applyOutputVolume(baseVolume);
                return;
            }
            int mode = com.chumosplayer.util.SettingsManager.getReplayGainMode(this);
            if (mode == com.chumosplayer.util.SettingsManager.RG_OFF) {
                rgFactor = 1f;
                applyOutputVolume(baseVolume);
                return;
            }
            final int preamp = com.chumosplayer.util.SettingsManager.getReplayGainPreamp(this);
            final boolean peak = com.chumosplayer.util.SettingsManager.isReplayGainPeakProtection(this);
            final String cacheKey = s.path + "|" + mode + "|" + preamp + "|" + peak;
            Float cached = RG_CACHE.get(cacheKey);
            if (cached != null) {
                rgFactor = cached;
                applyOutputVolume(baseVolume);
                return;
            }
            new Thread(() -> {
                float f = 1f;
                try {
                    ReplayGainReader.Gain g = ReplayGainReader.read(new java.io.File(s.path));
                    if (g != null) f = g.factor(mode, preamp, peak);
                } catch (Exception ignore) { }
                final float factor = f;
                if (RG_CACHE.size() > 512) RG_CACHE.clear();
                RG_CACHE.put(cacheKey, factor);
                resolveHandler.post(() -> {
                    if (token != rgToken) return;
                    rgFactor = factor;
                    applyOutputVolume(baseVolume);
                });
            }, "replaygain").start();
        } catch (Exception ignore) { }
    }

    /** 下一首将播放什么：随机模式无法预告返回 null，单曲循环返回当前曲 */
    public Song nextSong() {
        if (queue.isEmpty() || index < 0) return null;
        if (playMode == com.chumosplayer.util.SettingsManager.MODE_SHUFFLE) return null;
        if (playMode == com.chumosplayer.util.SettingsManager.MODE_SINGLE) return currentSong();
        int n = ((index + 1) % queue.size() + queue.size()) % queue.size();
        return queue.get(n);
    }

    // ---- A-B 片段复读（v2.1 新增）----
    /** 片段起点 / 终点（毫秒）；start < 0 表示未启用 */
    private int abStartMs = -1;
    private int abEndMs = -1;
    private final android.os.Handler abHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    /** 200ms 心跳：越过 B 点就跳回 A 点，只在片段生效且正在播放时动作 */
    private final Runnable abTick = new Runnable() {
        @Override public void run() {
            try {
                if (isAbActive() && isPlaying() && position() >= abEndMs) {
                    seekTo(abStartMs);
                    notifyProgress();
                }
            } catch (Exception ignore) { }
            if (isAbActive()) abHandler.postDelayed(this, 200L);
        }
    };

    // ---- 摇一摇切歌 / 耳机断开自动暂停（v2.1 新增）----
    private SensorManager sensorManager;
    private Sensor accelerometer;
    private boolean shakeRegistered;
    private long lastShakeAt;
    private final SensorEventListener shakeListener = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent event) {
            int level = com.chumosplayer.util.SettingsManager.getShakeLevel(PlayService.this);
            if (level == com.chumosplayer.util.SettingsManager.SHAKE_OFF) return;
            float x = event.values[0], y = event.values[1], z = event.values[2];
            float g = (float) Math.sqrt(x * x + y * y + z * z) / 9.80665f;
            if (g < com.chumosplayer.util.SettingsManager.shakeThreshold(level)) return;
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - lastShakeAt < 1500L) return;   // 一次摇动只切一首
            lastShakeAt = now;
            if (index < 0 || queue.isEmpty()) return;
            next();
            try {
                android.widget.Toast.makeText(PlayService.this, "摇一摇 · 已切到下一首",
                        android.widget.Toast.LENGTH_SHORT).show();
            } catch (Exception ignore) { }
        }

        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }
    };

    /** Android 8+ 隐式广播受限，ACTION_AUDIO_BECOMING_NOISY 必须动态注册 */
    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (!AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) return;
            if (!com.chumosplayer.util.SettingsManager.isPauseOnUnplug(PlayService.this)) return;
            if (!isPlaying()) return;
            try { player.pause(); } catch (Exception ignore) { }
            notifyState(false);
            try {
                android.widget.Toast.makeText(PlayService.this, "耳机已断开，暂停播放",
                        android.widget.Toast.LENGTH_SHORT).show();
            } catch (Exception ignore) { }
        }
    };

    // ---- 供桌面小组件读取的播放快照（同进程静态字段） ----
    private static volatile Song widgetSong;
    private static volatile boolean widgetPlaying;

    /** 当前歌曲快照；无播放时为 null */
    public static Song snapshotSong() { return widgetSong; }

    /** 是否正在播放的快照 */
    public static boolean snapshotPlaying() { return widgetPlaying; }

    /** 进程内单例引用（onCreate/onDestroy 维护），供删除文件前判断"正在播的是不是它" */
    private static volatile PlayService sInstance;

    /** 若正播放指定路径的本地歌曲则停止播放；返回是否执行了停止 */
    public static boolean stopIfPlayingPath(String path) {
        PlayService p = sInstance;
        if (p == null || path == null) return false;
        try {
            Song cur = p.currentSong();
            if (cur != null && path.equals(cur.path)) {
                p.stopPlayback();
                return true;
            }
        } catch (Exception ignore) { }
        return false;
    }

    // ---- 全局播放控制桥 ----
    // 任何页面（列表 / 聚合页 / 底部弹层）都能直接操作当前播放服务，
    // 不必各自 bindService；服务未启动时所有方法都是安全空操作。

    public static boolean isReady() { return sInstance != null; }

    public static java.util.List<Song> queueGlobal() {
        PlayService p = sInstance;
        return p == null ? new java.util.ArrayList<>() : p.queueSnapshot();
    }

    public static int currentIndexGlobal() {
        PlayService p = sInstance;
        return p == null ? -1 : p.currentIndex();
    }

    public static void playQueueGlobal(java.util.List<Song> songs, int start) {
        PlayService p = sInstance;
        if (p != null) {
            p.setFollowScope("");
            p.setQueue(songs, start);
        }
    }

    /** 带跟随范围的播放全部：scope 为 "*"（全部歌曲）、"folder:<分组名>" 或 "" */
    public static void playQueueGlobal(java.util.List<Song> songs, int start, String followScope) {
        PlayService p = sInstance;
        if (p != null) {
            p.setFollowScope(followScope);
            p.setQueue(songs, start);
        }
    }

    /** 随机播放全部：切到随机模式并从随机一首起播（APlayer 随机播放优化） */
    public static void playQueueShuffleGlobal(java.util.List<Song> songs, String followScope) {
        PlayService p = sInstance;
        if (p != null) {
            p.setFollowScope(followScope);
            p.setQueueShuffle(songs);
        }
    }

    public static void playAtGlobal(int i) {
        PlayService p = sInstance;
        if (p != null) p.playAt(i);
    }

    /** 设为下一首播放（插到当前曲目之后） */
    public static void playNextGlobal(Song s) {
        PlayService p = sInstance;
        if (p != null) p.playNext(s);
    }

    /** 追加到队列末尾 */
    public static void enqueueLastGlobal(Song s) {
        PlayService p = sInstance;
        if (p != null) p.addToQueue(s);
    }

    public static void removeAtGlobal(int i) {
        PlayService p = sInstance;
        if (p != null) p.removeAt(i);
    }

    public static void moveGlobal(int from, int to) {
        PlayService p = sInstance;
        if (p != null) p.moveQueue(from, to);
    }

    public static void clearQueueGlobal() {
        PlayService p = sInstance;
        if (p != null) p.stopPlayback();
    }

    public static void setSleepMinutesGlobal(int minutes) {
        PlayService p = sInstance;
        if (p != null) p.setSleepMinutes(minutes);
    }

    public static void setSleepOnSongEndGlobal(boolean on) {
        PlayService p = sInstance;
        if (p != null) p.setSleepOnSongEnd(on);
    }

    public static long sleepRemainingGlobal() {
        PlayService p = sInstance;
        return p == null ? 0 : p.sleepRemainingMs();
    }

    public static boolean isSleepOnSongEndGlobal() {
        PlayService p = sInstance;
        return p != null && p.isSleepOnSongEnd();
    }

    public static void setSpeedGlobal(float speed) {
        PlayService p = sInstance;
        if (p == null) return;
        com.chumosplayer.util.SettingsManager.setSpeed(p, speed);
        p.setSpeed(speed);
    }

    public static String[] eqPresetNamesGlobal() {
        PlayService p = sInstance;
        return p == null ? new String[0] : p.getEqPresetNames();
    }

    public static void setEqEnabledGlobal(boolean on) {
        PlayService p = sInstance;
        if (p != null) p.setEqEnabled(on);
    }

    public static void setEqPresetGlobal(int preset) {
        PlayService p = sInstance;
        if (p != null) p.setEqPreset(preset);
    }

    // ---- v2.1 全局桥：A-B 片段复读 / 摇一摇传感器 ----

    /** 当前片段 [起点, 终点]；未启用返回 [-1, -1] */
    public static int[] abGlobal() {
        PlayService p = sInstance;
        return p == null ? new int[]{-1, -1} : new int[]{p.abStartMs, p.abEndMs};
    }

    public static void setAbRepeatGlobal(int aMs, int bMs) {
        PlayService p = sInstance;
        if (p != null) p.setAbRepeat(aMs, bMs);
    }

    public static void clearAbRepeatGlobal() {
        PlayService p = sInstance;
        if (p != null) p.clearAbRepeat();
    }

    /** 设置页改了摇一摇档位后立刻生效，不必重启服务 */
    public static void refreshShakeSensorGlobal() {
        PlayService p = sInstance;
        if (p != null) p.refreshShakeSensor();
    }

    /** 设置页改了「车载蓝牙歌词」开关后立刻生效 */
    public static void refreshBluetoothLyricGlobal() {
        PlayService p = sInstance;
        if (p != null) p.refreshBluetoothLyricState();
    }

    /** 设置播放来源的跟随范围：全部歌曲 "*" / 文件夹路径 / "" 不跟随 */
    public static void setFollowScopeGlobal(String scope) {
        PlayService p = sInstance;
        if (p != null) p.setFollowScope(scope);
    }

    /** 媒体库重新扫描后，把新增且属于跟随范围的歌曲追加到队尾 */
    public static void appendNewSongsGlobal(java.util.List<Song> songs) {
        PlayService p = sInstance;
        if (p != null) p.appendNewSongs(songs);
    }

    // ---- 前台媒体通知（通知栏控制 / 锁屏 / 耳机） ----
    private static final int NOTI_ID = 2001;
    private static final String CH_PLAYBACK = "playback_control";
    private static final String ACTION_N_PLAY = "com.chumosplayer.action.N_PLAY";
    private static final String ACTION_N_PAUSE = "com.chumosplayer.action.N_PAUSE";
    private static final String ACTION_N_NEXT = "com.chumosplayer.action.N_NEXT";
    private static final String ACTION_N_PREV = "com.chumosplayer.action.N_PREV";
    private static final String ACTION_N_MODE = "com.chumosplayer.action.N_MODE";
    /** 是否已进入前台服务状态 */
    private boolean inForeground = false;
    /** 播放模式：见 SettingsManager.MODE_* */
    private int playMode = com.chumosplayer.util.SettingsManager.MODE_LOOP;

    public interface Listener {
        void onPlayingChanged(Song song, boolean playing);
        void onProgress(int curMs, int totalMs);
        /** 播放出错（文件缺失、格式不支持等） */
        void onError(String message);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        player = new MediaPlayer();
        player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        player.setAudioStreamType(AudioManager.STREAM_MUSIC);
        player.setOnCompletionListener(this);
        player.setOnPreparedListener(this);
        player.setOnErrorListener(this);
        playMode = com.chumosplayer.util.SettingsManager.getPlayMode(this);
        sInstance = this;
        amAudio = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
        setupMediaSession();
        setupAudioDeviceCallback();
        restorePlaybackState();
        // 插入耳机自动播放（动态注册，兼容 Android 8+ 隐式广播限制）
        try {
            registerReceiver(headsetPlugReceiver,
                    new IntentFilter(android.media.AudioManager.ACTION_HEADSET_PLUG));
        } catch (Exception ignore) { }
        // 每 30 秒结算一次收听时长（只有 isPlaying() 为真才累加）
        statsHandler.postDelayed(statsTick, 30000L);
        // 摇一摇传感器：只在设置开启时注册
        try {
            sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
            accelerometer = sensorManager != null
                    ? sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) : null;
        } catch (Exception ignore) { }
        refreshShakeSensor();
        // 耳机 / 蓝牙断开自动暂停（动态注册，兼容 Android 8+ 隐式广播限制）
        try {
            registerReceiver(noisyReceiver,
                    new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        } catch (Exception ignore) { }
    }

    /** 建立媒体会话：耳机线控（播放/暂停/上一首/下一首）与锁屏控制 */
    private void setupMediaSession() {
        try {
            mediaSession = new android.media.session.MediaSession(this, "ChumoPlayer");
            mediaSession.setCallback(new android.media.session.MediaSession.Callback() {
                @Override public void onPlay() { if (!isPlaying()) togglePlay(); }
                @Override public void onPause() { if (isPlaying()) togglePlay(); }
                @Override public void onSkipToNext() { next(); }
                @Override public void onSkipToPrevious() { prev(); }
                @Override public void onStop() { if (isPlaying()) togglePlay(); }
                /** 耳机/锁屏/系统媒体面板发起的快进快退 */
                @Override public void onSeekTo(long pos) { seekTo((int) pos); }
            });
            mediaSession.setActive(true);
            updatePlaybackState(false);
        } catch (Exception ignore) { }
    }

    /** 更新媒体会话的播放状态（让耳机/锁屏按键盘正确路由） */
    private void updatePlaybackState(boolean playing) {
        if (mediaSession == null) return;
        try {
            android.media.session.PlaybackState.Builder b =
                    new android.media.session.PlaybackState.Builder();
            b.setActions(android.media.session.PlaybackState.ACTION_PLAY
                    | android.media.session.PlaybackState.ACTION_PAUSE
                    | android.media.session.PlaybackState.ACTION_PLAY_PAUSE
                    | android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT
                    | android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    | android.media.session.PlaybackState.ACTION_STOP
                    | android.media.session.PlaybackState.ACTION_SEEK_TO);
            b.setState(playing ? android.media.session.PlaybackState.STATE_PLAYING
                            : android.media.session.PlaybackState.STATE_PAUSED,
                    position(), 1.0f);
            mediaSession.setPlaybackState(b.build());
        } catch (Exception ignore) { }
        publishMetadata(playing);
    }

    private void publishMetadata() {
        publishMetadata(isPlaying());
    }

    /**
     * 发布媒体会话元数据：
     * - 普通状态：歌名 / 歌手；
     * - 车载蓝牙歌词开启且连着蓝牙音频时：标题换成当前歌词行、副标题换成「歌手 - 歌名」，
     *   并附带 UCar 车机键（原歌名/歌手/整首 LRC），车机端可直接显示滚动歌词。
     */
    private void publishMetadata(boolean playing) {
        if (mediaSession == null) return;
        try {
            Song s = currentSong();
            if (s == null) return;
            String title = s.title == null ? "" : s.title;
            String artist = s.artist == null ? "" : s.artist;
            boolean btOn = com.chumosplayer.util.SettingsManager.isBluetoothLyricEnabled(this)
                    && isBluetoothAudioConnected();
            String lyricLine = activeLyricLine;
            if (btOn && playing && lyricLine != null) {
                String line = sanitizeSessionText(lyricLine);
                if (!line.isEmpty()) {
                    String t = title.trim(), a = artist.trim();
                    String combined = t.isEmpty() ? a : (a.isEmpty() ? t : a + " - " + t);
                    title = line;
                    artist = combined.isEmpty() ? line : combined;
                }
            }
            android.media.MediaMetadata.Builder m = new android.media.MediaMetadata.Builder();
            m.putString(android.media.MediaMetadata.METADATA_KEY_TITLE, title);
            m.putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, artist);
            m.putString(android.media.MediaMetadata.METADATA_KEY_ALBUM,
                    s.album == null ? "" : s.album);
            m.putString(android.media.MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title);
            m.putString(android.media.MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, artist);
            m.putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, duration());
            m.putString(META_UCAR_TITLE, s.title == null ? "" : s.title);
            m.putString(META_UCAR_ARTIST, s.artist == null ? "" : s.artist);
            if (btOn) {
                refreshWholeLyricIfNeeded();
                String whole = wholeLyric;
                if (whole != null && !whole.isEmpty()) {
                    m.putString(META_UCAR_LYRICS_WHOLE, whole);
                }
            }
            mediaSession.setMetadata(m.build());
        } catch (Exception ignore) { }
    }

    private static String sanitizeSessionText(String s) {
        if (s == null) return "";
        return s.replace('\r', ' ').replace('\n', ' ').trim();
    }

    // ---- 车载蓝牙歌词 ----

    private void setupAudioDeviceCallback() {
        if (android.os.Build.VERSION.SDK_INT < 23) return;
        try {
            android.media.AudioManager am =
                    (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            audioDeviceCallback = new android.media.AudioDeviceCallback() {
                @Override public void onAudioDevicesAdded(android.media.AudioDeviceInfo[] added) {
                    refreshBluetoothLyricState();
                }
                @Override public void onAudioDevicesRemoved(android.media.AudioDeviceInfo[] removed) {
                    refreshBluetoothLyricState();
                }
            };
            am.registerAudioDeviceCallback(audioDeviceCallback, btLyricHandler);
        } catch (Exception ignore) { }
    }

    private boolean isBluetoothAudioConnected() {
        if (android.os.Build.VERSION.SDK_INT < 23) return true;
        try {
            android.media.AudioManager am =
                    (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            for (android.media.AudioDeviceInfo d : am.getDevices(
                    android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
                if (isBluetoothAudioType(d.getType())) return true;
            }
        } catch (Exception ignore) { }
        return false;
    }

    private static boolean isBluetoothAudioType(int type) {
        if (type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            return true;
        }
        if (android.os.Build.VERSION.SDK_INT >= 31
                && (type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
                || type == android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER)) {
            return true;
        }
        return android.os.Build.VERSION.SDK_INT >= 33
                && type == android.media.AudioDeviceInfo.TYPE_BLE_BROADCAST;
    }

    private boolean isBluetoothLyricEnabledNow() {
        return com.chumosplayer.util.SettingsManager.isBluetoothLyricEnabled(this);
    }

    private boolean isBluetoothLyricActive() {
        return isBluetoothLyricEnabledNow() && isBluetoothAudioConnected() && isPlaying();
    }

    /** 开关切换 / 蓝牙设备变化 / 开始暂停时统一刷新车载歌词状态 */
    private void refreshBluetoothLyricState() {
        try {
            boolean want = isBluetoothLyricEnabledNow() && isBluetoothAudioConnected();
            Song s = currentSong();
            if (want && s != null) {
                ensureLyricsLoaded(s);
                if (isPlaying()) {
                    refreshBtLyricLine();
                    startBtLyricTicker();
                } else {
                    stopBtLyricTicker();
                }
            } else {
                stopBtLyricTicker();
                activeLyricLine = null;
            }
            publishMetadata();
        } catch (Exception ignore) { }
    }

    private void startBtLyricTicker() {
        if (btTickerRunning) return;
        if (!isBluetoothLyricEnabledNow() || !isBluetoothAudioConnected() || !isPlaying()) return;
        btTickerRunning = true;
        btLyricHandler.removeCallbacks(btLyricTick);
        btLyricHandler.post(btLyricTick);
    }

    private void stopBtLyricTicker() {
        btTickerRunning = false;
        btLyricHandler.removeCallbacks(btLyricTick);
    }

    /** 切歌后清空上一首的歌词与蓝牙歌词状态 */
    private void resetLyricsState() {
        lyricLoadToken++;
        lyricLoading = false;
        lyricSong = null;
        lyricLoadedFor = null;
        lyricLines = java.util.Collections.emptyList();
        wholeLyric = null;
        activeLyricLine = null;
        lyricFormatOffset = Integer.MIN_VALUE;
        stopBtLyricTicker();
    }

    /** 按需加载当前歌曲歌词（本地 .lrc 优先，其次内嵌 / 在线抓取）；失败也不重复联网 */
    private void ensureLyricsLoaded(final Song song) {
        if (song == null) return;
        if (song == lyricLoadedFor && !lyricLoading) return;
        if (lyricLoading && song == lyricSong) return;
        final int token = ++lyricLoadToken;
        lyricSong = song;
        lyricLines = java.util.Collections.emptyList();
        wholeLyric = null;
        activeLyricLine = null;
        lyricFormatOffset = Integer.MIN_VALUE;
        lyricLoading = true;
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            String lrc = null;
            try {
                if (!song.online && song.path != null) {
                    lrc = com.chumosplayer.util.LocalLrcLoader.load(song);
                }
                if (lrc == null || lrc.trim().isEmpty()) {
                    if (song.lrc != null && !song.lrc.trim().isEmpty()) lrc = song.lrc;
                }
                if (lrc == null || lrc.trim().isEmpty()) {
                    lrc = com.chumosplayer.util.LrcFetcher.fetchBlocking(app, song);
                }
            } catch (Exception ignore) { }
            final String fLrc = lrc;
            resolveHandler.post(() -> {
                if (token != lyricLoadToken) return;
                lyricLoading = false;
                lyricLoadedFor = song;
                if (fLrc != null && !fLrc.trim().isEmpty()) {
                    lyricLines = com.chumosplayer.util.LrcParser.parse(fLrc);
                } else {
                    lyricLines = java.util.Collections.emptyList();
                }
                wholeLyric = null;
                lyricFormatOffset = Integer.MIN_VALUE;
                refreshWholeLyricIfNeeded();
                refreshBtLyricLine();
                publishMetadata();
            });
        }, "bt-lyric-load").start();
    }

    private void refreshWholeLyricIfNeeded() {
        java.util.List<com.chumosplayer.util.LrcParser.Line> lines = lyricLines;
        if (lines == null || lines.isEmpty()) return;
        int off = com.chumosplayer.util.SettingsManager.getLyricOffsetMs(this);
        if (wholeLyric != null && off == lyricFormatOffset) return;
        lyricFormatOffset = off;
        wholeLyric = com.chumosplayer.util.LrcParser.format(lines, off,
                com.chumosplayer.util.LrcParser.MAX_WHOLE_LRC_LENGTH);
    }

    /** 根据播放进度计算当前歌词行；变化时才刷新媒体会话，避免高频更新耗电 */
    private void refreshBtLyricLine() {
        if (!isBluetoothLyricEnabledNow() || !isBluetoothAudioConnected()) {
            if (activeLyricLine != null) {
                activeLyricLine = null;
                publishMetadata();
            }
            return;
        }
        java.util.List<com.chumosplayer.util.LrcParser.Line> lines = lyricLines;
        String newLine = null;
        if (lines != null && !lines.isEmpty()) {
            long t = position()
                    + com.chumosplayer.util.SettingsManager.getLyricOffsetMs(this);
            for (int i = 0; i < lines.size(); i++) {
                com.chumosplayer.util.LrcParser.Line ln = lines.get(i);
                if (ln.timeMs <= t) newLine = ln.text;
                else break;
            }
        }
        String clean = newLine == null ? null : newLine.trim();
        if (clean != null && clean.isEmpty()) clean = null;
        boolean changed = (clean == null) ? (activeLyricLine != null)
                : !clean.equals(activeLyricLine);
        if (changed) {
            activeLyricLine = clean;
            publishMetadata();
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    /** 通知栏按钮 / 系统媒体控制发来的指令 */
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            String a = intent.getAction();
            try {
                if (ACTION_N_PLAY.equals(a) || ACTION_N_PAUSE.equals(a)) togglePlay();
                else if (ACTION_N_NEXT.equals(a)) next();
                else if (ACTION_N_PREV.equals(a)) prev();
                else if (ACTION_N_MODE.equals(a)) cyclePlayMode();
            } catch (Exception ignore) { }
        }
        return START_NOT_STICKY;
    }

    // ---- 公开控制 ----

    public void setQueue(List<Song> songs, int startIndex) {
        // 复制一份：后续的「下一首播放 / 加入队列」会改动队列，不能污染调用方的列表
        queue = songs == null ? new ArrayList<>() : new ArrayList<>(songs);
        shuffleOrder.clear();
        resumeSeekMs = -1;
        resumeKey = null;
        playAt(startIndex);
    }

    /** 随机播放全部：进入随机模式，从随机一首开始，其余按洗牌顺序播完一轮再重洗 */
    public void setQueueShuffle(List<Song> songs) {
        queue = songs == null ? new ArrayList<>() : new ArrayList<>(songs);
        shuffleOrder.clear();
        playMode = com.chumosplayer.util.SettingsManager.MODE_SHUFFLE;
        com.chumosplayer.util.SettingsManager.setPlayMode(this, playMode);
        if (queue.isEmpty()) return;
        int start = new java.util.Random().nextInt(queue.size());
        playAt(start);
    }

    /** 设为下一首播放：插到当前曲目之后，不影响正在播放的歌 */
    public void playNext(Song s) {
        if (s == null) return;
        Song copy = s.copy();
        if (queue.isEmpty()) {
            List<Song> q = new ArrayList<>();
            q.add(copy);
            setQueue(q, 0);
            return;
        }
        int at = index + 1;
        if (at < 0 || at > queue.size()) at = queue.size();
        queue.add(at, copy);
        onQueueChanged();
        notifyState(isPlaying());
    }

    /** 追加到队列末尾 */
    public void addToQueue(Song s) {
        if (s == null) return;
        Song copy = s.copy();
        if (queue.isEmpty()) {
            List<Song> q = new ArrayList<>();
            q.add(copy);
            setQueue(q, 0);
            return;
        }
        queue.add(copy);
        onQueueChanged();
        notifyState(isPlaying());
    }

    /** 从队列移除一首；移除正在播放的那首时自动接着播下一首 */
    public void removeAt(int i) {
        if (i < 0 || i >= queue.size()) return;
        boolean wasCurrent = (i == index);
        queue.remove(i);
        if (queue.isEmpty()) {
            stopPlayback();
            return;
        }
        if (i < index) index--;
        if (index >= queue.size()) index = queue.size() - 1;
        if (index < 0) index = 0;
        onQueueChanged();
        if (wasCurrent) {
            playAtInternal(index, false);
            return;
        }
        notifyState(isPlaying());
    }

    /** 队列内上移 / 下移；移动后重新定位当前曲目，避免播错歌 */
    public void moveQueue(int from, int to) {
        if (from < 0 || to < 0 || from >= queue.size() || to >= queue.size()
                || from == to) return;
        Song cur = currentSong();
        Song moved = queue.remove(from);
        queue.add(to, moved);
        if (cur != null) index = findIndex(cur);
        onQueueChanged();
        notifyState(isPlaying());
    }

    // ---- 随机播放顺序（移植自 APlayer 的洗牌优化） ----

    /** 重新洗牌：把 startIndex 放在这一轮的第一首，其余随机排列 */
    private void reshuffle(int startIndex) {
        shuffleOrder.clear();
        int n = queue.size();
        if (n <= 0) return;
        int start = Math.max(0, Math.min(startIndex, n - 1));
        shuffleOrder.add(start);
        java.util.List<Integer> rest = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) if (i != start) rest.add(i);
        java.util.Collections.shuffle(rest);
        shuffleOrder.addAll(rest);
    }

    private void ensureShuffleOrder() {
        int n = queue.size();
        if (n <= 0) {
            shuffleOrder.clear();
            return;
        }
        boolean valid = shuffleOrder.size() == n;
        if (valid) {
            boolean[] seen = new boolean[n];
            for (int idx : shuffleOrder) {
                if (idx < 0 || idx >= n || seen[idx]) {
                    valid = false;
                    break;
                }
                seen[idx] = true;
            }
        }
        if (!valid) reshuffle(index >= 0 && index < n ? index : 0);
    }

    /** 队列结构变化后重建随机顺序（不改变当前播放曲目） */
    private void onQueueChanged() {
        if (playMode == com.chumosplayer.util.SettingsManager.MODE_SHUFFLE && !queue.isEmpty()) {
            reshuffle(index >= 0 && index < queue.size() ? index : 0);
        } else {
            shuffleOrder.clear();
        }
    }

    private int shuffleNextIndex() {
        int n = queue.size();
        if (n <= 1) return index;
        ensureShuffleOrder();
        int pos = shuffleOrder.indexOf(index);
        if (pos < 0 || pos + 1 >= shuffleOrder.size()) {
            // 一轮播完：重新洗牌并从随机一首开始，避免每一轮顺序完全一样
            int start = new java.util.Random().nextInt(n);
            reshuffle(start);
            return start;
        }
        return shuffleOrder.get(pos + 1);
    }

    private int shufflePrevIndex() {
        int n = queue.size();
        if (n <= 1) return index;
        ensureShuffleOrder();
        int pos = shuffleOrder.indexOf(index);
        if (pos <= 0) return shuffleOrder.get(shuffleOrder.size() - 1);
        return shuffleOrder.get(pos - 1);
    }

    // ---- 跟随媒体库新歌（全部歌曲 / 文件夹播放时自动追加新扫描到的歌） ----

    public void setFollowScope(String scope) {
        followScope = scope == null ? "" : scope;
    }

    public String followScope() {
        return followScope;
    }

    private boolean inFollowScope(String scope, Song s) {
        if (scope == null || scope.isEmpty() || s == null) return false;
        if ("*".equals(scope)) return true;
        if (scope.startsWith("folder:")) {
            return folderKeyOf(s).equals(scope.substring("folder:".length()));
        }
        if (s.path == null || s.path.isEmpty()) return false;
        java.io.File parent = new java.io.File(s.path).getParentFile();
        if (parent == null) return false;
        String p = parent.getAbsolutePath();
        String sc = scope.endsWith(java.io.File.separator)
                ? scope.substring(0, scope.length() - 1) : scope;
        return p.equals(sc);
    }

    /** 与 LocalMusicFragment 的分组规则一致：下载器建的独立歌曲目录归到保存根目录名 */
    private String folderKeyOf(Song s) {
        if (s == null || s.path == null) return "未知目录";
        java.io.File p = new java.io.File(s.path).getParentFile();
        if (p == null) return "未知目录";
        java.io.File root = com.chumosplayer.util.DownloadUtil.saveDir(this);
        if (root != null) {
            try {
                String dp = p.getCanonicalPath();
                String rp = root.getCanonicalPath();
                if (dp.equals(rp) || dp.startsWith(rp + java.io.File.separator)) {
                    return root.getName();
                }
            } catch (Exception ignore) { }
        }
        return p.getName();
    }

    /** 媒体库扫描到新歌后调用：只追加属于当前跟随范围、且队列里还没有的歌 */
    public void appendNewSongs(List<Song> songs) {
        if (songs == null || songs.isEmpty() || queue.isEmpty()) return;
        String scope = followScope;
        if (scope == null || scope.isEmpty()) return;
        java.util.Set<String> known = new java.util.HashSet<>();
        for (Song q : queue) known.add(keyOf(q));
        java.util.List<Song> added = new java.util.ArrayList<>();
        for (Song s : songs) {
            if (s == null || !inFollowScope(scope, s)) continue;
            if (known.add(keyOf(s))) added.add(s.copy());
        }
        if (added.isEmpty()) return;
        boolean shuffleMode = playMode == com.chumosplayer.util.SettingsManager.MODE_SHUFFLE;
        if (shuffleMode) ensureShuffleOrder();
        int oldSize = queue.size();
        queue.addAll(added);
        if (shuffleMode) {
            // 已播部分与顺序保持不变，只把新歌随机插到队尾顺序里
            java.util.List<Integer> tail = new java.util.ArrayList<>();
            for (int i = oldSize; i < queue.size(); i++) tail.add(i);
            java.util.Collections.shuffle(tail);
            shuffleOrder.addAll(tail);
        }
        notifyState(isPlaying());
    }

    private int findIndex(Song cur) {
        String key = keyOf(cur);
        for (int i = 0; i < queue.size(); i++) {
            if (key.equals(keyOf(queue.get(i)))) return i;
        }
        return Math.max(0, Math.min(index, queue.size() - 1));
    }

    private static String keyOf(Song s) {
        if (s == null) return "";
        return (s.path == null ? "" : s.path) + "|"
                + (s.url == null ? "" : s.url) + "|"
                + (s.title == null ? "" : s.title);
    }

    public void playAt(int i) {
        playAtInternal(i, true);
    }

    /**
     * 实际切歌：userPick=true 表示用户手动选歌（随机模式下以该歌为起点重新洗牌），
     * 内部自动切歌（next/prev/播完续播）传 false，保持本轮随机顺序不变。
     */
    private void playAtInternal(int i, boolean userPick) {
        if (queue.isEmpty()) return;
        clearAbRepeat(); // 片段复读只作用于当前歌曲，切换曲目自动取消
        index = ((i % queue.size()) + queue.size()) % queue.size();
        Song s = queue.get(index);
        if (playMode == com.chumosplayer.util.SettingsManager.MODE_SHUFFLE) {
            // 随机模式：手动选歌/队列变化后以当前歌为第一首重新洗牌，保证一轮内每首都播到
            if (userPick || shuffleOrder.size() != queue.size()) reshuffle(index);
        } else if (!shuffleOrder.isEmpty()) {
            shuffleOrder.clear();
        }
        if (s != lastTrackForLyric) {
            lastTrackForLyric = s;
            resetLyricsState();
        }
        final int token = ++resolveToken;
        // 网易云歌曲：url 只是永久外链/占位或上一轮解析的直链，播放前换成当前有效的直链
        // （直链约 20 分钟过期，VIP 歌曲只有 45 秒试听）
        if (com.chumosplayer.net.NeteaseClient.isNeteaseSong(s)) {
            String cached = com.chumosplayer.net.NeteaseCache.cachedUrl(this, s.id);
            if (cached != null && !cached.isEmpty()) {
                s.url = cached;
            } else {
                final int wantIndex = index;
                final Song target = s;
                new Thread(() -> {
                    String url = null;
                    String err = null;
                    try {
                        url = com.chumosplayer.net.NeteaseCache.resolveDirect(PlayService.this, target);
                    } catch (Exception e) {
                        err = e.getMessage();
                    }
                    final String fUrl = url;
                    final String fErr = err;
                    resolveHandler.post(() -> {
                        if (token != resolveToken || index != wantIndex) return;
                        if (fUrl != null && !fUrl.isEmpty()) {
                            if (target.sourceUrl == null || target.sourceUrl.isEmpty()) {
                                target.sourceUrl = com.chumosplayer.net.NeteaseClient.outerUrl(target.id);
                            }
                            target.url = fUrl;
                            playAtInternal(wantIndex, false);
                        } else {
                            notifyError("网易云音源解析失败："
                                    + (fErr == null ? "未知错误" : fErr));
                        }
                    });
                }, "netease-resolve").start();
                return;
            }
        }
        // B 站歌曲：队列里可能还是 bilibili://bvid 占位（搜索列表未逐首解析 / 歌单存档），
        // 直接交给 MediaPlayer 会报错，播放前异步解析为直链
        if (s.online && s.url != null && s.url.startsWith("bilibili://")) {
            final int wantIndex = index;
            final Song target = s;
            new Thread(() -> {
                String url = null;
                String err = null;
                try {
                    url = com.chumosplayer.net.BilibiliClient.ensureResolved(target);
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final String fUrl = url;
                final String fErr = err;
                resolveHandler.post(() -> {
                    if (token != resolveToken || index != wantIndex) return;
                    if (fUrl != null && !fUrl.isEmpty()) {
                        playAtInternal(wantIndex, false);
                    } else {
                        notifyError("B站音源解析失败："
                                + (fErr == null ? "未知错误" : fErr));
                    }
                });
            }, "bilibili-resolve").start();
            return;
        }
        String src = s.online ? s.url : s.path;
        // FFmpeg 解码方式：本地文件（以及 APE 这种系统常不支持格式）先转 FLAC 缓存再交给 MediaPlayer
        if (!s.online && s.path != null) {
            String lower = s.path.toLowerCase(java.util.Locale.ROOT);
            boolean ffmpegRequired = com.chumosplayer.util.SettingsManager.getDecoderMode(this)
                    == com.chumosplayer.util.SettingsManager.DECODER_FFMPEG
                    || lower.endsWith(".ape");
            if (ffmpegRequired && !FFMPEG_FAILED.contains(s.path)) {
                java.io.File cached = com.chumosplayer.util.FFmpegDecoder.cachedFile(this, s.path);
                if (cached != null && cached.exists() && cached.length() > 0) {
                    src = cached.getAbsolutePath();
                } else {
                    final int wantIndex = index;
                    final Song target = s;
                    new Thread(() -> {
                        final java.io.File out = com.chumosplayer.util.FFmpegDecoder
                                .decodeToCache(PlayService.this, target.path);
                        resolveHandler.post(() -> {
                            if (token != resolveToken || index != wantIndex) return;
                            if (out != null && out.exists() && out.length() > 0) {
                                playAtInternal(wantIndex, false);
                            } else {
                                // 解码失败：记住这首，避免每次播放都重试，回退系统解码
                                FFMPEG_FAILED.add(target.path);
                                android.widget.Toast.makeText(PlayService.this,
                                        "FFmpeg 解码失败，已回退系统解码", android.widget.Toast.LENGTH_SHORT).show();
                                playAtInternal(wantIndex, false);
                            }
                        });
                    }, "ffmpeg-decode").start();
                    return;
                }
            }
        }
        // SMB 远程音乐：交给本地代理串流（MediaPlayer 只认 http）
        if (com.chumosplayer.net.SmbStreamer.isSmb(src)) {
            try {
                src = com.chumosplayer.net.SmbStreamer.mediaUrl(this, src);
            } catch (Exception e) {
                notifyError("SMB 串流失败：" + e.getMessage());
                return;
            }
        }
        if (src == null || src.trim().isEmpty()) {
            notifyError("无效的播放地址");
            return;
        }
        // 本地文件先确认存在，避免失效的媒体库记录触发 MediaPlayer error(-38)
        if (!s.online && !new java.io.File(src).exists()) {
            notifyError("文件不存在或已被移动：" + new java.io.File(src).getName());
            return;
        }
        try {
            // reset 起播放器进入未就绪态：清掉旧的 seek 请求，未 ready 前不接受 start/seek
            prepared = false;
            pendingSeekMs = -1;
            player.reset();
            // WebDAV 等需要鉴权的地址：把 Authorization 头一并交给播放器
            java.util.Map<String, String> headers = s.online
                    ? com.chumosplayer.net.WebDavClient.headersIfWebDav(this, src) : null;
            // B站 CDN 音频流需要 Referer / 浏览器 UA，合并进播放器请求头
            if (s.online) {
                java.util.Map<String, String> cdnHeaders =
                        com.chumosplayer.net.BilibiliClient.cdnHeaders(src);
                if (cdnHeaders != null) {
                    headers = headers == null
                            ? new java.util.HashMap<String, String>()
                            : new java.util.HashMap<>(headers);
                    headers.putAll(cdnHeaders);
                }
            }
            if (headers != null) {
                // 公开 API 里带 headers 的只有 (Context, Uri, Map) 这个重载
                player.setDataSource(this, android.net.Uri.parse(src), headers);
            } else {
                player.setDataSource(src);
            }
            player.prepareAsync(); // 异步准备，在线播放不卡 UI
        } catch (Exception e) {
            prepared = false;
            notifyError("无法播放：" + e.getMessage());
        }
    }

    public void togglePlay() {
        if (index < 0) return;
        if (!prepared) {
            // 断点恢复 / 上次出错后还没 prepare：按当前队列位置重新起播
            if (!queue.isEmpty() && index >= 0 && index < queue.size()) {
                playAtInternal(index, false);
            }
            return;
        }
        if (player.isPlaying()) {
            player.pause();
            abandonAudioFocus();
            resumeOnFocusGain = false;
            stopOutroTicker();
            savePlaybackState();
        } else {
            requestAudioFocus();
            player.start();
            startOutroTicker();
        }
        notifyState(player.isPlaying());
    }

    /** 停止并清空当前播放（删除正在播放的文件时用） */
    public void stopPlayback() {
        try {
            if (prepared) player.stop();
        } catch (Exception ignore) { }
        prepared = false;
        pendingSeekMs = -1;
        queue = new ArrayList<>();
        index = -1;
        widgetSong = null;
        widgetPlaying = false;
        sleepHandler.removeCallbacks(sleepTask);
        sleepHandler.removeCallbacks(sleepFadeTask);
        cancelFade();
        sleepDeadline = 0;
        sleepOnSongEnd = false;
        clearAbRepeat();
        shuffleOrder.clear();
        lastTrackForLyric = null;
        abandonAudioFocus();
        stopOutroTicker();
        rgFactor = 1f;
        rgToken++;
        resetLyricsState();
        try { com.chumosplayer.util.PlayStateStore.clear(this); } catch (Exception ignore) { }
        notifyState(false); // 迷你条/小组件/通知都会回到"未播放"
    }

    public void next() {
        if (playMode == com.chumosplayer.util.SettingsManager.MODE_SHUFFLE && queue.size() > 1) {
            playAtInternal(shuffleNextIndex(), false);
            return;
        }
        playAtInternal(index + 1, false);
    }

    public void prev() {
        if (playMode == com.chumosplayer.util.SettingsManager.MODE_SHUFFLE && queue.size() > 1) {
            playAtInternal(shufflePrevIndex(), false);
            return;
        }
        playAtInternal(index - 1, false);
    }

    // ---- 播放模式 ----

    /** 当前播放模式：列表循环 / 随机 / 单曲循环 */
    public int playMode() {
        return playMode;
    }

    /** 循环切换播放模式（顺序：列表循环 → 随机 → 单曲循环），返回新模式并持久化 */
    public int cyclePlayMode() {
        playMode = (playMode + 1) % com.chumosplayer.util.SettingsManager.MODE_COUNT;
        com.chumosplayer.util.SettingsManager.setPlayMode(this, playMode);
        if (playMode == com.chumosplayer.util.SettingsManager.MODE_SHUFFLE) {
            reshuffle(index >= 0 && index < queue.size() ? index : 0);
        } else {
            shuffleOrder.clear();
        }
        notifyState(isPlaying()); // 通知界面与通知栏刷新图标
        return playMode;
    }

    // ---- 睡眠定时（运行时状态，不落盘；重启 app 后自动回到"关闭"）----

    /** 设置睡眠定时：minutes > 0 表示多少分钟后暂停，0 表示取消定时 */
    public void setSleepMinutes(int minutes) {
        sleepHandler.removeCallbacks(sleepTask);
        sleepHandler.removeCallbacks(sleepFadeTask);
        sleepDeadline = 0;
        if (minutes > 0) {
            long total = minutes * 60000L;
            sleepDeadline = android.os.SystemClock.elapsedRealtime() + total;
            sleepHandler.postDelayed(sleepTask, total);
            // 最后 30 秒渐弱；定时太短时不渐弱，否则一设就小声
            if (total > 40000L) sleepHandler.postDelayed(sleepFadeTask, total - 30000L);
        }
        notifyState(isPlaying()); // 通知界面刷新定时标签
    }

    /** 「本首歌结束」模式开关 */
    public void setSleepOnSongEnd(boolean on) {
        sleepOnSongEnd = on;
        notifyState(isPlaying());
    }

    /** 定时剩余毫秒；未设置或已到期返回 0 */
    public long sleepRemainingMs() {
        if (sleepDeadline <= 0) return 0;
        return Math.max(0, sleepDeadline - android.os.SystemClock.elapsedRealtime());
    }

    public boolean isSleepOnSongEnd() { return sleepOnSongEnd; }

    /** 定时触发：暂停并回到开头，方便醒来接着听 */
    private void fireSleep(String msg) {
        sleepHandler.removeCallbacks(sleepTask);
        sleepHandler.removeCallbacks(sleepFadeTask);
        cancelFade();
        sleepDeadline = 0;
        sleepOnSongEnd = false;
        stopOutroTicker();
        abandonAudioFocus();
        if (index >= 0 && prepared) {
            try {
                if (player.isPlaying()) player.pause();
                player.seekTo(0);
                // 渐弱可能把音量留在 0，恢复目标音量，保证醒来续播时声音正常
                rgFactor = 1f;
                duckFactor = 1f;
                applyOutputVolume(1f);
            } catch (Exception ignore) { }
        }
        notifyState(false);
        try {
            android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show();
        } catch (Exception ignore) { }
    }

    // ---- A-B 片段复读 ----

    /**
     * 设定复读片段：至少 500ms，自动钳制到当前歌曲时长内；换歌时自动清除。
     */
    public void setAbRepeat(int aMs, int bMs) {
        int dur = duration();
        int a = Math.max(0, aMs);
        int b = bMs;
        if (dur > 0) {
            a = Math.min(a, Math.max(0, dur - 1));
            b = Math.min(b, dur);
        }
        if (b <= a || b - a < 500) {
            clearAbRepeat();
            notifyState(isPlaying());
            return;
        }
        abStartMs = a;
        abEndMs = b;
        abHandler.removeCallbacks(abTick);
        abHandler.postDelayed(abTick, 200L);
        notifyState(isPlaying());
    }

    public void clearAbRepeat() {
        abStartMs = -1;
        abEndMs = -1;
        abHandler.removeCallbacks(abTick);
    }

    /** 只设起点 A：记录待复读位置，等设了 B 才真正开始循环 */
    public void setAbStart(int aMs) {
        int a = Math.max(0, aMs);
        int dur = duration();
        if (dur > 0) a = Math.min(a, Math.max(0, dur - 1));
        clearAbRepeat();
        abStartMs = a;
        notifyState(isPlaying());
    }

    /** 设终点 B 并启用复读；片段过短时由 setAbRepeat 负责回退 */
    public void setAbEnd(int bMs) {
        if (abStartMs < 0) return;
        setAbRepeat(abStartMs, bMs);
    }

    public boolean isAbActive() { return abStartMs >= 0 && abEndMs > abStartMs; }

    public int abStart() { return abStartMs; }

    public int abEnd() { return abEndMs; }

    /** 按设置档位注册 / 注销加速度传感器；关闭档不占用传感器，避免后台耗电 */
    public void refreshShakeSensor() {
        int level = com.chumosplayer.util.SettingsManager.getShakeLevel(this);
        boolean want = level != com.chumosplayer.util.SettingsManager.SHAKE_OFF
                && accelerometer != null && sensorManager != null;
        if (want && !shakeRegistered) {
            shakeRegistered = sensorManager.registerListener(
                    shakeListener, accelerometer, SensorManager.SENSOR_DELAY_GAME);
        } else if (!want && shakeRegistered) {
            try { sensorManager.unregisterListener(shakeListener); } catch (Exception ignore) { }
            shakeRegistered = false;
        }
    }

    /**
     * 跳转到指定位置。
     * 缓冲中（尚未 prepare）时先记下请求，onPrepared 后补跳——这是"拖动进度条没反应"的主因之一。
     */
    public void seekTo(int ms) {
        if (index < 0 || player == null) return;
        if (!prepared) {
            pendingSeekMs = ms;
            return;
        }
        int dur = duration();
        int target = ms < 0 ? 0 : ms;
        if (dur > 0 && target > dur) target = dur; // 越界钳制，避免 seek 报错
        try {
            player.seekTo(target);
            // 让系统媒体面板（耳机/锁屏/蓝牙）上的进度同步到新位置
            updatePlaybackState(isPlaying());
            savePlaybackState();
        } catch (IllegalStateException e) {
            pendingSeekMs = target; // 状态刚好在切歌，稍后补跳
        }
    }

    /** 设置播放速度（0.5x ~ 2.0x）；需 Android 6.0+，低版本忽略 */
    public void setSpeed(float speed) {
        // 默认 1.0x 且从未设置过其它倍速时，完全不碰 PlaybackParams：
        // 部分机型 setPlaybackParams 调用后会出现进度/seek 异常，能不调就不调。
        boolean isDefault = Math.abs(speed - 1.0f) < 0.001f;
        if (isDefault && !nonDefaultSpeedApplied) return;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                android.media.PlaybackParams pp = player.getPlaybackParams();
                pp.setSpeed(speed);
                player.setPlaybackParams(pp);
                if (!isDefault) nonDefaultSpeedApplied = true;
            }
        } catch (Exception ignore) { }
    }

    public boolean isPlaying() {
        try {
            return index >= 0 && player.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    public Song currentSong() {
        return (index >= 0 && index < queue.size()) ? queue.get(index) : null;
    }

    public int currentIndex() { return index; }

    /** 当前播放队列的副本（供界面展示/跳转） */
    public java.util.List<Song> queueSnapshot() {
        return new java.util.ArrayList<>(queue);
    }

    public int position() {
        try {
            return index >= 0 ? player.getCurrentPosition() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * 总时长（毫秒）。
     * 优先用播放器实测值；部分在线音源（m4s/无时长信息的 mp3）getDuration() 返回 0，
     * 此时回退到歌曲元数据里的时长，否则进度条范围会退化成默认的 0~100，导致完全无法快进。
     */
    public int duration() {
        try {
            if (index >= 0) {
                int d = player.getDuration();
                if (d > 0) return d;
            }
        } catch (Exception ignore) { }
        Song s = currentSong();
        return (s != null && s.duration > 0) ? (int) s.duration : 0;
    }

    public void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) { listeners.remove(l); }

    // ---- MediaPlayer 回调 ----

    /** FFmpeg 解码失败过的文件（本次进程内不再重试，直接回退系统解码） */
    private static final java.util.Set<String> FFMPEG_FAILED =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    @Override
    public void onPrepared(MediaPlayer mp) {
        prepared = true;
        outroHandled = false;
        duckFactor = 1f;
        requestAudioFocus();
        // 先静音起播再淡入：切歌时不会出现"直接满音量"的突变
        try { mp.setVolume(0f, 0f); } catch (Exception ignore) { }
        mp.start();
        fadeIn();
        // 应用用户设置的播放速度
        try {
            setSpeed(com.chumosplayer.util.SettingsManager.getSpeed(this));
        } catch (Exception ignore) { }
        // 记录播放历史 + 听歌统计（次数、Top 歌曲 / 歌手）
        Song cur = currentSong();
        try {
            Song started = cur;
            com.chumosplayer.util.PlayHistory.record(this, started);
            com.chumosplayer.util.ListenStats.recordPlay(this, started);
        } catch (Exception ignore) { }
        setupAudioEffects();
        // 补上缓冲期间积压的快进/快退请求
        boolean seekRequested = false;
        if (pendingSeekMs >= 0) {
            int target = pendingSeekMs;
            pendingSeekMs = -1;
            seekTo(target);
            seekRequested = true;
        }
        // 断点续播：接着上次进度（仅同一首歌才生效）
        if (!seekRequested && resumeSeekMs >= 0 && cur != null
                && resumeKey != null && resumeKey.equals(keyOf(cur))) {
            int target = resumeSeekMs;
            resumeSeekMs = -1;
            resumeKey = null;
            seekTo(target);
            seekRequested = true;
        } else if (resumeSeekMs >= 0 && (cur == null || resumeKey == null
                || !resumeKey.equals(keyOf(cur)))) {
            resumeSeekMs = -1;
            resumeKey = null;
        }
        // 跳过片头（若没有从断点续播）
        if (!seekRequested) handleIntroSkip();
        // ReplayGain 增益（读取标签在后台线程，读完平滑生效）
        final int token = ++rgToken;
        applyReplayGainAsync(cur, token);
        startOutroTicker();
        savePlaybackState();
        notifyState(true);
        notifyProgress(); // 就绪后立刻回传一次，让 UI 拿到真实时长
    }

    // ---- 音效（均衡器等）----

    /** 在当前音频会话上重建音效链，并应用已保存的偏好 */
    private void setupAudioEffects() {
        releaseAudioEffects();
        try {
            int session = player.getAudioSessionId();
            equalizer = new android.media.audiofx.Equalizer(0, session);
            bassBoost = new android.media.audiofx.BassBoost(0, session);
            virtualizer = new android.media.audiofx.Virtualizer(0, session);
            applyAudioEffects();
        } catch (Exception ignore) {
            releaseAudioEffects();
        }
    }

    /** 按已保存偏好设置音效开关与均衡器预设 */
    private void applyAudioEffects() {
        boolean eqOn = com.chumosplayer.util.SettingsManager.isEqEnabled(this);
        try {
            if (equalizer != null) {
                equalizer.setEnabled(eqOn);
                if (eqOn) {
                    short preset = (short) com.chumosplayer.util.SettingsManager.getEqPreset(this);
                    if (preset >= 0 && preset < equalizer.getNumberOfPresets()) {
                        equalizer.usePreset(preset);
                    }
                }
            }
            if (bassBoost != null) {
                bassBoost.setEnabled(eqOn
                        && com.chumosplayer.util.SettingsManager.isBassBoost(this));
                if (bassBoost.getStrengthSupported()) bassBoost.setStrength((short) 500);
            }
            if (virtualizer != null) {
                virtualizer.setEnabled(eqOn
                        && com.chumosplayer.util.SettingsManager.isVirtualizer(this));
            }
        } catch (Exception ignore) { }
    }

    public void setEqEnabled(boolean enabled) {
        com.chumosplayer.util.SettingsManager.setEqEnabled(this, enabled);
        applyAudioEffects();
    }

    public void setEqPreset(int preset) {
        com.chumosplayer.util.SettingsManager.setEqPreset(this, preset);
        applyAudioEffects();
    }

    public void setBassBoost(boolean on) {
        com.chumosplayer.util.SettingsManager.setBassBoost(this, on);
        applyAudioEffects();
    }

    public void setVirtualizer(boolean on) {
        com.chumosplayer.util.SettingsManager.setVirtualizer(this, on);
        applyAudioEffects();
    }

    /** 当前均衡器预设名列表；不可用时返回空数组 */
    public String[] getEqPresetNames() {
        try {
            if (equalizer != null) {
                short n = equalizer.getNumberOfPresets();
                String[] names = new String[n];
                for (short i = 0; i < n; i++) names[i] = equalizer.getPresetName(i);
                return names;
            }
        } catch (Exception ignore) { }
        return new String[0];
    }

    private void releaseAudioEffects() {
        try { if (equalizer != null) equalizer.release(); } catch (Exception ignore) { }
        try { if (bassBoost != null) bassBoost.release(); } catch (Exception ignore) { }
        try { if (virtualizer != null) virtualizer.release(); } catch (Exception ignore) { }
        equalizer = null;
        bassBoost = null;
        virtualizer = null;
    }

    @Override
    public void onCompletion(MediaPlayer mp) {
        // 睡眠定时「本首歌结束」：播完就停，不切下一首
        if (sleepOnSongEnd) {
            sleepOnSongEnd = false;
            sleepHandler.removeCallbacks(sleepTask);
            sleepDeadline = 0;
            try {
                mp.pause();
                mp.seekTo(0);   // 回到开头，醒来按播放即可继续
            } catch (Exception ignore) { }
            notifyState(false);
            try {
                android.widget.Toast.makeText(this, "本首歌播放结束，已暂停 🌙",
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Exception ignore) { }
            return;
        }
        // 单曲循环：从头再播一遍（seekTo(0) 后 start，避免停在曲尾）
        if (playMode == com.chumosplayer.util.SettingsManager.MODE_SINGLE) {
            try {
                mp.seekTo(0);
                mp.start();
            } catch (Exception ignore) { }
            notifyState(true);
            return;
        }
        next(); // 列表循环顺序推进；随机模式在 next() 内部走随机
    }

    @Override
    public boolean onError(MediaPlayer mp, int what, int extra) {
        prepared = false;   // 进入 Error 状态，后续 seek/start 都会被忽略
        pendingSeekMs = -1;
        stopOutroTicker();
        abandonAudioFocus();
        // 在线直链有时效 / 线路可能失效：出错后让缓存失效，下次播放重新解析
        try {
            Song cur = currentSong();
            if (cur != null && cur.online) {
                if (cur.id > 0) {
                    com.chumosplayer.net.NeteaseCache.invalidate(this, cur.id);
                }
                if (cur.url != null && com.chumosplayer.net.BilibiliClient.isBilibiliCdn(cur.url)) {
                    com.chumosplayer.net.BilibiliClient.invalidateCache(cur);
                }
            }
        } catch (Exception ignore) { }
        notifyError("播放失败（错误码 " + what + "," + extra + "）");
        return true;
    }

    private void notifyState(boolean playing) {
        Song s = currentSong();
        widgetSong = s;
        widgetPlaying = playing;
        try {
            if (playing) {
                if (s != null && isBluetoothLyricEnabledNow() && isBluetoothAudioConnected()) {
                    ensureLyricsLoaded(s);
                    refreshBtLyricLine();
                    startBtLyricTicker();
                }
            } else {
                stopBtLyricTicker();
            }
        } catch (Exception ignore) { }
        updatePlaybackState(playing);
        for (Listener l : listeners) l.onPlayingChanged(s, playing);
        // 同步刷新桌面小组件（桌面没放组件时内部会直接返回）
        com.chumosplayer.widget.MusicWidgetProvider.updateAll(this);
        // 播放中则拉起前台通知并随状态刷新
        refreshNotification(playing);
    }

    /** 创建或刷新前台媒体通知；首次播放时才进前台，避免刚启动 app 就挂常驻通知 */
    private void refreshNotification(boolean playing) {
        try {
            Notification n = buildNotification();
            NotificationManager nm = notiManager();
            if (inForeground) {
                if (nm != null) nm.notify(NOTI_ID, n);
            } else if (playing && index >= 0) {
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTI_ID, n,
                            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } else {
                    startForeground(NOTI_ID, n);
                }
                inForeground = true;
            }
        } catch (Exception ignore) { }
    }

    private NotificationManager notiManager() {
        try {
            return (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        } catch (Exception e) {
            return null;
        }
    }

    /** 媒体样式通知：歌名/歌手 + 上一首/播放暂停/下一首，点正文进播放页 */
    private Notification buildNotification() {
        NotificationManager nm = notiManager();
        if (nm != null && android.os.Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CH_PLAYBACK, "播放控制",
                    NotificationManager.IMPORTANCE_LOW));
        }
        Song s = currentSong();
        boolean playing = isPlaying();

        Notification.Builder b;
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CH_PLAYBACK);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(s != null && s.title != null ? s.title : "初墨播放器")
                .setContentText(s != null && s.artist != null ? s.artist : "未在播放")
                .setPriority(Notification.PRIORITY_LOW)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setShowWhen(false)
                .setOngoing(true)
                .setContentIntent(openPlayerPending());
        try {
            if (mediaSession != null) {
                b.setStyle(new Notification.MediaStyle()
                        .setMediaSession(mediaSession.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
            }
        } catch (Exception ignore) { }
        b.addAction(android.R.drawable.ic_media_previous, "上一首", actionPending(ACTION_N_PREV, 1));
        b.addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                playing ? "暂停" : "播放",
                actionPending(playing ? ACTION_N_PAUSE : ACTION_N_PLAY, 2));
        b.addAction(android.R.drawable.ic_media_next, "下一首", actionPending(ACTION_N_NEXT, 3));
        // 播放模式放最后，保证紧凑视图（0,1,2）仍是 上一首/播放/下一首
        b.addAction(modeIcon(playMode), modeName(playMode), actionPending(ACTION_N_MODE, 4));
        return b.build();
    }

    /** 播放模式名称（静态，供界面提示复用） */
    public static String modeName(int mode) {
        switch (mode) {
            case com.chumosplayer.util.SettingsManager.MODE_SHUFFLE:
                return "随机播放";
            case com.chumosplayer.util.SettingsManager.MODE_SINGLE:
                return "单曲循环";
            default:
                return "列表循环";
        }
    }

    /** 播放模式图标资源 id（供界面按模式换图） */
    public static int modeIcon(int mode) {
        switch (mode) {
            case com.chumosplayer.util.SettingsManager.MODE_SHUFFLE:
                return com.chumosplayer.R.drawable.ic_shuffle;
            case com.chumosplayer.util.SettingsManager.MODE_SINGLE:
                return com.chumosplayer.R.drawable.ic_repeat_one;
            default:
                return com.chumosplayer.R.drawable.ic_repeat;
        }
    }

    private PendingIntent actionPending(String action, int reqCode) {
        Intent i = new Intent(this, PlayService.class);
        i.setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, reqCode, i, flags);
    }

    private PendingIntent openPlayerPending() {
        Intent i = new Intent(this, com.chumosplayer.NowPlayingActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, 0, i, flags);
    }

    private void notifyError(String message) {
        for (Listener l : listeners) l.onError(message);
    }

    /** 主动向监听者回传一次进度（用于就绪后刷新真实时长） */
    private void notifyProgress() {
        int cur = position();
        int total = duration();
        for (Listener l : listeners) l.onProgress(cur, total);
    }

    @Override
    public void onDestroy() {
        sInstance = null;
        try { savePlaybackState(); } catch (Exception ignore) { }
        try { unregisterReceiver(headsetPlugReceiver); } catch (Exception ignore) { }
        stopOutroTicker();
        abandonAudioFocus();
        statsHandler.removeCallbacks(statsTick);
        sleepHandler.removeCallbacks(sleepTask);
        sleepHandler.removeCallbacks(sleepFadeTask);
        cancelFade();
        abHandler.removeCallbacks(abTick);
        stopBtLyricTicker();
        lyricLoadToken++;
        if (audioDeviceCallback != null && android.os.Build.VERSION.SDK_INT >= 23) {
            try {
                android.media.AudioManager am =
                        (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
                if (am != null) am.unregisterAudioDeviceCallback(audioDeviceCallback);
            } catch (Exception ignore) { }
            audioDeviceCallback = null;
        }
        if (shakeRegistered) {
            try { sensorManager.unregisterListener(shakeListener); } catch (Exception ignore) { }
            shakeRegistered = false;
        }
        try { unregisterReceiver(noisyReceiver); } catch (Exception ignore) { }
        if (inForeground) {
            try {
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                } else {
                    stopForeground(true);
                }
            } catch (Exception ignore) { }
            inForeground = false;
        }
        releaseAudioEffects();
        if (mediaSession != null) {
            try { mediaSession.setActive(false); mediaSession.release(); } catch (Exception ignore) { }
            mediaSession = null;
        }
        if (player != null) {
            player.release();
            player = null;
        }
        super.onDestroy();
    }
}

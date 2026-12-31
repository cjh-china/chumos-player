package com.chumosplayer.util;

import android.content.Context;
import android.content.SharedPreferences;

import com.chumosplayer.model.Song;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

/**
 * 播放断点（APlayer 的 Play breakpoint）：
 * 把当前队列、下标、播放进度存到 SharedPreferences，下次启动恢复，
 * 用户点播放时从上次位置继续，而不是从第一首重新开始。
 */
public final class PlayStateStore {

    private static final String PREFS = "play_state";
    private static final String KEY_QUEUE = "queue_json";
    private static final String KEY_INDEX = "index";
    private static final String KEY_POS = "position_ms";
    private static final int MAX_QUEUE = 2000;

    private PlayStateStore() {}

    public static final class State {
        public List<Song> queue = new ArrayList<>();
        public int index = -1;
        public int positionMs = 0;

        public boolean isValid() {
            return queue != null && !queue.isEmpty() && index >= 0 && index < queue.size();
        }
    }

    public static void save(Context ctx, List<Song> queue, int index, int positionMs) {
        if (ctx == null) return;
        try {
            if (!SettingsManager.isRememberPosition(ctx)) {
                clear(ctx);
                return;
            }
            if (queue == null || queue.isEmpty() || index < 0 || index >= queue.size()) return;
            List<Song> copy = new ArrayList<>();
            int from = 0;
            // 队列过长时只保留当前曲目附近的一段，避免写爆 SharedPreferences
            if (queue.size() > MAX_QUEUE) {
                from = Math.max(0, index - 500);
                int to = Math.min(queue.size(), from + MAX_QUEUE);
                for (int i = from; i < to; i++) {
                    Song s = queue.get(i).archived();
                    copy.add(s);
                }
            } else {
                for (Song s : queue) copy.add(s.archived());
            }
            int newIndex = index - from;
            SharedPreferences.Editor e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
            e.putString(KEY_QUEUE, new Gson().toJson(copy));
            e.putInt(KEY_INDEX, newIndex);
            e.putInt(KEY_POS, Math.max(0, positionMs));
            e.apply();
        } catch (Exception ignore) { }
    }

    public static State load(Context ctx) {
        State st = new State();
        if (ctx == null) return st;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String json = sp.getString(KEY_QUEUE, null);
            if (json == null || json.isEmpty()) return st;
            Type type = new TypeToken<List<Song>>() { }.getType();
            List<Song> q = new Gson().fromJson(json, type);
            if (q == null || q.isEmpty()) return st;
            int idx = sp.getInt(KEY_INDEX, -1);
            if (idx < 0 || idx >= q.size()) idx = 0;
            st.queue = q;
            st.index = idx;
            st.positionMs = sp.getInt(KEY_POS, 0);
        } catch (Exception ignore) { }
        return st;
    }

    public static void clear(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
        } catch (Exception ignore) { }
    }
}

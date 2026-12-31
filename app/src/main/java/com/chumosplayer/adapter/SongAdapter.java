package com.chumosplayer.adapter;

import android.content.Context;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.chumosplayer.R;
import com.chumosplayer.model.Song;
import com.chumosplayer.util.CoverLoader;
import com.chumosplayer.util.Favorites;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 歌曲列表通用适配器：本地 / 在线 / 收藏 / 历史 / 歌单共用 */
public class SongAdapter extends RecyclerView.Adapter<SongAdapter.Holder> {

    public interface Listener {
        void onItemClick(Song song, int position);
        void onLyricsClick(Song song);
        void onDownloadClick(Song song);
        /** 长按歌曲；默认不处理 */
        default void onItemLongClick(Song song) { }
        /** 常驻「更多」按钮；默认沿用长按逻辑，保证旧页面不改动也能用 */
        default void onMoreClick(Song song) { onItemLongClick(song); }
        /** 多选模式下选中项数量变化；默认空实现，旧页面无需改动 */
        default void onSelectionChanged(int count) { }
    }

    private final List<Song> data;
    private final Listener listener;
    /** 在线列表显示下载按钮；本地列表显示歌词按钮 */
    private final boolean showActions;
    /** 收藏 key 缓存：避免滚动时反复反序列化 JSON */
    private Set<String> favKeys;
    /** 当前正在播放的歌曲，用于列表内状态高亮 */
    private Song currentSong;

    /** 多选模式：临时状态，退出即清空，不做持久化 */
    private boolean selectionMode;
    private final Set<String> selected = new HashSet<>();

    public SongAdapter(List<Song> data, Listener listener, boolean showActions) {
        this.data = data;
        this.listener = listener;
        this.showActions = showActions;
    }

    /** 外部（Activity / Fragment）在 onResume 时同步播放状态 */
    public void setCurrentSong(Song song) {
        this.currentSong = song;
        notifyDataSetChanged();
    }

    /** 收藏状态变化后重新读取并刷新列表 */
    public void refreshFavorites(Context c) {
        Set<String> keys = new HashSet<>();
        for (Song s : Favorites.getAll(c)) keys.add(keyOf(s));
        favKeys = keys;
        notifyDataSetChanged();
    }

    /** 进入 / 退出多选模式；退出时清空已选，避免下次进入残留上一次的选择 */
    public void setSelectionMode(boolean on) {
        this.selectionMode = on;
        if (!on) selected.clear();
        notifyDataSetChanged();
    }

    public boolean isSelectionMode() { return selectionMode; }

    public int selectedCount() { return selected.size(); }

    /** 已选歌曲快照（按当前列表顺序，便于「按顺序加入歌单 / 播放」） */
    public List<Song> selectedSongs() {
        List<Song> out = new java.util.ArrayList<>();
        if (data == null) return out;
        for (Song s : data) if (selected.contains(keyOf(s))) out.add(s);
        return out;
    }

    public void toggleSelected(Song s) {
        String k = keyOf(s);
        if (!selected.remove(k)) selected.add(k);
        notifyDataSetChanged();
    }

    /** 全选 / 取消全选当前列表 */
    public void selectAll(boolean on) {
        selected.clear();
        if (on && data != null) for (Song s : data) selected.add(keyOf(s));
        notifyDataSetChanged();
    }

    public boolean isAllSelected() {
        return data != null && !data.isEmpty() && selected.size() == data.size();
    }

    public void clearSelection() {
        selected.clear();
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_song, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int pos) {
        final Song s = data.get(pos);
        Context ctx = h.itemView.getContext();
        if (favKeys == null) {
            Set<String> keys = new HashSet<>();
            for (Song f : Favorites.getAll(ctx)) keys.add(keyOf(f));
            favKeys = keys;
        }
        String shownTitle = s.title;
        // 显示文件名（APlayer 的 Show display name）：用文件名代替标签标题
        if (!s.online && s.path != null
                && com.chumosplayer.util.SettingsManager.isShowFileName(ctx)) {
            java.io.File f = new java.io.File(s.path);
            String nm = f.getName();
            int dot = nm.lastIndexOf('.');
            shownTitle = dot > 0 ? nm.substring(0, dot) : nm;
        }
        h.tvTitle.setText(shownTitle);
        h.tvSubtitle.setText(s.subtitle());
        CoverLoader.load(h.ivCover, s);

        // 每行只留一个主要动作按钮 + 更多，避免按钮堆砌；多选模式下整行只服务「勾选」一件事
        h.btnLyrics.setVisibility(selectionMode ? View.GONE
                : (showActions ? View.GONE : View.VISIBLE));
        h.btnDownload.setVisibility(selectionMode ? View.GONE
                : (showActions ? View.VISIBLE : View.GONE));
        h.btnMore.setVisibility(selectionMode ? View.GONE : View.VISIBLE);
        if (selectionMode) {
            boolean on = selected.contains(keyOf(s));
            h.ivSelect.setVisibility(View.VISIBLE);
            h.ivSelect.setImageResource(on ? R.drawable.ic_check_circle : R.drawable.ic_circle);
            // 选中行给一层浅强调色底，勾选状态在远距离也能扫到（不依赖单一颜色载体：还有勾选图标）
            h.itemView.setBackgroundColor(on ? softAccent(ctx) : 0x00000000);
        } else {
            h.ivSelect.setVisibility(View.GONE);
            h.itemView.setBackgroundResource(R.drawable.bg_selectable);
        }
        h.ivFav.setVisibility(favKeys.contains(keyOf(s)) ? View.VISIBLE : View.GONE);

        boolean playing = currentSong != null
                && keyOf(currentSong).equals(keyOf(s));
        h.playingBar.setVisibility(playing ? View.VISIBLE : View.GONE);
        h.tvTitle.setTextColor(playing ? accent(ctx)
                : ctx.getResources().getColor(R.color.text_primary));
        h.tvTitle.setTypeface(null, playing
                ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);

        h.itemView.setOnClickListener(v -> {
            if (selectionMode) {
                toggleSelected(s);
                listener.onSelectionChanged(selected.size());
            } else {
                listener.onItemClick(s, h.getAdapterPosition());
            }
        });
        h.itemView.setOnLongClickListener(v -> {
            if (selectionMode) {
                toggleSelected(s);
                listener.onSelectionChanged(selected.size());
                return true;
            }
            listener.onMoreClick(s);
            return true;
        });
        h.ivSelect.setOnClickListener(v -> {
            toggleSelected(s);
            listener.onSelectionChanged(selected.size());
        });
        h.btnLyrics.setOnClickListener(v -> listener.onLyricsClick(s));
        h.btnDownload.setOnClickListener(v -> listener.onDownloadClick(s));
        h.btnMore.setOnClickListener(v -> listener.onMoreClick(s));
    }

    @Override
    public int getItemCount() {
        return data == null ? 0 : data.size();
    }

    private static String keyOf(Song s) {
        if (s == null) return "";
        return (s.title == null ? "" : s.title) + "|"
                + (s.artist == null ? "" : s.artist) + "|"
                + (s.path == null ? "" : s.path);
    }

    private static int accent(Context c) {
        TypedValue tv = new TypedValue();
        if (c.getTheme().resolveAttribute(R.attr.appAccent, tv, true) && tv.data != 0) {
            return tv.data;
        }
        return c.getResources().getColor(R.color.accent_active);
    }

    private static int softAccent(Context c) {
        TypedValue tv = new TypedValue();
        if (c.getTheme().resolveAttribute(R.attr.appAccentSoft, tv, true) && tv.data != 0) {
            return tv.data;
        }
        return c.getResources().getColor(R.color.soft_indigo);
    }

    static class Holder extends RecyclerView.ViewHolder {
        TextView tvTitle, tvSubtitle;
        ImageView ivCover, ivFav, ivSelect;
        ImageButton btnLyrics, btnDownload, btnMore;
        View playingBar;

        Holder(View v) {
            super(v);
            tvTitle = v.findViewById(R.id.tv_title);
            tvSubtitle = v.findViewById(R.id.tv_subtitle);
            ivCover = v.findViewById(R.id.iv_cover);
            ivFav = v.findViewById(R.id.iv_fav);
            ivSelect = v.findViewById(R.id.iv_select);
            btnLyrics = v.findViewById(R.id.btn_lyrics);
            btnDownload = v.findViewById(R.id.btn_download);
            btnMore = v.findViewById(R.id.btn_more);
            playingBar = v.findViewById(R.id.v_playing_bar);
        }
    }
}

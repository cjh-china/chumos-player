package com.chumosplayer.fragment;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.chumosplayer.R;
import com.chumosplayer.adapter.GroupAdapter;
import com.chumosplayer.adapter.SongAdapter;
import com.chumosplayer.model.Group;
import com.chumosplayer.model.Song;
import com.chumosplayer.playback.PlayService;
import com.chumosplayer.util.MusicLoader;
import com.chumosplayer.util.QueueSheet;
import com.chumosplayer.util.SettingsManager;
import com.chumosplayer.util.SongActions;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 本地音乐：歌曲 / 艺术家 / 专辑 / 文件夹 / 最近 + 实时搜索 + 排序 + 空状态 */
public class LocalMusicFragment extends Fragment
        implements SongAdapter.Listener, GroupAdapter.Listener {

    private static final int MODE_SONG = 0, MODE_ARTIST = 1, MODE_ALBUM = 2,
            MODE_FOLDER = 3, MODE_RECENT = 4, MODE_GENRE = 5;

    /** 展示用数据 */
    private final List<Song> songs = new ArrayList<>();
    private final List<Group> groups = new ArrayList<>();
    /** 全量数据：搜索从 allSongs 里过滤，不必重新扫描媒体库 */
    private final List<Song> allSongs = new ArrayList<>();
    private final List<Group> allGroups = new ArrayList<>();
    /** 当前模式的基础列表（最近模式是时间窗口子集） */
    private final List<Song> baseSongs = new ArrayList<>();

    private SongAdapter adapter;
    private GroupAdapter groupAdapter;
    private androidx.swiperefreshlayout.widget.SwipeRefreshLayout swipe;

    private final TextView[] tabs = new TextView[6];
    private View groupBackBar, recyclerGroup, recyclerLocal;
    private TextView groupTitle;
    private View emptyView;
    private TextView tvEmptyTitle, tvEmptyDesc, btnEmptyAction, tvResultCount;
    private EditText etSearch;
    private View btnClear;
    private RecyclerView recyclerLocalRv;
    private com.chumosplayer.widget.SectionIndexBar indexBar;

    private int mode = MODE_SONG;
    private Group openGroup;
    private String query = "";
    private int sortMode = 0;

    /** 多选模式：临时状态，退出页面或切换分类即复位 */
    private boolean selecting;
    /** 文件修改时间缓存：按「最近添加」排序时避免每次比较都 stat 磁盘 */
    private final Map<String, Long> mtimeCache = new java.util.HashMap<>();
    private View selectionBar, btnSelect;
    private TextView tvSelCount, btnSelAll;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_local, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        RecyclerView rv = view.findViewById(R.id.recycler_local);
        rv.setLayoutManager(new LinearLayoutManager(requireContext()));
        adapter = new SongAdapter(songs, this, false);
        rv.setAdapter(adapter);
        recyclerLocal = view.findViewById(R.id.swipe_local); // 外层 SwipeRefreshLayout
        recyclerLocalRv = rv;
        indexBar = view.findViewById(R.id.section_index);
        if (indexBar != null) {
            indexBar.setListener(label -> {
                int pos = findSectionPosition(label);
                if (pos >= 0 && recyclerLocalRv != null
                        && recyclerLocalRv.getLayoutManager() instanceof LinearLayoutManager) {
                    ((LinearLayoutManager) recyclerLocalRv.getLayoutManager())
                            .scrollToPositionWithOffset(pos, 0);
                }
            });
        }

        RecyclerView rg = view.findViewById(R.id.recycler_group);
        rg.setLayoutManager(new LinearLayoutManager(requireContext()));
        groupAdapter = new GroupAdapter(groups, this);
        rg.setAdapter(groupAdapter);
        recyclerGroup = rg;

        swipe = view.findViewById(R.id.swipe_local);
        swipe.setOnRefreshListener(this::reload);

        emptyView = view.findViewById(R.id.empty_view);
        tvEmptyTitle = view.findViewById(R.id.tv_empty_title);
        tvEmptyDesc = view.findViewById(R.id.tv_empty_desc);
        btnEmptyAction = view.findViewById(R.id.btn_empty_action);
        tvResultCount = view.findViewById(R.id.tv_result_count);
        etSearch = view.findViewById(R.id.et_local_search);
        btnClear = view.findViewById(R.id.btn_clear_search);
        sortMode = SettingsManager.getSortMode(requireContext());

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                query = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                btnClear.setVisibility(query.isEmpty() ? View.GONE : View.VISIBLE);
                applyFilter();
            }
        });
        btnClear.setOnClickListener(v -> etSearch.setText(""));
        view.findViewById(R.id.btn_sort).setOnClickListener(v -> pickSort());

        // ---- 多选：入口 + 底部操作栏 ----
        btnSelect = view.findViewById(R.id.btn_select);
        selectionBar = view.findViewById(R.id.selection_bar);
        tvSelCount = view.findViewById(R.id.tv_sel_count);
        btnSelAll = view.findViewById(R.id.btn_sel_all);
        btnSelect.setOnClickListener(v -> setSelecting(!selecting));
        view.findViewById(R.id.btn_sel_close).setOnClickListener(v -> setSelecting(false));
        btnSelAll.setOnClickListener(v -> {
            if (adapter == null) return;
            adapter.selectAll(!adapter.isAllSelected());
            updateSelCount();
        });
        view.findViewById(R.id.btn_sel_playlist).setOnClickListener(v -> batchAddToPlaylist());
        view.findViewById(R.id.btn_sel_fav).setOnClickListener(v -> batchFavorite());
        view.findViewById(R.id.btn_sel_delete).setOnClickListener(v -> confirmBatchDelete());

        tabs[0] = view.findViewById(R.id.tab_song);
        tabs[1] = view.findViewById(R.id.tab_artist);
        tabs[2] = view.findViewById(R.id.tab_album);
        tabs[3] = view.findViewById(R.id.tab_folder);
        tabs[4] = view.findViewById(R.id.tab_recent);
        tabs[5] = view.findViewById(R.id.tab_genre);
        for (int i = 0; i < tabs.length; i++) {
            final int m = i;
            tabs[i].setOnClickListener(v -> switchMode(m));
        }
        applyTabVisibility();

        groupBackBar = view.findViewById(R.id.group_back_bar);
        groupTitle = view.findViewById(R.id.group_title);
        view.findViewById(R.id.group_back).setOnClickListener(v -> {
            openGroup = null;
            applyFilter();
        });

        updateTabs();
    }

    private void switchMode(int m) {
        if (mode == m && openGroup == null && query.isEmpty()) return;
        mode = m;
        openGroup = null;
        if (!query.isEmpty()) etSearch.setText("");
        updateTabs();
        reload();
    }

    /** 按设置显示 / 隐藏分类 Chip */
    private void applyTabVisibility() {
        Set<String> enabled = SettingsManager.getHomeTabs(requireContext());
        String[] keys = SettingsManager.TAB_KEYS;
        for (int i = 0; i < tabs.length; i++) {
            if (tabs[i] != null) {
                tabs[i].setVisibility(enabled.contains(keys[i]) ? View.VISIBLE : View.GONE);
            }
        }
        if (!enabled.contains(keys[mode])) {
            for (int i = 0; i < keys.length; i++) {
                if (enabled.contains(keys[i])) {
                    mode = i;
                    break;
                }
            }
            openGroup = null;
            updateTabs();
        }
    }

    /** 选中 Chip 用主题色容器 + 主题色文字，未选中为中性容器 */
    private void updateTabs() {
        int accent = QueueSheet.accent(requireContext());
        int normal = requireContext().getResources().getColor(R.color.text_secondary);
        for (int i = 0; i < tabs.length; i++) {
            if (tabs[i] == null) continue;
            boolean sel = i == mode;
            tabs[i].setBackgroundResource(sel ? R.drawable.bg_chip_active : R.drawable.bg_chip);
            tabs[i].setTextColor(sel ? accent : normal);
            tabs[i].setTypeface(null, sel ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
        }
    }

    private void pickSort() {
        final String[] labels = {"按歌名 A–Z", "按歌手", "按时长（长 → 短）",
                "按歌名 Z–A", "按专辑", "最近添加（新 → 旧）"};
        new android.app.AlertDialog.Builder(requireContext())
                .setTitle("排序方式")
                .setSingleChoiceItems(labels, sortMode, (d, which) -> {
                    sortMode = which;
                    SettingsManager.setSortMode(requireContext(), which);
                    applyFilter();
                    d.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 重新扫描（下拉刷新 / 黑名单变更后调用） */
    public void reload() {
        if (!com.chumosplayer.util.Permissions.hasAudioRead(requireContext())) {
            if (swipe != null) swipe.setRefreshing(false);
            requestPermissions(com.chumosplayer.util.Permissions.audioReadRequest(), 1);
            return;
        }
        doLoad();
        if (swipe != null) swipe.setRefreshing(false);
    }

    private void doLoad() {
        genreToken++;
        final List<Song> oldAll = new ArrayList<>(allSongs);
        allSongs.clear();
        allGroups.clear();
        baseSongs.clear();
        songs.clear();
        groups.clear();
        openGroup = null;

        allSongs.addAll(MusicLoader.loadLocal(requireContext()));
        maybeAppendNewSongs(oldAll, allSongs);
        if (mode == MODE_RECENT) {
            int days = SettingsManager.getRecentDays(requireContext());
            List<Song> recent = MusicLoader.loadRecent(requireContext(), days);
            Set<String> paths = new HashSet<>();
            for (Song s : allSongs) if (s.path != null) paths.add(s.path);
            for (Song s : recent) {
                // 最近列表可能与全库扫描口径略有差异，统一按路径去重后并入
                if (s.path != null && paths.contains(s.path)) baseSongs.add(s);
            }
        } else {
            baseSongs.addAll(allSongs);
        }
        if (mode == MODE_ARTIST || mode == MODE_ALBUM || mode == MODE_FOLDER) {
            buildGroups(allSongs);
        } else if (mode == MODE_GENRE) {
            loadGenresAsync();
        }
        applyFilter();
    }

    /** 流派分组需要按 Genre 表逐个查询成员，放到子线程避免卡列表 */
    private int genreToken = 0;

    private void loadGenresAsync() {
        final int token = ++genreToken;
        final List<Song> snapshot = new ArrayList<>(allSongs);
        final android.content.Context app = requireContext().getApplicationContext();
        new Thread(() -> {
            java.util.Map<String, List<Song>> map = MusicLoader.loadGenres(app, snapshot);
            final List<Group> out = new ArrayList<>();
            for (java.util.Map.Entry<String, List<Song>> e : map.entrySet()) {
                List<Song> songsOf = e.getValue();
                if (songsOf == null || songsOf.isEmpty()) continue;
                Group g = new Group(e.getKey());
                g.songs.addAll(songsOf);
                out.add(g);
            }
            if (!isAdded()) return;
            requireActivity().runOnUiThread(() -> {
                if (!isAdded() || token != genreToken || mode != MODE_GENRE) return;
                allGroups.clear();
                allGroups.addAll(out);
                applyFilter();
            });
        }, "genre-load").start();
    }

    /** 重新扫描后把新增歌曲追加到队列末尾（仅当正在按「全部歌曲 / 文件夹」范围播放） */
    private void maybeAppendNewSongs(List<Song> oldAll, List<Song> newAll) {
        if (oldAll == null || oldAll.isEmpty() || newAll == null || newAll.isEmpty()) return;
        if (!com.chumosplayer.playback.PlayService.isReady()) return;
        Set<String> oldPaths = new HashSet<>();
        for (Song s : oldAll) if (s.path != null) oldPaths.add(s.path);
        List<Song> added = new ArrayList<>();
        for (Song s : newAll) {
            if (s.path != null && !oldPaths.contains(s.path)) added.add(s);
        }
        if (!added.isEmpty()) {
            try {
                com.chumosplayer.playback.PlayService.appendNewSongsGlobal(added);
            } catch (Exception ignore) { }
        }
    }

    /** 当前列表对应的跟随范围：全部歌曲 "*" / 文件夹分组 "folder:名字" / 其它 "" */
    private String currentFollowScope() {
        if (!query.isEmpty()) return "";
        if (openGroup != null) {
            return mode == MODE_FOLDER ? "folder:" + openGroup.name : "";
        }
        return mode == MODE_SONG ? "*" : "";
    }

    /** 按艺术家 / 专辑 / 文件夹分组 */
    private void buildGroups(List<Song> all) {
        Map<String, Group> map = new LinkedHashMap<>();
        for (Song s : all) {
            String key;
            if (mode == MODE_ARTIST) {
                key = isUnknown(s.artist) ? "未知艺术家" : s.artist;
            } else if (mode == MODE_ALBUM) {
                key = isUnknown(s.album) ? "未知专辑" : s.album;
            } else {
                key = folderKey(s);
            }
            Group g = map.get(key);
            if (g == null) {
                g = new Group(key);
                map.put(key, g);
            }
            g.songs.add(s);
        }
        allGroups.addAll(map.values());
    }

    private static boolean isUnknown(String v) {
        return v == null || v.isEmpty() || "<unknown>".equals(v);
    }

    /** 下载器会给每首歌建独立文件夹，统一归到保存根目录 */
    private String folderKey(Song s) {
        if (s.path == null) return "未知目录";
        File p = new File(s.path).getParentFile();
        if (p == null) return "未知目录";
        File root = com.chumosplayer.util.DownloadUtil.saveDir(requireContext());
        return isUnderOrEqual(p, root) ? root.getName() : p.getName();
    }

    private static boolean isUnderOrEqual(File dir, File root) {
        if (dir == null || root == null) return false;
        try {
            String dp = dir.getCanonicalPath();
            String rp = root.getCanonicalPath();
            return dp.equals(rp) || dp.startsWith(rp + File.separator);
        } catch (Exception e) {
            return false;
        }
    }

    /** 根据搜索词 / 当前模式，计算展示数据并切换视图 */
    private void applyFilter() {
        songs.clear();
        groups.clear();
        boolean searching = !query.isEmpty();
        if (searching) {
            for (Song s : allSongs) {
                if (matches(s, query)) songs.add(s);
            }
        } else if (openGroup != null) {
            songs.addAll(openGroup.songs);
        } else if (mode == MODE_SONG || mode == MODE_RECENT) {
            songs.addAll(baseSongs);
        } else {
            groups.addAll(allGroups);
        }
        sortSongs(songs);

        if (searching) {
            tvResultCount.setVisibility(View.VISIBLE);
            tvResultCount.setText("全库搜索 · 找到 " + songs.size() + " 首");
        } else {
            tvResultCount.setVisibility(View.GONE);
        }
        applyView();
        updateSectionIndex();
        adapter.notifyDataSetChanged();
        groupAdapter.notifyDataSetChanged();
    }

    /** 列表模式 + 按标题/歌手/专辑字母排序时显示右侧首字母索引条（APlayer 首字母索引） */
    private boolean indexSortActive() {
        return sortMode == 0 || sortMode == 1 || sortMode == 4;
    }

    private String sectionKey(Song s) {
        if (s == null) return "";
        if (sortMode == 1) return safe(s.artist);
        if (sortMode == 4) return safe(s.album);
        return safe(s.title);
    }

    private void updateSectionIndex() {
        if (indexBar == null) return;
        boolean show = query.isEmpty() && openGroup == null
                && (mode == MODE_SONG || mode == MODE_RECENT)
                && indexSortActive() && songs.size() > 8;
        indexBar.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    /** 索引条按下的字母 → 第一首属于该分组（或之后最近分组）的歌曲下标 */
    private int findSectionPosition(String label) {
        int target = com.chumosplayer.util.SectionIndexer.labelOrder(label);
        int nextPos = -1;
        for (int i = 0; i < songs.size(); i++) {
            String l = com.chumosplayer.util.SectionIndexer.label(sectionKey(songs.get(i)));
            if (label.equals(l)) return i;
            if (nextPos < 0 && com.chumosplayer.util.SectionIndexer.labelOrder(l) > target) {
                nextPos = i;
            }
        }
        return nextPos >= 0 ? nextPos : (songs.isEmpty() ? -1 : songs.size() - 1);
    }

    private static boolean matches(Song s, String q) {
        return contains(s.title, q) || contains(s.artist, q) || contains(s.album, q)
                || contains(s.path, q);
    }

    private static boolean contains(String src, String q) {
        return src != null && src.toLowerCase(Locale.ROOT).contains(q);
    }

    private void sortSongs(List<Song> list) {
        final int m = sortMode;
        Collections.sort(list, new Comparator<Song>() {
            @Override public int compare(Song a, Song b) {
                switch (m) {
                    case 1: return com.chumosplayer.util.SectionIndexer.compare(
                            safe(a.artist), safe(b.artist));
                    case 2: return Long.compare(b.duration, a.duration);
                    case 3: return safe(b.title).compareToIgnoreCase(safe(a.title));
                    case 4: return com.chumosplayer.util.SectionIndexer.compare(
                            safe(a.album), safe(b.album));
                    case 5: return Long.compare(mtimeOf(b), mtimeOf(a));
                    default: return com.chumosplayer.util.SectionIndexer.compare(
                            safe(a.title), safe(b.title));
                }
            }
        });
    }

    /** 文件最后修改时间（带缓存）：本地曲库的「最近添加」只能靠它近似 */
    private long mtimeOf(Song s) {
        if (s == null || s.path == null) return 0;
        Long v = mtimeCache.get(s.path);
        if (v != null) return v;
        long t = new File(s.path).lastModified();
        mtimeCache.put(s.path, t);
        return t;
    }

    private static String safe(String v) { return v == null ? "" : v; }

    /** 根据当前状态切换列表 / 分组 / 空态的可见性 */
    private void applyView() {
        boolean searching = !query.isEmpty();
        boolean inGroup = openGroup != null && !searching;
        boolean groupMode = !searching && !inGroup
                && (mode == MODE_ARTIST || mode == MODE_ALBUM || mode == MODE_FOLDER
                || mode == MODE_GENRE);

        groupBackBar.setVisibility(inGroup ? View.VISIBLE : View.GONE);
        if (inGroup) groupTitle.setText(openGroup.name);

        // 分组（艺术家/专辑/文件夹）列表里没有统一的歌曲行，多选入口不该出现
        if (btnSelect != null) btnSelect.setVisibility(groupMode ? View.GONE : View.VISIBLE);
        if (groupMode && selecting) setSelecting(false);

        recyclerGroup.setVisibility(groupMode ? View.VISIBLE : View.GONE);
        recyclerLocal.setVisibility(groupMode ? View.GONE : View.VISIBLE);

        boolean empty = groupMode ? groups.isEmpty() : songs.isEmpty();
        showEmpty(empty, searching);
    }

    private void showEmpty(boolean empty, boolean searching) {
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (!empty) return;
        if (searching) {
            tvEmptyTitle.setText(R.string.empty_search_title);
            tvEmptyDesc.setText(R.string.empty_search_desc);
            btnEmptyAction.setText("清空搜索");
            btnEmptyAction.setVisibility(View.VISIBLE);
            btnEmptyAction.setOnClickListener(v -> etSearch.setText(""));
        } else {
            tvEmptyTitle.setText(R.string.empty_local_title);
            tvEmptyDesc.setText(R.string.empty_local_desc);
            btnEmptyAction.setText("重新扫描");
            btnEmptyAction.setVisibility(View.VISIBLE);
            btnEmptyAction.setOnClickListener(v -> reload());
        }
    }

    @Override
    public void onGroupClick(Group group) {
        openGroup = group;
        applyFilter();
    }

    @Override
    public void onResume() {
        super.onResume();
        loadIfNeeded();
        if (adapter != null) {
            adapter.setCurrentSong(PlayService.snapshotSong());
            adapter.refreshFavorites(requireContext());
        }
    }

    private void loadIfNeeded() {
        if (!com.chumosplayer.util.Permissions.hasAudioRead(requireContext())) {
            requestPermissions(com.chumosplayer.util.Permissions.audioReadRequest(), 1);
            return;
        }
        if (allSongs.isEmpty()) doLoad();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        if (requestCode == 1 && com.chumosplayer.util.Permissions.hasAudioRead(requireContext())) {
            doLoad();
        } else if (requestCode == 1) {
            Toast.makeText(requireContext(),
                    com.chumosplayer.util.Permissions.audioDeniedMessage(requireContext()),
                    Toast.LENGTH_LONG).show();
        }
    }

    // ---- 多选操作：一次处理多首，避免逐首点开菜单 ----

    /** 进入 / 退出多选模式：只改列表与底部栏状态，不动数据 */
    private void setSelecting(boolean on) {
        if (selecting == on) return;
        selecting = on;
        if (adapter != null) adapter.setSelectionMode(on);
        if (selectionBar != null) selectionBar.setVisibility(on ? View.VISIBLE : View.GONE);
        updateSelCount();
    }

    private void updateSelCount() {
        int n = adapter == null ? 0 : adapter.selectedCount();
        if (tvSelCount != null) tvSelCount.setText("已选 " + n + " 首");
        if (btnSelAll != null) {
            boolean all = adapter != null && adapter.isAllSelected();
            btnSelAll.setText(all ? "取消全选" : "全选");
        }
    }

    @Override
    public void onSelectionChanged(int count) {
        updateSelCount();
    }

    /** 批量加入歌单：先选目标歌单，也允许现场新建 */
    private void batchAddToPlaylist() {
        final List<Song> sel = adapter == null ? new ArrayList<>() : adapter.selectedSongs();
        if (sel.isEmpty()) {
            Toast.makeText(requireContext(), "先选几首歌", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<com.chumosplayer.util.PlaylistStore.Playlist> lists =
                com.chumosplayer.util.PlaylistStore.load(requireContext());
        String[] names = new String[lists.size() + 1];
        names[0] = "＋ 新建歌单…";
        for (int i = 0; i < lists.size(); i++) {
            names[i + 1] = lists.get(i).name + "（" + lists.get(i).songs.size() + " 首）";
        }
        new android.app.AlertDialog.Builder(requireContext())
                .setTitle("把 " + sel.size() + " 首加入歌单")
                .setItems(names, (d, which) -> {
                    if (which == 0) promptNewPlaylist(sel);
                    else addAllTo(lists.get(which - 1), sel);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void promptNewPlaylist(final List<Song> sel) {
        final android.widget.EditText et = new android.widget.EditText(requireContext());
        et.setHint("歌单名称");
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        et.setPadding(pad, pad / 2, pad, pad / 2);
        new android.app.AlertDialog.Builder(requireContext())
                .setTitle("新建歌单")
                .setView(et)
                .setPositiveButton("创建", (d, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) {
                        Toast.makeText(requireContext(), "名称不能为空", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    addAllTo(com.chumosplayer.util.PlaylistStore.create(requireContext(), name), sel);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void addAllTo(com.chumosplayer.util.PlaylistStore.Playlist p, List<Song> sel) {
        int added = 0;
        for (Song s : sel) {
            if (com.chumosplayer.util.PlaylistStore.addSong(requireContext(), p.id, s)) added++;
        }
        Toast.makeText(requireContext(),
                "已加入「" + p.name + "」" + added + " 首"
                        + (added < sel.size() ? "，其余已存在" : ""),
                Toast.LENGTH_SHORT).show();
        setSelecting(false);
    }

    /** 批量收藏：已在收藏里的自动跳过，并如实告知数量 */
    private void batchFavorite() {
        final List<Song> sel = adapter == null ? new ArrayList<>() : adapter.selectedSongs();
        if (sel.isEmpty()) {
            Toast.makeText(requireContext(), "先选几首歌", Toast.LENGTH_SHORT).show();
            return;
        }
        int added = 0;
        for (Song s : sel) {
            if (com.chumosplayer.util.Favorites.add(requireContext(), s)) added++;
        }
        Toast.makeText(requireContext(),
                added == 0 ? "所选歌曲都已在收藏里" : "已收藏 " + added + " 首",
                Toast.LENGTH_SHORT).show();
        if (adapter != null) adapter.refreshFavorites(requireContext());
        setSelecting(false);
    }

    /** 批量删除：与单曲删除共用清理逻辑，只是循环执行并在最后统一刷新 */
    private void confirmBatchDelete() {
        final List<Song> sel = adapter == null ? new ArrayList<>() : adapter.selectedSongs();
        if (sel.isEmpty()) {
            Toast.makeText(requireContext(), "先选几首歌", Toast.LENGTH_SHORT).show();
            return;
        }
        new android.app.AlertDialog.Builder(requireContext())
                .setTitle("删除 " + sel.size() + " 首歌曲")
                .setMessage("将把这些文件及同名歌词 / 封面移入回收站，并清理歌单、收藏、播放历史里的引用。"
                        + "\n之后可在 设置 → 本地音乐 → 恢复误删歌曲 中找回。")
                .setPositiveButton("移入回收站", (d, w) -> doDeleteBatch(sel))
                .setNegativeButton("取消", null)
                .show();
    }

    private void doDeleteBatch(final List<Song> sel) {
        final android.content.Context app = requireContext().getApplicationContext();
        new Thread(() -> {
            int ok = 0;
            for (Song s : sel) {
                try {
                    if (deleteSongFiles(app, s)) ok++;
                } catch (Exception ignore) { }
            }
            final int success = ok;
            if (!isAdded()) return;
            requireActivity().runOnUiThread(() -> {
                if (!isAdded()) return;
                setSelecting(false);
                reload();
                Toast.makeText(requireContext(),
                        "已移入回收站 " + success + " / " + sel.size() + " 首",
                        Toast.LENGTH_SHORT).show();
            });
        }, "batch-delete").start();
    }

    @Override
    public void onItemClick(Song song, int position) {
        int p = position < 0 ? 0 : position;
        ((Callback) requireActivity()).onPlayQueue(new ArrayList<>(songs), p,
                currentFollowScope());
    }

    @Override
    public void onLyricsClick(Song song) {
        showLyricsFor(song);
    }

    private void showLyricsFor(Song song) {
        String lrc = com.chumosplayer.util.LocalLrcLoader.load(song);
        if (lrc != null && !lrc.isEmpty()) {
            song.lrc = lrc;
            LyricsDialogFragment.show(getParentFragmentManager(), song);
            return;
        }
        Toast.makeText(requireContext(), "正在联网查找歌词…", Toast.LENGTH_SHORT).show();
        com.chumosplayer.util.LrcFetcher.fetch(requireContext(), song, fetched -> {
            if (!isAdded()) return;
            song.lrc = fetched;
            LyricsDialogFragment.show(getParentFragmentManager(), song);
        });
    }

    @Override
    public void onDownloadClick(Song song) { }

    /** 常驻「更多」与长按走同一套操作菜单 */
    @Override
    public void onMoreClick(Song song) {
        SongActions.show(requireContext(), song, true,
                SettingsManager.isTagEditorEnabled(requireContext()),
                new SongActions.Callback() {
                    @Override public void showLyrics(Song s) { showLyricsFor(s); }
                    @Override public void editTags(Song s) { showTagEditor(s); }
                    @Override public void deleteSong(Song s) { confirmDelete(s); }
                    @Override public void blockFolder(Song s) {
                        LocalMusicFragment.this.blockFolder(s);
                    }
                    @Override public void refresh() {
                        if (adapter != null) adapter.refreshFavorites(requireContext());
                    }
                });
    }

    /** 删除歌曲：先确认，再依次处理 播放中 / 侧车 / 媒体库 / 引用 / 文件 */
    private void confirmDelete(final Song song) {
        final File f = new File(song.path == null ? "" : song.path);
        new android.app.AlertDialog.Builder(requireContext())
                .setTitle("删除歌曲")
                .setMessage("将把文件移入回收站：\n" + f.getName()
                        + "\n\n同时移走同名歌词与封面，并清理歌单 / 收藏 / 播放历史里的引用。"
                        + "\n之后可在 设置 → 本地音乐 → 恢复误删歌曲 中找回。")
                .setPositiveButton("移入回收站", (d, w) -> doDelete(song, f))
                .setNegativeButton("取消", null)
                .show();
    }

    private void doDelete(final Song song, final File f) {
        final android.content.Context app = requireContext().getApplicationContext();
        new Thread(() -> {
            String name = f.getName();
            int dot = name.lastIndexOf('.');
            final String base = dot > 0 ? name.substring(0, dot) : name;
            final boolean success = deleteSongFiles(app, song);
            if (!isAdded()) return;
            requireActivity().runOnUiThread(() -> {
                if (!isAdded()) return;
                reload();
                Toast.makeText(requireContext(),
                        success ? "已移入回收站：" + base : "删除失败：文件不存在或没有写权限",
                        success ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
            });
        }, "delete-song").start();
    }

    /**
     * 删除一首歌的全部痕迹：先停播，再清同名侧车文件（歌词 / 封面）、媒体库记录、
     * 歌单收藏历史里的引用，最后删音频本身。单曲与批量删除共用，保证两条路径行为一致。
     *
     * @return 音频文件是否真的被删除
     */
    private static boolean deleteSongFiles(android.content.Context app, Song song) {
        com.chumosplayer.playback.PlayService.stopIfPlayingPath(song.path);
        boolean moved = com.chumosplayer.util.TrashManager.moveToTrash(app, song);
        if (moved && song.id > 0) {
            try {
                app.getContentResolver().delete(
                        android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        android.provider.MediaStore.Audio.Media._ID + "=?",
                        new String[]{String.valueOf(song.id)});
            } catch (Exception ignore) { }
        }
        return moved;
    }

    /** 长按屏蔽：下载目录下的歌，屏蔽范围提到保存根目录 */
    private void blockFolder(Song song) {
        if (song.path == null) return;
        File parent = new File(song.path).getParentFile();
        if (parent == null) return;
        File root = com.chumosplayer.util.DownloadUtil.saveDir(requireContext());
        final File target = isUnderOrEqual(parent, root) ? root : parent;
        final boolean lifted = target != parent;
        final String dir = target.getAbsolutePath();
        new android.app.AlertDialog.Builder(requireContext())
                .setTitle("屏蔽文件夹")
                .setMessage("将下列文件夹加入黑名单？其下歌曲将不再显示：\n\n" + dir
                        + (lifted ? "\n\n（含其下所有歌曲文件夹）" : ""))
                .setPositiveButton("屏蔽", (d, w) -> {
                    com.chumosplayer.util.BlacklistManager.add(requireContext(), dir);
                    reload();
                    Toast.makeText(requireContext(),
                            lifted ? "已屏蔽下载目录：" + target.getName() : "已屏蔽该文件夹",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showTagEditor(Song song) {
        android.widget.LinearLayout box = new android.widget.LinearLayout(requireContext());
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        final android.widget.EditText etTitle = new android.widget.EditText(requireContext());
        final android.widget.EditText etArtist = new android.widget.EditText(requireContext());
        final android.widget.EditText etAlbum = new android.widget.EditText(requireContext());
        etTitle.setHint("标题");
        etTitle.setText(song.title == null ? "" : song.title);
        etArtist.setHint("艺术家");
        etArtist.setText(song.artist == null ? "" : song.artist);
        etAlbum.setHint("专辑");
        etAlbum.setText(song.album == null ? "" : song.album);
        final android.widget.EditText etLyrics = new android.widget.EditText(requireContext());
        etLyrics.setHint("歌词（LRC，留空表示不改动）");
        etLyrics.setGravity(android.view.Gravity.TOP);
        etLyrics.setMinLines(4);
        String existing = song.lrc;
        if (existing == null || existing.isEmpty()) {
            existing = com.chumosplayer.util.LocalLrcLoader.load(song);
        }
        etLyrics.setText(existing == null ? "" : existing);
        box.addView(etTitle);
        box.addView(etArtist);
        box.addView(etAlbum);
        box.addView(etLyrics);
        android.widget.ScrollView scroll = new android.widget.ScrollView(requireContext());
        scroll.addView(box);
        new android.app.AlertDialog.Builder(requireContext())
                .setTitle("编辑标签")
                .setView(scroll)
                .setPositiveButton("保存", (d, w) -> saveTags(song,
                        etTitle.getText().toString().trim(),
                        etArtist.getText().toString().trim(),
                        etAlbum.getText().toString().trim(),
                        etLyrics.getText().toString()))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void saveTags(Song song, String t, String ar, String al, String lrc) {
        final File f = new File(song.path == null ? "" : song.path);
        final String lyrics = lrc == null ? "" : lrc.trim();
        new Thread(() -> {
            boolean ok = com.chumosplayer.util.TagEditor.write(f, t, ar, al,
                    lyrics.isEmpty() ? null : lyrics);
            if (ok && !lyrics.isEmpty()) {
                com.chumosplayer.util.LrcFetcher.saveToLocal(song, lyrics);
            }
            if (ok) {
                android.media.MediaScannerConnection.scanFile(requireContext(),
                        new String[]{f.getAbsolutePath()}, null, null);
            }
            if (!isAdded()) return;
            requireActivity().runOnUiThread(() -> {
                if (ok) {
                    song.title = t;
                    song.artist = ar;
                    song.album = al;
                    if (!lyrics.isEmpty()) song.lrc = lyrics;
                    applyFilter();
                    Toast.makeText(requireContext(), "标签已保存", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(requireContext(),
                            "保存失败（格式不支持或文件只读）", Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    public interface Callback {
        void onPlayQueue(List<Song> queue, int startIndex);
        /** 带跟随范围（"*" 全部歌曲 / "folder:名字" 文件夹 / "" 不跟随），用于自动追加新扫描歌曲 */
        default void onPlayQueue(List<Song> queue, int startIndex, String followScope) {
            onPlayQueue(queue, startIndex);
        }
    }
}

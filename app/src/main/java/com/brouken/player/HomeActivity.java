package com.brouken.player;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentUris;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Home em pe com os videos reais do aparelho (MediaStore). */
public class HomeActivity extends Activity {

    private static final int REQ_PERMISSION = 42;
    private static final int ORANGE = Color.rgb(255, 122, 0);
    private static final int BG = Color.BLACK;
    private static final int CARD = Color.rgb(17, 17, 17);
    private static final int CHIP = Color.rgb(26, 26, 26);
    private static final int MUTED = Color.rgb(170, 170, 170);

    private enum Tab { TUDO, RECENTES, FAVORITOS, PASTAS }
    private enum Section { LOCAL, DOWNLOADS }

    static class VideoItem {
        long id;
        Uri uri;
        String name;
        String bucket;
        String relativePath;
        long durationMs;
        long sizeBytes;
        long dateAdded;
    }

    private final List<VideoItem> all = new ArrayList<>();
    private final List<VideoItem> shown = new ArrayList<>();
    private final Map<Long, Bitmap> thumbCache = new HashMap<>();
    private final ExecutorService thumbExecutor = Executors.newFixedThreadPool(3);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private Tab tab = Tab.TUDO;
    private Section section = Section.LOCAL;
    private String query = "";
    private String selectedBucket = null;
    private Set<String> favorites = new HashSet<>();

    private GridView grid;
    private TextView emptyView;
    private TextView summaryView;
    private LinearLayout chipsRow;
    private LinearLayout bottomRow;
    private VideoAdapter adapter;

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Barras do sistema visiveis, fundo AMOLED.
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        favorites = new HashSet<>(getSharedPreferences("home", MODE_PRIVATE)
                .getStringSet("favorites", new HashSet<>()));
        buildUi();
        if (hasPermission()) {
            loadVideos();
        } else {
            showPermissionMessage();
            requestPermissions(new String[]{neededPermission()}, REQ_PERMISSION);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (hasPermission() && !all.isEmpty()) loadVideos();
    }

    @Override
    protected void onDestroy() {
        thumbExecutor.shutdownNow();
        super.onDestroy();
    }

    private String neededPermission() {
        if (Build.VERSION.SDK_INT >= 33) return Manifest.permission.READ_MEDIA_VIDEO;
        return Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean hasPermission() {
        return checkSelfPermission(neededPermission()) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSION) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                loadVideos();
            } else {
                showPermissionMessage();
            }
        }
    }

    private void showPermissionMessage() {
        emptyView.setVisibility(View.VISIBLE);
        emptyView.setText("O Just Player precisa de permissão para ver os vídeos do celular.\n\n"
                + "Sem ela a Home fica vazia. Toque aqui para permitir.");
        emptyView.setOnClickListener(v ->
                requestPermissions(new String[]{neededPermission()}, REQ_PERMISSION));
        summaryView.setText("Sem permissão de vídeos");
    }

    private TextView label(String text, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(12), dp(16), dp(8));

        TextView title = label("Just Player", 28, Color.WHITE, true);
        root.addView(title);

        EditText search = new EditText(this);
        search.setHint("Buscar vídeo");
        search.setHintTextColor(MUTED);
        search.setTextColor(Color.WHITE);
        search.setSingleLine(true);
        search.setBackground(rounded(CHIP, 24));
        search.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchLp.topMargin = dp(12);
        search.setLayoutParams(searchLp);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                applyFilter();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        root.addView(search);

        chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams chipsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipsLp.topMargin = dp(12);
        chipsRow.setLayoutParams(chipsLp);
        root.addView(chipsRow);
        buildChips();

        summaryView = label("", 13, MUTED, false);
        summaryView.setPadding(0, dp(12), 0, dp(4));
        root.addView(summaryView);

        FrameLayout frame = new FrameLayout(this);
        frame.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        grid = new GridView(this);
        grid.setNumColumns(2);
        grid.setHorizontalSpacing(dp(12));
        grid.setVerticalSpacing(dp(16));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        adapter = new VideoAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> openVideo(shown.get(position)));
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            toggleFavorite(shown.get(position));
            return true;
        });
        frame.addView(grid);
        emptyView = label("", 15, MUTED, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(24), dp(24), dp(24), dp(24));
        emptyView.setVisibility(View.GONE);
        frame.addView(emptyView);
        root.addView(frame);

        bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setPadding(0, dp(8), 0, dp(4));
        root.addView(bottomRow);
        buildBottom();

        setContentView(root);
    }

    private Button pill(String text, boolean selected, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(selected ? Color.WHITE : MUTED);
        b.setBackground(rounded(selected ? ORANGE : CHIP, 24));
        b.setPadding(dp(14), dp(6), dp(14), dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        return b;
    }

    private void buildChips() {
        chipsRow.removeAllViews();
        chipsRow.addView(pill("Tudo", tab == Tab.TUDO, v -> { tab = Tab.TUDO; refresh(); }));
        chipsRow.addView(pill("Recentes", tab == Tab.RECENTES, v -> { tab = Tab.RECENTES; refresh(); }));
        chipsRow.addView(pill("Favoritos", tab == Tab.FAVORITOS, v -> { tab = Tab.FAVORITOS; refresh(); }));
        String pastas = selectedBucket == null ? "Pastas" : "Pastas: " + selectedBucket;
        chipsRow.addView(pill(pastas, tab == Tab.PASTAS, v -> chooseBucket()));
    }

    private void buildBottom() {
        bottomRow.removeAllViews();
        bottomRow.addView(bottomItem("Local", section == Section.LOCAL, v -> {
            section = Section.LOCAL; refresh();
        }));
        bottomRow.addView(bottomItem("Downloads", section == Section.DOWNLOADS, v -> {
            section = Section.DOWNLOADS; refresh();
        }));
        bottomRow.addView(bottomItem("Configurações", false, v ->
                startActivity(new Intent(this, SettingsActivity.class))));
    }

    private TextView bottomItem(String text, boolean selected, View.OnClickListener click) {
        TextView t = label(text, 14, selected ? ORANGE : MUTED, selected);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(10), 0, dp(10));
        t.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        t.setOnClickListener(click);
        return t;
    }

    private void refresh() {
        buildChips();
        buildBottom();
        applyFilter();
    }

    private void chooseBucket() {
        Map<String, Integer> buckets = new LinkedHashMap<>();
        for (VideoItem item : all) {
            String bucket = item.bucket == null ? "Sem pasta" : item.bucket;
            buckets.put(bucket, buckets.containsKey(bucket) ? buckets.get(bucket) + 1 : 1);
        }
        if (buckets.isEmpty()) {
            Toast.makeText(this, "Nenhuma pasta com vídeo", Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> names = new ArrayList<>(buckets.keySet());
        String[] labels = new String[names.size() + 1];
        labels[0] = "Todas as pastas";
        for (int i = 0; i < names.size(); i++) {
            labels[i + 1] = names.get(i) + " (" + buckets.get(names.get(i)) + ")";
        }
        new AlertDialog.Builder(this)
                .setTitle("Pastas")
                .setItems(labels, (dialog, which) -> {
                    selectedBucket = which == 0 ? null : names.get(which - 1);
                    tab = Tab.PASTAS;
                    refresh();
                })
                .show();
    }

    private void loadVideos() {
        thumbExecutor.execute(() -> {
            List<VideoItem> result = queryVideos();
            mainHandler.post(() -> {
                all.clear();
                all.addAll(result);
                applyFilter();
            });
        });
    }

    private List<VideoItem> queryVideos() {
        List<VideoItem> result = new ArrayList<>();
        boolean modern = Build.VERSION.SDK_INT >= 29;
        List<String> projection = new ArrayList<>();
        projection.add(MediaStore.Video.Media._ID);
        projection.add(MediaStore.Video.Media.DISPLAY_NAME);
        projection.add(MediaStore.Video.Media.SIZE);
        projection.add(MediaStore.Video.Media.DATE_ADDED);
        if (modern) {
            projection.add(MediaStore.Video.Media.DURATION);
            projection.add(MediaStore.Video.Media.BUCKET_DISPLAY_NAME);
            projection.add(MediaStore.Video.Media.RELATIVE_PATH);
        } else {
            projection.add(MediaStore.Video.Media.DATA);
        }
        Uri collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        String sort = MediaStore.Video.Media.DATE_ADDED + " DESC";
        try (Cursor cursor = getContentResolver().query(collection,
                projection.toArray(new String[0]), null, null, sort)) {
            if (cursor == null) return result;
            int idCol = cursor.getColumnIndex(MediaStore.Video.Media._ID);
            int nameCol = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME);
            int sizeCol = cursor.getColumnIndex(MediaStore.Video.Media.SIZE);
            int dateCol = cursor.getColumnIndex(MediaStore.Video.Media.DATE_ADDED);
            int durationCol = modern ? cursor.getColumnIndex(MediaStore.Video.Media.DURATION) : -1;
            int bucketCol = modern ? cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME) : -1;
            int pathCol = modern ? cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                    : cursor.getColumnIndex(MediaStore.Video.Media.DATA);
            while (cursor.moveToNext()) {
                VideoItem item = new VideoItem();
                item.id = cursor.getLong(idCol);
                item.uri = ContentUris.withAppendedId(collection, item.id);
                item.name = nameCol >= 0 ? cursor.getString(nameCol) : "Vídeo";
                if (item.name == null) item.name = "Vídeo";
                item.sizeBytes = sizeCol >= 0 ? cursor.getLong(sizeCol) : 0;
                item.dateAdded = dateCol >= 0 ? cursor.getLong(dateCol) : 0;
                item.durationMs = durationCol >= 0 ? cursor.getLong(durationCol) : 0;
                item.bucket = bucketCol >= 0 ? cursor.getString(bucketCol) : null;
                String path = pathCol >= 0 ? cursor.getString(pathCol) : null;
                item.relativePath = path;
                if (item.bucket == null && path != null) {
                    String[] parts = path.split("/");
                    if (parts.length >= 2) item.bucket = parts[parts.length - 2];
                }
                result.add(item);
            }
        } catch (SecurityException e) {
            // Permissao revogada no meio: Home mostra a mensagem de permissao.
            mainHandler.post(this::showPermissionMessage);
        }
        return result;
    }

    private boolean isDownload(VideoItem item) {
        String path = ((item.relativePath == null ? "" : item.relativePath) + "/"
                + (item.bucket == null ? "" : item.bucket)).toLowerCase(Locale.ROOT);
        return path.contains("download");
    }

    private void applyFilter() {
        shown.clear();
        long nowSeconds = System.currentTimeMillis() / 1000;
        for (VideoItem item : all) {
            if (section == Section.DOWNLOADS && !isDownload(item)) continue;
            if (tab == Tab.FAVORITOS && !favorites.contains(item.uri.toString())) continue;
            if (tab == Tab.PASTAS && selectedBucket != null
                    && !selectedBucket.equals(item.bucket)) continue;
            if (tab == Tab.RECENTES && nowSeconds - item.dateAdded > 30L * 24 * 3600) continue;
            if (!query.isEmpty() && !item.name.toLowerCase(Locale.ROOT).contains(query)) continue;
            shown.add(item);
        }
        // "Tudo" em ordem alfabetica; as outras abas ficam das mais novas pras antigas.
        if (tab == Tab.TUDO) {
            shown.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        }
        adapter.notifyDataSetChanged();
        if (hasPermission()) {
            emptyView.setOnClickListener(null);
            if (shown.isEmpty()) {
                emptyView.setVisibility(View.VISIBLE);
                emptyView.setText(tab == Tab.FAVORITOS
                        ? "Nenhum favorito ainda.\nSegure um vídeo para favoritar."
                        : "Nenhum vídeo aqui.");
            } else {
                emptyView.setVisibility(View.GONE);
            }
            summaryView.setText(shown.size() + (shown.size() == 1 ? " vídeo" : " vídeos")
                    + "  •  " + freeSpaceText());
        }
    }

    private String freeSpaceText() {
        try {
            StatFs stat = new StatFs(Environment.getExternalStorageDirectory().getPath());
            long free = stat.getAvailableBytes();
            return formatSize(free) + " livres";
        } catch (Exception e) {
            return "";
        }
    }

    private String formatSize(long bytes) {
        if (bytes <= 0) return "0 B";
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format(Locale.ROOT, value >= 100 ? "%.0f %s" : "%.1f %s", value, units[unit]);
    }

    private String formatDuration(long ms) {
        if (ms <= 0) return "";
        long totalSeconds = ms / 1000;
        long h = totalSeconds / 3600;
        long m = (totalSeconds % 3600) / 60;
        long s = totalSeconds % 60;
        if (h > 0) return String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.ROOT, "%02d:%02d", m, s);
    }

    private void toggleFavorite(VideoItem item) {
        String key = item.uri.toString();
        boolean added;
        if (favorites.contains(key)) {
            favorites.remove(key);
            added = false;
        } else {
            favorites.add(key);
            added = true;
        }
        SharedPreferences prefs = getSharedPreferences("home", MODE_PRIVATE);
        prefs.edit().putStringSet("favorites", new HashSet<>(favorites)).apply();
        Toast.makeText(this, added ? "Favoritado" : "Removido dos favoritos",
                Toast.LENGTH_SHORT).show();
        applyFilter();
    }

    private void openVideo(VideoItem item) {
        Intent intent = new Intent(this, PlayerActivity.class);
        intent.setAction(Intent.ACTION_VIEW);
        intent.setDataAndType(item.uri, "video/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(intent);
    }

    private class VideoAdapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int position) { return shown.get(position); }
        @Override public long getItemId(int position) { return shown.get(position).id; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            VideoItem item = shown.get(position);
            LinearLayout card;
            ImageView thumb;
            TextView duration;
            TextView name;
            TextView meta;
            if (convertView instanceof LinearLayout) {
                card = (LinearLayout) convertView;
                FrameLayout frame = (FrameLayout) card.getChildAt(0);
                thumb = (ImageView) frame.getChildAt(0);
                duration = (TextView) frame.getChildAt(1);
                name = (TextView) card.getChildAt(1);
                meta = (TextView) card.getChildAt(2);
            } else {
                card = new LinearLayout(HomeActivity.this);
                card.setOrientation(LinearLayout.VERTICAL);
                FrameLayout frame = new FrameLayout(HomeActivity.this);
                thumb = new ImageView(HomeActivity.this);
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                thumb.setBackground(rounded(CARD, 12));
                frame.addView(thumb, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(110)));
                duration = label("", 12, Color.WHITE, true);
                duration.setBackground(rounded(Color.argb(180, 0, 0, 0), 8));
                duration.setPadding(dp(6), dp(2), dp(6), dp(2));
                FrameLayout.LayoutParams durLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                durLp.gravity = Gravity.BOTTOM | Gravity.END;
                durLp.rightMargin = dp(6);
                durLp.bottomMargin = dp(6);
                frame.addView(duration, durLp);
                card.addView(frame);
                name = label("", 14, Color.WHITE, false);
                name.setMaxLines(1);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                name.setPadding(0, dp(6), 0, 0);
                card.addView(name);
                meta = label("", 12, MUTED, false);
                card.addView(meta);
            }
            boolean fav = favorites.contains(item.uri.toString());
            name.setText((fav ? "★ " : "") + item.name);
            name.setTextColor(Color.WHITE);
            meta.setText(formatSize(item.sizeBytes)
                    + (item.bucket == null ? "" : "  •  " + item.bucket));
            String dur = formatDuration(item.durationMs);
            duration.setText(dur);
            duration.setVisibility(dur.isEmpty() ? View.GONE : View.VISIBLE);
            thumb.setTag(item.id);
            Bitmap cached = thumbCache.get(item.id);
            if (cached != null) {
                thumb.setImageBitmap(cached);
            } else {
                thumb.setImageBitmap(null);
                loadThumb(item, thumb);
            }
            return card;
        }

        private void loadThumb(VideoItem item, ImageView thumb) {
            thumbExecutor.execute(() -> {
                Bitmap bitmap = null;
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        bitmap = getContentResolver().loadThumbnail(item.uri, new Size(320, 200), null);
                    } else {
                        bitmap = MediaStore.Video.Thumbnails.getThumbnail(
                                getContentResolver(), item.id,
                                MediaStore.Video.Thumbnails.MINI_KIND, null);
                    }
                } catch (Exception ignored) {
                    bitmap = null;
                }
                if (bitmap != null) {
                    Bitmap result = bitmap;
                    mainHandler.post(() -> {
                        thumbCache.put(item.id, result);
                        if (thumb.getTag() != null && thumb.getTag().equals(item.id)) {
                            thumb.setImageBitmap(result);
                        }
                    });
                }
            });
        }
    }
}

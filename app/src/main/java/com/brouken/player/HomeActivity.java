package com.brouken.player;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentUris;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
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

/** Home em pe com os videos reais do aparelho (MediaStore), verde do app. */
public class HomeActivity extends Activity {

    private static final int REQ_PERMISSION = 42;
    private static final int REQ_PICK = 43;
    private static final int GREEN = Color.rgb(61, 220, 132); // #3DDC84, verde do app
    private static final int BG = Color.rgb(11, 11, 16);
    private static final int SURFACE = Color.rgb(26, 26, 34);
    private static final int CHIP = Color.rgb(30, 30, 40);
    private static final int MUTED = Color.rgb(168, 168, 180);
    private static final int ON_GREEN = Color.rgb(6, 32, 20);

    private enum Tab { TUDO, RECENTES, FAVORITOS, PASTAS }
    private enum Section { LOCAL, DOWNLOADS }

    static class VideoItem {
        long id; Uri uri; String name; String bucket; String relativePath;
        long durationMs; long sizeBytes; long dateAdded;
    }

    private final List<VideoItem> all = new ArrayList<>();
    private final List<VideoItem> shown = new ArrayList<>();
    private final Map<Long, Bitmap> thumbCache = new HashMap<>();
    private final ExecutorService executor = Executors.newFixedThreadPool(3);
    private final ExecutorService loadExecutor = Executors.newSingleThreadExecutor();
    private boolean loading;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private Tab tab = Tab.TUDO;
    private Section section = Section.LOCAL;
    private String query = "";
    private String selectedBucket = null;
    private boolean sortByName = true;
    private Set<String> favorites = new HashSet<>();

    private GridView grid;
    private TextView emptyView;
    private TextView sectionTitle;
    private LinearLayout chipsRow;
    private LinearLayout bottomRow;
    private EditText search;
    private android.widget.Button selectButton;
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

    private TextView label(String text, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private ImageView icon(int res, int sizeDp, int tint) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setImageTintList(ColorStateList.valueOf(tint));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return iv;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        favorites = new HashSet<>(getSharedPreferences("home", MODE_PRIVATE)
                .getStringSet("favorites", new HashSet<>()));
        buildUi();
        // Sem popup de permissao automatico: carrega os selecionados guardados
        // e, se ja tiver acesso, os videos do aparelho.
        loadAll();
    }

    @Override protected void onResume() {
        super.onResume();
        // Ao voltar (ex.: das Configuracoes) recarrega: os selecionados
        // guardados continuam na grade, nunca somem.
        loadAll();
    }

    @Override protected void onDestroy() { executor.shutdownNow(); loadExecutor.shutdownNow(); super.onDestroy(); }

    private String neededPermission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_VIDEO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean hasPermission() {
        return checkSelfPermission(neededPermission()) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSION) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) loadAll();
            else showSelectMessage();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK && resultCode == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++)
                    uris.add(data.getClipData().getItemAt(i).getUri());
            } else if (data.getData() != null) uris.add(data.getData());
            if (!uris.isEmpty()) {
                saveSelected(uris);
                loadAll();
                if (uris.size() == 1) {
                    Intent intent = new Intent(this, PlayerActivity.class);
                    intent.setAction(Intent.ACTION_VIEW);
                    intent.setDataAndType(uris.get(0), "video/*");
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(intent);
                }
            }
        }
    }

    private void showSelectMessage() {
        if (!all.isEmpty()) { applyFilter(); return; }
        emptyView.setVisibility(View.VISIBLE);
        emptyView.setText("Nenhum vídeo por aqui ainda.\n\nToque no botão abaixo para selecionar as mídias do celular.");
        emptyView.setOnClickListener(null);
        if (selectButton != null) selectButton.setVisibility(View.VISIBLE);
    }

    // Selecionados guardados pra sempre: permissao persistente + lista salva.
    private void saveSelected(List<Uri> uris) {
        List<String> saved = savedSelectedUris();
        for (Uri uri : uris) {
            try {
                getContentResolver().takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {}
            if (!saved.contains(uri.toString())) saved.add(uri.toString());
        }
        try {
            org.json.JSONArray array = new org.json.JSONArray();
            for (String u : saved) array.put(u);
            getSharedPreferences("home", MODE_PRIVATE).edit()
                    .putString("selected_uris", array.toString()).apply();
        } catch (Exception ignored) {}
    }

    private List<String> savedSelectedUris() {
        List<String> result = new ArrayList<>();
        String json = getSharedPreferences("home", MODE_PRIVATE)
                .getString("selected_uris", null);
        if (json == null) return result;
        try {
            org.json.JSONArray array = new org.json.JSONArray(json);
            for (int i = 0; i < array.length(); i++) result.add(array.getString(i));
        } catch (Exception ignored) {}
        return result;
    }

    private void pickVideos() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.setType("video/*");
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(pick, REQ_PICK);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        // Insets de verdade: nada embaixo da barra de status nem dos botoes do sistema.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom, left, right;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                top = bars.top; bottom = bars.bottom; left = bars.left; right = bars.right;
            } else {
                top = insets.getSystemWindowInsetTop(); bottom = insets.getSystemWindowInsetBottom();
                left = insets.getSystemWindowInsetLeft(); right = insets.getSystemWindowInsetRight();
            }
            v.setPadding(left + dp(16), top + dp(6), right + dp(16), bottom);
            return insets;
        });

        // Topo: logo verde + titulo + busca/ordenar/menu (vetores)
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = icon(R.drawable.ic_home_play, 26, GREEN);
        top.addView(logo);
        TextView title = label("Just Player", 22, Color.WHITE, true);
        title.setPadding(dp(8), 0, 0, 0);
        top.addView(title);
        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        top.addView(spacer);
        top.addView(topIcon(R.drawable.ic_home_search, v -> {
            search.setVisibility(search.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            if (search.getVisibility() == View.VISIBLE) search.requestFocus();
        }));
        top.addView(topIcon(R.drawable.ic_home_sort, v -> {
            sortByName = !sortByName;
            Toast.makeText(this, sortByName ? "Ordenado por nome" : "Ordenado por data",
                    Toast.LENGTH_SHORT).show();
            applyFilter();
        }));
        top.addView(topIcon(R.drawable.ic_home_more, v ->
                startActivity(new Intent(this, SettingsActivity.class))));
        root.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        search = new EditText(this);
        search.setHint("Buscar vídeo");
        search.setHintTextColor(MUTED);
        search.setTextColor(Color.WHITE);
        search.setTextSize(14);
        search.setSingleLine(true);
        search.setBackground(rounded(CHIP, 20));
        search.setPadding(dp(14), dp(8), dp(14), dp(8));
        search.setVisibility(View.GONE);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        searchLp.topMargin = dp(4); searchLp.bottomMargin = dp(4);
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

        // Chips com icone, rolando de lado pra nunca espremer
        HorizontalScrollView chipsScroll = new HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsRow.setPadding(0, dp(6), 0, dp(6));
        chipsScroll.addView(chipsRow);
        root.addView(chipsScroll);
        buildChips();

        // Secao: relogio + nome + Ver tudo
        LinearLayout sectionRow = new LinearLayout(this);
        sectionRow.setOrientation(LinearLayout.HORIZONTAL);
        sectionRow.setGravity(Gravity.CENTER_VERTICAL);
        sectionRow.setPadding(0, dp(8), 0, dp(8));
        sectionRow.addView(icon(R.drawable.ic_home_clock, 20, GREEN));
        sectionTitle = label("Recentes", 16, Color.WHITE, true);
        sectionTitle.setPadding(dp(8), 0, 0, 0);
        sectionRow.addView(sectionTitle);
        View spacer2 = new View(this);
        spacer2.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        sectionRow.addView(spacer2);
        TextView verTudo = label("Ver tudo", 13, GREEN, false);
        verTudo.setOnClickListener(v -> { tab = Tab.TUDO; section = Section.LOCAL; refresh(); });
        sectionRow.addView(verTudo);
        ImageView chevron = icon(R.drawable.ic_home_chevron, 18, GREEN);
        chevron.setOnClickListener(v -> { tab = Tab.TUDO; section = Section.LOCAL; refresh(); });
        sectionRow.addView(chevron);
        root.addView(sectionRow);

        FrameLayout frame = new FrameLayout(this);
        frame.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        grid = new GridView(this);
        grid.setNumColumns(2);
        grid.setHorizontalSpacing(dp(12));
        grid.setVerticalSpacing(dp(14));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setClipToPadding(false);
        adapter = new VideoAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, pos, id) -> openVideo(shown.get(pos)));
        grid.setOnItemLongClickListener((p, v, pos, id) -> { toggleFavorite(shown.get(pos)); return true; });
        frame.addView(grid);
        emptyView = label("", 14, MUTED, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(24), dp(24), dp(24), dp(24));
        emptyView.setVisibility(View.GONE);
        frame.addView(emptyView);
        selectButton = new android.widget.Button(this);
        selectButton.setText("Selecionar mídias");
        selectButton.setAllCaps(false);
        selectButton.setTextSize(14);
        selectButton.setTextColor(ON_GREEN);
        selectButton.setTypeface(Typeface.DEFAULT_BOLD);
        selectButton.setBackground(rounded(GREEN, 18));
        selectButton.setPadding(dp(20), dp(10), dp(20), dp(10));
        FrameLayout.LayoutParams selLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        selLp.gravity = Gravity.CENTER;
        selLp.topMargin = dp(110);
        selectButton.setLayoutParams(selLp);
        selectButton.setVisibility(View.GONE);
        selectButton.setOnClickListener(v -> pickVideos());
        frame.addView(selectButton);

        // Botao flutuante verde (vetor de video) abre o seletor de arquivo
        ImageView fab = icon(R.drawable.ic_home_videocam, 26, ON_GREEN);
        fab.setBackground(rounded(GREEN, 16));
        fab.setPadding(dp(13), dp(13), dp(13), dp(13));
        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(dp(52), dp(52));
        fabLp.gravity = Gravity.BOTTOM | Gravity.END;
        fabLp.bottomMargin = dp(16);
        fab.setLayoutParams(fabLp);
        fab.setOnClickListener(v -> pickVideos());
        frame.addView(fab);
        root.addView(frame);

        // Navegacao inferior com icones, sem Em alta
        bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setBackground(rounded(SURFACE, 20));
        bottomRow.setPadding(dp(4), dp(6), dp(4), dp(6));
        LinearLayout.LayoutParams bottomLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(60));
        bottomLp.bottomMargin = dp(6);
        bottomRow.setLayoutParams(bottomLp);
        root.addView(bottomRow);
        buildBottom();

        setContentView(root);
        root.requestApplyInsets();
    }

    private ImageView topIcon(int res, View.OnClickListener click) {
        ImageView iv = icon(res, 24, Color.WHITE);
        iv.setPadding(dp(8), dp(8), dp(8), dp(8));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        iv.setOnClickListener(click);
        return iv;
    }

    private View chip(int iconRes, String text, boolean selected, View.OnClickListener click) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setBackground(rounded(selected ? GREEN : CHIP, 18));
        c.setPadding(dp(14), 0, dp(14), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.rightMargin = dp(8);
        c.setLayoutParams(lp);
        c.addView(icon(iconRes, 16, selected ? ON_GREEN : Color.WHITE));
        TextView t = label(text, 13, selected ? ON_GREEN : Color.WHITE, selected);
        t.setSingleLine(true);
        t.setPadding(dp(6), 0, 0, 0);
        c.addView(t);
        c.setOnClickListener(click);
        return c;
    }

    private void buildChips() {
        chipsRow.removeAllViews();
        chipsRow.addView(chip(R.drawable.ic_home_play, "Tudo", tab == Tab.TUDO,
                v -> { tab = Tab.TUDO; refresh(); }));
        chipsRow.addView(chip(R.drawable.ic_home_movie, "Recentes", tab == Tab.RECENTES,
                v -> { tab = Tab.RECENTES; refresh(); }));
        chipsRow.addView(chip(R.drawable.ic_home_star, "Favoritos", tab == Tab.FAVORITOS,
                v -> { tab = Tab.FAVORITOS; refresh(); }));
        String pastas = selectedBucket == null ? "Pastas" : "Pastas: " + selectedBucket;
        chipsRow.addView(chip(R.drawable.ic_home_folder, pastas, tab == Tab.PASTAS,
                v -> chooseBucket()));
    }

    private void buildBottom() {
        bottomRow.removeAllViews();
        bottomRow.addView(bottomItem(R.drawable.ic_home_home, "Local",
                section == Section.LOCAL, v -> { section = Section.LOCAL; refresh(); }));
        bottomRow.addView(bottomItem(R.drawable.ic_home_download, "Downloads",
                section == Section.DOWNLOADS, v -> { section = Section.DOWNLOADS; refresh(); }));
        bottomRow.addView(bottomItem(R.drawable.ic_home_settings, "Configurações",
                false, v -> startActivity(new Intent(this, SettingsActivity.class))));
    }

    private View bottomItem(int iconRes, String text, boolean selected, View.OnClickListener click) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);
        item.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        ImageView iv = icon(iconRes, 22, selected ? GREEN : MUTED);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(22), dp(22));
        iconLp.gravity = Gravity.CENTER_HORIZONTAL;
        iv.setLayoutParams(iconLp);
        item.addView(iv);
        TextView t = label(text, 11, selected ? GREEN : MUTED, selected);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        textLp.gravity = Gravity.CENTER_HORIZONTAL;
        t.setLayoutParams(textLp);
        item.addView(t);
        item.setOnClickListener(click);
        return item;
    }

    private void refresh() { buildChips(); buildBottom(); applyFilter(); }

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
        for (int i = 0; i < names.size(); i++)
            labels[i + 1] = names.get(i) + " (" + buckets.get(names.get(i)) + ")";
        new AlertDialog.Builder(this).setTitle("Pastas").setItems(labels, (d, which) -> {
            selectedBucket = which == 0 ? null : names.get(which - 1);
            tab = Tab.PASTAS;
            refresh();
        }).show();
    }

    // Cache dos selecionados (nome/tamanho/duracao) salvo no aparelho:
    // ao abrir, os videos aparecem na hora, sem ler arquivo por arquivo.
    private org.json.JSONObject selectedMetaCache() {
        String json = getSharedPreferences("home", MODE_PRIVATE)
                .getString("selected_meta", null);
        if (json == null) return new org.json.JSONObject();
        try { return new org.json.JSONObject(json); }
        catch (Exception e) { return new org.json.JSONObject(); }
    }

    private VideoItem itemFromMeta(Uri uri, org.json.JSONObject meta) {
        VideoItem item = new VideoItem();
        item.id = uri.hashCode();
        item.uri = uri;
        item.name = meta.optString("n", "Vídeo");
        item.bucket = "Selecionados";
        item.sizeBytes = meta.optLong("s", 0);
        item.durationMs = meta.optLong("d", 0);
        item.dateAdded = meta.optLong("t", System.currentTimeMillis() / 1000);
        return item;
    }

    private List<VideoItem> cachedSelectedItems() {
        org.json.JSONObject cache = selectedMetaCache();
        List<VideoItem> result = new ArrayList<>();
        for (String u : savedSelectedUris()) {
            org.json.JSONObject meta = cache.optJSONObject(u);
            if (meta != null) result.add(itemFromMeta(Uri.parse(u), meta));
        }
        return result;
    }

    private List<VideoItem> selectedItems() {
            org.json.JSONObject cache = selectedMetaCache();
            org.json.JSONObject newCache = new org.json.JSONObject();
            boolean cacheChanged = false;
            List<VideoItem> result = new ArrayList<>();
            for (String u : savedSelectedUris()) {
                Uri uri = Uri.parse(u);
                org.json.JSONObject meta = cache.optJSONObject(u);
                if (meta != null && meta.has("n")) {
                    // Ja conhecido: usa o cache, sem abrir o arquivo de novo.
                    try { newCache.put(u, meta); } catch (Exception ignored) {}
                    result.add(itemFromMeta(uri, meta));
                    continue;
                }
                try {
                    getContentResolver().takePersistableUriPermission(uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {}
                VideoItem item = new VideoItem();
                item.id = uri.hashCode();
                item.uri = uri;
                item.name = "Vídeo";
                item.bucket = "Selecionados";
                item.dateAdded = System.currentTimeMillis() / 1000;
                try (Cursor c = getContentResolver().query(uri,
                        new String[]{android.provider.OpenableColumns.DISPLAY_NAME,
                                android.provider.OpenableColumns.SIZE}, null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        String n = c.getString(0);
                        if (n != null) item.name = n;
                        item.sizeBytes = c.getLong(1);
                    }
                } catch (Exception ignored) {}
                try {
                    android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
                    r.setDataSource(this, uri);
                    String d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
                    if (d != null) item.durationMs = Long.parseLong(d);
                    r.release();
                } catch (Exception ignored) {}
                try {
                    org.json.JSONObject m = new org.json.JSONObject();
                    m.put("n", item.name); m.put("s", item.sizeBytes);
                    m.put("d", item.durationMs); m.put("t", item.dateAdded);
                    newCache.put(u, m);
                    cacheChanged = true;
                } catch (Exception ignored) {}
                result.add(item);
            }
            if (cacheChanged || newCache.length() != cache.length()) {
                getSharedPreferences("home", MODE_PRIVATE).edit()
                        .putString("selected_meta", newCache.toString()).apply();
            }
            return result;
    }

    private void loadAll() {
        // Mostra os selecionados guardados na hora, sem esperar leitura nenhuma.
        boolean hadItems = !all.isEmpty();
        if (!hadItems) {
            List<VideoItem> cached = cachedSelectedItems();
            if (!cached.isEmpty()) { all.addAll(cached); applyFilter(); }
        }
        synchronized (this) {
            if (loading) return; // onCreate + onResume nao carregam duas vezes
            loading = true;
        }
        loadExecutor.execute(() -> {
            try {
                List<VideoItem> result = selectedItems();
                if (!hadItems && !result.isEmpty()) {
                    List<VideoItem> selectedCopy = new ArrayList<>(result);
                    mainHandler.post(() -> { all.clear(); all.addAll(selectedCopy); applyFilter(); });
                }
                if (hasPermission()) {
                    for (VideoItem item : queryVideos()) {
                        boolean duplicate = false;
                        for (VideoItem kept : result) {
                            if (kept.name.equals(item.name) && kept.sizeBytes == item.sizeBytes
                                    && item.sizeBytes > 0) { duplicate = true; break; }
                        }
                        if (!duplicate) result.add(item);
                    }
                }
                mainHandler.post(() -> { all.clear(); all.addAll(result); applyFilter(); });
            } finally {
                synchronized (HomeActivity.this) { loading = false; }
            }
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
        try (Cursor cursor = getContentResolver().query(collection,
                projection.toArray(new String[0]), null, null,
                MediaStore.Video.Media.DATE_ADDED + " DESC")) {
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
            mainHandler.post(this::showSelectMessage);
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
        if (sortByName) shown.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        else shown.sort((a, b) -> Long.compare(b.dateAdded, a.dateAdded));
        sectionTitle.setText(section == Section.DOWNLOADS ? "Downloads"
                : tab == Tab.FAVORITOS ? "Favoritos"
                : tab == Tab.PASTAS ? "Pastas" : "Recentes");
        adapter.notifyDataSetChanged();
        // Texto de vazio so quando realmente nao tem video, nunca sobre a grade.
        if (shown.isEmpty()) {
            emptyView.setOnClickListener(null);
            emptyView.setVisibility(View.VISIBLE);
            emptyView.setText(all.isEmpty()
                    ? "Nenhum vídeo por aqui ainda.\n\nToque no botão abaixo para selecionar as mídias do celular."
                    : tab == Tab.FAVORITOS
                    ? "Nenhum favorito ainda.\nSegure um vídeo para favoritar."
                    : "Nenhum vídeo aqui.");
            if (selectButton != null)
                selectButton.setVisibility(all.isEmpty() ? View.VISIBLE : View.GONE);
        } else {
            emptyView.setVisibility(View.GONE);
            if (selectButton != null) selectButton.setVisibility(View.GONE);
        }
    }

    private String formatSize(long bytes) {
        if (bytes <= 0) return "0 B";
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        double value = bytes; int unit = 0;
        while (value >= 1024 && unit < units.length - 1) { value /= 1024; unit++; }
        return String.format(Locale.ROOT, value >= 100 ? "%.0f %s" : "%.1f %s", value, units[unit]);
    }

    private String formatDuration(long ms) {
        if (ms <= 0) return "";
        long s = ms / 1000, h = s / 3600, m = (s % 3600) / 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s % 60)
                : String.format(Locale.ROOT, "%02d:%02d", m, s % 60);
    }

    private void toggleFavorite(VideoItem item) {
        String key = item.uri.toString();
        boolean added = !favorites.contains(key);
        if (added) favorites.add(key); else favorites.remove(key);
        getSharedPreferences("home", MODE_PRIVATE).edit()
                .putStringSet("favorites", new HashSet<>(favorites)).apply();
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
            LinearLayout card; ImageView thumb; TextView duration, name, meta; ImageView dots;
            if (convertView instanceof LinearLayout) {
                card = (LinearLayout) convertView;
                FrameLayout frame = (FrameLayout) card.getChildAt(0);
                thumb = (ImageView) frame.getChildAt(0);
                duration = (TextView) frame.getChildAt(1);
                LinearLayout nameRow = (LinearLayout) card.getChildAt(1);
                name = (TextView) nameRow.getChildAt(0);
                dots = (ImageView) nameRow.getChildAt(1);
                meta = (TextView) card.getChildAt(2);
            } else {
                card = new LinearLayout(HomeActivity.this);
                card.setOrientation(LinearLayout.VERTICAL);
                FrameLayout frame = new FrameLayout(HomeActivity.this);
                thumb = new ImageView(HomeActivity.this);
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                thumb.setBackground(rounded(SURFACE, 12));
                thumb.setClipToOutline(true);
                thumb.setOutlineProvider(new ViewOutlineProvider() {
                    @Override public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(12));
                    }
                });
                frame.addView(thumb, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(96)));
                duration = label("", 11, Color.WHITE, true);
                duration.setBackground(rounded(Color.argb(190, 0, 0, 0), 7));
                duration.setPadding(dp(6), dp(2), dp(6), dp(2));
                FrameLayout.LayoutParams durLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                durLp.gravity = Gravity.BOTTOM | Gravity.END;
                durLp.rightMargin = dp(6); durLp.bottomMargin = dp(6);
                frame.addView(duration, durLp);
                card.addView(frame);
                LinearLayout nameRow = new LinearLayout(HomeActivity.this);
                nameRow.setOrientation(LinearLayout.HORIZONTAL);
                nameRow.setGravity(Gravity.CENTER_VERTICAL);
                nameRow.setPadding(0, dp(6), 0, 0);
                name = label("", 13, Color.WHITE, false);
                name.setMaxLines(1);
                name.setEllipsize(TextUtils.TruncateAt.END);
                name.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                nameRow.addView(name);
                dots = icon(R.drawable.ic_home_more, 18, MUTED);
                dots.setPadding(dp(4), dp(2), dp(4), dp(2));
                dots.setLayoutParams(new LinearLayout.LayoutParams(dp(26), dp(22)));
                nameRow.addView(dots);
                card.addView(nameRow);
                meta = label("", 11, MUTED, false);
                meta.setMaxLines(1);
                meta.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(meta);
            }
            boolean fav = favorites.contains(item.uri.toString());
            name.setText((fav ? "★ " : "") + item.name);
            meta.setText(formatSize(item.sizeBytes)
                    + (item.bucket == null ? "" : "  •  " + item.bucket));
            String dur = formatDuration(item.durationMs);
            duration.setText(dur);
            duration.setVisibility(dur.isEmpty() ? View.GONE : View.VISIBLE);
            dots.setOnClickListener(v -> new AlertDialog.Builder(HomeActivity.this)
                    .setTitle(item.name)
                    .setItems(new String[]{fav ? "Remover dos favoritos" : "Favoritar", "Abrir"},
                            (d, which) -> { if (which == 0) toggleFavorite(item); else openVideo(item); })
                    .show());
            thumb.setTag(item.id);
            Bitmap cached = thumbCache.get(item.id);
            if (cached != null) thumb.setImageBitmap(cached);
            else { thumb.setImageBitmap(null); loadThumb(item, thumb); }
            return card;
        }

        private void loadThumb(VideoItem item, ImageView thumb) {
            executor.execute(() -> {
                Bitmap bitmap = null;
                try {
                    if (Build.VERSION.SDK_INT >= 29)
                        bitmap = getContentResolver().loadThumbnail(item.uri, new Size(320, 200), null);
                    else
                        bitmap = MediaStore.Video.Thumbnails.getThumbnail(getContentResolver(),
                                item.id, MediaStore.Video.Thumbnails.MINI_KIND, null);
                } catch (Exception ignored) { bitmap = null; }
                if (bitmap != null) {
                    Bitmap result = bitmap;
                    mainHandler.post(() -> {
                        thumbCache.put(item.id, result);
                        if (item.id == (thumb.getTag() instanceof Long ? (Long) thumb.getTag() : -1))
                            thumb.setImageBitmap(result);
                    });
                }
            });
        }
    }
}

package com.hhhj.freedidi;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Html;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    private static final String BASE = "https://www.freedidi.com";
    private static final String API = BASE + "/wp-json/wp/v2";
    private static final int PAGE_SIZE = 20;

    private final ExecutorService io = Executors.newFixedThreadPool(4);
    private final Object webFetchLock = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> imageCache = new LruCache<>(24 * 1024 * 1024);
    private final List<Article> articles = new ArrayList<>();
    private final Map<Integer, String> categoryNames = new LinkedHashMap<>();
    private final Map<Integer, String> categorySlugs = new LinkedHashMap<>();

    private SharedPreferences prefs;
    private boolean dark;
    private int fontScale;
    private int currentPage = 1;
    private int totalPages = 1;
    private int selectedCategory = 0;
    private String selectedCategorySlug = "";
    private String query = "";
    private boolean loading;
    private boolean offlineMode;
    private boolean favoritesMode;
    private volatile boolean downloadCancelled;
    private Article currentArticle;
    private List<Article> offlineIndex;

    private LinearLayout root;
    private LinearLayout listBox;
    private LinearLayout chipBox;
    private TextView statusView;
    private EditText searchBox;
    private ScrollView listScroll;
    private Button loadMoreButton;
    private WebView webView;

    private int bg() { return dark ? Color.rgb(16, 20, 24) : Color.rgb(246, 247, 249); }
    private int surface() { return dark ? Color.rgb(26, 33, 41) : Color.WHITE; }
    private int textColor() { return dark ? Color.rgb(237, 242, 247) : Color.rgb(23, 32, 42); }
    private int muted() { return dark ? Color.rgb(154, 167, 180) : Color.rgb(104, 112, 122); }
    private int accent() { return Color.rgb(11, 122, 117); }
    private int border() { return dark ? Color.rgb(45, 56, 68) : Color.rgb(226, 232, 240); }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("reader", MODE_PRIVATE);
        dark = prefs.getBoolean("dark", false);
        fontScale = prefs.getInt("fontScale", 100);
        buildListUi();
        loadCategories();
        loadArticles(true);
    }

    @Override
    protected void onDestroy() {
        if (webView != null) webView.destroy();
        io.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (currentArticle != null) {
            currentArticle = null;
            buildListUi();
            renderArticles(false);
            buildChips();
        } else {
            super.onBackPressed();
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int color, int radiusDp, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) d.setStroke(dp(1), strokeColor);
        return d;
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.25f);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private Button smallButton(String label, boolean primary) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTextColor(primary ? Color.WHITE : textColor());
        b.setBackground(rounded(primary ? accent() : surface(), 18, primary ? 0 : border()));
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setMinHeight(dp(38));
        b.setMinimumHeight(dp(38));
        return b;
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private void applyInsets(View view) {
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(0, insets.getSystemWindowInsetTop(), 0,
                    insets.getSystemWindowInsetBottom());
            return insets;
        });
        view.requestApplyInsets();
    }

    private void buildListUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg());
        applyInsets(root);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18), dp(14), dp(14), dp(6));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = text("零度阅读", 26, textColor(), true);
        TextView sub = text("freedidi.com · 非官方精简阅读器", 12, muted(), false);
        titles.addView(title);
        titles.addView(sub);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button theme = smallButton(dark ? "浅色" : "深色", false);
        theme.setOnClickListener(v -> {
            dark = !dark;
            prefs.edit().putBoolean("dark", dark).apply();
            if (currentArticle != null) showArticle(currentArticle);
            else { buildListUi(); buildChips(); renderArticles(false); }
        });
        header.addView(theme);
        root.addView(header);

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        searchRow.setPadding(dp(14), dp(6), dp(14), dp(4));

        searchBox = new EditText(this);
        searchBox.setHint("搜索文章、软件、教程…");
        searchBox.setText(query);
        searchBox.setSingleLine(true);
        searchBox.setTextSize(15);
        searchBox.setTextColor(textColor());
        searchBox.setHintTextColor(muted());
        searchBox.setPadding(dp(14), 0, dp(14), 0);
        searchBox.setBackground(rounded(surface(), 20, border()));
        searchBox.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchBox.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { doSearch(); return true; }
            return false;
        });
        searchRow.addView(searchBox, new LinearLayout.LayoutParams(0, dp(44), 1f));

        Button searchBtn = smallButton("搜索", true);
        LinearLayout.LayoutParams sbp = lp(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        sbp.leftMargin = dp(8);
        searchRow.addView(searchBtn, sbp);
        searchBtn.setOnClickListener(v -> doSearch());
        root.addView(searchRow);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(dp(14), dp(4), dp(14), dp(2));
        Button fav = smallButton(favoritesMode ? "★ 收藏中" : "☆ 收藏", favoritesMode);
        fav.setOnClickListener(v -> {
            favoritesMode = !favoritesMode;
            offlineMode = false;
            buildListUi(); buildChips(); loadArticles(true);
        });
        Button offline = smallButton(offlineMode ? "离线中" : "离线", offlineMode);
        offline.setOnClickListener(v -> showOfflineMenu());
        Button download = smallButton("下载全部", false);
        download.setOnClickListener(v -> confirmDownloadAll());
        Button refresh = smallButton("刷新", false);
        refresh.setOnClickListener(v -> loadArticles(true));
        actions.addView(fav, new LinearLayout.LayoutParams(0, dp(38), 1f));
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, dp(38), 1f);
        ap.leftMargin = dp(8);
        actions.addView(offline, ap);
        LinearLayout.LayoutParams ap2 = new LinearLayout.LayoutParams(0, dp(38), 1.35f);
        ap2.leftMargin = dp(8);
        actions.addView(download, ap2);
        LinearLayout.LayoutParams ap3 = new LinearLayout.LayoutParams(0, dp(38), 1f);
        ap3.leftMargin = dp(8);
        actions.addView(refresh, ap3);
        root.addView(actions);

        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipBox = new LinearLayout(this);
        chipBox.setOrientation(LinearLayout.HORIZONTAL);
        chipBox.setPadding(dp(14), dp(8), dp(14), dp(4));
        chipScroll.addView(chipBox);
        root.addView(chipScroll);

        statusView = text("", 12, muted(), false);
        statusView.setPadding(dp(18), dp(2), dp(18), dp(4));
        root.addView(statusView);

        listScroll = new ScrollView(this);
        listScroll.setFillViewport(true);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(14), dp(4), dp(14), dp(20));
        listScroll.addView(listBox);
        root.addView(listScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        buildChips();
    }

    private void doSearch() {
        query = searchBox.getText().toString().trim();
        favoritesMode = false;
        loadArticles(true);
    }

    private void buildChips() {
        if (chipBox == null) return;
        chipBox.removeAllViews();
        addChip(0, "全部");
        for (Map.Entry<Integer, String> e : categoryNames.entrySet()) {
            addChip(e.getKey(), e.getValue());
        }
    }

    private void addChip(int id, String name) {
        Button chip = smallButton(name, selectedCategory == id && !favoritesMode);
        LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        p.rightMargin = dp(8);
        chipBox.addView(chip, p);
        chip.setOnClickListener(v -> {
            selectedCategory = id;
            selectedCategorySlug = categorySlugs.containsKey(id) ? categorySlugs.get(id) : "";
            favoritesMode = false;
            buildListUi();
            loadArticles(true);
        });
    }

    private void setStatus(String s) {
        if (statusView != null) statusView.setText(s);
    }

    private void loadCategories() {
        io.execute(() -> {
            try {
                String body = httpGet(API + "/categories?per_page=100&orderby=count&order=desc&hide_empty=true&_fields=id,name,count,slug");
                JSONArray arr = new JSONArray(body);
                Map<Integer, String> map = new LinkedHashMap<>();
                Map<Integer, String> slugs = new LinkedHashMap<>();
                for (int i = 0; i < arr.length() && map.size() < 30; i++) {
                    JSONObject o = arr.getJSONObject(i);
                    map.put(o.optInt("id"), decode(o.optString("name")));
                    slugs.put(o.optInt("id"), o.optString("slug"));
                }
                if (map.isEmpty()) throw new IllegalStateException("no categories");
                main.post(() -> {
                    categoryNames.clear(); categoryNames.putAll(map);
                    categorySlugs.clear(); categorySlugs.putAll(slugs);
                    buildChips();
                });
            } catch (Exception ignored) {
                // REST may be closed while RSS stays open: fall back to the site's
                // main public categories, addressed by slug through category feeds.
                main.post(() -> {
                    if (!categoryNames.isEmpty()) return;
                    addPresetCategory(-1, "AI", "ai");
                    addPresetCategory(-2, "免费资源", "%e5%85%8d%e8%b4%b9%e8%b5%84%e6%ba%90");
                    addPresetCategory(-3, "网络安全", "%e7%bd%91%e7%bb%9c%e5%ae%89%e5%85%a8");
                    addPresetCategory(-4, "Claude", "claude");
                    addPresetCategory(-5, "DeepSeek", "deepseek");
                    addPresetCategory(-6, "Qwen", "qwen");
                    buildChips();
                });
            }
        });
    }

    private void addPresetCategory(int id, String name, String slug) {
        categoryNames.put(id, name);
        categorySlugs.put(id, slug);
    }

    private String feedUrl(int page) throws Exception {
        if (!query.isEmpty()) {
            return BASE + "/?s=" + URLEncoder.encode(query, "UTF-8") +
                    "&feed=rss2&paged=" + page;
        }
        if (selectedCategorySlug != null && !selectedCategorySlug.isEmpty()) {
            return BASE + "/category/" + selectedCategorySlug + "/feed/?paged=" + page;
        }
        return BASE + "/feed/?paged=" + page;
    }

    private void loadArticles(boolean reset) {
        if (loading) return;
        if (reset) {
            currentPage = 1;
            totalPages = 1;
            articles.clear();
            renderArticles(true);
        }
        loading = true;
        setStatus(offlineMode ? "正在读取本地离线内容…" :
                favoritesMode ? "正在读取收藏…" : "正在加载文章…");

        io.execute(() -> {
            try {
                List<Article> result;
                int pages = 1;
                if (offlineMode) {
                    result = loadOfflinePage();
                    pages = offlineTotalPages();
                } else if (favoritesMode) {
                    result = loadFavorites();
                } else {
                    StringBuilder url = new StringBuilder(API)
                            .append("/posts?per_page=").append(PAGE_SIZE)
                            .append("&page=").append(currentPage)
                            .append("&_embed=1");
                    if (selectedCategory > 0) url.append("&categories=").append(selectedCategory);
                    if (!query.isEmpty()) url.append("&search=").append(URLEncoder.encode(query, "UTF-8"));
                    if (selectedCategory < 0) {
                        // Preset categories are addressed by slug through RSS.
                        result = parseRss(httpGet(feedUrl(currentPage)));
                        pages = result.size() >= 5 ? currentPage + 1 : currentPage;
                    } else {
                        try {
                            HttpResult r = httpGetFull(url.toString());
                            result = parsePosts(new JSONArray(r.body));
                            pages = parseInt(r.headers.get("x-wp-totalpages"), 0);
                            if (pages <= 0) {
                                pages = result.size() >= PAGE_SIZE ? currentPage + 1 : currentPage;
                            }
                        } catch (Exception apiError) {
                            // Some WordPress sites block the REST API but keep RSS open.
                            result = parseRss(httpGet(feedUrl(currentPage)));
                            pages = result.size() >= 5 ? currentPage + 1 : currentPage;
                        }
                    }
                    if (reset && query.isEmpty() && selectedCategory == 0) saveListCache(result);
                }
                final List<Article> finalResult = result;
                final int finalPages = pages;
                main.post(() -> {
                    loading = false;
                    totalPages = Math.max(finalPages, currentPage);
                    if (reset) articles.clear();
                    articles.addAll(finalResult);
                    renderArticles(false);
                    String mode = offlineMode ? "离线本地" : favoritesMode ? "收藏" : "在线";
                    setStatus(mode + " · 已显示 " + articles.size() + " 篇" +
                            (query.isEmpty() ? "" : " · 搜索「" + query + "」") +
                            " · 内容来源 freedidi.com");
                });
            } catch (Exception e) {
                main.post(() -> {
                    loading = false;
                    if (reset && !offlineMode && !favoritesMode) {
                        List<Article> cached = readListCache();
                        if (!cached.isEmpty()) {
                            articles.clear();
                            articles.addAll(cached);
                            renderArticles(false);
                            setStatus("网络加载失败，已显示上次缓存的 " + cached.size() + " 篇。点“刷新”重试。");
                            return;
                        }
                    }
                    renderArticles(false);
                    setStatus("加载失败：" + friendlyError(e) + "。可点“刷新”重试，或先“下载全部到本地”后离线阅读。");
                });
            }
        });
    }

    private String friendlyError(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) return e.getClass().getSimpleName();
        if (m.contains("404")) return "网站接口返回 404";
        if (m.contains("403")) return "网站接口返回 403（可能被防护拦截）";
        return m.length() > 90 ? m.substring(0, 90) : m;
    }

    private int parseInt(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return fallback; }
    }

    private void renderArticles(boolean showLoading) {
        if (listBox == null) return;
        listBox.removeAllViews();
        if (showLoading) {
            ProgressBar bar = new ProgressBar(this);
            LinearLayout.LayoutParams p = lp(dp(42), dp(42));
            p.gravity = Gravity.CENTER_HORIZONTAL;
            p.topMargin = dp(36);
            listBox.addView(bar, p);
            TextView t = text("正在整理文章…", 14, muted(), false);
            t.setGravity(Gravity.CENTER);
            listBox.addView(t);
            return;
        }
        if (articles.isEmpty()) {
            TextView t = text(offlineMode ? "本地还没有离线文章。\n点上方“下载全部到本地”，下载后就能离线看。" :
                    favoritesMode ? "还没有收藏。\n打开文章后点右上角 ☆ 就能收藏。" :
                    "没有找到文章，换个关键词或分类试试。", 15, muted(), false);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(20), dp(48), dp(20), dp(20));
            listBox.addView(t);
            return;
        }
        for (Article a : articles) listBox.addView(articleCard(a));

        if (!favoritesMode && currentPage < totalPages) {
            loadMoreButton = smallButton("加载更多", true);
            LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
            p.topMargin = dp(4);
            listBox.addView(loadMoreButton, p);
            loadMoreButton.setOnClickListener(v -> {
                currentPage++;
                loadArticles(false);
            });
        } else if (articles.size() >= PAGE_SIZE) {
            TextView end = text("— 已经到底了 —", 12, muted(), false);
            end.setGravity(Gravity.CENTER);
            end.setPadding(0, dp(10), 0, dp(10));
            listBox.addView(end);
        }
    }

    private View articleCard(Article a) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(surface(), 18, border()));
        card.setPadding(dp(14), dp(12), dp(14), dp(14));
        LinearLayout.LayoutParams cp = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.bottomMargin = dp(14);
        card.setLayoutParams(cp);
        card.setOnClickListener(v -> openArticle(a));

        if (a.cover != null && !a.cover.isEmpty()) {
            ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setBackground(rounded(dark ? Color.rgb(35, 45, 56) : Color.rgb(232, 238, 243), 14, 0));
            LinearLayout.LayoutParams ip = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(176));
            ip.bottomMargin = dp(12);
            card.addView(img, ip);
            loadImage(a.cover, img);
        }

        String meta = joinMeta(a);
        if (!meta.isEmpty()) {
            TextView m = text(meta, 12, accent(), true);
            m.setPadding(0, 0, 0, dp(6));
            card.addView(m);
        }
        TextView title = text(a.title, 19, textColor(), true);
        title.setMaxLines(3);
        title.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(title);

        if (a.excerpt != null && !a.excerpt.trim().isEmpty()) {
            TextView ex = text(a.excerpt.trim(), 14, muted(), false);
            ex.setMaxLines(3);
            ex.setEllipsize(TextUtils.TruncateAt.END);
            ex.setPadding(0, dp(7), 0, 0);
            card.addView(ex);
        }
        TextView read = text(isFavorite(a.id) ? "★ 已收藏 · 点击阅读 →" : "点击阅读 →", 13, accent(), true);
        read.setPadding(0, dp(10), 0, 0);
        card.addView(read);
        return card;
    }

    private String joinMeta(Article a) {
        StringBuilder sb = new StringBuilder();
        if (a.catsText != null && !a.catsText.isEmpty()) sb.append(a.catsText);
        String d = prettyDate(a.date);
        if (!d.isEmpty()) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(d);
        }
        return sb.toString();
    }

    private String prettyDate(String date) {
        if (date == null) return "";
        return date.length() >= 10 ? date.substring(0, 10) : date;
    }

    private void loadImage(String url, ImageView target) {
        Bitmap cached = imageCache.get(url);
        if (cached != null) { target.setImageBitmap(cached); return; }
        target.setTag(url);
        io.execute(() -> {
            try {
                Bitmap bmp = downloadBitmap(url);
                if (bmp != null) {
                    imageCache.put(url, bmp);
                    main.post(() -> {
                        if (url.equals(target.getTag())) target.setImageBitmap(bmp);
                    });
                }
            } catch (Exception ignored) {}
        });
    }

    private Bitmap downloadBitmap(String url) throws Exception {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 2;
            return BitmapFactory.decodeStream(in, null, opts);
        } finally {
            c.disconnect();
        }
    }

    private void openArticle(Article a) {
        if (a.content != null && a.content.length() > 80) {
            saveArticle(a);
            showArticle(a);
            return;
        }
        Article cached = readCachedArticle(a.id);
        if (cached != null && cached.content != null && cached.content.length() > 80) {
            showArticle(cached);
            return;
        }
        setStatus("正在打开文章…");
        io.execute(() -> {
            try {
                String body = httpGet(API + "/posts/" + a.id + "?_embed=1");
                Article full = parsePost(new JSONObject(body));
                saveArticle(full);
                main.post(() -> showArticle(full));
            } catch (Exception e) {
                main.post(() -> Toast.makeText(this,
                        "文章打开失败：" + friendlyError(e), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showArticle(Article a) {
        currentArticle = a;
        LinearLayout detail = new LinearLayout(this);
        detail.setOrientation(LinearLayout.VERTICAL);
        detail.setBackgroundColor(bg());
        applyInsets(detail);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(10), dp(10), dp(8));

        Button back = smallButton("← 返回", false);
        back.setOnClickListener(v -> onBackPressed());
        bar.addView(back);

        TextView spacer = text("", 12, muted(), false);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        Button smaller = smallButton("A-", false);
        smaller.setOnClickListener(v -> changeFont(-10, a));
        bar.addView(smaller);
        Button bigger = smallButton("A+", false);
        LinearLayout.LayoutParams bp = lp(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        bp.leftMargin = dp(6);
        bar.addView(bigger, bp);
        bigger.setOnClickListener(v -> changeFont(10, a));

        Button fav = smallButton(isFavorite(a.id) ? "★" : "☆", isFavorite(a.id));
        LinearLayout.LayoutParams fp = lp(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        fp.leftMargin = dp(6);
        bar.addView(fav, fp);
        fav.setOnClickListener(v -> {
            toggleFavorite(a.id);
            showArticle(a);
            Toast.makeText(this, isFavorite(a.id) ? "已收藏" : "已取消收藏", Toast.LENGTH_SHORT).show();
        });

        Button original = smallButton("原文", false);
        LinearLayout.LayoutParams op = lp(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        op.leftMargin = dp(6);
        bar.addView(original, op);
        original.setOnClickListener(v -> {
            if (a.link != null && !a.link.isEmpty()) {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(a.link)));
            }
        });
        detail.addView(bar);

        if (webView != null) webView.destroy();
        webView = new WebView(this);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setTextZoom(fontScale);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        webView.setBackgroundColor(bg());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith("about:") || url.startsWith("data:")) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception ignored) {}
                return true;
            }
        });
        detail.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(detail);
        webView.loadDataWithBaseURL(BASE + "/", articleHtml(a), "text/html", "UTF-8", null);
    }

    private void changeFont(int delta, Article a) {
        fontScale = Math.max(80, Math.min(150, fontScale + delta));
        prefs.edit().putInt("fontScale", fontScale).apply();
        if (webView != null) webView.getSettings().setTextZoom(fontScale);
    }

    private String articleHtml(Article a) {
        String fg = dark ? "#EDF2F7" : "#17202A";
        String mutedHex = dark ? "#9AA7B4" : "#68707A";
        String card = dark ? "#1A2129" : "#FFFFFF";
        String codeBg = dark ? "#111820" : "#F1F5F9";
        String cover = (a.cover == null || a.cover.isEmpty()) ? "" :
                "<img class='cover' src='" + escapeAttr(a.cover) + "'/>";
        String content = cleanContent(a.content == null ? "" : a.content);
        return "<!doctype html><html><head><meta charset='utf-8'>" +
                "<meta name='viewport' content='width=device-width, initial-scale=1'>" +
                "<style>" +
                "body{margin:0;padding:18px 18px 42px;background:" + (dark ? "#101418" : "#F6F7F9") +
                ";color:" + fg + ";font-family:-apple-system,'Noto Sans SC',sans-serif;font-size:17px;line-height:1.85;word-break:break-word}" +
                ".wrap{max-width:760px;margin:0 auto}" +
                ".cover{width:100%;max-height:320px;object-fit:cover;border-radius:18px;margin:2px 0 18px}" +
                "h1{font-size:27px;line-height:1.35;margin:0 0 10px}" +
                ".meta{color:" + mutedHex + ";font-size:13px;margin-bottom:18px}" +
                ".body{background:" + card + ";border-radius:18px;padding:20px 18px}" +
                ".body img{max-width:100%;height:auto;border-radius:12px;margin:12px auto;display:block}" +
                ".body iframe,.body video{width:100%;aspect-ratio:16/9;height:auto;border:0;border-radius:12px;margin:12px 0}" +
                ".body a{color:#0B7A75;text-decoration:none;word-break:break-all}" +
                ".body pre{background:" + codeBg + ";padding:14px;border-radius:12px;overflow-x:auto;font-size:13px;line-height:1.6}" +
                ".body code{background:" + codeBg + ";padding:2px 5px;border-radius:6px;font-size:14px}" +
                ".body pre code{background:transparent;padding:0}" +
                ".body blockquote{margin:16px 0;padding:10px 14px;border-left:4px solid #0B7A75;background:" + codeBg + ";border-radius:0 12px 12px 0}" +
                ".body table{width:100%;border-collapse:collapse;overflow-x:auto;display:block;font-size:14px}" +
                ".body td,.body th{border:1px solid " + (dark ? "#2D3844" : "#E2E8F0") + ";padding:8px}" +
                ".source{color:" + mutedHex + ";font-size:13px;margin-top:20px;text-align:center}" +
                "</style></head><body><div class='wrap'>" + cover +
                "<h1>" + escapeHtml(a.title) + "</h1>" +
                "<div class='meta'>" + escapeHtml(joinMeta(a)) + "</div>" +
                "<div class='body'>" + content + "</div>" +
                "<div class='source'>内容来源：freedidi.com（零度博客）<br>本应用为非官方个人阅读器</div>" +
                "</div></body></html>";
    }

    private String cleanContent(String html) {
        String out = html;
        out = out.replaceAll("(?is)<script.*?</script>", "");
        out = out.replaceAll("(?is)<ins[^>]*class=\"[^\"]*adsbygoogle[^\"]*\".*?</ins>", "");
        out = out.replaceAll("(?is)<!--.*?-->", "");
        // Protocol-relative and lazy-loaded images.
        out = out.replace("src=\"//", "src=\"https://");
        out = out.replace("src='//", "src='https://");
        Matcher m = Pattern.compile("(?i)<img([^>]*?)data-src=[\"']([^\"']+)[\"']([^>]*?)>").matcher(out);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String tag = "<img" + m.group(1) + "src=\"" + m.group(2) + "\"" + m.group(3) + ">";
            m.appendReplacement(sb, Matcher.quoteReplacement(tag));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String escapeAttr(String s) {
        return escapeHtml(s).replace("'", "&#39;").replace("\"", "&quot;");
    }

    private boolean isFavorite(int id) {
        return prefs.getStringSet("favorites", new HashSet<>()).contains(String.valueOf(id));
    }

    private void toggleFavorite(int id) {
        Set<String> set = new HashSet<>(prefs.getStringSet("favorites", new HashSet<>()));
        String key = String.valueOf(id);
        if (set.contains(key)) set.remove(key); else set.add(key);
        prefs.edit().putStringSet("favorites", set).apply();
    }

    private List<Article> loadFavorites() throws Exception {
        Set<String> ids = prefs.getStringSet("favorites", new HashSet<>());
        List<Article> out = new ArrayList<>();
        if (ids.isEmpty()) return out;
        for (String id : ids) {
            Article cached = readCachedArticle(parseInt(id, 0));
            if (cached != null) out.add(cached);
        }
        if (out.size() < ids.size()) {
            String include = TextUtils.join(",", ids);
            String body = httpGet(API + "/posts?per_page=100&_embed=1&include=" + include);
            for (Article a : parsePosts(new JSONArray(body))) {
                boolean exists = false;
                for (Article x : out) if (x.id == a.id) exists = true;
                if (!exists) { out.add(a); saveArticle(a); }
            }
        }
        out.sort((x, y) -> String.valueOf(y.date).compareTo(String.valueOf(x.date)));
        return out;
    }

    private void showOfflineMenu() {
        int count = offlineArticleCount();
        String[] items = count > 0
                ? new String[]{"离线阅读（本地 " + count + " 篇）", "下载 / 更新全部文章", "清除离线缓存"}
                : new String[]{"还没有离线文章，先下载全部", "下载全部文章"};
        new AlertDialog.Builder(this)
                .setTitle("离线阅读")
                .setItems(items, (dialog, which) -> {
                    if (count > 0 && which == 0) {
                        offlineMode = true;
                        favoritesMode = false;
                        offlineIndex = null;
                        buildListUi();
                        loadArticles(true);
                    } else if (count > 0 && which == 2) {
                        confirmClearOffline();
                    } else {
                        confirmDownloadAll();
                    }
                })
                .show();
    }

    private void confirmClearOffline() {
        new AlertDialog.Builder(this)
                .setTitle("清除离线缓存？")
                .setMessage("只删除本机下载的文章，不影响收藏记录和网站内容。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清除", (d, w) -> io.execute(() -> {
                    deleteRecursive(articlesDir());
                    new File(getFilesDir(), "offline_index.json").delete();
                    offlineIndex = null;
                    main.post(() -> {
                        offlineMode = false;
                        buildListUi();
                        loadArticles(true);
                        Toast.makeText(this, "离线缓存已清除", Toast.LENGTH_SHORT).show();
                    });
                }))
                .show();
    }

    private void confirmDownloadAll() {
        new AlertDialog.Builder(this)
                .setTitle("下载全部文章到本地？")
                .setMessage("会把 freedidi.com 的全部文章正文下载到这台手机里，之后可离线搜索和阅读。\n\n" +
                        "文章可能有数千篇，下载需要一些时间和流量，建议连 Wi-Fi。图片默认在线加载，不占本地空间；" +
                        "已打开过的图片由系统缓存。下载中可以随时取消，已下载的部分会保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开始下载", (d, w) -> downloadAll())
                .show();
    }

    private void downloadAll() {
        downloadCancelled = false;
        TextView msg = new TextView(this);
        msg.setText("正在连接网站，准备下载…");
        msg.setPadding(dp(22), dp(18), dp(22), dp(8));
        msg.setTextSize(15);
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(msg);
        LinearLayout.LayoutParams bp = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        bp.leftMargin = dp(22); bp.rightMargin = dp(22); bp.bottomMargin = dp(16);
        box.addView(bar, bp);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("下载全部文章")
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("取消下载", (d, w) -> downloadCancelled = true)
                .create();
        dialog.show();

        io.execute(() -> {
            int downloaded = 0;
            int total = 0;
            List<Article> index = new ArrayList<>();
            try {
                try {
                    int page = 1;
                    int pages = 1;
                    while (page <= pages && !downloadCancelled) {
                        String url = API + "/posts?per_page=100&page=" + page +
                                "&_fields=id,date,link,title,excerpt,content,categories,featured_media";
                        HttpResult r = httpGetFull(url);
                        total = parseInt(r.headers.get("x-wp-total"), total);
                        List<Article> batch = parsePosts(new JSONArray(r.body));
                        if (batch.isEmpty()) break;
                        pages = parseInt(r.headers.get("x-wp-totalpages"), 0);
                        if (pages <= 0) pages = batch.size() >= 100 ? page + 1 : page;
                        for (Article a : batch) {
                            saveArticle(a);
                            index.add(a.metadataOnly());
                            downloaded++;
                        }
                        final int done = downloaded;
                        final int totalFinal = total;
                        final int pageFinal = page;
                        final int pagesFinal = pages;
                        main.post(() -> {
                            bar.setIndeterminate(false);
                            if (totalFinal > 0) {
                                bar.setMax(totalFinal);
                                bar.setProgress(done);
                            }
                            msg.setText("已下载 " + done + (totalFinal > 0 ? " / " + totalFinal : "") +
                                    " 篇（" + (totalFinal > 0
                                            ? "第 " + pageFinal + "/" + pagesFinal + " 页"
                                            : "第 " + pageFinal + " 批") +
                                    "）\n请保持应用打开，下载中可取消。");
                        });
                        page++;
                    }
                } catch (Exception apiError) {
                    if (downloaded > 0) throw apiError;
                    // REST closed: walk the public RSS feed page by page instead.
                    Set<Integer> seen = new HashSet<>();
                    int page = 1;
                    while (!downloadCancelled && page <= 2000) {
                        List<Article> batch;
                        try {
                            batch = parseRss(httpGet(BASE + "/feed/?paged=" + page));
                        } catch (Exception feedError) {
                            if (page == 1) throw feedError;
                            break;
                        }
                        int fresh = 0;
                        for (Article a : batch) {
                            if (!seen.add(a.id)) continue;
                            saveArticle(a);
                            index.add(a.metadataOnly());
                            downloaded++;
                            fresh++;
                        }
                        final int done = downloaded;
                        final int pageFinal = page;
                        main.post(() -> {
                            bar.setIndeterminate(true);
                            msg.setText("已下载 " + done + " 篇（RSS 第 " + pageFinal +
                                    " 页，网站未提供总数）\n请保持应用打开，下载中可取消。");
                        });
                        if (fresh == 0) break;
                        page++;
                        Thread.sleep(120);
                    }
                }
                if (!index.isEmpty()) saveOfflineIndex(index);
                final int done = downloaded;
                final boolean cancelled = downloadCancelled;
                main.post(() -> {
                    dialog.dismiss();
                    offlineIndex = null;
                    Toast.makeText(this, cancelled
                            ? "已取消，本地保留 " + done + " 篇，可离线阅读"
                            : "下载完成：本地共 " + done + " 篇", Toast.LENGTH_LONG).show();
                    if (done > 0) {
                        offlineMode = true;
                        favoritesMode = false;
                        buildListUi();
                        loadArticles(true);
                    }
                });
            } catch (Exception e) {
                if (!index.isEmpty()) saveOfflineIndex(index);
                final int done = downloaded;
                main.post(() -> {
                    dialog.dismiss();
                    offlineIndex = null;
                    new AlertDialog.Builder(this)
                            .setTitle("下载中断")
                            .setMessage("已下载 " + done + " 篇并保存在本地。\n失败原因：" + friendlyError(e) +
                                    "\n\n可以稍后重新点“下载全部到本地”继续更新。")
                            .setPositiveButton("离线看已下载的", (d, w) -> {
                                if (done > 0) {
                                    offlineMode = true;
                                    favoritesMode = false;
                                    buildListUi();
                                    loadArticles(true);
                                }
                            })
                            .setNegativeButton("关闭", null)
                            .show();
                });
            }
        });
    }

    private List<Article> loadOfflinePage() {
        List<Article> filtered = filteredOffline();
        int from = Math.min((currentPage - 1) * PAGE_SIZE, filtered.size());
        int to = Math.min(from + PAGE_SIZE, filtered.size());
        List<Article> out = new ArrayList<>();
        for (int i = from; i < to; i++) {
            Article meta = filtered.get(i);
            Article full = readCachedArticle(meta.id);
            out.add(full != null ? full : meta);
        }
        return out;
    }

    private int offlineTotalPages() {
        int n = filteredOffline().size();
        return Math.max(1, (n + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    private List<Article> filteredOffline() {
        if (offlineIndex == null) offlineIndex = readOfflineIndex();
        List<Article> out = new ArrayList<>();
        String q = query.toLowerCase(Locale.ROOT);
        for (Article a : offlineIndex) {
            if (selectedCategory > 0 && !a.categoryIds.contains(selectedCategory)) continue;
            if (selectedCategory < 0) {
                String name = categoryNames.get(selectedCategory);
                if (name == null || a.catsText == null || !a.catsText.contains(name)) continue;
            }
            if (!q.isEmpty()) {
                String hay = (a.title + " " + a.excerpt).toLowerCase(Locale.ROOT);
                if (!hay.contains(q)) continue;
            }
            out.add(a);
        }
        return out;
    }

    private int offlineArticleCount() {
        if (offlineIndex == null) offlineIndex = readOfflineIndex();
        return offlineIndex.size();
    }

    private List<Article> parseRss(String xml) {
        List<Article> out = new ArrayList<>();
        Matcher items = Pattern.compile("(?is)<item>(.*?)</item>").matcher(xml);
        while (items.find()) {
            String item = items.group(1);
            Article a = new Article();
            a.title = decode(xmlTag(item, "title"));
            a.link = decode(xmlTag(item, "link"));
            a.date = decode(xmlTag(item, "pubDate"));
            a.content = xmlTag(item, "content:encoded");
            if (a.content.isEmpty()) a.content = xmlTag(item, "description");
            a.excerpt = stripTags(xmlTag(item, "description"));
            if (a.excerpt.isEmpty()) {
                String plain = stripTags(a.content);
                a.excerpt = plain.length() > 140 ? plain.substring(0, 140) + "…" : plain;
            }
            List<String> cats = new ArrayList<>();
            Matcher cm = Pattern.compile("(?is)<category[^>]*>(.*?)</category>").matcher(item);
            while (cm.find()) cats.add(decode(unwrapCdata(cm.group(1))));
            a.catsText = TextUtils.join(" · ", cats);
            a.cover = firstImage(a.content);
            a.id = Math.abs((a.link + a.title).hashCode());
            if (a.id == 0) a.id = out.size() + 1;
            if (!a.title.isEmpty()) out.add(a);
        }
        if (out.isEmpty()) throw new IllegalStateException("RSS 中没有文章");
        return out;
    }

    private String xmlTag(String xml, String tag) {
        Matcher m = Pattern.compile("(?is)<" + Pattern.quote(tag) + "[^>]*>(.*?)</" +
                Pattern.quote(tag) + ">").matcher(xml);
        return m.find() ? unwrapCdata(m.group(1)).trim() : "";
    }

    private String unwrapCdata(String s) {
        if (s == null) return "";
        String out = s.trim();
        if (out.startsWith("<![CDATA[") && out.endsWith("]]>")) {
            out = out.substring(9, out.length() - 3);
        }
        return out;
    }

    private List<Article> parsePosts(JSONArray arr) {
        List<Article> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) out.add(parsePost(o));
        }
        return out;
    }

    private Article parsePost(JSONObject o) {
        Article a = new Article();
        a.id = o.optInt("id");
        a.date = o.optString("date");
        a.link = o.optString("link");
        a.title = decode(rendered(o, "title"));
        a.excerpt = stripTags(rendered(o, "excerpt"));
        a.content = rendered(o, "content");

        JSONArray cats = o.optJSONArray("categories");
        if (cats != null) {
            for (int i = 0; i < cats.length(); i++) a.categoryIds.add(cats.optInt(i));
        }
        a.catsText = categoryText(a.categoryIds);

        JSONObject embedded = o.optJSONObject("_embedded");
        if (embedded != null) {
            JSONArray media = embedded.optJSONArray("wp:featuredmedia");
            if (media != null && media.length() > 0) {
                JSONObject m = media.optJSONObject(0);
                if (m != null) {
                    a.cover = m.optString("source_url");
                    JSONObject details = m.optJSONObject("media_details");
                    if (details != null) {
                        JSONObject sizes = details.optJSONObject("sizes");
                        if (sizes != null) {
                            String[] preferred = {"medium_large", "large", "medium", "full"};
                            for (String key : preferred) {
                                JSONObject size = sizes.optJSONObject(key);
                                if (size != null && !size.optString("source_url").isEmpty()) {
                                    a.cover = size.optString("source_url");
                                    break;
                                }
                            }
                        }
                    }
                }
            }
            if (a.catsText.isEmpty()) {
                JSONArray terms = embedded.optJSONArray("wp:term");
                List<String> names = new ArrayList<>();
                if (terms != null) {
                    for (int i = 0; i < terms.length(); i++) {
                        JSONArray group = terms.optJSONArray(i);
                        if (group == null) continue;
                        for (int j = 0; j < group.length(); j++) {
                            JSONObject term = group.optJSONObject(j);
                            if (term != null && "category".equals(term.optString("taxonomy"))) {
                                names.add(decode(term.optString("name")));
                                int cid = term.optInt("id");
                                if (cid > 0 && !a.categoryIds.contains(cid)) a.categoryIds.add(cid);
                            }
                        }
                    }
                }
                a.catsText = TextUtils.join(" · ", names);
            }
        }
        if (a.cover == null || a.cover.isEmpty()) a.cover = firstImage(a.content);
        if (a.excerpt == null || a.excerpt.trim().isEmpty()) {
            String plain = stripTags(a.content);
            a.excerpt = plain.length() > 140 ? plain.substring(0, 140) + "…" : plain;
        }
        return a;
    }

    private String categoryText(List<Integer> ids) {
        List<String> names = new ArrayList<>();
        for (Integer id : ids) {
            String name = categoryNames.get(id);
            if (name != null && !name.isEmpty()) names.add(name);
        }
        return TextUtils.join(" · ", names);
    }

    private String rendered(JSONObject o, String key) {
        JSONObject v = o.optJSONObject(key);
        if (v != null) return v.optString("rendered");
        return o.optString(key);
    }

    private String firstImage(String html) {
        if (html == null) return "";
        Matcher m = Pattern.compile("(?i)<img[^>]+(?:data-src|src)=[\"']([^\"']+)[\"']").matcher(html);
        if (m.find()) {
            String src = m.group(1);
            if (src.startsWith("//")) src = "https:" + src;
            if (src.startsWith("/")) src = BASE + src;
            return src;
        }
        return "";
    }

    private String stripTags(String html) {
        if (html == null) return "";
        String noTags = html.replaceAll("(?is)<script.*?</script>", " ")
                .replaceAll("(?is)<style.*?</style>", " ")
                .replaceAll("<[^>]+>", " ");
        return decode(noTags).replaceAll("\\s+", " ").trim();
    }

    private String decode(String s) {
        if (s == null) return "";
        return Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().trim();
    }

    private HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(45000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36");
        c.setRequestProperty("Accept", "application/json,application/rss+xml,text/xml,text/html,*/*");
        c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        return c;
    }

    private String httpGet(String url) throws Exception {
        return httpGetFull(url).body;
    }

    private HttpResult httpGetFull(String url) throws Exception {
        Exception directError = null;
        String directBody = "";
        HttpURLConnection c = null;
        try {
            c = open(url);
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            directBody = readAll(in);
            if (code < 400 && looksLikeData(url, directBody)) {
                HttpResult r = new HttpResult();
                r.body = normalizeBody(directBody);
                for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && !e.getValue().isEmpty()) {
                        r.headers.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue().get(0));
                    }
                }
                return r;
            }
            directError = new Exception("HTTP " + code + describeBody(directBody));
        } catch (Exception e) {
            directError = e;
        } finally {
            if (c != null) c.disconnect();
        }

        // The site sits behind Cloudflare: a plain HTTP client can receive a
        // verification page instead of JSON/RSS even though the same URL works
        // in a browser. Retry through a real WebView (same engine as Chrome),
        // which carries cookies and passes the check the normal way.
        try {
            String body = fetchViaWebView(url);
            if (looksLikeData(url, body)) {
                HttpResult r = new HttpResult();
                r.body = normalizeBody(body);
                return r;
            }
            throw new Exception("浏览器通道返回的也不是文章数据" + describeBody(body));
        } catch (Exception webError) {
            String direct = directError == null ? "" : directError.getMessage();
            throw new Exception("直连失败（" + direct + "）；" + webError.getMessage());
        }
    }

    private boolean looksLikeData(String url, String body) {
        if (body == null) return false;
        String t = body.trim();
        if (t.isEmpty()) return false;
        if (url.contains("/wp-json/")) return t.startsWith("[") || t.startsWith("{");
        if (url.contains("/feed")) return t.contains("<item") || t.contains("<rss");
        return true;
    }

    private String normalizeBody(String body) {
        // WordPress answers an out-of-range page with this error object;
        // for the reader that simply means "no more articles".
        if (body != null && body.contains("rest_post_invalid_page_number")) return "[]";
        return body == null ? "" : body;
    }

    private String describeBody(String body) {
        if (body == null || body.trim().isEmpty()) return "（空响应）";
        String lower = body.toLowerCase(Locale.ROOT);
        if (lower.contains("just a moment") || lower.contains("cloudflare") ||
                lower.contains("challenge") || lower.contains("attention required")) {
            return "（网站返回了验证页）";
        }
        if (lower.contains("<html")) return "（网站返回了网页而非数据）";
        return "";
    }

    private String fetchViaWebView(String url) throws Exception {
        synchronized (webFetchLock) {
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> result = new AtomicReference<>("");
            AtomicReference<String> error = new AtomicReference<>("");
            AtomicReference<WebView> holder = new AtomicReference<>();

            Object bridge = new Object() {
                @JavascriptInterface
                public void onResult(int status, String text) {
                    result.set(text == null ? "" : text);
                    if (status >= 400 && !looksLikeData(url, text)) {
                        error.set("HTTP " + status + describeBody(text));
                    }
                    latch.countDown();
                }

                @JavascriptInterface
                public void onError(String message) {
                    error.set(message == null ? "WebView fetch failed" : message);
                    latch.countDown();
                }
            };

            main.post(() -> {
                try {
                    WebView wv = new WebView(MainActivity.this);
                    holder.set(wv);
                    // Attach invisibly so the engine runs timers/network normally.
                    wv.setAlpha(0f);
                    try {
                        ((ViewGroup) getWindow().getDecorView()).addView(wv,
                                new FrameLayout.LayoutParams(1, 1));
                    } catch (Exception ignored) {}
                    WebSettings s = wv.getSettings();
                    s.setJavaScriptEnabled(true);
                    s.setDomStorageEnabled(true);
                    s.setLoadsImagesAutomatically(false);
                    s.setBlockNetworkImage(true);
                    CookieManager.getInstance().setAcceptCookie(true);
                    CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
                    wv.addJavascriptInterface(bridge, "ReaderBridge");
                    wv.setWebViewClient(new WebViewClient() {
                        private boolean started = false;

                        @Override
                        public void onPageFinished(WebView view, String pageUrl) {
                            if (started || pageUrl == null || pageUrl.startsWith("about:")) return;
                            started = true;
                            String script =
                                    "(async function(){" +
                                    "  var target=" + JSONObject.quote(url) + ";" +
                                    "  var last='';" +
                                    "  for(var i=0;i<6;i++){" +
                                    "    try{" +
                                    "      var r=await fetch(target,{credentials:'include'," +
                                    "        headers:{'Accept':'application/json,application/rss+xml,text/xml,*/*'}});" +
                                    "      var t=await r.text(); last=t;" +
                                    "      var s=t.trim();" +
                                    "      if(s.startsWith('[')||s.startsWith('{')||t.indexOf('<item')>=0){" +
                                    "        ReaderBridge.onResult(r.status,t); return;" +
                                    "      }" +
                                    "    }catch(e){ last=String(e); }" +
                                    "    await new Promise(function(res){setTimeout(res,3000);});" +
                                    "  }" +
                                    "  ReaderBridge.onResult(0,last);" +
                                    "})();";
                            view.evaluateJavascript(script, null);
                        }
                    });
                    wv.loadUrl(BASE + "/");
                } catch (Exception e) {
                    error.set(String.valueOf(e.getMessage()));
                    latch.countDown();
                }
            });

            boolean finished = latch.await(75, TimeUnit.SECONDS);
            main.post(() -> {
                WebView wv = holder.get();
                if (wv != null) {
                    wv.stopLoading();
                    if (wv.getParent() instanceof ViewGroup) {
                        ((ViewGroup) wv.getParent()).removeView(wv);
                    }
                    wv.destroy();
                }
            });
            if (!finished) throw new Exception("浏览器通道超时");
            if (!error.get().isEmpty() && result.get().isEmpty()) {
                throw new Exception(error.get());
            }
            return result.get();
        }
    }

    private String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[8192];
            int n;
            while ((n = reader.read(buf)) != -1) sb.append(buf, 0, n);
        }
        return sb.toString();
    }

    private File articlesDir() {
        File dir = new File(getFilesDir(), "articles");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private void saveArticle(Article a) {
        if (a == null || a.id <= 0) return;
        try {
            writeFile(new File(articlesDir(), a.id + ".json"), a.toJson(true).toString());
        } catch (Exception ignored) {}
    }

    private Article readCachedArticle(int id) {
        try {
            File f = new File(articlesDir(), id + ".json");
            if (!f.exists()) return null;
            return Article.fromJson(new JSONObject(readFile(f)));
        } catch (Exception e) {
            return null;
        }
    }

    private void saveListCache(List<Article> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Article a : list) arr.put(a.toJson(true));
            writeFile(new File(getFilesDir(), "list_cache.json"), arr.toString());
        } catch (Exception ignored) {}
    }

    private List<Article> readListCache() {
        List<Article> out = new ArrayList<>();
        try {
            File f = new File(getFilesDir(), "list_cache.json");
            if (!f.exists()) return out;
            JSONArray arr = new JSONArray(readFile(f));
            for (int i = 0; i < arr.length(); i++) out.add(Article.fromJson(arr.getJSONObject(i)));
        } catch (Exception ignored) {}
        return out;
    }

    private void saveOfflineIndex(List<Article> index) {
        try {
            JSONArray arr = new JSONArray();
            for (Article a : index) arr.put(a.toJson(false));
            writeFile(new File(getFilesDir(), "offline_index.json"), arr.toString());
        } catch (Exception ignored) {}
    }

    private List<Article> readOfflineIndex() {
        List<Article> out = new ArrayList<>();
        try {
            File f = new File(getFilesDir(), "offline_index.json");
            if (f.exists()) {
                JSONArray arr = new JSONArray(readFile(f));
                for (int i = 0; i < arr.length(); i++) out.add(Article.fromJson(arr.getJSONObject(i)));
                return out;
            }
            // Fall back to whatever individual articles are cached.
            File[] files = articlesDir().listFiles();
            if (files != null) {
                for (File file : files) {
                    try {
                        Article a = Article.fromJson(new JSONObject(readFile(file)));
                        out.add(a.metadataOnly());
                    } catch (Exception ignored) {}
                }
                out.sort((x, y) -> String.valueOf(y.date).compareTo(String.valueOf(x.date)));
            }
        } catch (Exception ignored) {}
        return out;
    }

    private void writeFile(File f, String content) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private String readFile(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            return readAll(in);
        }
    }

    private void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File child : children) deleteRecursive(child);
        }
        f.delete();
    }

    private static class HttpResult {
        String body = "";
        Map<String, String> headers = new LinkedHashMap<>();
    }

    private static class Article {
        int id;
        String title = "";
        String excerpt = "";
        String content = "";
        String date = "";
        String link = "";
        String cover = "";
        String catsText = "";
        List<Integer> categoryIds = new ArrayList<>();

        Article metadataOnly() {
            Article a = new Article();
            a.id = id;
            a.title = title;
            a.excerpt = excerpt;
            a.date = date;
            a.link = link;
            a.cover = cover;
            a.catsText = catsText;
            a.categoryIds = new ArrayList<>(categoryIds);
            return a;
        }

        JSONObject toJson(boolean includeContent) throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("title", title);
            o.put("excerpt", excerpt);
            if (includeContent) o.put("content", content);
            o.put("date", date);
            o.put("link", link);
            o.put("cover", cover);
            o.put("catsText", catsText);
            JSONArray cats = new JSONArray();
            for (Integer c : categoryIds) cats.put(c);
            o.put("categoryIds", cats);
            return o;
        }

        static Article fromJson(JSONObject o) {
            Article a = new Article();
            a.id = o.optInt("id");
            a.title = o.optString("title");
            a.excerpt = o.optString("excerpt");
            a.content = o.optString("content");
            a.date = o.optString("date");
            a.link = o.optString("link");
            a.cover = o.optString("cover");
            a.catsText = o.optString("catsText");
            JSONArray cats = o.optJSONArray("categoryIds");
            if (cats != null) {
                for (int i = 0; i < cats.length(); i++) a.categoryIds.add(cats.optInt(i));
            }
            return a;
        }
    }
}

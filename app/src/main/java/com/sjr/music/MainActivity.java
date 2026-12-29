package com.sjr.music;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * SJR Music, in native Android views.
 *
 * Library / Playing / Queue / Settings / About, the same look as the HTML
 * player: black-green screen, Comfortaa, #1DB954 green, the pivot sort tabs,
 * the floating mini player and the bottom navigation. Playback lives in
 * PlaybackService (MediaPlayer + MediaSession + media notification).
 */
public class MainActivity extends Activity implements PlaybackService.Callback {

    static MainActivity instance;

    static final int FG = 0xFFFFFFFF;
    static final int MUTED = 0xFFA0A0A0;
    static final int SURFACE = 0xFF121212;
    static final int TILE = 0xFF1E1E1E;
    static final int TEXT_SOFT = 0xFFD0D0D0;

    /** The portfolio's Metro ease: cubic-bezier(0.1, 0.9, 0.2, 1). */
    static final Interpolator EASE_METRO = new PathInterpolator(0.1f, 0.9f, 0.2f, 1f);

    private static final String PREFS = "sjr-music";
    private static final int REQ_PICK_FOLDER = 1001;
    private static final int REQ_OPEN_PLAYLIST = 1002;
    private static final int REQ_SAVE_PLAYLIST = 1003;
    private static final int REQ_CREATE_PLAYLIST = 1004;
    private static final int REQ_NOTIFICATIONS = 9001;

    private Typeface tfLight, tfRegular, tfSemi;

    // ------------------------------------------------------------------ state
    private final List<Track> tracks = new ArrayList<>();   // what the list shows
    private final List<Track> library = new ArrayList<>();  // everything in the folder
    private String playlistName = null;                     // set while a .xspf is open
    private final List<Integer> order = new ArrayList<>();
    private final List<Integer> visible = new ArrayList<>();
    private final List<Object> rows = new ArrayList<>();   // track index, or an album name
    private int pos = -1;
    private int current = -1;
    private boolean shuffle = false;
    private String repeat = "off";
    private String sort = "title";
    private String query = "";
    private String folderName = "";
    private boolean hasFolder = false;
    private Uri treeUri;
    private float volume = 0.7f;
    private boolean scanning = false;
    private int scanDone = 0, scanTotal = 0;
    private String view = "library";
    private int viewIndex = 0;
    private int accentIndex = 0;
    private boolean animateRows = false;
    private boolean animateNextRender = false;

    private PlaybackService svc;
    private boolean bound = false;
    private final Handler handler = new Handler(Looper.getMainLooper());

    // ------------------------------------------------------------------ views
    private FrameLayout host;
    private final List<View> views = new ArrayList<>();
    private ListView libraryList;
    private ListView queueList;
    private EditText searchInput;
    private TextView listCount, listProgress, emptyText, emptyPick, queueHeader;
    private View emptyBox;
    private TextView[] pivotLabels = new TextView[4];
    private View[] pivotLines = new View[4];

    private ImageView bigArt, miniArt, npShuffle, npRepeat;
    private final TextView[] metaValues = new TextView[8];
    private View metaCard;
    private final List<Runnable> accentViews = new ArrayList<>();
    private boolean trackAccent = true;
    private boolean applyingAccent = false;
    private View[] swatches;
    private TextView autoAccentPill;
    private TextView bigMono, npTitle, npArtist, npAlbum, npElapsed, npTotal;
    private SeekView seekBar, miniProgress, volumeBar;
    private ImageView npPlay, miniPlay;
    private TextView miniTitle, miniArtist, volumeValue;
    private TextView folderLabel, folderNote, toastView;
    private TextView playlistLabel, playlistClose;
    private View miniBar;
    private static final String[] VIEW_KEYS = {"library", "nowplaying", "queue", "settings", "about"};
    private static final String[] NAV_WIDE = {"library", "queue", "settings", "about"};
    private TextView[] navLabels = new TextView[0];
    private ImageView[] navIcons = new ImageView[0];
    private String[] navKeys = new String[0];
    private boolean wide = false;

    private final TrackAdapter trackAdapter = new TrackAdapter();
    private final QueueAdapter queueAdapter = new QueueAdapter();

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;
        tfLight = Typeface.createFromAsset(getAssets(), "fonts/comfortaa_light.ttf");
        tfRegular = Typeface.createFromAsset(getAssets(), "fonts/comfortaa_regular.ttf");
        tfSemi = Typeface.createFromAsset(getAssets(), "fonts/comfortaa_semibold.ttf");
        Thumbs.init(this);

        loadPrefs();
        wide = isWideMode();
        buildUi();
        showView("library");

        startService(new Intent(this, PlaybackService.class));

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
        }

        if (treeUri != null) {
            rescan(false);
        } else {
            renderLibrary();
        }
        handler.postDelayed(tick, 500);
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncService();
        updateNowPlayingUI();
    }

    @Override
    protected void onDestroy() {
        if (instance == this) { instance = null; }
        handler.removeCallbacksAndMessages(null);
        if (svc != null) { svc.setCallback(null); }
        super.onDestroy();
    }

    /** The service lives in the same process; pick up its instance when it exists. */
    private void syncService() {
        PlaybackService s = PlaybackService.instance;
        if (s != svc) {
            svc = s;
            if (svc != null) { svc.setCallback(MainActivity.this); }
        }
    }

    // ------------------------------------------------------------------ playback callbacks

    @Override
    public void onPlaybackState() {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                updateNowPlayingUI();
                trackAdapter.notifyDataSetChanged();
                queueAdapter.notifyDataSetChanged();
            }
        });
    }

    @Override
    public void onTrackCompleted() {
        runOnUiThread(new Runnable() {
            @Override public void run() { next(true); }
        });
    }

    /** Called by the service for the notification / lock screen buttons. */
    void onMediaButton(String cmd) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if ("nexttrack".equals(cmd)) { next(false); }
                else if ("previoustrack".equals(cmd)) { prev(); }
            }
        });
    }

    // ------------------------------------------------------------------ UI construction

    /** A tablet held sideways: two panes. Phones and portrait tablets keep one column. */
    private boolean isWideMode() {
        android.content.res.Configuration c = getResources().getConfiguration();
        return c.smallestScreenWidthDp >= 600 && c.screenWidthDp > c.screenHeightDp;
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean nowWide = isWideMode();
        if (nowWide != wide) {
            wide = nowWide;
            rebuildUi();
        }
    }

    /** Rebuilds the whole screen after a layout change (phone <-> two panes). */
    private void rebuildUi() {
        String keep = view;
        views.clear();
        accentViews.clear();
        swatches = null;
        autoAccentPill = null;
        metaCard = null;
        viewIndex = -1;
        buildUi();
        showView(keep == null ? "library" : keep);
        updateFolderUI();
        updatePlaylistUI();
        updateNowPlayingUI();
        updateSwatches();
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, float sp, Typeface tf, int color) {
        final TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTypeface(tf);
        t.setTextColor(color);
        if (trackAccent && color == Accent.current) {
            accentViews.add(new Runnable() {
                @Override public void run() { t.setTextColor(Accent.current); }
            });
        }
        return t;
    }

    private ImageView icon(int res, int color, int sizeDp) {
        final ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setColorFilter(color);
        if (trackAccent && color == Accent.current) {
            accentViews.add(new Runnable() {
                @Override public void run() { iv.setColorFilter(Accent.current); }
            });
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        iv.setLayoutParams(lp);
        return iv;
    }

    private GradientDrawable round(final int fill, float radiusDp, final int stroke, final int strokeWidthDp) {
        final GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) { g.setStroke(dp(strokeWidthDp), stroke); }
        if (trackAccent) {
            if (fill == Accent.current) {
                accentViews.add(new Runnable() {
                    @Override public void run() { g.setColor(Accent.current); }
                });
            }
            if (stroke == Accent.current && stroke != 0) {
                accentViews.add(new Runnable() {
                    @Override public void run() { g.setStroke(dp(strokeWidthDp), Accent.current); }
                });
            }
        }
        return g;
    }

    private View space(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(h)));
        return v;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return l;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return l;
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF12261A, 0xFF000000});
        root.setBackground(bg);

        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.VERTICAL);

        views.clear();
        viewIndex = -1;   // so the first showView() does not think the view is already shown
        views.add(buildLibraryView());
        views.add(buildNowView());
        views.add(buildQueueView());
        views.add(buildSettingsView());
        views.add(buildAboutView());
        for (View v : views) { v.setVisibility(View.GONE); }

        // the mini player is built in both layouts (its views are referenced elsewhere)
        View mini = buildMini();

        if (wide) {
            // ---- two panes: the player on the left, everything else on the right ----
            LinearLayout body = new LinearLayout(this);
            body.setOrientation(LinearLayout.HORIZONTAL);

            FrameLayout left = new FrameLayout(this);
            left.setBackgroundColor(0xFF080808);
            left.addView(views.get(1));
            views.get(1).setVisibility(View.VISIBLE);
            int screenW = getResources().getDisplayMetrics().widthPixels;
            int paneW = Math.max(dp(300), Math.min(dp(460), Math.round(screenW * 0.42f)));
            body.addView(left, new LinearLayout.LayoutParams(paneW, ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout right = new LinearLayout(this);
            right.setOrientation(LinearLayout.VERTICAL);
            host = new FrameLayout(this);
            right.addView(host, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            for (int i : new int[]{0, 2, 3, 4}) { host.addView(views.get(i)); }
            right.addView(buildNav(false));
            body.addView(right, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            main.addView(body, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            host = new FrameLayout(this);
            main.addView(host, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            for (View v : views) { host.addView(v); }
            views.get(0).setVisibility(View.VISIBLE);
            main.addView(mini, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            main.addView(buildNav(true));
        }

        root.addView(main);
        toastView = text("", 13, tfRegular, FG);
        toastView.setBackground(round(Accent.current, 3, 0, 0));
        toastView.setPadding(dp(18), dp(9), dp(18), dp(9));
        toastView.setVisibility(View.GONE);
        FrameLayout.LayoutParams toastLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        toastLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        toastLp.bottomMargin = dp(130);
        root.addView(toastView, toastLp);

        setContentView(root);

        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    android.graphics.Insets bars = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                                    | WindowInsets.Type.ime());
                    v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                    return WindowInsets.CONSUMED;
                }
            });
        }
    }

    private View header(String title) {
        LinearLayout bar = row();
        bar.setPadding(dp(12), dp(8), dp(12), dp(4));
        bar.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_note);
        logo.setColorFilter(Color.WHITE);
        logo.setBackground(round(Accent.current, 9, 0, 0));
        logo.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(18), dp(18));
        llp.rightMargin = dp(8);
        bar.addView(logo, llp);
        bar.addView(text(title, 13, tfRegular, FG));
        return bar;
    }

    // ------------------------------------------------------------------ library

    private View buildLibraryView() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // logo row
        LinearLayout logoRow = row();
        logoRow.setPadding(dp(14), dp(8), dp(14), dp(2));
        logoRow.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_note);
        logo.setColorFilter(Color.WHITE);
        logo.setBackground(round(Accent.current, 20, 0, 0));
        logo.setPadding(dp(9), dp(9), dp(9), dp(9));
        logoRow.addView(logo, new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView name = text("Music", 28, tfLight, Accent.current);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.leftMargin = dp(8);
        logoRow.addView(name, nlp);
        v.addView(logoRow);

        // search
        LinearLayout search = row();
        search.setBackground(round(Accent.current, 2, 0, 0));
        search.setGravity(Gravity.CENTER_VERTICAL);
        search.setPadding(dp(10), 0, dp(10), 0);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
        slp.setMargins(dp(12), dp(4), dp(12), dp(6));
        search.setLayoutParams(slp);
        searchInput = new EditText(this);
        searchInput.setBackground(null);
        searchInput.setHint("search your library…");
        searchInput.setHintTextColor(0xD9FFFFFF);
        searchInput.setTextColor(FG);
        searchInput.setTextSize(14);
        searchInput.setTypeface(tfLight);
        searchInput.setSingleLine(true);
        searchInput.setPadding(0, 0, 0, 0);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                query = s.toString();
                renderLibrary();
            }
        });
        search.addView(searchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView searchIcon = icon(R.drawable.ic_search, Color.WHITE, 16);
        search.addView(searchIcon);
        v.addView(search);

        // pivot
        LinearLayout pivot = row();
        pivot.setPadding(dp(14), dp(2), dp(14), dp(8));
        String[] names = {"a–z", "artist", "album", "recent"};
        final String[] keys = {"title", "artist", "album", "recent"};
        for (int i = 0; i < names.length; i++) {
            LinearLayout item = column();
            item.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            final TextView tv = text(names[i], 20, tfLight, MUTED);
            final View line = new View(this);
            line.setBackgroundColor(Accent.current);
            accentViews.add(new Runnable() {
                @Override public void run() { line.setBackgroundColor(Accent.current); }
            });
            int textW = Math.round(tv.getPaint().measureText(names[i]));
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(textW, dp(2));
            llp.topMargin = dp(3);
            item.addView(tv);
            item.addView(line, llp);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.rightMargin = dp(18);
            final String key = keys[i];
            item.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View x) { setSort(key); }
            });
            pivot.addView(item, ilp);
            pivotLabels[i] = tv;
            pivotLines[i] = line;
        }
        v.addView(pivot);

        // list header
        LinearLayout head = row();
        head.setPadding(dp(14), dp(6), dp(14), dp(8));
        head.setGravity(Gravity.CENTER_VERTICAL);
        listCount = text("0 TRACKS", 11, tfSemi, MUTED);
        head.addView(listCount, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView shuffleAll = text("shuffle all", 11, tfRegular, Accent.current);
        shuffleAll.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) {
                if (tracks.isEmpty()) { return; }
                shuffle = true;
                rebuildOrder();
                playTrack(visible.isEmpty() ? 0 : visible.get((int) (Math.random() * visible.size())));
                toast("Shuffle on");
            }
        });
        head.addView(shuffleAll);
        v.addView(head);

        listProgress = text("", 11, tfRegular, MUTED);
        listProgress.setPadding(dp(14), 0, dp(14), dp(6));
        listProgress.setVisibility(View.GONE);
        v.addView(listProgress);

        // list
        libraryList = new ListView(this);
        libraryList.setDivider(null);
        libraryList.setDividerHeight(0);
        libraryList.setAdapter(trackAdapter);
        libraryList.setSelector(android.R.color.transparent);
        libraryList.setVerticalScrollBarEnabled(false);
        libraryList.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= rows.size()) { return; }
                Object r = rows.get(position);
                if (r instanceof Integer) { playTrack((Integer) r); }
            }
        });
        // the list and the empty state share the same area under the header
        FrameLayout listHost = new FrameLayout(this);
        listHost.addView(libraryList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        emptyBox = buildEmpty();
        listHost.addView(emptyBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL | Gravity.TOP));
        v.addView(listHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return v;
    }

    private View buildEmpty() {
        LinearLayout box = column();
        box.setPadding(dp(24), dp(44), dp(24), dp(24));
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView big = text("♪", 34, tfLight, 0x73FFFFFF);
        big.setGravity(Gravity.CENTER);
        box.addView(big);
        emptyText = text("No music yet.", 13, tfRegular, MUTED);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(10);
        box.addView(emptyText, tlp);
        emptyPick = text("choose folder…", 13, tfRegular, FG);
        emptyPick.setBackground(round(Accent.current, 2, 0, 0));
        emptyPick.setPadding(dp(18), dp(10), dp(18), dp(10));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(14);
        emptyPick.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { pickFolder(); }
        });
        box.addView(emptyPick, plp);
        box.setVisibility(View.GONE);
        return box;
    }

    // ------------------------------------------------------------------ now playing

    private View buildNowView() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        v.addView(header("playing"));

        ScrollView sc = new ScrollView(this);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setGravity(Gravity.CENTER_HORIZONTAL);
        inner.setPadding(dp(14), 0, dp(14), dp(10));

        // big art
        FrameLayout artWrap = new FrameLayout(this);
        artWrap.setBackground(round(0xFF1A1A1A, 0, 0, 0));
        int artSize = dp(200);
        LinearLayout.LayoutParams awlp = new LinearLayout.LayoutParams(artSize, artSize);
        awlp.topMargin = dp(6);
        awlp.bottomMargin = dp(14);
        bigArt = new ImageView(this);
        bigArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bigMono = text("♪", 64, tfLight, 0xD9FFFFFF);
        bigMono.setGravity(Gravity.CENTER);
        artWrap.addView(bigMono, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        artWrap.addView(bigArt, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        inner.addView(artWrap, awlp);

        npTitle = text("Nothing playing", 16, tfSemi, FG);
        npTitle.setGravity(Gravity.CENTER);
        npTitle.setMaxLines(2);
        npTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        inner.addView(npTitle);

        npArtist = text("—", 12.5f, tfRegular, MUTED);
        npArtist.setGravity(Gravity.CENTER);
        npArtist.setSingleLine(true);
        npArtist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        al.topMargin = dp(2);
        inner.addView(npArtist, al);

        npAlbum = text("", 11.5f, tfRegular, Accent.current);
        npAlbum.setGravity(Gravity.CENTER);
        npAlbum.setSingleLine(true);
        LinearLayout.LayoutParams all = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        all.topMargin = dp(5);
        inner.addView(npAlbum, all);

        seekBar = new SeekView(this, 4, 12);
        accentViews.add(new Runnable() {
            @Override public void run() { seekBar.setFillColor(Accent.current); }
        });
        LinearLayout.LayoutParams skl = new LinearLayout.LayoutParams(dp(240), dp(20));
        skl.topMargin = dp(10);
        seekBar.setOnSeek(new SeekView.OnSeek() {
            @Override public void onSeek(float p) {
                if (svc != null && svc.getDuration() > 0) { svc.seekTo((int) (p * svc.getDuration())); }
            }
        });
        inner.addView(seekBar, skl);

        LinearLayout timeRow = row();
        timeRow.setLayoutParams(new LinearLayout.LayoutParams(dp(240), ViewGroup.LayoutParams.WRAP_CONTENT));
        npElapsed = text("0:00", 11, tfRegular, MUTED);
        npTotal = text("0:00", 11, tfRegular, MUTED);
        timeRow.addView(npElapsed, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        timeRow.addView(npTotal);
        inner.addView(timeRow);

        // controls
        LinearLayout controls = row();
        controls.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(12);
        controls.setLayoutParams(clp);

        npShuffle = icon(R.drawable.ic_shuffle, FG, 32);
        npShuffle.setPadding(dp(6), dp(6), dp(6), dp(6));
        npShuffle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { toggleShuffle(); }
        });
        controls.addView(npShuffle);

        ImageView prevBtn = icon(R.drawable.ic_prev, FG, 38);
        prevBtn.setPadding(dp(6), dp(6), dp(6), dp(6));
        prevBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { prev(); }
        });
        controls.addView(prevBtn);

        npPlay = new ImageView(this);
        npPlay.setImageResource(R.drawable.ic_play);
        npPlay.setColorFilter(Color.WHITE);
        npPlay.setBackground(round(Accent.current, 28, 0, 0));
        npPlay.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(dp(56), dp(56));
        pl.leftMargin = dp(14);
        pl.rightMargin = dp(14);
        npPlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { togglePlay(); }
        });
        controls.addView(npPlay, pl);

        ImageView nextBtn = icon(R.drawable.ic_next, FG, 38);
        nextBtn.setPadding(dp(6), dp(6), dp(6), dp(6));
        nextBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { next(false); }
        });
        controls.addView(nextBtn);

        npRepeat = icon(R.drawable.ic_repeat, FG, 32);
        npRepeat.setPadding(dp(6), dp(6), dp(6), dp(6));
        npRepeat.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { cycleRepeat(); }
        });
        controls.addView(npRepeat);
        inner.addView(controls);

        // volume
        LinearLayout volRow = row();
        volRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(dp(240), ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = dp(14);
        volRow.setLayoutParams(vlp);
        volRow.addView(icon(R.drawable.ic_volume, MUTED, 18));
        volumeBar = new SeekView(this, 3, 14);
        accentViews.add(new Runnable() {
            @Override public void run() { volumeBar.setFillColor(Accent.current); }
        });
        LinearLayout.LayoutParams vbl = new LinearLayout.LayoutParams(0, dp(20), 1f);
        vbl.leftMargin = dp(10);
        vbl.rightMargin = dp(10);
        volumeBar.setProgress(volume);
        volumeBar.setTrackColor(0xFF333333);
        volumeBar.setKnobColor(Accent.current);
        accentViews.add(new Runnable() {
            @Override public void run() { volumeBar.setKnobColor(Accent.current); }
        });
        volumeBar.setShowKnob(true);
        volumeBar.setOnSeek(new SeekView.OnSeek() {
            @Override public void onSeek(float p) { setVolume(p, false); }
        });
        volRow.addView(volumeBar, vbl);
        volumeValue = text("70%", 11, tfRegular, MUTED);
        volRow.addView(volumeValue);
        inner.addView(volRow);

        inner.addView(buildMetaCard());

        sc.addView(inner);
        v.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return v;
    }

    /** The panel under the volume row: everything the file says about itself. */
    private View buildMetaCard() {
        LinearLayout card = column();
        card.setBackgroundColor(TILE);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(260), ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(16);
        card.setLayoutParams(clp);

        TextView head = text("Metadata", 11, tfSemi, Accent.current);
        head.setPadding(0, 0, 0, dp(6));
        card.addView(head);

        String[] labels = {"Title", "Artist", "Album", "File", "Format", "Size", "Duration", "Added"};
        for (int i = 0; i < labels.length; i++) {
            LinearLayout r = row();
            r.setPadding(0, dp(3), 0, dp(3));
            TextView k = text(labels[i], 11.5f, tfRegular, MUTED);
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(dp(74), ViewGroup.LayoutParams.WRAP_CONTENT);
            r.addView(k, klp);
            TextView v = text("—", 11.5f, tfRegular, FG);
            v.setSingleLine(true);
            v.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(r);
            metaValues[i] = v;
        }
        card.setVisibility(View.GONE);
        metaCard = card;
        return card;
    }

    private void updateMetaCard(Track t) {
        if (metaValues[0] == null) { return; }
        if (metaCard != null) { metaCard.setVisibility(t == null ? View.GONE : View.VISIBLE); }
        if (t == null) {
            for (TextView v : metaValues) { if (v != null) { v.setText("—"); } }
            return;
        }
        metaValues[0].setText(t.title == null ? "—" : t.title);
        metaValues[1].setText(t.artist == null || t.artist.isEmpty() ? "—" : t.artist);
        metaValues[2].setText(t.album == null || t.album.isEmpty() ? "—" : t.album);
        metaValues[3].setText(t.name);
        String ext = t.name != null && t.name.lastIndexOf('.') >= 0
                ? t.name.substring(t.name.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT) : "—";
        metaValues[4].setText(ext);
        metaValues[5].setText(t.size > 0 ? String.format(Locale.ROOT, "%.1f MB", t.size / 1048576f) : "—");
        long dur = (svc != null && svc.getDuration() > 0) ? svc.getDuration() : t.durationMs;
        metaValues[6].setText(dur > 0 ? fmt((int) (dur / 1000)) : "—");
        metaValues[7].setText(t.modified > 0
                ? new java.text.SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(new java.util.Date(t.modified))
                : "—");
    }

    // ------------------------------------------------------------------ queue

    private View buildQueueView() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        v.addView(header("queue"));

        LinearLayout head = row();
        head.setPadding(dp(14), dp(6), dp(14), dp(8));
        head.setGravity(Gravity.CENTER_VERTICAL);
        queueHeader = text("UP NEXT · 0", 11, tfSemi, MUTED);
        head.addView(queueHeader, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView clear = text("clear", 11, tfRegular, Accent.current);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) {
                order.clear();
                pos = -1;
                queueAdapter.notifyDataSetChanged();
                updateQueueHeader();
                toast("Queue cleared");
            }
        });
        head.addView(clear);
        v.addView(head);

        queueList = new ListView(this);
        queueList.setDivider(null);
        queueList.setDividerHeight(0);
        queueList.setAdapter(queueAdapter);
        queueList.setSelector(android.R.color.transparent);
        queueList.setVerticalScrollBarEnabled(false);
        queueList.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                int at = pos + 1 + position;
                if (at >= 0 && at < order.size()) { playTrack(order.get(at)); }
            }
        });
        v.addView(queueList, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return v;
    }

    // ------------------------------------------------------------------ settings

    private View buildSettingsView() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        v.addView(header("settings"));

        ScrollView sc = new ScrollView(this);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(16), dp(4), dp(16), dp(24));

        inner.addView(text("Music folder", 22, tfLight, Accent.current));
        LinearLayout card = column();
        card.setBackgroundColor(TILE);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(8);
        cardLp.bottomMargin = dp(12);
        folderLabel = text("No folder chosen", 15, tfRegular, FG);
        folderNote = text("Pick a folder on this device. Nothing is uploaded — the files stay where they are.",
                11.5f, tfRegular, MUTED);
        card.addView(folderLabel);
        card.addView(folderNote);
        inner.addView(card, cardLp);

        inner.addView(pill("choose folder…", false, new View.OnClickListener() {
            @Override public void onClick(View x) { pickFolder(); }
        }));
        inner.addView(pill("rescan folder", true, new View.OnClickListener() {
            @Override public void onClick(View x) { rescan(true); }
        }));
        inner.addView(pill("forget folder", true, new View.OnClickListener() {
            @Override public void onClick(View x) { forgetFolder(); }
        }));

        inner.addView(sectionTitle("Playlist"));
        LinearLayout plCard = column();
        plCard.setBackgroundColor(TILE);
        plCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams plLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plLp.topMargin = dp(8);
        plLp.bottomMargin = dp(12);
        playlistLabel = text("No playlist open", 15, tfRegular, FG);
        TextView plNote = text("An .xspf playlist names tracks by file; each one is matched to a " +
                "track in the folder above.", 11.5f, tfRegular, MUTED);
        plCard.addView(playlistLabel);
        plCard.addView(plNote);
        inner.addView(plCard, plLp);
        inner.addView(pill("open playlist (.xspf)…", false, new View.OnClickListener() {
            @Override public void onClick(View x) { openPlaylist(); }
        }));
        inner.addView(pill("create playlist…", true, new View.OnClickListener() {
            @Override public void onClick(View x) { createPlaylist(); }
        }));
        inner.addView(pill("save playlist (.xspf)…", true, new View.OnClickListener() {
            @Override public void onClick(View x) { savePlaylist(); }
        }));
        playlistClose = pill("close playlist", true, new View.OnClickListener() {
            @Override public void onClick(View x) { closePlaylist(); }
        });
        playlistClose.setVisibility(View.GONE);
        inner.addView(playlistClose);

        inner.addView(sectionTitle("Accent"));
        inner.addView(bodyText("The Windows Phone accent colour: one colour for the whole app. " +
                "\"auto\" takes it from the cover art of the track that is playing."));
        autoAccentPill = pill("auto — from cover art", true, new View.OnClickListener() {
            @Override public void onClick(View x) { setAutoAccent(!Accent.auto); }
        });
        inner.addView(autoAccentPill);
        inner.addView(buildSwatches());
        inner.addView(space(10));

        inner.addView(sectionTitle("Reading tags"));
        inner.addView(bodyText("Titles, artists, albums and cover art come from each file's own tags: " +
                "MP3 (ID3v1 and ID3v2), FLAC, and Ogg Vorbis or Opus. Files with no tags fall back to the " +
                "file name (Artist - Title). Cover art is kept as a small thumbnail in the app's cache."));

        inner.addView(sectionTitle("This app"));
        inner.addView(bodyText("SJR Music is one native Android app. Pick a folder, and it plays — " +
                "nothing is uploaded, and the folder is remembered for next time."));

        sc.addView(inner);
        v.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return v;
    }

    private View buildSwatches() {
        LinearLayout box = column();
        int n = Accent.COLORS.length;
        swatches = new View[n];
        LinearLayout line = null;
        for (int i = 0; i < n; i++) {
            if (i % 5 == 0) { line = row(); box.addView(line); }
            final int idx = i;
            View sw = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(36), dp(36));
            lp.setMargins(dp(5), dp(5), dp(5), dp(5));
            sw.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View x) { pickAccent(idx); }
            });
            line.addView(sw, lp);
            swatches[i] = sw;
        }
        updateSwatches();
        return box;
    }

    private void updateSwatches() {
        if (swatches == null) { return; }
        for (int i = 0; i < swatches.length; i++) {
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(Accent.COLORS[i]);
            boolean on = !Accent.auto && i == accentIndex;
            if (on) { g.setStroke(dp(2), 0xFFFFFFFF); }
            swatches[i].setBackground(g);
        }
        if (autoAccentPill != null) {
            autoAccentPill.setText(Accent.auto ? "auto — on (cover art)" : "auto — from cover art");
            autoAccentPill.setBackground(Accent.auto
                    ? round(Accent.current, 2, 0, 0) : round(0x00000000, 2, Accent.current, 1));
            autoAccentPill.setTextColor(Accent.auto ? FG : Accent.current);
        }
    }

    private void pickAccent(int idx) {
        accentIndex = idx;
        Accent.auto = false;
        Accent.current = Accent.COLORS[idx];
        applyAccent();
        savePrefs();
        toast("Accent: " + Accent.NAMES[idx]);
    }

    private void setAutoAccent(boolean on) {
        Accent.auto = on;
        if (on) {
            Track t = current >= 0 && current < tracks.size() ? tracks.get(current) : null;
            Bitmap art = t != null && t.thumbKey != null ? Thumbs.load(t.thumbKey) : null;
            int c = Accent.fromBitmap(art);
            if (c != 0) { Accent.current = c; }
            toast(c != 0 ? "Accent follows the cover art" : "Play a track with cover art");
        } else {
            Accent.current = Accent.COLORS[accentIndex];
            toast("Accent: " + Accent.NAMES[accentIndex]);
        }
        applyAccent();
        savePrefs();
    }

    private TextView sectionTitle(String s) {
        TextView t = text(s, 22, tfLight, Accent.current);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(16);
        lp.bottomMargin = dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    private TextView bodyText(String s) {
        TextView t = text(s, 12.5f, tfLight, TEXT_SOFT);
        t.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        t.setLayoutParams(lp);
        return t;
    }

    private TextView pill(String label, boolean ghost, View.OnClickListener click) {
        TextView b = text(label, 13, tfRegular, ghost ? Accent.current : FG);
        b.setBackground(ghost ? round(0x00000000, 2, Accent.current, 1) : round(Accent.current, 2, 0, 0));
        b.setPadding(dp(18), dp(10), dp(18), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        lp.bottomMargin = dp(10);
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        return b;
    }

    // ------------------------------------------------------------------ about

    private View buildAboutView() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        v.addView(header("about"));

        ScrollView sc = new ScrollView(this);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(16), dp(4), dp(16), dp(20));

        TextView h = text("SJR Music", 22, tfLight, Accent.current);
        inner.addView(h);
        inner.addView(bodyText("A local music player in the Windows Phone 8 style of IA Music. " +
                "It plays the audio files in the folder you choose in Settings."));
        inner.addView(bodyText("Titles, artists, albums and cover art are read from each file's own tags — " +
                "MP3, FLAC and Ogg Vorbis / Opus. Files with no tags fall back to the file name " +
                "(Artist - Title)."));

        String[][] keys = {
                {"Play / pause", "tap the big button"},
                {"Next / previous", "the arrows on the player"},
                {"Shuffle", "the crossed arrows"},
                {"Repeat off / all / one", "the loop arrow"},
                {"Search", "the green box at the top"},
        };
        LinearLayout kbd = column();
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        klp.topMargin = dp(12);
        klp.bottomMargin = dp(14);
        kbd.setLayoutParams(klp);
        for (String[] k : keys) {
            LinearLayout r = row();
            r.setPadding(0, dp(6), 0, dp(6));
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.addView(text(k[0], 12.5f, tfLight, TEXT_SOFT),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            r.addView(text(k[1], 11, tfRegular, Accent.current));
            kbd.addView(r);
        }
        inner.addView(kbd);

        TextView foot = text("Copyleft 2026. Made by Soumyajit Roy.", 11, tfRegular, MUTED);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(14);
        foot.setLayoutParams(flp);
        inner.addView(foot);

        sc.addView(inner);
        v.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return v;
    }

    // ------------------------------------------------------------------ mini player + nav

    private View buildMini() {
        LinearLayout mini = new LinearLayout(this);
        mini.setOrientation(LinearLayout.VERTICAL);
        mini.setBackgroundColor(0xFF0C0C0C);
        mini.setVisibility(View.GONE);
        miniBar = mini;

        miniProgress = new SeekView(this, 3, 0);
        accentViews.add(new Runnable() {
            @Override public void run() { miniProgress.setFillColor(Accent.current); }
        });
        miniProgress.setOnSeek(new SeekView.OnSeek() {
            @Override public void onSeek(float p) {
                if (svc != null && svc.getDuration() > 0) { svc.seekTo((int) (p * svc.getDuration())); }
            }
        });
        mini.addView(miniProgress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        LinearLayout r = row();
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(10), 0, dp(10), 0);
        mini.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58)));

        FrameLayout art = new FrameLayout(this);
        art.setBackgroundColor(0xFF222222);
        miniArt = new ImageView(this);
        miniArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.addView(miniArt, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        r.addView(art, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout info = column();
        info.setPadding(dp(10), 0, 0, 0);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        info.setLayoutParams(ilp);
        miniTitle = text("Nothing playing", 13, tfSemi, FG);
        miniTitle.setSingleLine(true);
        miniTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        miniArtist = text("—", 11, tfRegular, MUTED);
        miniArtist.setSingleLine(true);
        miniArtist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(miniTitle);
        info.addView(miniArtist);
        info.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { showView("nowplaying"); }
        });
        r.addView(info);

        ImageView mPrev = icon(R.drawable.ic_prev, FG, 32);
        mPrev.setPadding(dp(6), dp(6), dp(6), dp(6));
        mPrev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { prev(); }
        });
        r.addView(mPrev);

        miniPlay = new ImageView(this);
        miniPlay.setImageResource(R.drawable.ic_play);
        miniPlay.setColorFilter(Color.WHITE);
        miniPlay.setBackground(round(Accent.current, 19, 0, 0));
        miniPlay.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams mpl = new LinearLayout.LayoutParams(dp(38), dp(38));
        mpl.leftMargin = dp(2);
        mpl.rightMargin = dp(2);
        miniPlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { togglePlay(); }
        });
        r.addView(miniPlay, mpl);

        ImageView mNext = icon(R.drawable.ic_next, FG, 32);
        mNext.setPadding(dp(6), dp(6), dp(6), dp(6));
        mNext.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { next(false); }
        });
        r.addView(mNext);
        return mini;
    }

    private int navIconFor(String key) {
        if ("library".equals(key)) { return R.drawable.ic_library; }
        if ("nowplaying".equals(key)) { return R.drawable.ic_note; }
        if ("queue".equals(key)) { return R.drawable.ic_queue; }
        if ("settings".equals(key)) { return R.drawable.ic_settings; }
        return R.drawable.ic_about;
    }

    private String navTitleFor(String key) {
        if ("library".equals(key)) { return "Library"; }
        if ("nowplaying".equals(key)) { return "Playing"; }
        if ("queue".equals(key)) { return "Queue"; }
        if ("settings".equals(key)) { return "Settings"; }
        return "About";
    }

    /** The bottom tray. In the two-pane layout there is no Playing item: the player is always on screen. */
    private View buildNav(boolean withPlaying) {
        navKeys = withPlaying ? VIEW_KEYS.clone() : NAV_WIDE.clone();
        navIcons = new ImageView[navKeys.length];
        navLabels = new TextView[navKeys.length];
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(0xFF080808);
        nav.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        for (int i = 0; i < navKeys.length; i++) {
            final String key = navKeys[i];
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            ImageView ic = icon(navIconFor(key), MUTED, 22);
            TextView lb = text(navTitleFor(key), 9.5f, tfRegular, MUTED);
            lb.setGravity(Gravity.CENTER);
            lb.setSingleLine(true);
            item.addView(ic);
            item.addView(lb);
            item.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View x) { showView(key); }
            });
            nav.addView(item);
            navIcons[i] = ic;
            navLabels[i] = lb;
        }
        return nav;
    }

    // ------------------------------------------------------------------ navigation

    private void applyNavColors() {
        for (int i = 0; i < navKeys.length; i++) {
            boolean on = navKeys[i].equals(view);
            navIcons[i].setColorFilter(on ? Accent.current : MUTED);
            navLabels[i].setTextColor(on ? Accent.current : MUTED);
        }
    }

    /** Repaints everything that is drawn in the accent, right now. */
    private void applyAccent() {
        for (Runnable r : accentViews) { r.run(); }
        applyNavColors();
        updatePivot();
        updateNowPlayingUI();
        trackAdapter.notifyDataSetChanged();
        queueAdapter.notifyDataSetChanged();
        updateSwatches();
    }

    private int indexOfView(String key) {
        for (int i = 0; i < VIEW_KEYS.length; i++) { if (VIEW_KEYS[i].equals(key)) { return i; } }
        return 0;
    }

    /**
     * Page switch, in the portfolio's Metro motion: the page leaving rises 20dp
     * and fades, the page arriving comes up 28dp and fades in over 0.45 s with
     * cubic-bezier(0.1, 0.9, 0.2, 1).
     */
    private void showView(String key) {
        if (wide && "nowplaying".equals(key)) { key = "library"; }   // the player is always visible
        final int target = indexOfView(key);
        final View in = views.get(target);
        final View out = viewIndex >= 0 ? views.get(viewIndex) : null;

        boolean same = target == viewIndex && in.getVisibility() == View.VISIBLE;
        view = key;
        viewIndex = target;
        applyNavColors();   // after viewIndex moves, so the highlight follows this tap

        if ("nowplaying".equals(key)) { updateNowPlayingUI(); }
        if ("queue".equals(key)) { queueAdapter.notifyDataSetChanged(); updateQueueHeader(); }
        if ("settings".equals(key)) { updateFolderUI(); updatePlaylistUI(); }
        if ("library".equals(key) && !same) { animateNextRender = true; renderLibrary(); }

        if (same || out == in) { return; }
        if (out == null) {
            in.setVisibility(View.VISIBLE);
            in.setAlpha(1f);
            in.setTranslationY(0f);
            return;
        }

        out.animate().cancel();
        out.animate()
                .alpha(0f)
                .translationY(-dp(20))
                .setDuration(220)
                .setInterpolator(EASE_METRO)
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        if (viewIndex != views.indexOf(out)) {
                            out.setVisibility(View.GONE);
                            out.setAlpha(1f);
                            out.setTranslationY(0f);
                        }
                    }
                })
                .start();

        in.animate().cancel();
        in.setVisibility(View.VISIBLE);
        in.setAlpha(0f);
        in.setTranslationY(dp(28));
        in.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(450)
                .setInterpolator(EASE_METRO)
                .start();
    }

    /** A row arriving: 24dp down and 97% size, fading in, 60 ms apart (tileIn). */
    private void enterRow(View v, int position) {
        v.setAlpha(0f);
        v.setTranslationY(dp(24));
        v.setScaleX(0.97f);
        v.setScaleY(0.97f);
        v.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(Math.min(position, 8) * 60L)
                .setDuration(420)
                .setInterpolator(EASE_METRO)
                .start();
    }

    @Override
    public void onBackPressed() {
        if (!"library".equals(view)) { showView("library"); return; }
        super.onBackPressed();
    }

    // ------------------------------------------------------------------ folder

    private void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_PICK_FOLDER);
        } catch (Exception e) {
            toast("No folder picker on this phone");
        }
    }

    // ------------------------------------------------------------------ playlists

    private void openPlaylist() {
        if (library.isEmpty()) { toast("Pick a music folder first"); return; }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        // no MIME filter: many file managers do not know .xspf and would hide it
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_OPEN_PLAYLIST);
        } catch (Exception e) {
            toast("No file picker on this phone");
        }
    }

    private void loadPlaylist(Uri uri) {
        try {
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) { toast("Could not open that playlist"); return; }
            Xspf.Playlist pl;
            try { pl = Xspf.parse(in); } finally { in.close(); }

            Track now = (current >= 0 && current < tracks.size()) ? tracks.get(current) : null;
            List<Track> picked = new ArrayList<>();
            int missing = 0;
            for (Xspf.Entry e : pl.entries) {
                Track t = Xspf.match(e, library);
                if (t == null) { missing++; continue; }
                if (!picked.contains(t)) { picked.add(t); }
            }
            if (picked.isEmpty()) { toast("None of its tracks is in " + folderName); return; }

            playlistName = (pl.title == null || pl.title.isEmpty()) ? "playlist" : pl.title;
            tracks.clear();
            tracks.addAll(picked);
            current = now != null ? tracks.indexOf(now) : -1;
            pos = -1;
            rebuildOrder();
            renderLibrary();
            updatePlaylistUI();
            showView("library");
            toast("Playlist · " + picked.size() + " track" + (picked.size() == 1 ? "" : "s")
                    + (missing > 0 ? " · " + missing + " not found" : ""));
        } catch (Exception e) {
            toast("Could not read that playlist");
        }
    }

    private void createPlaylist() {
        if (library.isEmpty()) { toast("Pick a music folder first"); return; }
        PlaylistActivity.source = new ArrayList<>(library);
        startActivityForResult(new Intent(this, PlaylistActivity.class), REQ_CREATE_PLAYLIST);
    }

    private void savePlaylist() {
        if (tracks.isEmpty()) { toast("Nothing to save"); return; }
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/xspf+xml");
        i.putExtra(Intent.EXTRA_TITLE,
                (playlistName == null ? "sjr-music" : playlistName.replace('/', '_')) + ".xspf");
        try {
            startActivityForResult(i, REQ_SAVE_PLAYLIST);
        } catch (Exception e) {
            toast("No file picker on this phone");
        }
    }

    private void writePlaylist(Uri uri) {
        try {
            OutputStream out = getContentResolver().openOutputStream(uri);
            if (out == null) { toast("Could not write the playlist"); return; }
            try {
                String xml = Xspf.build(playlistName == null ? "SJR Music" : playlistName, tracks);
                out.write(xml.getBytes("UTF-8"));
            } finally {
                out.close();
            }
            toast("Saved " + tracks.size() + " tracks");
        } catch (Exception e) {
            toast("Could not write the playlist");
        }
    }

    private void closePlaylist() {
        if (playlistName == null) { return; }
        Track now = (current >= 0 && current < tracks.size()) ? tracks.get(current) : null;
        playlistName = null;
        tracks.clear();
        tracks.addAll(library);
        sortTracks();
        current = now != null ? tracks.indexOf(now) : -1;
        rebuildOrder();
        renderLibrary();
        updatePlaylistUI();
        toast("Playlist closed");
    }

    private void updatePlaylistUI() {
        if (playlistLabel == null) { return; }
        playlistLabel.setText(playlistName == null ? "No playlist open" : playlistName);
        if (playlistClose != null) {
            playlistClose.setVisibility(playlistName == null ? View.GONE : View.VISIBLE);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OPEN_PLAYLIST) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                loadPlaylist(data.getData());
            }
            return;
        }
        if (requestCode == REQ_SAVE_PLAYLIST) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                writePlaylist(data.getData());
            }
            return;
        }
        if (requestCode == REQ_CREATE_PLAYLIST) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                loadPlaylist(data.getData());
            }
            return;
        }
        if (requestCode != REQ_PICK_FOLDER) { return; }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) { return; }
        Uri tree = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) { }
        treeUri = tree;
        savePrefs();
        rescan(true);
    }

    private void rescan(boolean announce) {
        if (treeUri == null) { pickFolder(); return; }
        if (scanning) { return; }
        scanning = true;
        final Uri tree = treeUri;
        new Thread(new Runnable() {
            @Override public void run() {
                final Library.Result r = Library.scan(MainActivity.this, tree, new Library.Listener() {
                    @Override public void onProgress(final int done, final int total, final String name) {
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                scanDone = done;
                                scanTotal = total;
                                listProgress.setVisibility(View.VISIBLE);
                                listProgress.setText("Reading tags " + done + " / " + total + " · " + name);
                            }
                        });
                    }
                });
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        scanning = false;
                        listProgress.setVisibility(View.GONE);
                        applyLibrary(r);
                    }
                });
            }
        }).start();
    }

    private void applyLibrary(Library.Result r) {
        playlistName = null;
        updatePlaylistUI();
        library.clear();
        library.addAll(r.tracks);
        tracks.clear();
        tracks.addAll(r.tracks);
        folderName = r.folderName;
        hasFolder = true;
        current = -1;
        pos = -1;
        sortTracks();
        rebuildOrder();
        animateNextRender = true;
        renderLibrary();
        updateFolderUI();
        if (tracks.isEmpty()) {
            toast(r.error != null ? "Could not read " + folderName : "No audio files in " + folderName);
        } else {
            toast(folderName + " · " + tracks.size() + " track" + (tracks.size() == 1 ? "" : "s"));
            restoreLastTrack();
        }
    }

    private void forgetFolder() {
        treeUri = null;
        playlistName = null;
        updatePlaylistUI();
        library.clear();
        tracks.clear();
        order.clear();
        current = -1;
        pos = -1;
        hasFolder = false;
        folderName = "";
        if (svc != null) { svc.stop(); }
        miniBar.setVisibility(View.GONE);
        savePrefs();
        renderLibrary();
        updateFolderUI();
        toast("Folder forgotten");
    }

    private void updateFolderUI() {
        if (folderLabel == null) { return; }
        folderLabel.setText(hasFolder ? folderName : "No folder chosen");
        folderNote.setText(hasFolder
                ? tracks.size() + " track" + (tracks.size() == 1 ? "" : "s") + " · read from this device"
                : "Pick a folder on this device. Nothing is uploaded — the files stay where they are.");
    }

    // ------------------------------------------------------------------ library rendering

    private void setSort(String key) {
        if (playlistName != null) { toast("A playlist keeps its own order"); return; }
        sort = key;
        sortTracks();
        rebuildOrder();
        updatePivot();
        animateNextRender = true;
        renderLibrary();
        savePrefs();
    }

    private void updatePivot() {
        String[] keys = {"title", "artist", "album", "recent"};
        for (int i = 0; i < keys.length; i++) {
            boolean on = playlistName == null && keys[i].equals(sort);
            pivotLabels[i].setTextColor(on ? Accent.current : MUTED);
            pivotLines[i].setVisibility(on ? View.VISIBLE : View.GONE);
        }
    }

    private void sortTracks() {
        if (playlistName != null) { return; }   // a playlist keeps its own order
        Track now = (current >= 0 && current < tracks.size()) ? tracks.get(current) : null;
        Collections.sort(tracks, new Comparator<Track>() {
            @Override public int compare(Track a, Track b) {
                if ("artist".equals(sort)) {
                    int c = String.CASE_INSENSITIVE_ORDER.compare(a.artist, b.artist);
                    if (c != 0) { return c; }
                    return String.CASE_INSENSITIVE_ORDER.compare(a.title, b.title);
                }
                if ("album".equals(sort)) {
                    String aa = a.album == null || a.album.isEmpty() ? "\u0000" : a.album;
                    String ab = b.album == null || b.album.isEmpty() ? "\u0000" : b.album;
                    int c = String.CASE_INSENSITIVE_ORDER.compare(aa, ab);
                    if (c != 0) { return c; }
                    return String.CASE_INSENSITIVE_ORDER.compare(a.title, b.title);
                }
                if ("recent".equals(sort)) { return Long.compare(b.modified, a.modified); }
                return String.CASE_INSENSITIVE_ORDER.compare(a.title, b.title);
            }
        });
        // the list was re-ordered: keep pointing at the same track
        if (now != null) { current = tracks.indexOf(now); }
    }

    private void rebuildOrder() {
        order.clear();
        for (int i = 0; i < tracks.size(); i++) { order.add(i); }
        if (shuffle) { Collections.shuffle(order); }
        pos = (current >= 0) ? order.indexOf(current) : -1;
    }

    private boolean matches(Track t) {
        if (query == null || query.trim().isEmpty()) { return true; }
        String q = query.trim().toLowerCase(Locale.ROOT);
        String hay = ((t.title == null ? "" : t.title) + " " + (t.artist == null ? "" : t.artist) + " "
                + (t.album == null ? "" : t.album) + " " + t.name).toLowerCase(Locale.ROOT);
        return hay.contains(q);
    }

    private void renderLibrary() {
        animateRows = animateNextRender;
        animateNextRender = false;
        if (animateRows) {
            handler.postDelayed(new Runnable() {
                @Override public void run() { animateRows = false; }
            }, 700);
        }
        visible.clear();
        for (int i = 0; i < tracks.size(); i++) { if (matches(tracks.get(i))) { visible.add(i); } }

        // in the album pivot the list is grouped under album headings
        rows.clear();
        if ("album".equals(sort) && playlistName == null) {
            String last = null;
            for (int idx : visible) {
                Track t = tracks.get(idx);
                String al = (t.album == null || t.album.isEmpty()) ? "Unknown album" : t.album;
                if (last == null || !last.equalsIgnoreCase(al)) { rows.add(al); last = al; }
                rows.add(idx);
            }
        } else {
            rows.addAll(visible);
        }
        trackAdapter.notifyDataSetChanged();
        updatePivot();
        listCount.setText((playlistName == null ? "" : playlistName.toUpperCase(Locale.ROOT) + " · ")
                + visible.size() + " TRACK" + (visible.size() == 1 ? "" : "S")
                + (query.trim().isEmpty() ? "" : " · FILTERED"));
        boolean empty = visible.isEmpty();
        libraryList.setVisibility(empty ? View.GONE : View.VISIBLE);
        emptyBox.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (empty) {
            if (tracks.isEmpty()) {
                emptyText.setText(hasFolder ? "No audio files in " + folderName + "." : "No music yet.\nChoose a folder of audio files on this device to start.");
                emptyPick.setText(hasFolder ? "choose another folder…" : "choose folder…");
            } else {
                emptyText.setText("No track matches “" + query + "”.");
                emptyPick.setText("clear search");
                emptyPick.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View x) { searchInput.setText(""); }
                });
            }
        }
        updateQueueHeader();
    }

    private void updateQueueHeader() {
        if (queueHeader == null) { return; }
        int n = Math.max(0, order.size() - (pos + 1));
        queueHeader.setText("UP NEXT · " + n);
    }

    // ------------------------------------------------------------------ playback control

    private void togglePlay() {
        syncService();
        if (svc == null) { return; }
        if (svc.hasTrack()) {
            if (svc.isPlaying()) { svc.pause(); } else { svc.resume(); }
        } else if (!tracks.isEmpty()) {
            playTrack(visible.isEmpty() ? 0 : visible.get(0));
        }
    }

    private void playTrack(int idx) {
        syncService();
        if (idx < 0 || idx >= tracks.size() || svc == null) { return; }
        current = idx;
        pos = order.indexOf(idx);
        Track t = tracks.get(idx);
        Bitmap art = t.thumbKey != null ? Thumbs.load(t.thumbKey) : null;
        svc.play(t.uri, t.title, t.artist, t.album, art, volume, true);
        svc.showNotification();
        miniBar.setVisibility(View.VISIBLE);
        updateNowPlayingUI();
        trackAdapter.notifyDataSetChanged();
        queueAdapter.notifyDataSetChanged();
        updateQueueHeader();
        savePrefs();
    }

    private void next(boolean auto) {
        if (order.isEmpty() || svc == null) { return; }
        if (auto && "one".equals(repeat)) {
            svc.seekTo(0);
            svc.resume();
            return;
        }
        int p = pos + 1;
        if (p >= order.size()) {
            if ("all".equals(repeat)) { p = 0; } else { svc.pause(); return; }
        }
        playTrack(order.get(p));
    }

    private void prev() {
        if (order.isEmpty() || svc == null) { return; }
        int p = pos - 1;
        if (p < 0) { p = 0; }
        playTrack(order.get(p));
    }

    private void toggleShuffle() {
        shuffle = !shuffle;
        rebuildOrder();
        updateNowPlayingUI();
        toast(shuffle ? "Shuffle on" : "Shuffle off");
        savePrefs();
    }

    private void cycleRepeat() {
        repeat = "off".equals(repeat) ? "all" : ("all".equals(repeat) ? "one" : "off");
        updateNowPlayingUI();
        toast("Repeat: " + repeat);
        savePrefs();
    }

    private void setVolume(float v, boolean silent) {
        volume = Math.max(0f, Math.min(1f, v));
        if (svc != null) { svc.setVolume(volume); }
        if (volumeBar != null) { volumeBar.setProgress(volume); }
        if (volumeValue != null) { volumeValue.setText(Math.round(volume * 100) + "%"); }
        if (!silent) { savePrefs(); }
    }

    private void updateNowPlayingUI() {
        Track t = current >= 0 && current < tracks.size() ? tracks.get(current) : null;
        boolean playing = svc != null && svc.isPlaying();
        int dur = svc != null ? svc.getDuration() : 0;
        int position = svc != null ? svc.getPosition() : 0;

        updateMetaCard(t);
        if (t == null) {
            if (npTitle != null) {
                npTitle.setText("Nothing playing");
                npArtist.setText("—");
                npAlbum.setText("");
                bigArt.setImageDrawable(null);
                bigMono.setText("♪");
                npElapsed.setText("0:00");
                npTotal.setText("0:00");
                seekBar.setProgress(0);
                miniBar.setVisibility(View.GONE);
            }
            return;
        }
        if (npTitle == null) { return; }

        npTitle.setText(t.title);
        npArtist.setText(t.artist);
        npAlbum.setText(t.album == null ? "" : t.album);
        miniTitle.setText(t.title);
        miniArtist.setText(t.artist);

        Bitmap art = t.thumbKey != null ? Thumbs.load(t.thumbKey) : null;
        if (Accent.auto && art != null && !applyingAccent) {
            int c = Accent.fromBitmap(art);
            if (c != 0 && c != Accent.current) {
                applyingAccent = true;
                Accent.current = c;
                applyAccent();
                applyingAccent = false;
                savePrefs();
            }
        }
        if (art != null) {
            bigArt.setImageBitmap(art);
            miniArt.setImageBitmap(art);
            bigMono.setVisibility(View.GONE);
        } else {
            bigArt.setImageDrawable(null);
            miniArt.setImageDrawable(null);
            bigMono.setVisibility(View.VISIBLE);
            bigMono.setText(t.title != null && !t.title.isEmpty()
                    ? String.valueOf(t.title.trim().charAt(0)).toUpperCase(Locale.ROOT) : "?");
        }

        npPlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        miniPlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        npShuffle.setColorFilter(shuffle ? Accent.current : FG);
        npRepeat.setImageResource("one".equals(repeat) ? R.drawable.ic_repeat_one : R.drawable.ic_repeat);
        npRepeat.setColorFilter("off".equals(repeat) ? FG : Accent.current);

        int total = dur > 0 ? dur : (int) t.durationMs;
        npTotal.setText(fmt(total / 1000));
        npElapsed.setText(fmt(position / 1000));
        seekBar.setProgress(total > 0 ? position / (float) total : 0);
        miniProgress.setProgress(total > 0 ? position / (float) total : 0);
        miniBar.setVisibility(View.VISIBLE);
    }

    private static String fmt(int sec) {
        if (sec < 0) { sec = 0; }
        return (sec / 60) + ":" + (sec % 60 < 10 ? "0" : "") + (sec % 60);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            syncService();
            if (svc != null && svc.hasTrack()) {
                int dur = svc.getDuration();
                int position = svc.getPosition();
                int total = dur > 0 ? dur : 0;
                if (npElapsed != null) {
                    npElapsed.setText(fmt(position / 1000));
                    if (total > 0) { npTotal.setText(fmt(total / 1000)); }
                    seekBar.setProgress(total > 0 ? position / (float) total : 0);
                    miniProgress.setProgress(total > 0 ? position / (float) total : 0);
                }
            }
            handler.postDelayed(this, 500);
        }
    };

    // ------------------------------------------------------------------ toast

    private void toast(String msg) {
        if (toastView == null) { return; }
        toastView.setText(msg);
        toastView.setVisibility(View.VISIBLE);
        toastView.animate().cancel();
        toastView.setAlpha(0f);
        toastView.animate().alpha(1f).setDuration(200).start();
        handler.removeCallbacks(hideToast);
        handler.postDelayed(hideToast, 2000);
    }

    private final Runnable hideToast = new Runnable() {
        @Override public void run() {
            if (toastView == null) { return; }
            toastView.animate().alpha(0f).setDuration(250).withEndAction(new Runnable() {
                @Override public void run() { toastView.setVisibility(View.GONE); }
            }).start();
        }
    };

    // ------------------------------------------------------------------ prefs

    private SharedPreferences prefs() { return getSharedPreferences(PREFS, MODE_PRIVATE); }

    private void loadPrefs() {
        SharedPreferences p = prefs();
        String uri = p.getString("folderUri", null);
        if (uri != null) { treeUri = Uri.parse(uri); }
        folderName = p.getString("folderName", "");
        volume = p.getFloat("volume", 0.7f);
        shuffle = p.getBoolean("shuffle", false);
        repeat = p.getString("repeat", "off");
        sort = p.getString("sort", "title");
        Accent.auto = p.getBoolean("accentAuto", false);
        accentIndex = p.getInt("accentIndex", 0);
        if (accentIndex < 0 || accentIndex >= Accent.COLORS.length) { accentIndex = 0; }
        Accent.current = p.getInt("accentColor", Accent.COLORS[accentIndex]);
        if (!Accent.auto) { Accent.current = Accent.COLORS[accentIndex]; }
    }

    private void savePrefs() {
        prefs().edit()
                .putString("folderUri", treeUri == null ? null : treeUri.toString())
                .putString("folderName", folderName)
                .putFloat("volume", volume)
                .putBoolean("shuffle", shuffle)
                .putString("repeat", repeat)
                .putString("sort", sort)
                .putInt("accentIndex", accentIndex)
                .putInt("accentColor", Accent.current)
                .putBoolean("accentAuto", Accent.auto)
                .putString("lastFile", current >= 0 && current < tracks.size() ? tracks.get(current).name : null)
                .apply();
    }

    private void restoreLastTrack() {
        syncService();
        String last = prefs().getString("lastFile", null);
        if (last == null || svc == null) { return; }
        for (int i = 0; i < tracks.size(); i++) {
            if (last.equals(tracks.get(i).name)) {
                current = i;
                pos = order.indexOf(i);
                Track t = tracks.get(i);
                Bitmap art = t.thumbKey != null ? Thumbs.load(t.thumbKey) : null;
                svc.play(t.uri, t.title, t.artist, t.album, art, volume, false);
                miniBar.setVisibility(View.VISIBLE);
                updateNowPlayingUI();
                trackAdapter.notifyDataSetChanged();
                return;
            }
        }
    }

    // ------------------------------------------------------------------ adapters

    private View trackRow(final int idx) {
        Track t = tracks.get(idx);
        boolean playing = idx == current;
        LinearLayout row = row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(10), dp(14), dp(10));
        if (playing) { row.setBackgroundColor(0x1F1DB954); }

        FrameLayout art = new FrameLayout(this);
        art.setBackgroundColor(0xFF1A1A1A);
        Bitmap bmp = t.thumbKey != null ? Thumbs.load(t.thumbKey) : null;
        if (bmp != null) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(bmp);
            art.addView(iv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            TextView mono = text(letterOf(t), 18, tfSemi, 0xD9FFFFFF);
            mono.setGravity(Gravity.CENTER);
            mono.setBackground(monogram(t));
            art.addView(mono, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(44), dp(44));
        alp.rightMargin = dp(12);
        row.addView(art, alp);

        LinearLayout meta = column();
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        meta.setLayoutParams(mlp);
        TextView name = text(t.title, 14.5f, playing ? tfSemi : tfLight, Accent.current);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView sub = text(t.artist + (t.album == null || t.album.isEmpty() ? "" : " · " + t.album),
                11.5f, tfRegular, MUTED);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        meta.addView(name);
        meta.addView(sub);
        row.addView(meta);

        if (playing) {
            ImageView note = icon(R.drawable.ic_note, Accent.current, 15);
            row.addView(note);
        } else {
            TextView dur = text(t.durationMs > 0 ? fmt((int) (t.durationMs / 1000)) : "", 11.5f, tfRegular, MUTED);
            dur.setMinWidth(dp(26));
            dur.setGravity(Gravity.CENTER);
            row.addView(dur);
        }
        return row;
    }

    private String letterOf(Track t) {
        String s = t.title == null ? "" : t.title.trim();
        if (s.isEmpty()) { s = t.name == null ? "?" : t.name; }
        return s.substring(0, 1).toUpperCase(Locale.ROOT);
    }

    private GradientDrawable monogram(Track t) {
        int h = hashStr((t.title == null ? "" : t.title) + "|" + (t.artist == null ? "" : t.artist));
        float[] a = {h, 0.42f, 0.34f};
        float[] b = {(h + 40) % 360, 0.40f, 0.18f};
        return new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.HSVToColor(a), Color.HSVToColor(b)});
    }

    private static int hashStr(String s) {
        int h = 0;
        for (int i = 0; i < s.length(); i++) { h = (h * 31 + s.charAt(i)) | 0; }
        return Math.abs(h) % 360;
    }

    private View albumHeader(String name) {
        TextView t = text(name.toUpperCase(Locale.ROOT), 11, tfSemi, MUTED);
        t.setPadding(dp(14), dp(14), dp(14), dp(6));
        return t;
    }

    private class TrackAdapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View convertView, ViewGroup parent) {
            Object r = rows.get(position);
            trackAccent = false;
            View v = (r instanceof String) ? albumHeader((String) r) : trackRow((Integer) r);
            trackAccent = true;
            if (animateRows) { enterRow(v, position); }
            return v;
        }
    }

    private class QueueAdapter extends BaseAdapter {
        @Override public int getCount() { return Math.max(0, order.size() - (pos + 1)); }
        @Override public Object getItem(int position) { return order.get(pos + 1 + position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View convertView, ViewGroup parent) {
            int idx = order.get(pos + 1 + position);
            Track t = tracks.get(idx);
            trackAccent = false;
            boolean playing = idx == current;
            LinearLayout row = row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            if (playing) { row.setBackgroundColor(0x1F1DB954); }

            TextView num = text(String.valueOf(position + 1), 11, tfRegular, MUTED);
            num.setGravity(Gravity.RIGHT);
            row.addView(num, new LinearLayout.LayoutParams(dp(20), ViewGroup.LayoutParams.WRAP_CONTENT));

            FrameLayout art = new FrameLayout(MainActivity.this);
            art.setBackgroundColor(0xFF1A1A1A);
            Bitmap bmp = t.thumbKey != null ? Thumbs.load(t.thumbKey) : null;
            if (bmp != null) {
                ImageView iv = new ImageView(MainActivity.this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageBitmap(bmp);
                art.addView(iv, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                TextView mono = text(letterOf(t), 14, tfSemi, 0xD9FFFFFF);
                mono.setGravity(Gravity.CENTER);
                mono.setBackground(monogram(t));
                art.addView(mono, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(34), dp(34));
            alp.leftMargin = dp(12);
            alp.rightMargin = dp(12);
            row.addView(art, alp);

            LinearLayout meta = column();
            TextView name = text(t.title, 14.5f, playing ? tfSemi : tfLight, Accent.current);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            TextView sub = text(t.artist, 11.5f, tfRegular, MUTED);
            sub.setSingleLine(true);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            meta.addView(name);
            meta.addView(sub);
            row.addView(meta);
            trackAccent = true;
            return row;
        }
    }

    // ------------------------------------------------------------------ seek bar

    /** A thin track with a green fill, dragged with a finger. */
    public static class SeekView extends View {
        public interface OnSeek { void onSeek(float p); }

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float progress = 0f;
        private int trackColor = 0xFF2A2A2A;
        private int fillColor = Accent.current;
        private int knobColor = Color.WHITE;
        private boolean showKnob = false;
        private final int trackH;
        private final int knobR;
        private OnSeek listener;

        public SeekView(Context c, int trackHeightDp, int knobRadiusDp) {
            super(c);
            float d = c.getResources().getDisplayMetrics().density;
            trackH = Math.max(1, Math.round(trackHeightDp * d));
            knobR = Math.round(knobRadiusDp * d * 0.5f);
            setPadding(0, Math.round(8 * d), 0, Math.round(8 * d));
        }

        public void setProgress(float p) {
            progress = Math.max(0f, Math.min(1f, p));
            invalidate();
        }

        public void setTrackColor(int c) { trackColor = c; }
        public void setFillColor(int c) { fillColor = c; invalidate(); }
        public void setKnobColor(int c) { knobColor = c; }
        public void setShowKnob(boolean b) { showKnob = b; }
        public void setOnSeek(OnSeek l) { listener = l; }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            int cy = h / 2;
            paint.setColor(trackColor);
            canvas.drawRoundRect(0, cy - trackH / 2f, w, cy + trackH / 2f, trackH / 2f, trackH / 2f, paint);
            float x = w * progress;
            paint.setColor(fillColor);
            canvas.drawRoundRect(0, cy - trackH / 2f, Math.max(trackH, x), cy + trackH / 2f,
                    trackH / 2f, trackH / 2f, paint);
            if (showKnob && knobR > 0) {
                paint.setColor(knobColor);
                canvas.drawCircle(x, cy, knobR, paint);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE
                    || action == MotionEvent.ACTION_UP) {
                float p = getWidth() == 0 ? 0 : Math.max(0f, Math.min(1f, e.getX() / getWidth()));
                if (action != MotionEvent.ACTION_UP) {
                    progress = p;
                    invalidate();
                }
                if (listener != null && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_MOVE)) {
                    if (action == MotionEvent.ACTION_UP) { listener.onSeek(p); }
                }
                return true;
            }
            return super.onTouchEvent(e);
        }
    }
}

package com.sjr.music;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * "New playlist": the library with a tick box on every track. Ticked tracks
 * make an XSPF playlist, in the order they were ticked, saved wherever the
 * user picks with the system file dialog. The saved file is handed back to
 * MainActivity, which opens it as the current playlist.
 */
public class PlaylistActivity extends Activity {

    /** Filled in by MainActivity before this activity starts. */
    static List<Track> source = new ArrayList<>();

    private static final int REQ_SAVE = 2001;

    private final LinkedHashSet<Integer> selected = new LinkedHashSet<>();
    private Typeface tfLight, tfRegular, tfSemi;
    private TextView countView, saveBtn;
    private EditText nameInput;
    private RowAdapter adapter;

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, float sp, Typeface tf, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTypeface(tf);
        t.setTextColor(color);
        return t;
    }

    private GradientDrawable round(int fill, float radiusDp, int stroke, int strokeWidthDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) { g.setStroke(dp(strokeWidthDp), stroke); }
        return g;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        tfLight = Typeface.createFromAsset(getAssets(), "fonts/comfortaa_light.ttf");
        tfRegular = Typeface.createFromAsset(getAssets(), "fonts/comfortaa_regular.ttf");
        tfSemi = Typeface.createFromAsset(getAssets(), "fonts/comfortaa_semibold.ttf");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF000000);

        // header
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(10), dp(12), dp(4));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_note);
        logo.setColorFilter(Color.WHITE);
        logo.setBackground(round(Accent.current, 9, 0, 0));
        logo.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(18), dp(18));
        llp.rightMargin = dp(8);
        bar.addView(logo, llp);
        bar.addView(text("new playlist", 13, tfRegular, Color.WHITE));
        root.addView(bar);

        // name
        nameInput = new EditText(this);
        nameInput.setBackground(round(0xFF1E1E1E, 2, 0, 0));
        nameInput.setHint("playlist name");
        nameInput.setHintTextColor(0xFFA0A0A0);
        nameInput.setTextColor(Color.WHITE);
        nameInput.setTextSize(14);
        nameInput.setTypeface(tfLight);
        nameInput.setSingleLine(true);
        nameInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        nameInput.setText("My Playlist");
        nameInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { }
        });
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.setMargins(dp(14), dp(6), dp(14), dp(6));
        root.addView(nameInput, nlp);

        countView = text("tap tracks to add them · 0 selected", 11, tfRegular, 0xFFA0A0A0);
        countView.setPadding(dp(14), dp(2), dp(14), dp(8));
        root.addView(countView);

        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(android.R.color.transparent);
        list.setVerticalScrollBarEnabled(false);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= source.size()) { return; }
                if (selected.contains(position)) { selected.remove(position); }
                else { selected.add(position); }
                adapter.notifyDataSetChanged();
                updateCount();
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // save bar
        LinearLayout bar2 = new LinearLayout(this);
        bar2.setOrientation(LinearLayout.HORIZONTAL);
        bar2.setGravity(Gravity.CENTER_VERTICAL);
        bar2.setPadding(dp(14), dp(8), dp(14), dp(12));
        bar2.setBackgroundColor(0xFF080808);
        saveBtn = text("save playlist (.xspf)…", 13, tfRegular, Color.WHITE);
        saveBtn.setBackground(round(Accent.current, 2, 0, 0));
        saveBtn.setPadding(dp(18), dp(10), dp(18), dp(10));
        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { save(); }
        });
        bar2.addView(saveBtn);
        root.addView(bar2);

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
        updateCount();
    }

    private void updateCount() {
        countView.setText("tap tracks to add them · " + selected.size() + " selected");
        saveBtn.setAlpha(selected.isEmpty() ? 0.4f : 1f);
    }

    private void save() {
        if (selected.isEmpty()) {
            countView.setText("pick at least one track first");
            return;
        }
        String name = nameInput.getText().toString().trim();
        if (name.isEmpty()) { name = "My Playlist"; }
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/xspf+xml");
        i.putExtra(Intent.EXTRA_TITLE, name.replace('/', '_') + ".xspf");
        try {
            startActivityForResult(i, REQ_SAVE);
        } catch (Exception e) {
            countView.setText("No file picker on this phone");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_SAVE) { return; }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) { return; }
        Uri uri = data.getData();
        try {
            String name = nameInput.getText().toString().trim();
            if (name.isEmpty()) { name = "My Playlist"; }
            List<Track> picked = new ArrayList<>();
            for (Integer idx : selected) {
                if (idx >= 0 && idx < source.size()) { picked.add(source.get(idx)); }
            }
            OutputStream out = getContentResolver().openOutputStream(uri);
            if (out == null) { countView.setText("Could not write the playlist"); return; }
            try {
                out.write(Xspf.build(name, picked).getBytes("UTF-8"));
            } finally {
                out.close();
            }
            setResult(RESULT_OK, new Intent().setData(uri));
            finish();
        } catch (Exception e) {
            countView.setText("Could not write the playlist");
        }
    }

    // ------------------------------------------------------------------ rows

    private View row(int idx) {
        Track t = source.get(idx);
        boolean on = selected.contains(idx);
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(14), dp(10), dp(14), dp(10));
        if (on) { r.setBackgroundColor(0x1F1DB954); }

        FrameLayout box = new FrameLayout(this);
        box.setBackground(on ? round(Accent.current, 4, 0, 0) : round(0x00000000, 4, 0xFF555555, 1));
        if (on) {
            ImageView tick = new ImageView(this);
            tick.setImageResource(R.drawable.ic_check);
            tick.setColorFilter(Color.WHITE);
            tick.setPadding(dp(4), dp(4), dp(4), dp(4));
            box.addView(tick, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(22), dp(22));
        blp.rightMargin = dp(12);
        r.addView(box, blp);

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
            TextView mono = text(t.title != null && !t.title.isEmpty()
                    ? t.title.trim().substring(0, 1).toUpperCase(Locale.ROOT) : "?", 14, tfSemi, 0xD9FFFFFF);
            mono.setGravity(Gravity.CENTER);
            mono.setBackgroundColor(0xFF2A2A2A);
            art.addView(mono, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(36), dp(36));
        alp.rightMargin = dp(12);
        r.addView(art, alp);

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(t.title, 14.5f, tfLight, Accent.current);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView sub = text(t.artist, 11.5f, tfRegular, 0xFFA0A0A0);
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        meta.addView(name);
        meta.addView(sub);
        r.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return r;
    }

    private class RowAdapter extends BaseAdapter {
        @Override public int getCount() { return source.size(); }
        @Override public Object getItem(int position) { return source.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View convertView, ViewGroup parent) {
            return row(position);
        }
    }
}

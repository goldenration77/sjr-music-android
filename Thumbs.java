package com.sjr.music;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;

/**
 * Cover art cache: one small JPEG per track in getCacheDir()/thumbs, keyed by a
 * SHA-1 of the file's uri, size and date. The full picture is decoded once,
 * scaled to 128 px and never kept in memory beyond a small LRU of bitmaps.
 */
public class Thumbs {

    public static final int PX = 128;
    private static final int KEEP = 500;

    private static File dir;
    private static LruCache<String, Bitmap> mem;

    public static void init(Context ctx) {
        dir = new File(ctx.getCacheDir(), "thumbs");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        mem = new LruCache<String, Bitmap>(96) {
            @Override protected int sizeOf(String key, Bitmap value) { return 1; }
        };
    }

    public static String key(String uri, long modified, long size) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest((uri + "|" + modified + "|" + size).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) { sb.append(String.format(Locale.ROOT, "%02x", b)); }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    public static File file(String key) {
        if (dir == null || key == null || !key.matches("[0-9a-f]{16,64}")) { return null; }
        return new File(dir, key + ".jpg");
    }

    public static boolean exists(String key) {
        File f = file(key);
        return f != null && f.isFile();
    }

    /** Stores a cover picture as a 128 px JPEG. Returns the key, or null. */
    public static String save(String key, byte[] image) {
        File out = file(key);
        if (out == null || image == null || image.length == 0) { return null; }
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(image, 0, image.length, bounds);
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= PX && bounds.outHeight / (sample * 2) >= PX) { sample *= 2; }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeByteArray(image, 0, image.length, opts);
            if (bmp == null) { return null; }
            int w = bmp.getWidth(), h = bmp.getHeight();
            float scale = Math.min(1f, PX / (float) Math.max(w, h));
            if (scale < 1f) {
                bmp = Bitmap.createScaledBitmap(bmp,
                        Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), true);
            }
            File tmp = new File(dir, key + ".tmp");
            FileOutputStream os = new FileOutputStream(tmp);
            try {
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, os);
            } finally {
                os.close();
                bmp.recycle();
            }
            if (!tmp.renameTo(out)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return null;
            }
            prune();
            return key;
        } catch (Exception e) {
            return null;
        }
    }

    public static Bitmap load(String key) {
        File f = file(key);
        if (f == null || !f.isFile()) { return null; }
        Bitmap cached = mem.get(key);
        if (cached != null) { return cached; }
        Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath());
        if (bmp != null) { mem.put(key, bmp); }
        return bmp;
    }

    private static void prune() {
        File[] files = dir.listFiles();
        if (files == null || files.length <= KEEP) { return; }
        Arrays.sort(files, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        int drop = files.length - KEEP + 100;
        for (int i = 0; i < drop && i < files.length; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }
}

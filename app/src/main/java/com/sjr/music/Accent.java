package com.sjr.music;

import android.graphics.Bitmap;
import android.graphics.Color;

/**
 * The Windows Phone accent colour: one colour that the whole UI is painted in,
 * picked by the user (or, in auto mode, taken from the cover art of the track
 * that is playing).
 */
public class Accent {

    /** The classic Metro accent palette, plus the app's own green first. */
    public static final int[] COLORS = {
            0xFF1DB954, // sjr green (the app's own)
            0xFFA4C400, // lime
            0xFF60A917, // green
            0xFF008A00, // emerald
            0xFF00ABA9, // teal
            0xFF1BA1E2, // cyan
            0xFF0050EF, // cobalt
            0xFF6A00FF, // indigo
            0xFFAA00FF, // violet
            0xFFF472D0, // pink
            0xFFD80073, // magenta
            0xFFA20025, // crimson
            0xFFE51400, // red
            0xFFFA6800, // orange
            0xFFF0A30A, // amber
            0xFFE3C800, // yellow
            0xFF825A2C, // brown
            0xFF6D8764, // olive
            0xFF647687, // taupe
            0xFF76608A, // mauve
            0xFFA0522D, // sienna
    };

    public static final String[] NAMES = {
            "green", "lime", "green", "emerald", "teal", "cyan", "cobalt", "indigo", "violet",
            "pink", "magenta", "crimson", "red", "orange", "amber", "yellow", "brown", "olive",
            "taupe", "mauve", "sienna"
    };

    /** The colour in use right now. */
    public static int current = COLORS[0];

    /** True when the accent follows the cover art. */
    public static boolean auto = false;

    /**
     * A readable accent out of a cover picture: the busiest colourful hue,
     * lifted so it stays bright on the black screen.
     */
    public static int fromBitmap(Bitmap bmp) {
        if (bmp == null) { return 0; }
        try {
            int size = 24;
            Bitmap small = Bitmap.createScaledBitmap(bmp, size, size, true);
            int[] px = new int[size * size];
            small.getPixels(px, 0, size, 0, 0, size, size);

            float[] weight = new float[12];
            float[] rSum = new float[12];
            float[] gSum = new float[12];
            float[] bSum = new float[12];
            float[] hsv = new float[3];
            for (int c : px) {
                Color.colorToHSV(c, hsv);
                if (hsv[2] < 0.18f || hsv[1] < 0.22f) { continue; }   // dark or grey
                int bucket = Math.min(11, (int) (hsv[0] / 30f));
                float w = hsv[1] * hsv[2];
                weight[bucket] += w;
                rSum[bucket] += Color.red(c) * w;
                gSum[bucket] += Color.green(c) * w;
                bSum[bucket] += Color.blue(c) * w;
            }
            int best = -1;
            float bestW = 0;
            for (int i = 0; i < 12; i++) {
                if (weight[i] > bestW) { bestW = weight[i]; best = i; }
            }
            if (best < 0 || bestW <= 0) { return 0; }
            int r = (int) (rSum[best] / bestW);
            int g = (int) (gSum[best] / bestW);
            int b = (int) (bSum[best] / bestW);
            Color.colorToHSV(Color.rgb(r, g, b), hsv);
            hsv[1] = Math.max(0.55f, Math.min(1f, hsv[1] * 1.15f));
            hsv[2] = Math.max(0.80f, Math.min(1f, hsv[2] * 1.25f));
            return Color.HSVToColor(hsv);
        } catch (Exception e) {
            return 0;
        }
    }
}

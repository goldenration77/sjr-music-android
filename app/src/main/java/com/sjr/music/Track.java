package com.sjr.music;

/** One audio file in the library. */
public class Track {
    public String uri;        // content:// uri of the document in the picked folder
    public String name;       // file name, e.g. "Artist - Title.mp3"
    public String title;
    public String artist;
    public String album;
    public long durationMs;   // 0 when unknown
    public long modified;     // last modified, millis
    public long size;
    public String thumbKey;   // SHA-1 of the cover in the thumbnail cache, null if none

    /** "Artist - Title" out of a file name, the same fallback the page uses. */
    public static String[] splitName(String fileName) {
        String stem = fileName.replaceFirst("\\.[^.]+$", "");
        int i = stem.indexOf(" - ");
        if (i > 0) {
            String a = stem.substring(0, i).trim();
            String t = stem.substring(i + 3).trim();
            if (!a.isEmpty() && !t.isEmpty()) { return new String[]{a, t}; }
        }
        return new String[]{"Unknown artist", stem.trim()};
    }
}

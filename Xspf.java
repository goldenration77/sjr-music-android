package com.sjr.music;

import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * XSPF (XML Shareable Playlist Format) reading and writing.
 *
 * A playlist is a list of tracks with a location, title, creator, album and
 * duration. On the way in only the location matters (the rest is a fallback
 * when the file itself has no tags); on the way out every track is written
 * with a file:// location built from the folder the track lives in.
 */
public class Xspf {

    public static class Entry {
        public String location;
        public String title;
        public String creator;
        public String album;
        public String image;
        public long durationMs;
    }

    public static class Playlist {
        public String title = "";
        public final List<Entry> entries = new ArrayList<>();
    }

    private static String local(String name) {
        if (name == null) { return ""; }
        int i = name.indexOf(':');
        return i >= 0 ? name.substring(i + 1) : name;
    }

    private static String text(XmlPullParser p) throws Exception {
        String t = p.nextText();
        return t == null ? "" : t.trim();
    }

    public static Playlist parse(InputStream in) throws Exception {
        Playlist out = new Playlist();
        XmlPullParser p = Xml.newPullParser();
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        p.setInput(in, "UTF-8");
        int event = p.getEventType();
        Entry cur = null;
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                String tag = local(p.getName());
                if ("track".equals(tag)) {
                    cur = new Entry();
                } else if (cur != null) {
                    if ("location".equals(tag)) {
                        String v = text(p);
                        if (cur.location == null && !v.isEmpty()) { cur.location = v; }
                    } else if ("title".equals(tag)) {
                        cur.title = text(p);
                    } else if ("creator".equals(tag)) {
                        cur.creator = text(p);
                    } else if ("album".equals(tag)) {
                        cur.album = text(p);
                    } else if ("image".equals(tag)) {
                        if (cur.image == null) { cur.image = text(p); }
                    } else if ("duration".equals(tag)) {
                        try { cur.durationMs = Long.parseLong(text(p)); } catch (Exception ignored) { }
                    }
                } else if ("title".equals(tag)) {
                    out.title = text(p);
                }
            } else if (event == XmlPullParser.END_TAG) {
                if ("track".equals(local(p.getName())) && cur != null) {
                    out.entries.add(cur);
                    cur = null;
                }
            }
            event = p.next();
        }
        return out;
    }

    /** The file name a location points at, URL-decoded; "" when there is none. */
    public static String fileNameOf(String location) {
        if (location == null) { return ""; }
        String s = location.trim();
        if (s.isEmpty()) { return ""; }
        try {
            Uri u = Uri.parse(s);
            String last = u.getLastPathSegment();
            if (last != null && !last.isEmpty()) { return last; }
        } catch (Exception ignored) { }
        int slash = s.lastIndexOf('/');
        return slash >= 0 ? s.substring(slash + 1) : s;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }

    /** file:///storage/emulated/0/... for a document in the primary storage, else null. */
    public static String fileUriFor(String docUri) {
        try {
            String id = DocumentsContract.getDocumentId(Uri.parse(docUri));
            int colon = id.indexOf(':');
            if (colon < 0) { return null; }
            String volume = id.substring(0, colon);
            String path = id.substring(colon + 1);
            if (!"primary".equalsIgnoreCase(volume)) { return null; }
            StringBuilder sb = new StringBuilder("file:///storage/emulated/0");
            for (String seg : path.split("/")) {
                if (seg.isEmpty()) { continue; }
                sb.append('/').append(enc(seg));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static String esc(String s) {
        if (s == null) { return ""; }
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&apos;"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Writes the tracks as an XSPF playlist. */
    public static String build(String title, List<Track> tracks) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<playlist version=\"1\" xmlns=\"http://xspf.org/ns/0/\">\n");
        sb.append("  <title>").append(esc(title == null ? "SJR Music" : title)).append("</title>\n");
        sb.append("  <trackList>\n");
        for (Track t : tracks) {
            String loc = fileUriFor(t.uri);
            if (loc == null) { loc = enc(t.name); }
            sb.append("    <track>\n");
            sb.append("      <location>").append(esc(loc)).append("</location>\n");
            if (t.title != null && !t.title.isEmpty()) {
                sb.append("      <title>").append(esc(t.title)).append("</title>\n");
            }
            if (t.artist != null && !t.artist.isEmpty()) {
                sb.append("      <creator>").append(esc(t.artist)).append("</creator>\n");
            }
            if (t.album != null && !t.album.isEmpty()) {
                sb.append("      <album>").append(esc(t.album)).append("</album>\n");
            }
            if (t.durationMs > 0) {
                sb.append("      <duration>").append(t.durationMs).append("</duration>\n");
            }
            sb.append("    </track>\n");
        }
        sb.append("  </trackList>\n");
        sb.append("</playlist>\n");
        return sb.toString();
    }

    /** Case-insensitive match of a playlist entry to a library track, by file name. */
    public static Track match(Entry e, List<Track> library) {
        String want = fileNameOf(e.location);
        if (want.isEmpty() && e.title != null) {
            want = e.title.toLowerCase(Locale.ROOT);
        }
        if (want.isEmpty()) { return null; }
        String w = want.toLowerCase(Locale.ROOT);
        for (Track t : library) {
            if (t.name != null && t.name.toLowerCase(Locale.ROOT).equals(w)) { return t; }
        }
        for (Track t : library) {
            if (t.name != null && t.name.toLowerCase(Locale.ROOT).equals(w + ".mp3")) { return t; }
        }
        return null;
    }
}

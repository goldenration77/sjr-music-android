package com.sjr.music;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Walks a folder the user picked (a SAF tree) and turns it into a list of
 * tracks: names, tags, cover thumbnails and durations.
 */
public class Library {

    private static final Pattern AUDIO =
            Pattern.compile("\\.(mp3|wav|ogg|oga|m4a|aac|flac|opus)$", Pattern.CASE_INSENSITIVE);

    public interface Listener {
        void onProgress(int done, int total, String name);
    }

    public static class Result {
        public String folderName = "";
        public List<Track> tracks = new ArrayList<>();
        public String error;
    }

    public static String folderName(Context ctx, Uri tree) {
        String name = null;
        Cursor c = null;
        try {
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            c = ctx.getContentResolver().query(doc,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) { name = c.getString(0); }
        } catch (Exception ignored) {
        } finally {
            if (c != null) { c.close(); }
        }
        if (name == null || name.isEmpty()) {
            String seg = tree.getLastPathSegment();
            name = seg == null ? "folder" : seg.substring(seg.lastIndexOf(':') + 1);
        }
        return name.isEmpty() ? "folder" : name;
    }

    public static Result scan(Context ctx, Uri tree, Listener listener) {
        Result result = new Result();
        result.folderName = folderName(ctx, tree);
        try {
            walk(ctx, tree, DocumentsContract.getTreeDocumentId(tree), 0, result.tracks);
        } catch (Exception e) {
            result.error = String.valueOf(e.getMessage());
            return result;
        }

        ContentResolver cr = ctx.getContentResolver();
        int total = result.tracks.size();
        for (int i = 0; i < total; i++) {
            Track t = result.tracks.get(i);
            if (listener != null) { listener.onProgress(i + 1, total, t.name); }
            readTags(ctx, cr, t);
        }
        return result;
    }

    private static void readTags(Context ctx, ContentResolver cr, Track t) {
        Uri uri = Uri.parse(t.uri);
        TagReader.Source src = null;
        try {
            src = new TagReader.DocSource(cr, uri);
            Tags tags = TagReader.read(src, t.name);
            t.title = tags.title;
            t.artist = tags.artist;
            t.album = tags.album;
            if (tags.cover != null && tags.cover.length > 0) {
                String key = Thumbs.key(t.uri, t.modified, t.size);
                if (key != null) {
                    if (!Thumbs.exists(key)) { Thumbs.save(key, tags.cover); }
                    if (Thumbs.exists(key)) { t.thumbKey = key; }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (src != null) { src.close(); }
        }
        String[] parts = Track.splitName(t.name);
        if (t.title == null || t.title.isEmpty()) { t.title = parts[1]; }
        if (t.artist == null || t.artist.isEmpty()) { t.artist = parts[0]; }
        if (t.album == null) { t.album = ""; }

        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(ctx, uri);
            String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null) { t.durationMs = Long.parseLong(d); }
        } catch (Exception ignored) {
        } finally {
            try { mmr.release(); } catch (Exception ignored) { }
        }
    }

    private static void walk(Context ctx, Uri tree, String docId, int depth, List<Track> out) {
        if (depth > 4) { return; }
        Cursor c = null;
        try {
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
            String[] cols = {
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
            };
            c = ctx.getContentResolver().query(children, cols, null, null, null);
            while (c != null && c.moveToNext()) {
                String id = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    walk(ctx, tree, id, depth + 1, out);
                    continue;
                }
                if (name == null || !AUDIO.matcher(name).find()) { continue; }
                Track t = new Track();
                t.uri = DocumentsContract.buildDocumentUriUsingTree(tree, id).toString();
                t.name = name;
                t.size = c.isNull(3) ? 0 : c.getLong(3);
                t.modified = c.isNull(4) ? 0 : c.getLong(4);
                out.add(t);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) { c.close(); }
        }
    }
}

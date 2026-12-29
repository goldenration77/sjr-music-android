package com.sjr.music;

import android.content.ContentResolver;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Reads title, artist, album and cover art straight out of the file, for the
 * same three formats the web player handled: MP3 (ID3v1 / ID3v2), FLAC and
 * Ogg Vorbis / Opus. Nothing is decoded here - only the tag bytes are read.
 */
public class TagReader {

    /** Random access to one file. */
    public interface Source {
        long size();
        byte[] read(long start, long length) throws IOException;
        void close();
    }

    /** A content:// document opened through the resolver. */
    public static class DocSource implements Source {
        private final InputStream in;
        private final FileChannel ch;
        private final long size;

        public DocSource(ContentResolver cr, Uri uri) throws IOException {
            ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r");
            if (pfd == null) { throw new IOException("cannot open " + uri); }
            this.in = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
            this.ch = ((java.io.FileInputStream) in).getChannel();
            long n = pfd.getStatSize();
            this.size = n > 0 ? n : ch.size();
        }

        @Override public long size() { return size; }

        @Override public byte[] read(long start, long length) throws IOException {
            if (length <= 0 || start >= size) { return new byte[0]; }
            int want = (int) Math.min(length, Math.min(size - start, 16L * 1024 * 1024));
            ByteBuffer buf = ByteBuffer.allocate(want);
            ch.position(start);
            while (buf.hasRemaining()) {
                int n = ch.read(buf);
                if (n < 0) { break; }
            }
            if (buf.position() == want) { return buf.array(); }
            byte[] out = new byte[buf.position()];
            System.arraycopy(buf.array(), 0, out, 0, out.length);
            return out;
        }

        @Override public void close() {
            try { in.close(); } catch (IOException ignored) { }
        }
    }

    public static Tags read(Source src, String fileName) {
        Tags tags = new Tags();
        String lower = fileName.toLowerCase(Locale.ROOT);
        try {
            if (lower.endsWith(".mp3")) { readId3(src, tags); }
            else if (lower.endsWith(".flac")) { readFlac(src, tags); }
            else if (lower.endsWith(".ogg") || lower.endsWith(".oga") || lower.endsWith(".opus")) {
                readOgg(src, tags);
            } else if (lower.endsWith(".m4a") || lower.endsWith(".m4b") || lower.endsWith(".mp4")) {
                readMp4(src, tags);
            }
        } catch (Exception e) {
            // a broken tag never stops the track from playing
        }
        return tags;
    }

    // ------------------------------------------------------------------ MP3

    private static int synchsafe(byte[] b, int o) {
        return ((b[o] & 0x7F) << 21) | ((b[o + 1] & 0x7F) << 14) | ((b[o + 2] & 0x7F) << 7) | (b[o + 3] & 0x7F);
    }

    private static int be32(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static String decodeText(int encoding, byte[] b, int from, int to) {
        int len = Math.max(0, to - from);
        if (len == 0) { return ""; }
        Charset cs;
        int start = from;
        if (encoding == 1) {
            boolean be = len >= 2 && (b[from] & 0xFF) == 0xFE && (b[from + 1] & 0xFF) == 0xFF;
            boolean bomLe = len >= 2 && (b[from] & 0xFF) == 0xFF && (b[from + 1] & 0xFF) == 0xFE;
            cs = be ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE;
            if (be || bomLe) { start += 2; }
        } else if (encoding == 2) {
            cs = StandardCharsets.UTF_16BE;
        } else if (encoding == 3) {
            cs = StandardCharsets.UTF_8;
        } else {
            cs = StandardCharsets.ISO_8859_1;
        }
        String s = new String(b, start, Math.max(0, to - start), cs);
        int nul = s.indexOf('\0');
        if (nul >= 0) { s = s.substring(0, nul); }
        return s.trim();
    }

    private static void readId3(Source src, Tags tags) throws IOException {
        byte[] head = src.read(0, 10);
        if (head.length >= 10 && head[0] == 'I' && head[1] == 'D' && head[2] == '3') {
            int version = head[3] & 0xFF;
            int size = synchsafe(head, 6);
            if ((version == 3 || version == 4) && size > 0 && size < 32 * 1024 * 1024) {
                byte[] body = src.read(10, size);
                int pos = 0;
                while (pos + 10 <= body.length) {
                    String id = new String(body, pos, 4, StandardCharsets.ISO_8859_1);
                    if (id.trim().isEmpty() || body[pos] == 0) { break; }
                    int fsize = version == 4 ? synchsafe(body, pos + 4) : be32(body, pos + 4);
                    if (fsize <= 0) { break; }
                    int from = pos + 10;
                    int to = Math.min(body.length, from + fsize);
                    if ("TIT2".equals(id) && tags.title == null && to > from) {
                        tags.title = emptyToNull(decodeText(body[from] & 0xFF, body, from + 1, to));
                    } else if ("TPE1".equals(id) && tags.artist == null && to > from) {
                        tags.artist = emptyToNull(decodeText(body[from] & 0xFF, body, from + 1, to));
                    } else if ("TALB".equals(id) && tags.album == null && to > from) {
                        tags.album = emptyToNull(decodeText(body[from] & 0xFF, body, from + 1, to));
                    } else if ("APIC".equals(id) && tags.cover == null) {
                        parseApic(body, from, to, tags);
                    }
                    pos = from + fsize;
                }
            }
        }
        if (tags.title == null && tags.artist == null && src.size() >= 128) {
            byte[] tail = src.read(src.size() - 128, 128);
            if (tail.length >= 128 && tail[0] == 'T' && tail[1] == 'A' && tail[2] == 'G') {
                tags.title = emptyToNull(decodeText(0, tail, 3, 33));
                tags.artist = emptyToNull(decodeText(0, tail, 33, 63));
                tags.album = emptyToNull(decodeText(0, tail, 63, 93));
            }
        }
    }

    private static String emptyToNull(String s) {
        return (s == null || s.isEmpty()) ? null : s;
    }

    private static void parseApic(byte[] b, int from, int to, Tags tags) {
        if (to - from < 4) { return; }
        int enc = b[from] & 0xFF;
        int pos = from + 1;
        int cut = indexOfZero(b, pos, to);
        if (cut < 0) { return; }
        String mime = decodeText(0, b, pos, cut);
        pos = cut + 1;
        if (pos >= to) { return; }
        pos += 1; // picture type
        if (enc == 1 || enc == 2) {
            while (pos + 1 < to) {
                if (b[pos] == 0 && b[pos + 1] == 0) { pos += 2; break; }
                pos += 2;
            }
        } else {
            cut = indexOfZero(b, pos, to);
            if (cut < 0) { return; }
            pos = cut + 1;
        }
        if (pos >= to) { return; }
        tags.cover = slice(b, pos, to);
        tags.coverMime = mime == null || mime.isEmpty() ? "image/jpeg" : mime;
    }

    private static int indexOfZero(byte[] b, int from, int to) {
        for (int i = from; i < to; i++) { if (b[i] == 0) { return i; } }
        return -1;
    }

    private static byte[] slice(byte[] b, int from, int to) {
        byte[] out = new byte[Math.max(0, to - from)];
        System.arraycopy(b, from, out, 0, out.length);
        return out;
    }

    // ------------------------------------------------------------------ M4A (MP4)

    private static long u64be(byte[] b, int o) {
        return ((long) (b[o] & 0xFF) << 56) | ((long) (b[o + 1] & 0xFF) << 48)
                | ((long) (b[o + 2] & 0xFF) << 40) | ((long) (b[o + 3] & 0xFF) << 32)
                | ((long) (b[o + 4] & 0xFF) << 24) | ((long) (b[o + 5] & 0xFF) << 16)
                | ((long) (b[o + 6] & 0xFF) << 8) | (b[o + 7] & 0xFF);
    }

    private static String fourcc(byte[] b, int o) {
        return new String(b, o, 4, StandardCharsets.ISO_8859_1);
    }

    /** M4A is an MP4 container: walk to moov -> udta -> meta -> ilst. */
    private static void readMp4(Source src, Tags tags) throws IOException {
        long pos = 0;
        long size = src.size();
        while (pos + 8 <= size) {
            byte[] h = src.read(pos, 8);
            if (h.length < 8) { break; }
            long boxSize = u32be(h, 0);
            String type = fourcc(h, 4);
            int header = 8;
            if (boxSize == 1) {
                byte[] ext = src.read(pos + 8, 8);
                if (ext.length < 8) { break; }
                boxSize = u64be(ext, 0);
                header = 16;
            } else if (boxSize == 0) {
                boxSize = size - pos;
            }
            if (boxSize < header) { break; }
            if ("moov".equals(type)) {
                long len = Math.min(boxSize - header, 16L * 1024 * 1024);
                byte[] moov = src.read(pos + header, len);
                parseMoov(moov, tags);
                return;
            }
            pos += boxSize;
        }
    }

    private static void parseMoov(byte[] b, Tags tags) {
        int pos = 0;
        while (pos + 8 <= b.length) {
            long size = u32be(b, pos);
            String type = fourcc(b, pos + 4);
            int header = 8;
            if (size == 1) {
                if (pos + 16 > b.length) { break; }
                size = u64be(b, pos + 8);
                header = 16;
            }
            if (size < header || pos + size > b.length) { break; }
            int from = pos + header;
            int to = (int) (pos + size);
            if ("udta".equals(type) || "trak".equals(type)) {
                findBox(b, from, to, "meta", tags);
            } else if ("meta".equals(type)) {
                parseMeta(b, from, to, tags);
            }
            pos = to;
        }
    }

    /** Finds a child box by name and hands it to parseMeta. */
    private static void findBox(byte[] b, int from, int to, String want, Tags tags) {
        int pos = from;
        while (pos + 8 <= to) {
            long size = u32be(b, pos);
            String type = fourcc(b, pos + 4);
            if (size < 8 || pos + size > to) { break; }
            if (want.equals(type)) { parseMeta(b, pos + 8, (int) (pos + size), tags); }
            pos += size;
        }
    }

    private static void parseMeta(byte[] b, int from, int to, Tags tags) {
        int pos = from + 4;   // version + flags
        while (pos + 8 <= to) {
            long size = u32be(b, pos);
            String type = fourcc(b, pos + 4);
            if (size < 8 || pos + size > to) { break; }
            if ("ilst".equals(type)) { parseIlst(b, pos + 8, (int) (pos + size), tags); }
            pos += size;
        }
    }

    private static void parseIlst(byte[] b, int from, int to, Tags tags) {
        int pos = from;
        while (pos + 8 <= to) {
            long size = u32be(b, pos);
            if (size < 8 || pos + size > to) { break; }
            String name = fourcc(b, pos + 4);
            int p = pos + 8;
            int end = (int) (pos + size);
            while (p + 8 <= end) {
                long dsize = u32be(b, p);
                String dtype = fourcc(b, p + 4);
                if (dsize < 8 || p + dsize > end) { break; }
                if ("data".equals(dtype) && dsize > 16) {
                    int kind = (int) (u32be(b, p + 8) & 0xFFFFFF);
                    int a = p + 16;
                    int z = (int) (p + dsize);
                    if ("\u00A9nam".equals(name)) {
                        tags.title = decodeUtf8(b, a, z);
                    } else if ("\u00A9ART".equals(name)) {
                        tags.artist = decodeUtf8(b, a, z);
                    } else if ("\u00A9alb".equals(name)) {
                        tags.album = decodeUtf8(b, a, z);
                    } else if ("covr".equals(name) && tags.cover == null) {
                        tags.cover = slice(b, a, z);
                        tags.coverMime = kind == 14 ? "image/png" : "image/jpeg";
                    }
                }
                p += dsize;
            }
            pos = end;
        }
    }

    private static String decodeUtf8(byte[] b, int from, int to) {
        String s = new String(b, from, Math.max(0, to - from), StandardCharsets.UTF_8);
        int nul = s.indexOf('\0');
        if (nul >= 0) { s = s.substring(0, nul); }
        s = s.trim();
        return s.isEmpty() ? null : s;
    }

    // ------------------------------------------------------------------ FLAC

    private static void readFlac(Source src, Tags tags) throws IOException {
        byte[] magic = src.read(0, 4);
        if (magic.length < 4 || magic[0] != 'f' || magic[1] != 'L' || magic[2] != 'a' || magic[3] != 'C') { return; }
        long pos = 4;
        for (int guard = 0; guard < 64; guard++) {
            byte[] hdr = src.read(pos, 4);
            if (hdr.length < 4) { break; }
            boolean last = (hdr[0] & 0x80) != 0;
            int type = hdr[0] & 0x7F;
            int len = ((hdr[1] & 0xFF) << 16) | ((hdr[2] & 0xFF) << 8) | (hdr[3] & 0xFF);
            byte[] block = src.read(pos + 4, len);
            pos += 4 + len;
            if (type == 4) {
                Map<String, String> c = parseVorbisComments(block);
                if (c.containsKey("TITLE")) { tags.title = c.get("TITLE"); }
                if (c.containsKey("ARTIST")) { tags.artist = c.get("ARTIST"); }
                if (c.containsKey("ALBUM")) { tags.album = c.get("ALBUM"); }
            } else if (type == 6 && tags.cover == null) {
                parseFlacPicture(block, tags);
            }
            if (last) { break; }
        }
    }

    private static int u32le(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }

    private static long u32be(byte[] b, int o) {
        return ((long) (b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static Map<String, String> parseVorbisComments(byte[] data) {
        Map<String, String> out = new HashMap<>();
        try {
            int pos = 0;
            int vendorLen = u32le(data, pos);
            pos += 4 + vendorLen;
            int count = u32le(data, pos);
            pos += 4;
            for (int i = 0; i < count && pos + 4 <= data.length; i++) {
                int len = u32le(data, pos);
                pos += 4;
                if (len < 0 || pos + len > data.length) { break; }
                String item = new String(data, pos, len, StandardCharsets.UTF_8);
                pos += len;
                int eq = item.indexOf('=');
                if (eq > 0) {
                    String key = item.substring(0, eq).toUpperCase(Locale.ROOT);
                    if (!out.containsKey(key)) { out.put(key, item.substring(eq + 1).trim()); }
                }
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static void parseFlacPicture(byte[] block, Tags tags) {
        try {
            int pos = 4; // picture type
            int mimeLen = (int) u32be(block, pos); pos += 4;
            String mime = new String(block, pos, mimeLen, StandardCharsets.ISO_8859_1);
            pos += mimeLen;
            int descLen = (int) u32be(block, pos);
            pos += 4 + descLen + 16;
            int dataLen = (int) u32be(block, pos);
            pos += 4;
            if (dataLen <= 0 || pos + dataLen > block.length) { return; }
            tags.cover = slice(block, pos, pos + dataLen);
            tags.coverMime = mime == null || mime.isEmpty() ? "image/jpeg" : mime;
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------ Ogg / Opus

    private static void readOgg(Source src, Tags tags) throws IOException {
        long total = Math.min(src.size(), 4L * 1024 * 1024);
        byte[] data = src.read(0, total);
        java.io.ByteArrayOutputStream packets = new java.io.ByteArrayOutputStream();
        java.util.List<byte[]> list = new java.util.ArrayList<>();
        java.io.ByteArrayOutputStream pieces = new java.io.ByteArrayOutputStream();
        int pos = 0;
        while (pos + 27 <= data.length && list.size() < 4) {
            if (!(data[pos] == 'O' && data[pos + 1] == 'g' && data[pos + 2] == 'g' && data[pos + 3] == 'S')) { break; }
            int segments = data[pos + 26] & 0xFF;
            if (pos + 27 + segments > data.length) { break; }
            int bodyLen = 0;
            for (int s = 0; s < segments; s++) { bodyLen += data[pos + 27 + s] & 0xFF; }
            int start = pos + 27 + segments;
            int off = start;
            for (int s2 = 0; s2 < segments; s2++) {
                int seg = data[pos + 27 + s2] & 0xFF;
                if (off + seg <= data.length) { pieces.write(data, off, seg); }
                off += seg;
                if (seg < 255) {
                    list.add(pieces.toByteArray());
                    pieces.reset();
                }
            }
            pos = start + bodyLen;
        }
        for (byte[] pk : list) {
            String tag = new String(pk, 0, Math.min(8, pk.length), StandardCharsets.ISO_8859_1);
            int from = -1;
            if (tag.length() >= 7 && tag.substring(0, 7).equals("\u0003vorbis")) { from = 7; }
            else if (tag.startsWith("OpusTags")) { from = 8; }
            if (from < 0) { continue; }
            byte[] rest = slice(pk, from, pk.length);
            Map<String, String> c = parseVorbisComments(rest);
            if (c.containsKey("TITLE")) { tags.title = c.get("TITLE"); }
            if (c.containsKey("ARTIST")) { tags.artist = c.get("ARTIST"); }
            if (c.containsKey("ALBUM")) { tags.album = c.get("ALBUM"); }
            String pic = c.get("METADATA_BLOCK_PICTURE");
            if (pic != null) {
                try {
                    byte[] bin = Base64.getDecoder().decode(pic);
                    parseFlacPicture(bin, tags);
                } catch (Exception ignored) { }
            }
            break;
        }
        packets.close();
    }
}

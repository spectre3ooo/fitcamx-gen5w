package fitcamx.app;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;

/**
 * Cheap codec check for MP4 clips whose moov sits at the end of the file (the dashcam
 * writes ftyp, mdat, then moov). Reads the first 64 KB to walk the top-level boxes up to
 * the moov offset, then the first 256 KB of moov, and reports the video sample entry
 * (avc1/avc3 = H.264, hvc1/hev1 = H.265) with its width and height.
 *
 * Over the camera's HTTP server this is two Range requests (it answers 206). KitKat's
 * MediaExtractor reports 1440p avc1 as video/notsupported, so it can't be used here.
 * Plain Java (no Android APIs) for the desktop JVM checks.
 */
public final class Mp4Probe {
    private Mp4Probe() {}

    public enum VideoCodec { H264, HEVC, OTHER, UNKNOWN }

    public static final class Result {
        public final VideoCodec codec;
        public final String fourcc;
        public final int width;
        public final int height;

        public Result(VideoCodec codec, String fourcc, int width, int height) {
            this.codec = codec;
            this.fourcc = fourcc;
            this.width = width;
            this.height = height;
        }

        @Override
        public String toString() {
            return codec + (fourcc != null ? " (" + fourcc + " " + width + "x" + height + ")" : "");
        }
    }

    public static final Result UNKNOWN = new Result(VideoCodec.UNKNOWN, null, 0, 0);

    /** Reads up to {@code length} bytes at {@code offset}; may return fewer at end of file. */
    public interface RangeReader {
        byte[] read(long offset, int length) throws Exception;
    }

    static final int HEAD_BYTES = 64 * 1024;
    static final int MOOV_BYTES = 256 * 1024;

    private static long u32(byte[] b, int o) {
        return ((long) (b[o] & 0xff) << 24) | ((b[o + 1] & 0xff) << 16) | ((b[o + 2] & 0xff) << 8) | (b[o + 3] & 0xff);
    }

    private static long u64(byte[] b, int o) {
        return (u32(b, o) << 32) | u32(b, o + 4);
    }

    private static String fourcc(byte[] b, int o) {
        char[] c = new char[4];
        for (int i = 0; i < 4; i++) c[i] = (char) (b[o + i] & 0xff);
        return new String(c);
    }

    /**
     * Walks top-level boxes in the first bytes of a file: returns the offset of moov if it
     * starts inside {@code head}, otherwise the offset of the first box starting beyond
     * {@code head} (where moov follows mdat). -1 for a malformed or open-ended box.
     */
    public static long findMoovOffset(byte[] head) {
        if (head == null) return -1;
        long o = 0;
        while (o + 8 <= head.length) {
            int io = (int) o;
            long size = u32(head, io);
            String type = fourcc(head, io + 4);
            if (type.equals("moov")) return o;
            if (size == 1) {
                if (io + 16 > head.length) return -1;
                size = u64(head, io + 8);
            } else if (size == 0) {
                return -1;   // box runs to end of file: no moov after it
            }
            if (size < 8) return -1;
            o += size;
        }
        return o;
    }

    /** First video sample entry in an stsd found in {@code buf} (a moov, possibly truncated). */
    public static Result findVideoSampleEntry(byte[] buf) {
        if (buf == null) return UNKNOWN;
        Result other = null;
        for (int i = 4; i + 48 <= buf.length; i++) {
            if (buf[i] != 's' || buf[i + 1] != 't' || buf[i + 2] != 's' || buf[i + 3] != 'd') continue;
            // box: size(4) 'stsd'(4) version/flags(4) entry_count(4); entry: size(4) fourcc(4) ...
            String fc = fourcc(buf, i + 16);
            int entry = i + 12;
            int w = ((buf[entry + 32] & 0xff) << 8) | (buf[entry + 33] & 0xff);
            int h = ((buf[entry + 34] & 0xff) << 8) | (buf[entry + 35] & 0xff);
            if (fc.equals("avc1") || fc.equals("avc3")) return new Result(VideoCodec.H264, fc, w, h);
            if (fc.equals("hvc1") || fc.equals("hev1")) return new Result(VideoCodec.HEVC, fc, w, h);
            if (other == null && (fc.equals("mp4v") || fc.equals("jpeg") || fc.equals("mjpa") || fc.equals("s263"))) {
                other = new Result(VideoCodec.OTHER, fc, w, h);
            }
        }
        return other != null ? other : UNKNOWN;
    }

    /** Head, then moov (skipping up to three non-moov boxes after mdat). Never throws. */
    public static Result probe(RangeReader reader) {
        try {
            byte[] head = reader.read(0, HEAD_BYTES);
            long off = findMoovOffset(head);
            if (off < 0) return UNKNOWN;
            for (int hop = 0; hop < 4; hop++) {
                if (off + 8 <= head.length) {
                    // moov starts inside the head (fast-start file)
                    byte[] moov = reader.read(off, MOOV_BYTES);
                    return findVideoSampleEntry(moov);
                }
                byte[] box = reader.read(off, MOOV_BYTES);
                if (box == null || box.length < 8) return UNKNOWN;
                String type = fourcc(box, 4);
                if (type.equals("moov")) return findVideoSampleEntry(box);
                long size = u32(box, 0);
                if (size == 1 && box.length >= 16) size = u64(box, 8);
                if (size < 8) return UNKNOWN;
                off += size;
            }
        } catch (Exception ignored) {}
        return UNKNOWN;
    }

    /** True for a front clip LibVLC can decode at full rate: H.264 up to 2560x1600 (1440p class). */
    public static boolean isFullRateH264(Result r) {
        return r != null && r.codec == VideoCodec.H264 && r.width > 0 && r.height > 0
                && (long) r.width * r.height <= 2560L * 1600L;
    }

    // ------------------------------------------------------------------ readers

    public static RangeReader forSource(final String source) {
        if (source.startsWith("http://")) {
            return new RangeReader() {
                @Override
                public byte[] read(long offset, int length) throws Exception {
                    return httpRange(source, offset, length, 4000);
                }
            };
        }
        final String path = source.startsWith("file://") ? source.substring(7) : source;
        return new RangeReader() {
            @Override
            public byte[] read(long offset, int length) throws Exception {
                RandomAccessFile f = new RandomAccessFile(path, "r");
                try {
                    long avail = Math.max(0, f.length() - offset);
                    byte[] b = new byte[(int) Math.min(length, avail)];
                    f.seek(offset);
                    f.readFully(b);
                    return b;
                } finally {
                    f.close();
                }
            }
        };
    }

    /** HTTP/1.0 Range GET over a raw socket; accepts 206, or 200 for offset 0 (reads only {@code length}). */
    public static byte[] httpRange(String url, long offset, int length, int timeoutMs) throws Exception {
        URL u = new URL(url);
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(InetAddress.getByName(u.getHost()), u.getPort() > 0 ? u.getPort() : 80), timeoutMs);
            s.setSoTimeout(timeoutMs);
            OutputStream out = s.getOutputStream();
            String path = u.getFile().isEmpty() ? "/" : u.getFile();
            out.write(("GET " + path + " HTTP/1.0\r\nHost: " + u.getHost() + "\r\nRange: bytes=" + offset + "-" + (offset + length - 1)
                    + "\r\nConnection: close\r\n\r\n").getBytes("ISO-8859-1"));
            out.flush();
            InputStream in = s.getInputStream();
            // headers
            StringBuilder hdr = new StringBuilder();
            int state = 0, c;
            while (state < 4 && (c = in.read()) >= 0) {
                hdr.append((char) c);
                if (c == '\r') state = (state == 0 || state == 2) ? state + 1 : 1;
                else if (c == '\n') state = (state == 1 || state == 3) ? state + 1 : 0;
                else state = 0;
                if (hdr.length() > 16384) throw new Exception("header too long");
            }
            String status = hdr.toString().split("\r\n")[0];
            String[] sp = status.split(" ");
            String code = sp.length > 1 ? sp[1] : "";
            if (!code.equals("206") && !(code.equals("200") && offset == 0)) throw new Exception("range not served: " + status);
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while (body.size() < length && (n = in.read(buf, 0, Math.min(buf.length, length - body.size()))) > 0) {
                body.write(buf, 0, n);
            }
            return body.toByteArray();
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }
}

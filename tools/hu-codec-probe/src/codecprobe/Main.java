package codecprobe;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.ByteBuffer;

/**
 * Head-unit decoder probe (run as root via app_process):
 *   list     <dir url>                 print the camera's HTML directory listing (file names)
 *   fetch    <url> <file> [maxMB]       download (raw-socket HTTP/1.0; okhttp is unusable here)
 *   codecs                              list video decoders and their colour formats
 *   decode   <file> <codec|auto> [n]    decode n video frames to ByteBuffers, report fps / errors
 */
public class Main {
    static void p(String s) { System.out.println(s); System.out.flush(); }
    static int levelOverride = -1;
    static int spsPatched = 0;

    /** Rewrites level_idc in every H.264 SPS (Annex-B, NAL type 7) in [off, off+len). */
    static void patchSps(ByteBuffer b, int off, int len) {
        if (levelOverride < 0) return;
        for (int i = off; i + 7 < off + len; i++) {
            if (b.get(i) == 0 && b.get(i + 1) == 0 && b.get(i + 2) == 1 && (b.get(i + 3) & 0x1f) == 7) {
                int old = b.get(i + 6) & 0xff;
                if (old != levelOverride) { b.put(i + 6, (byte) levelOverride); spsPatched++; if (spsPatched <= 2) p("  SPS level " + old + " -> " + levelOverride); }
            }
        }
    }

    public static void main(String[] a) throws Exception {
        int rc = 0;
        try {
            if (a[0].equals("list")) list(a[1]);
            else if (a[0].equals("fetch")) fetch(a[1], a[2], a.length > 3 ? Long.parseLong(a[3]) : -1);
            else if (a[0].equals("codecs")) codecs();
            else if (a[0].equals("tail")) tail(a[1], Integer.parseInt(a[2]));
            else if (a[0].equals("range")) range(a[1], a[2], a[3]);
            else if (a[0].equals("rawdecode")) { levelOverride = Integer.parseInt(a[7]); rc = rawdecode(a[1], a[2], a[3], a[4], Integer.parseInt(a[5]), Integer.parseInt(a[6])); }
            else if (a[0].equals("decode")) { if (a.length > 4) levelOverride = Integer.parseInt(a[4]); rc = decode(a[1], a[2], a.length > 3 ? Integer.parseInt(a[3]) : 300); }
        } catch (Throwable t) {
            p("FATAL " + t);
            t.printStackTrace(System.out);
            rc = 1;
        }
        System.exit(rc);
    }

    static InputStream open(String url, Socket[] holder) throws Exception {
        URL u = new URL(url);
        Socket s = new Socket();
        s.connect(new InetSocketAddress(u.getHost(), u.getPort() > 0 ? u.getPort() : 80), 4000);
        s.setSoTimeout(15000);
        holder[0] = s;
        OutputStream o = s.getOutputStream();
        o.write(("GET " + u.getFile() + " HTTP/1.0\r\nHost: " + u.getHost() + "\r\n\r\n").getBytes("ISO-8859-1"));
        o.flush();
        InputStream in = s.getInputStream();
        // skip headers
        int state = 0, c;
        StringBuilder hdr = new StringBuilder();
        while (state < 4 && (c = in.read()) >= 0) {
            hdr.append((char) c);
            state = (c == '\r' || c == '\n') ? ((state == 0 && c == '\r') || (state == 2 && c == '\r') ? state + 1 : (state == 1 || state == 3) && c == '\n' ? state + 1 : 0) : 0;
        }
        p("  " + hdr.toString().split("\r\n")[0]);
        return in;
    }

    /** GET the last n bytes (HTTP Range) and report sample-entry fourccs (avc1/avc3/hvc1/hev1) found. */
    static void tail(String url, int n) throws Exception {
        URL u = new URL(url);
        Socket s = new Socket();
        s.connect(new InetSocketAddress(u.getHost(), u.getPort() > 0 ? u.getPort() : 80), 4000);
        s.setSoTimeout(15000);
        s.getOutputStream().write(("GET " + u.getFile() + " HTTP/1.0\r\nHost: " + u.getHost() + "\r\nRange: bytes=-" + n + "\r\n\r\n").getBytes("ISO-8859-1"));
        InputStream in = s.getInputStream();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[65536]; int k;
        while ((k = in.read(buf)) > 0 && b.size() < n + 4096) b.write(buf, 0, k);
        s.close();
        String d = new String(b.toByteArray(), "ISO-8859-1");
        p("  status: " + d.substring(0, Math.max(0, d.indexOf("\r\n"))) + ", got " + b.size() + " bytes");
        for (String t : new String[] {"moov", "stsd", "avc1", "avc3", "avcC", "hvc1", "hev1", "hvcC"}) {
            int i = d.indexOf(t);
            p("  " + t + (i >= 0 ? " found" : " -"));
        }
    }

    /** GET bytes=spec (e.g. "0-65535" or "123-") into a file. */
    static void range(String url, String spec, String file) throws Exception {
        URL u = new URL(url);
        Socket s = new Socket();
        s.connect(new InetSocketAddress(u.getHost(), u.getPort() > 0 ? u.getPort() : 80), 4000);
        s.setSoTimeout(20000);
        s.getOutputStream().write(("GET " + u.getFile() + " HTTP/1.0\r\nHost: " + u.getHost() + "\r\nRange: bytes=" + spec + "\r\n\r\n").getBytes("ISO-8859-1"));
        InputStream in = s.getInputStream();
        int st = 0, c; StringBuilder h = new StringBuilder();
        while (st < 4 && (c = in.read()) >= 0) { h.append((char) c); st = (c == '\r' || c == '\n') ? ((st == 0 || st == 2) && c == '\r' ? st + 1 : (st == 1 || st == 3) && c == '\n' ? st + 1 : 0) : 0; }
        OutputStream o = new FileOutputStream(file); byte[] buf = new byte[65536]; long t = 0; int k;
        while ((k = in.read(buf)) > 0) { o.write(buf, 0, k); t += k; }
        o.close(); s.close();
        p("  " + h.toString().split("\r\n")[0] + " -> " + t + " bytes");
    }

    /** Feed MP4 samples (length-prefixed NALs) listed in listFile from dataFile, converted to Annex-B. */
    static int rawdecode(String dataFile, String listFile, String csdFile, String codecName, int w, int h) throws Exception {
        java.io.RandomAccessFile raf = new java.io.RandomAccessFile(dataFile, "r");
        java.util.List<int[]> samples = new java.util.ArrayList<int[]>();
        java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(listFile));
        br.readLine();
        String line;
        while ((line = br.readLine()) != null) { String[] f = line.trim().split(" "); samples.add(new int[] {Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2])}); }
        byte[] csd = new byte[(int) new java.io.File(csdFile).length()];
        new java.io.FileInputStream(csdFile).read(csd);
        // split csd into SPS / PPS at the second start code
        int split = -1;
        for (int i = 4; i + 3 < csd.length; i++) if (csd[i] == 0 && csd[i + 1] == 0 && csd[i + 2] == 0 && csd[i + 3] == 1) { split = i; break; }
        ByteBuffer sps = ByteBuffer.wrap(java.util.Arrays.copyOfRange(csd, 0, split));
        ByteBuffer pps = ByteBuffer.wrap(java.util.Arrays.copyOfRange(csd, split, csd.length));
        patchSps(sps, 0, sps.limit());
        MediaFormat fmt = MediaFormat.createVideoFormat("video/avc", w, h);
        fmt.setByteBuffer("csd-0", sps);
        fmt.setByteBuffer("csd-1", pps);
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 * 1024 * 1024);
        MediaCodec c = MediaCodec.createByCodecName(codecName);
        c.configure(fmt, null, null, 0);
        p("  configured " + w + "x" + h);
        c.start();
        p("  started");
        ByteBuffer[] ins = c.getInputBuffers();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int si = 0, out = 0;
        long t0 = System.currentTimeMillis(), firstOut = -1, last = t0;
        byte[] buf = new byte[4 * 1024 * 1024];
        while (out < samples.size()) {
            if (si < samples.size()) {
                int ii = c.dequeueInputBuffer(10000);
                if (ii >= 0) {
                    int[] sm = samples.get(si);
                    raf.seek(sm[0]); raf.readFully(buf, 0, sm[1]);
                    for (int q = 0; q + 4 <= sm[1]; ) { int len = ((buf[q] & 0xff) << 24) | ((buf[q + 1] & 0xff) << 16) | ((buf[q + 2] & 0xff) << 8) | (buf[q + 3] & 0xff); buf[q] = 0; buf[q + 1] = 0; buf[q + 2] = 0; buf[q + 3] = 1; q += 4 + len; }
                    ins[ii].clear(); ins[ii].put(buf, 0, sm[1]);
                    patchSps(ins[ii], 0, sm[1]);
                    c.queueInputBuffer(ii, 0, sm[1], si * 33333L, sm[2] == 1 ? MediaCodec.BUFFER_FLAG_SYNC_FRAME : 0);
                    si++;
                }
            }
            int oi = c.dequeueOutputBuffer(info, 10000);
            if (oi >= 0) { if (firstOut < 0) firstOut = System.currentTimeMillis(); out++; c.releaseOutputBuffer(oi, false); last = System.currentTimeMillis(); }
            else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) p("  output format: " + c.getOutputFormat());
            if (System.currentTimeMillis() - last > 8000) { p("  STALL (fed " + si + ", out " + out + ")"); break; }
        }
        long dt = Math.max(1, System.currentTimeMillis() - (firstOut > 0 ? firstOut : t0));
        p(String.format("  RESULT %s %dx%d: %d frames out of %d fed, first output %d ms, %.1f fps (local file, ByteBuffer output)", codecName, w, h, out, si, firstOut > 0 ? firstOut - t0 : -1, out * 1000.0 / dt));
        c.stop(); c.release(); raf.close();
        return 0;
    }

    static void list(String url) throws Exception {
        Socket[] h = new Socket[1];
        InputStream in = open(url, h);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        h[0].close();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)href=\"([^\"]+\\.(mp4|mov|ts))\"[^<]*</a>[^<]*(?:<[^>]*>)*\\s*([0-9.]+\\s*[KMG]?B?)?").matcher(b.toString("UTF-8"));
        int count = 0;
        while (m.find()) { p(m.group(1)); count++; }
        p(count + " files");
    }

    static void fetch(String url, String file, long maxMB) throws Exception {
        Socket[] h = new Socket[1];
        InputStream in = open(url, h);
        OutputStream out = new FileOutputStream(file);
        byte[] buf = new byte[65536];
        long total = 0, limit = maxMB > 0 ? maxMB << 20 : Long.MAX_VALUE, t0 = System.currentTimeMillis();
        int n;
        while (total < limit && (n = in.read(buf)) > 0) { out.write(buf, 0, n); total += n; }
        out.close();
        h[0].close();
        long ms = Math.max(1, System.currentTimeMillis() - t0);
        p(String.format("  wrote %d bytes in %d ms (%.1f MB/s)", total, ms, total / 1048.576 / ms));
    }

    static void codecs() {
        for (int i = 0; i < MediaCodecList.getCodecCount(); i++) {
            MediaCodecInfo ci = MediaCodecList.getCodecInfoAt(i);
            if (ci.isEncoder()) continue;
            for (String t : ci.getSupportedTypes()) {
                if (!t.startsWith("video/")) continue;
                StringBuilder sb = new StringBuilder(ci.getName() + " " + t);
                try {
                    MediaCodecInfo.CodecCapabilities cc = ci.getCapabilitiesForType(t);
                    sb.append(" colors=");
                    for (int f : cc.colorFormats) sb.append(String.format("0x%x,", f));
                    sb.append(" profiles=");
                    for (MediaCodecInfo.CodecProfileLevel pl : cc.profileLevels) sb.append(pl.profile).append('/').append(pl.level).append(',');
                } catch (Throwable e) { sb.append(" caps error ").append(e); }
                p(sb.toString());
            }
        }
    }

    static int decode(String file, String codecName, int frames) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(file);
        int track = -1;
        MediaFormat fmt = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            if (f.getString(MediaFormat.KEY_MIME).startsWith("video/")) { track = i; fmt = f; break; }
        }
        if (track < 0) { p("no video track"); return 1; }
        p("  track: " + fmt);
        ex.selectTrack(track);
        if (levelOverride >= 0 && fmt.containsKey("csd-0")) {
            ByteBuffer csd = fmt.getByteBuffer("csd-0");
            patchSps(csd, 0, csd.limit());
            fmt.setByteBuffer("csd-0", csd);
        }
        String mime = fmt.getString(MediaFormat.KEY_MIME);
        MediaCodec c = codecName.equals("auto") ? MediaCodec.createDecoderByType(mime) : MediaCodec.createByCodecName(codecName);
        p("  codec created: " + codecName);
        c.configure(fmt, null, null, 0);
        p("  configured");
        c.start();
        p("  started");
        ByteBuffer[] ins = c.getInputBuffers();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inputDone = false;
        int out = 0, fed = 0;
        long t0 = System.currentTimeMillis(), firstOut = -1, lastProgress = t0;
        while (out < frames) {
            if (!inputDone) {
                int ii = c.dequeueInputBuffer(10000);
                if (ii >= 0) {
                    int sz = ex.readSampleData(ins[ii], 0);
                    if (sz < 0) { c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true; }
                    else { patchSps(ins[ii], 0, sz); c.queueInputBuffer(ii, 0, sz, ex.getSampleTime(), 0); ex.advance(); fed++; }
                }
            }
            int oi = c.dequeueOutputBuffer(info, 10000);
            if (oi >= 0) {
                if (firstOut < 0) firstOut = System.currentTimeMillis();
                out++;
                c.releaseOutputBuffer(oi, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                lastProgress = System.currentTimeMillis();
            } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                p("  output format: " + c.getOutputFormat());
            }
            if (System.currentTimeMillis() - lastProgress > 8000) { p("  STALL: no output for 8 s (fed " + fed + ", out " + out + ")"); break; }
        }
        long t1 = System.currentTimeMillis();
        long dt = Math.max(1, t1 - (firstOut > 0 ? firstOut : t0));
        p("  SPS rewrites: " + spsPatched);
        p(String.format("  RESULT %s: %d frames out, %d fed, first output after %d ms, %.1f fps steady",
                codecName, out, fed, (firstOut > 0 ? firstOut - t0 : -1), out * 1000.0 / dt));
        c.stop();
        c.release();
        ex.release();
        return 0;
    }
}

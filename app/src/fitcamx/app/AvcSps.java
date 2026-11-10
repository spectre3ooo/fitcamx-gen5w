package fitcamx.app;

import java.nio.ByteBuffer;

/**
 * H.264 SPS level patch for the Telechips VPU (OMX.TCC.avcdec), plain Java so it can be
 * checked on a desktop JVM.
 *
 * The VIOFO A129 Plus writes level_idc 51 (5.1) in its SPS. The TCC803x VPU rejects that
 * ("Not supported Level [L5.1]", ACodec error 0x80001003) although it decodes the 1080p
 * stream fine once level_idc says 4.0. level_idc is the third byte of the SPS payload:
 * start code, NAL header (type 7), profile_idc, constraint flags, level_idc. Those bytes
 * cannot form an emulation-prevention sequence, so the byte can be rewritten in place.
 */
public final class AvcSps {
    private AvcSps() {}

    /** Level the VPU accepts for the camera's 1080p clips (4.0). */
    public static final int VPU_MAX_LEVEL = 40;

    /**
     * Rewrites level_idc to {@code maxLevel} in every SPS NAL (type 7) that follows an
     * Annex-B start code (00 00 01 or 00 00 00 01) in {@code [off, off + len)}, when its level
     * is above {@code maxLevel}. Uses absolute get/put, so the buffer's position is untouched.
     *
     * @return number of SPS NALs rewritten
     */
    public static int capLevel(ByteBuffer b, int off, int len, int maxLevel) {
        if (b == null || len <= 0) return 0;
        int end = Math.min(off + len, b.limit());
        int patched = 0;
        // need start code (3) + NAL header + profile + constraints + level: index i + 6 < end
        for (int i = Math.max(0, off); i + 6 < end; i++) {
            if (b.get(i) == 0 && b.get(i + 1) == 0 && b.get(i + 2) == 1 && (b.get(i + 3) & 0x1f) == 7) {
                int level = b.get(i + 6) & 0xff;
                if (level > maxLevel) {
                    b.put(i + 6, (byte) maxLevel);
                    patched++;
                }
                i += 6;
            }
        }
        return patched;
    }

    public static int capLevel(byte[] a, int off, int len, int maxLevel) {
        return a == null ? 0 : capLevel(ByteBuffer.wrap(a), off, len, maxLevel);
    }

    /** level_idc of the first SPS in {@code [off, off + len)}, or -1. */
    public static int firstLevel(ByteBuffer b, int off, int len) {
        if (b == null) return -1;
        int end = Math.min(off + len, b.limit());
        for (int i = Math.max(0, off); i + 6 < end; i++) {
            if (b.get(i) == 0 && b.get(i + 1) == 0 && b.get(i + 2) == 1 && (b.get(i + 3) & 0x1f) == 7) {
                return b.get(i + 6) & 0xff;
            }
        }
        return -1;
    }

    /** Hardware path eligibility: H.264 up to 1920x1088 (the VPU fails above, "VPU SPEC OUT"). */
    public static boolean fitsVpu(String mime, int width, int height) {
        if (!"video/avc".equals(mime) || width <= 0 || height <= 0) return false;
        int longSide = Math.max(width, height), shortSide = Math.min(width, height);
        return longSide <= 1920 && shortSide <= 1088;
    }
}

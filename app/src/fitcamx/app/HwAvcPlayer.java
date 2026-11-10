package fitcamx.app;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.view.Surface;

import java.nio.ByteBuffer;

/**
 * Hardware H.264 gallery player: MediaExtractor (camera HTTP URL or USB file) feeding
 * MediaCodec "OMX.TCC.avcdec", rendering straight to the gallery Surface, paced by PTS.
 *
 * Only for video/avc up to 1920x1088 ({@link AvcSps#fitsVpu}); every SPS (csd-0 and
 * in-band) gets its level capped to 4.0 ({@link AvcSps}) because the VPU refuses the
 * camera's level 5.1. Anything that goes wrong before the first frame is shown is
 * reported through {@link Listener#onFallback} so the caller can use LibVLC instead.
 *
 * One worker thread owns the extractor and the codec; the public methods only set
 * flags. Callbacks arrive on the worker thread. No audio (as with the LibVLC gallery).
 */
public final class HwAvcPlayer {
    public static final String CODEC_NAME = "OMX.TCC.avcdec";
    private static final long FIRST_FRAME_TIMEOUT_MS = 10000;
    private static final long POSITION_INTERVAL_MS = 250;

    public interface Listener {
        /** Not usable (not H.264 / too large / codec failed) before any frame was shown. */
        void onFallback(String reason);
        /** Track opened; video size and duration (0 if unknown). */
        void onPrepared(int width, int height, long durationMs);
        /** First frame rendered. */
        void onPlaying();
        void onTimeChanged(long positionMs, long durationMs);
        void onEndReached();
        /** Failure after playback had started. */
        void onError(String message);
    }

    private final String source;
    private final Surface surface;
    private final Listener listener;
    private final Thread worker;

    private volatile boolean released = false;
    private volatile boolean paused = false;
    private volatile boolean ended = false;
    private volatile long seekRequestUs = -1;
    private volatile long positionUs = 0;
    private volatile long durationUs = 0;
    private volatile boolean rendering = false;

    public HwAvcPlayer(String source, Surface surface, Listener listener) {
        this.source = source;
        this.surface = surface;
        this.listener = listener;
        this.worker = new Thread(new Runnable() {
            @Override
            public void run() {
                runPlayer();
            }
        }, "fitcamx-hw-avc");
    }

    public void start() {
        worker.start();
    }

    public void pause() {
        paused = true;
    }

    public void resume() {
        if (ended) {
            seekTo(0);
        }
        paused = false;
    }

    public void seekTo(long positionMs) {
        seekRequestUs = Math.max(0, positionMs) * 1000L;
    }

    public boolean isPaused() {
        return paused;
    }

    public boolean isEnded() {
        return ended;
    }

    /** True once a frame was rendered and the player is not released. */
    public boolean isRendering() {
        return rendering && !released;
    }

    public long getPositionMs() {
        return positionUs / 1000;
    }

    public long getDurationMs() {
        return durationUs / 1000;
    }

    /**
     * Stops the worker, which releases the codec and extractor (and with them the Surface).
     * Waits up to {@code waitMs}; a worker blocked in a network read releases them when the
     * read returns.
     */
    public void release(long waitMs) {
        released = true;
        if (Thread.currentThread() != worker) {
            try {
                worker.join(waitMs);
            } catch (InterruptedException ignored) {}
            if (worker.isAlive()) {
                DebugLogger.log("HW_AVC", "Worker still busy after " + waitMs + " ms (blocked read); it releases the codec on return");
            }
        }
    }

    // ------------------------------------------------------------------ worker

    private void runPlayer() {
        MediaExtractor ex = null;
        MediaCodec codec = null;
        boolean firstFrame = false;
        String fallback = null;    // reported after the codec has let go of the Surface
        String error = null;
        try {
            // 1. Open and check the track
            ex = new MediaExtractor();
            ex.setDataSource(source);
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("video/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (released) return;
            if (fmt == null) {
                fallback = "no video track";
                return;
            }
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            int w = fmt.containsKey(MediaFormat.KEY_WIDTH) ? fmt.getInteger(MediaFormat.KEY_WIDTH) : 0;
            int h = fmt.containsKey(MediaFormat.KEY_HEIGHT) ? fmt.getInteger(MediaFormat.KEY_HEIGHT) : 0;
            durationUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;
            DebugLogger.log("HW_AVC", "Track: " + mime + " " + w + "x" + h + " duration " + (durationUs / 1000) + " ms (" + source + ")");
            if (!AvcSps.fitsVpu(mime, w, h)) {
                fallback = mime + " " + w + "x" + h + " is not H.264 within 1920x1088";
                return;
            }
            ex.selectTrack(track);

            // 2. Cap the SPS level in csd-0
            if (fmt.containsKey("csd-0")) {
                ByteBuffer csd = fmt.getByteBuffer("csd-0");
                int before = AvcSps.firstLevel(csd, 0, csd.limit());
                int n = AvcSps.capLevel(csd, 0, csd.limit(), AvcSps.VPU_MAX_LEVEL);
                fmt.setByteBuffer("csd-0", csd);
                DebugLogger.log("HW_AVC", "csd-0 SPS level " + before + (n > 0 ? " -> " + AvcSps.VPU_MAX_LEVEL : " (unchanged)"));
            }

            // 3. Codec on the Surface
            try {
                codec = MediaCodec.createByCodecName(CODEC_NAME);
                codec.configure(fmt, surface, null, 0);
                codec.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT);
                codec.start();
            } catch (Throwable t) {
                fallback = CODEC_NAME + " configure/start failed: " + t;
                return;
            }
            listener.onPrepared(w, h, durationUs / 1000);

            ByteBuffer[] inputs = codec.getInputBuffers();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            long dropUntilUs = -1;
            long clockBaseMs = -1;      // wall time corresponding to pts 0
            int heldIndex = -1;         // decoded frame waiting for its time
            long heldPtsUs = 0;
            long lastPositionReport = 0;
            long startedAt = System.currentTimeMillis();
            boolean wasPaused = false;
            int inbandPatched = 0;

            while (!released) {
                // Seek
                long seekUs = seekRequestUs;
                if (seekUs >= 0) {
                    seekRequestUs = -1;
                    if (heldIndex >= 0) {
                        codec.releaseOutputBuffer(heldIndex, false);
                        heldIndex = -1;
                    }
                    ex.seekTo(seekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    codec.flush();
                    inputDone = false;
                    ended = false;
                    dropUntilUs = seekUs;
                    clockBaseMs = -1;
                    positionUs = seekUs;
                    DebugLogger.log("HW_AVC", "Seek to " + (seekUs / 1000) + " ms (sync sample " + (ex.getSampleTime() / 1000) + " ms)");
                }

                if (paused || ended) {
                    wasPaused = true;
                    Thread.sleep(30);
                    continue;
                }
                if (wasPaused) {
                    wasPaused = false;
                    clockBaseMs = -1;   // re-anchor the clock on resume
                }

                // Feed input
                if (!inputDone) {
                    int ii = codec.dequeueInputBuffer(5000);
                    if (ii >= 0) {
                        ByteBuffer buf = inputs[ii];
                        buf.clear();
                        int size = ex.readSampleData(buf, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            inbandPatched += AvcSps.capLevel(buf, 0, size, AvcSps.VPU_MAX_LEVEL);
                            int flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_SYNC_FRAME : 0;
                            codec.queueInputBuffer(ii, 0, size, ex.getSampleTime(), flags);
                            ex.advance();
                        }
                    }
                }

                // Take a decoded frame
                if (heldIndex < 0) {
                    int oi = codec.dequeueOutputBuffer(info, 5000);
                    if (oi >= 0) {
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            codec.releaseOutputBuffer(oi, false);
                            ended = true;
                            positionUs = durationUs > 0 ? durationUs : positionUs;
                            DebugLogger.log("HW_AVC", "End of stream (" + inbandPatched + " in-band SPS patched)");
                            listener.onTimeChanged(positionUs / 1000, durationUs / 1000);
                            listener.onEndReached();
                            continue;
                        }
                        if (dropUntilUs >= 0 && info.presentationTimeUs < dropUntilUs) {
                            codec.releaseOutputBuffer(oi, false);   // decode up to the seek target
                            continue;
                        }
                        dropUntilUs = -1;
                        heldIndex = oi;
                        heldPtsUs = info.presentationTimeUs;
                    } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        DebugLogger.log("HW_AVC", "Output format: " + codec.getOutputFormat());
                    }
                }

                // Render it when due
                if (heldIndex >= 0) {
                    long now = System.currentTimeMillis();
                    if (clockBaseMs < 0) clockBaseMs = now - heldPtsUs / 1000;
                    long dueIn = clockBaseMs + heldPtsUs / 1000 - now;
                    if (dueIn > 0) {
                        Thread.sleep(Math.min(dueIn, 20));
                        continue;   // re-check pause/seek/release while waiting
                    }
                    if (dueIn < -500) {
                        clockBaseMs = now - heldPtsUs / 1000;   // decoder/network behind: slow down, don't skip
                    }
                    codec.releaseOutputBuffer(heldIndex, true);
                    heldIndex = -1;
                    positionUs = heldPtsUs;
                    if (!firstFrame) {
                        firstFrame = true;
                        rendering = true;
                        DebugLogger.log("HW_AVC", "First frame after " + (now - startedAt) + " ms");
                        listener.onPlaying();
                    }
                    if (now - lastPositionReport >= POSITION_INTERVAL_MS) {
                        lastPositionReport = now;
                        listener.onTimeChanged(positionUs / 1000, durationUs / 1000);
                    }
                } else if (!firstFrame && System.currentTimeMillis() - startedAt > FIRST_FRAME_TIMEOUT_MS) {
                    fallback = "no frame from " + CODEC_NAME + " within " + FIRST_FRAME_TIMEOUT_MS + " ms";
                    return;
                }
            }
        } catch (Throwable t) {
            if (!released) {
                if (firstFrame) {
                    DebugLogger.log("HW_AVC", "Playback error: " + t);
                    error = "hardware decoder: " + t.getMessage();
                } else {
                    fallback = "hardware path failed: " + t;
                }
            }
        } finally {
            rendering = false;
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) {}
                try { codec.release(); } catch (Throwable ignored) {}
            }
            if (ex != null) {
                try { ex.release(); } catch (Throwable ignored) {}
            }
            DebugLogger.log("HW_AVC", "Released codec and extractor");
            if (!released) {
                if (fallback != null) {
                    DebugLogger.log("HW_AVC", "Falling back to LibVLC: " + fallback);
                    listener.onFallback(fallback);
                } else if (error != null) {
                    listener.onError(error);
                }
            }
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import android.graphics.Rect;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceControl;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;

/**
 * Screen recorder for demos. Android's own screenrecord films only the logical display area, so it
 * cuts the strip off. This one mirrors the panel with the same projection the engine puts on the
 * real screen, so the recording shows exactly what the panel shows. Writes an MP4 to a file
 * stored in the developer-accessible temporary directory.
 */
final class Recorder {
    static final String OUT = "/data/local/tmp/kintline-demo.mp4";

    private final int w, h;
    private final long untilMs;
    private IBinder display;
    private Surface input;
    private MediaCodec codec;
    private MediaMuxer muxer;
    private int track = -1;
    private volatile boolean stop;
    private Thread thread;

    private Recorder(int w, int h, int seconds) {
        this.w = w & ~1;
        this.h = h & ~1;
        this.untilMs = SystemClock.uptimeMillis() + Math.max(1, Math.min(300, seconds)) * 1000L;
    }

    /** Starts recording `seconds` of the panel at w x h (oriented panel size), mirroring projection `p`. */
    static Recorder start(int w, int h, int seconds, Geometry.Proj p) throws Exception {
        Recorder r = new Recorder(w, h, seconds);
        r.open(p);
        return r;
    }

    private void open(Geometry.Proj p) throws Exception {
        MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE, 24_000_000);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, 60);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000); // keep frames coming on a still screen
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        input = codec.createInputSurface();
        codec.start();
        muxer = new MediaMuxer(OUT, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

        display = createDisplay();
        SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        SurfaceControl.Transaction.class.getMethod("setDisplaySurface", IBinder.class, Surface.class).invoke(t, display, input);
        SurfaceControl.Transaction.class.getMethod("setDisplayLayerStack", IBinder.class, int.class).invoke(t, display, 0);
        project(t, p);
        t.apply();

        thread = new Thread(this::drain, "recorder");
        thread.start();
        Log.i("recording " + w + "x" + h + " to " + OUT);
    }

    /** Follows the real screen's projection (called from the engine's apply()). */
    void project(SurfaceControl.Transaction t, Geometry.Proj p) {
        if (display == null || p == null) return;
        Sf.setProjection(t, display, p.rotation, p.layerStack, new Rect(0, 0, w, h));
    }

    boolean done() {
        return stop;
    }

    void stop() {
        stop = true;
    }

    private void drain() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean eosSent = false;
        try {
            while (true) {
                if (!eosSent && (stop || SystemClock.uptimeMillis() > untilMs)) {
                    codec.signalEndOfInputStream();
                    eosSent = true;
                }
                int i = codec.dequeueOutputBuffer(info, 50_000);
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                } else if (i >= 0) {
                    ByteBuffer b = codec.getOutputBuffer(i);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                    if (info.size > 0 && track >= 0 && b != null) muxer.writeSampleData(track, b, info);
                    codec.releaseOutputBuffer(i, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                }
            }
        } catch (RuntimeException e) {
            Log.w("recorder: " + e);
        } finally {
            stop = true;
            release();
            Log.i("recording finished: " + OUT);
        }
    }

    private void release() {
        try {
            destroyDisplay(display);
        } catch (Exception e) {
            Log.w("recorder display: " + e);
        }
        display = null;
        try {
            codec.stop();
            codec.release();
        } catch (RuntimeException ignored) {
        }
        try {
            if (track >= 0) muxer.stop();
            muxer.release();
        } catch (RuntimeException ignored) {
        }
        if (input != null) input.release();
    }

    // Virtual SurfaceFlinger displays: the call moved between Android versions; try what exists.

    private static IBinder createDisplay() throws Exception {
        for (Class<?> c : displayClasses()) {
            for (Method m : c.getMethods()) {
                if (!m.getName().equals("createDisplay") && !m.getName().equals("createVirtualDisplay")) continue;
                Class<?>[] ps = m.getParameterTypes();
                Object[] args = new Object[ps.length];
                boolean ok = ps.length >= 2 && ps[0] == String.class;
                for (int i = 0; ok && i < ps.length; i++) {
                    if (ps[i] == String.class) args[i] = i == 0 ? "kintline-rec" : "kintline-rec-" + System.nanoTime();
                    else if (ps[i] == boolean.class) args[i] = false;
                    else if (ps[i] == float.class) args[i] = 0f;
                    else ok = false;
                }
                if (!ok) continue;
                Object r = m.invoke(null, args);
                if (r instanceof IBinder) return (IBinder) r;
            }
        }
        throw new IllegalStateException("no way to create a virtual display");
    }

    private static void destroyDisplay(IBinder d) throws Exception {
        if (d == null) return;
        for (Class<?> c : displayClasses()) {
            for (Method m : c.getMethods()) {
                if ((m.getName().equals("destroyDisplay") || m.getName().equals("destroyVirtualDisplay"))
                        && m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == IBinder.class) {
                    m.invoke(null, d);
                    return;
                }
            }
        }
    }

    private static Class<?>[] displayClasses() {
        try {
            return new Class<?>[] {Sf.displayControlClass(), SurfaceControl.class};
        } catch (Exception e) {
            return new Class<?>[] {SurfaceControl.class};
        }
    }
}

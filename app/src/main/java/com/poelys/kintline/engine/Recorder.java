// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import android.graphics.Rect;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.IBinder;
import android.view.Surface;
import android.view.SurfaceControl;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;

final class Recorder {
    private final int w, h, fps;
    private final String outputPath;

    private IBinder display;
    private Surface input;
    private MediaCodec codec;
    private MediaMuxer muxer;
    private int track = -1;

    private volatile boolean stopRequested;
    private volatile boolean finished;
    private Thread thread;

    private Recorder(int w, int h, int fps, String outputPath) {
        this.w = w & ~1;
        this.h = h & ~1;
        this.fps = fps;
        this.outputPath = outputPath;
    }

    static Recorder start(int w, int h, int fps, String outputPath,
                          Geometry.Proj projection) throws Exception {
        Recorder r = new Recorder(w, h, fps, outputPath);
        r.open(projection);
        return r;
    }

    private void open(Geometry.Proj projection) throws Exception {
        File output = new File(outputPath);
        File parent = output.getParentFile();

        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IllegalStateException("Cannot create recording folder: " + parent);
        }

        MediaFormat format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, w, h);

        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE,
                Math.max(4_000_000, (int) ((long) w * h * fps / 8)));
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER,
                1_000_000L / fps);

        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        input = codec.createInputSurface();
        codec.start();

        muxer = new MediaMuxer(output.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

        display = createDisplay();

        SurfaceControl.Transaction transaction = new SurfaceControl.Transaction();
        SurfaceControl.Transaction.class.getMethod(
                "setDisplaySurface", IBinder.class, Surface.class)
                .invoke(transaction, display, input);

        SurfaceControl.Transaction.class.getMethod(
                "setDisplayLayerStack", IBinder.class, int.class)
                .invoke(transaction, display, 0);

        project(transaction, projection);
        transaction.apply();

        thread = new Thread(this::drain, "kintline-recorder");
        thread.start();

        Log.i("recording started: " + w + "x" + h + " @" + fps
                + " fps -> " + output.getAbsolutePath());
    }

    void project(SurfaceControl.Transaction transaction, Geometry.Proj p) {
        if (display == null || p == null) return;

        Sf.setProjection(transaction, display, p.rotation,
                p.layerStack, new Rect(0, 0, w, h));
    }

    boolean done() {
        return finished;
    }

    void stop() {
        stopRequested = true;
    }

    private void drain() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean eosSent = false;

        try {
            while (true) {
                if (!eosSent && stopRequested) {
                    codec.signalEndOfInputStream();
                    eosSent = true;
                }

                int index = codec.dequeueOutputBuffer(info, 50_000);

                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();

                } else if (index >= 0) {
                    ByteBuffer buffer = codec.getOutputBuffer(index);

                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        info.size = 0;
                    }

                    if (info.size > 0 && track >= 0 && buffer != null) {
                        muxer.writeSampleData(track, buffer, info);
                    }

                    boolean end = (info.flags
                            & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;

                    codec.releaseOutputBuffer(index, false);

                    if (end) break;
                }
            }
        } catch (RuntimeException e) {
            Log.w("recording error: " + e);
        } finally {
            release();
            finished = true;
            Log.i("recording finished: " + outputPath);
        }
    }

    private void release() {
        try {
            destroyDisplay(display);
        } catch (Exception e) {
            Log.w("recorder display cleanup: " + e);
        }
        display = null;

        try {
            if (codec != null) {
                codec.stop();
                codec.release();
            }
        } catch (RuntimeException ignored) {
        }

        try {
            if (muxer != null) {
                if (track >= 0) muxer.stop();
                muxer.release();
            }
        } catch (RuntimeException ignored) {
        }

        if (input != null) {
            input.release();
            input = null;
        }
    }

    private static IBinder createDisplay() throws Exception {
        for (Class<?> c : displayClasses()) {
            for (Method m : c.getMethods()) {
                if (!m.getName().equals("createDisplay")
                        && !m.getName().equals("createVirtualDisplay")) {
                    continue;
                }

                Class<?>[] types = m.getParameterTypes();
                Object[] args = new Object[types.length];

                boolean valid = types.length >= 2 && types[0] == String.class;

                for (int i = 0; valid && i < types.length; i++) {
                    if (types[i] == String.class) {
                        args[i] = i == 0 ? "kintline-rec"
                                : "kintline-rec-" + System.nanoTime();
                    } else if (types[i] == boolean.class) {
                        args[i] = false;
                    } else if (types[i] == float.class) {
                        args[i] = 0f;
                    } else {
                        valid = false;
                    }
                }

                if (!valid) continue;

                Object result = m.invoke(null, args);
                if (result instanceof IBinder) return (IBinder) result;
            }
        }

        throw new IllegalStateException("Cannot create recorder display");
    }

    private static void destroyDisplay(IBinder display) throws Exception {
        if (display == null) return;

        for (Class<?> c : displayClasses()) {
            for (Method m : c.getMethods()) {
                if ((m.getName().equals("destroyDisplay")
                        || m.getName().equals("destroyVirtualDisplay"))
                        && m.getParameterTypes().length == 1
                        && m.getParameterTypes()[0] == IBinder.class) {
                    m.invoke(null, display);
                    return;
                }
            }
        }
    }

    private static Class<?>[] displayClasses() {
        try {
            return new Class<?>[] {
                    Sf.displayControlClass(),
                    SurfaceControl.class
            };
        } catch (Exception e) {
            return new Class<?>[] { SurfaceControl.class };
        }
    }
}

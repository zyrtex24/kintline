// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.opengl.EGL14;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.EGLExt;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.IBinder;
import android.view.Surface;
import android.view.SurfaceControl;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

final class Recorder {
    private final int w, h, fps;
    private final String outputPath;

    private IBinder display;
    private Surface captureSurface;
    private Surface encoderInput;
    private MediaCodec codec;
    private MediaMuxer muxer;
    private int track = -1;

    private volatile boolean stopRequested;
    private volatile boolean finished;
    private Thread drainThread;
    private Thread renderThread;
    private final CountDownLatch rendererReady = new CountDownLatch(1);
    private final CountDownLatch captureAttached = new CountDownLatch(1);
    private volatile Throwable rendererFailure;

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
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            format.setInteger(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps);
        }
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

        String encoderName = new MediaCodecList(MediaCodecList.REGULAR_CODECS)
                .findEncoderForFormat(format);
        if (encoderName == null) {
            throw new IllegalStateException("No AVC encoder supports " + w + "x" + h
                    + " at " + fps + " FPS");
        }

        codec = MediaCodec.createByCodecName(encoderName);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        encoderInput = codec.createInputSurface();
        codec.start();

        muxer = new MediaMuxer(output.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

        // The display feeds a SurfaceTexture. A dedicated EGL thread samples that
        // texture at a fixed cadence and submits frames to the encoder surface.
        startRenderer(encoderInput);

        if (!rendererReady.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out creating EGL capture surface");
        }
        if (rendererFailure != null) {
            throw new IllegalStateException("Cannot initialize frame pacer", rendererFailure);
        }

        display = createDisplay();
        SurfaceControl.Transaction transaction = new SurfaceControl.Transaction();
        SurfaceControl.Transaction.class.getMethod(
                "setDisplaySurface", IBinder.class, Surface.class)
                .invoke(transaction, display, captureSurface);
        SurfaceControl.Transaction.class.getMethod(
                "setDisplayLayerStack", IBinder.class, int.class)
                .invoke(transaction, display, 0);
        project(transaction, projection);
        transaction.apply();

        drainThread = new Thread(this::drain, "kintline-recorder-drain");
        drainThread.start();
        captureAttached.countDown();

        Log.i("recording started: " + w + "x" + h + " @" + fps
                + " fps (EGL paced) -> " + output.getAbsolutePath());
    }

    private void startRenderer(Surface encoderInput) {
        renderThread = new Thread(() -> renderLoop(encoderInput), "kintline-recorder-pacer");
        renderThread.start();
    }

    private void renderLoop(Surface encoderInput) {
        EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
        EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
        EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
        SurfaceTexture texture = null;
        Surface textureSurface = null;
        int textureId = 0;
        int program = 0;

        try {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                throw new IllegalStateException("eglGetDisplay failed");
            }
            int[] version = new int[2];
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
                throw new IllegalStateException("eglInitialize failed");
            }

            int[] configAttrs = {
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    0x3142, 1, // EGL_RECORDABLE_ANDROID
                    EGL14.EGL_NONE
            };
            android.opengl.EGLConfig[] configs = new android.opengl.EGLConfig[1];
            int[] count = new int[1];
            if (!EGL14.eglChooseConfig(eglDisplay, configAttrs, 0,
                    configs, 0, 1, count, 0) || count[0] == 0) {
                throw new IllegalStateException("No recordable EGL config");
            }

            int[] contextAttrs = { EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE };
            eglContext = EGL14.eglCreateContext(eglDisplay, configs[0],
                    EGL14.EGL_NO_CONTEXT, contextAttrs, 0);
            if (eglContext == EGL14.EGL_NO_CONTEXT) {
                throw new IllegalStateException("eglCreateContext failed");
            }

            int[] surfaceAttrs = { EGL14.EGL_NONE };
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0],
                    encoderInput, surfaceAttrs, 0);
            if (eglSurface == EGL14.EGL_NO_SURFACE) {
                throw new IllegalStateException("eglCreateWindowSurface failed");
            }
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                throw new IllegalStateException("eglMakeCurrent failed");
            }
            EGL14.eglSwapInterval(eglDisplay, 0);

            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            textureId = ids[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            texture = new SurfaceTexture(textureId);
            texture.setDefaultBufferSize(w, h);
            textureSurface = new Surface(texture);
            captureSurface = textureSurface;
            program = createProgram();
            rendererReady.countDown();

            if (!captureAttached.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Capture display was not attached");
            }

            // Rotate the sampled display texture by 180 degrees. SurfaceTexture's
            // transform matrix is still applied below for buffer/crop transforms.
            FloatBuffer vertices = floatBuffer(new float[] {
                -1f, -1f, 0f, 0f,
                 1f, -1f, 1f, 0f,
                -1f,  1f, 0f, 1f,
                 1f,  1f, 1f, 1f
            });
            int position = GLES20.glGetAttribLocation(program, "aPosition");
            int texCoord = GLES20.glGetAttribLocation(program, "aTexCoord");
            int matrix = GLES20.glGetUniformLocation(program, "uTexMatrix");
            float[] transform = new float[16];

            final long period = 1_000_000_000L / fps;
            final long startNs = System.nanoTime();
            long frame = 0;

            while (!stopRequested) {
                long targetNs = startNs + frame * period;
                long waitNs = targetNs - System.nanoTime();
                if (waitNs > 0) LockSupport.parkNanos(waitNs);
                if (stopRequested) break;

                // If rendering fell behind, skip missed slots rather than burst
                // several frames into the encoder with near-identical timestamps.
                long now = System.nanoTime();
                if (now > targetNs + period) {
                    frame = Math.max(frame, (now - startNs) / period);
                    targetNs = startNs + frame * period;
                }

                texture.updateTexImage();
                texture.getTransformMatrix(transform);

                GLES20.glViewport(0, 0, w, h);
                GLES20.glUseProgram(program);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "sTexture"), 0);
                GLES20.glUniformMatrix4fv(matrix, 1, false, transform, 0);

                vertices.position(0);
                GLES20.glEnableVertexAttribArray(position);
                GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT,
                        false, 16, vertices);
                vertices.position(2);
                GLES20.glEnableVertexAttribArray(texCoord);
                GLES20.glVertexAttribPointer(texCoord, 2, GLES20.GL_FLOAT,
                        false, 16, vertices);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

                long presentationNs = (frame * 1_000_000_000L) / fps;
                EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, presentationNs);
                if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                    throw new IllegalStateException("eglSwapBuffers failed: 0x"
                            + Integer.toHexString(EGL14.eglGetError()));
                }
                frame++;
            }
        } catch (Throwable t) {
            rendererFailure = t;
            Log.w("recording frame pacer: " + t);
        } finally {
            rendererReady.countDown();
            try {
                if (textureSurface != null) textureSurface.release();
                if (texture != null) texture.release();
                if (program != 0) GLES20.glDeleteProgram(program);
                if (textureId != 0) GLES20.glDeleteTextures(1, new int[] { textureId }, 0);
            } catch (RuntimeException ignored) {
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface);
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext);
                }
                EGL14.eglTerminate(eglDisplay);
            }
            try {
                codec.signalEndOfInputStream();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static int createProgram() {
        String vertex =
                "attribute vec4 aPosition;\n" +
                "attribute vec4 aTexCoord;\n" +
                "uniform mat4 uTexMatrix;\n" +
                "varying vec2 vTexCoord;\n" +
                "void main(){ gl_Position=aPosition; vTexCoord=(uTexMatrix*aTexCoord).xy; }";
        String fragment =
                "#extension GL_OES_EGL_image_external : require\n" +
                "precision mediump float;\n" +
                "varying vec2 vTexCoord;\n" +
                "uniform samplerExternalOES sTexture;\n" +
                "void main(){ gl_FragColor=texture2D(sTexture,vTexCoord); }";
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vertex);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragment);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, vs);
        GLES20.glAttachShader(p, fs);
        GLES20.glLinkProgram(p);
        int[] status = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        if (status[0] == 0) {
            String error = GLES20.glGetProgramInfoLog(p);
            GLES20.glDeleteProgram(p);
            throw new IllegalStateException("EGL shader link failed: " + error);
        }
        return p;
    }

    private static int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) {
            String error = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new IllegalStateException("EGL shader compile failed: " + error);
        }
        return shader;
    }

    private static FloatBuffer floatBuffer(float[] values) {
        FloatBuffer buffer = ByteBuffer.allocateDirect(values.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        buffer.put(values).position(0);
        return buffer;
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
        try {
            while (true) {
                int index = codec.dequeueOutputBuffer(info, 50_000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outputFormat = codec.getOutputFormat();
                    Log.i("recording encoder output format: " + outputFormat);
                    track = muxer.addTrack(outputFormat);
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
            try {
                if (renderThread != null) renderThread.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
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
        if (encoderInput != null) {
            encoderInput.release();
            encoderInput = null;
        }
        try {
            if (muxer != null) {
                if (track >= 0) muxer.stop();
                muxer.release();
            }
        } catch (RuntimeException ignored) {
        }
    }

    private static IBinder createDisplay() throws Exception {
        for (Class<?> c : displayClasses()) {
            for (Method m : c.getMethods()) {
                if (!m.getName().equals("createDisplay")
                        && !m.getName().equals("createVirtualDisplay")) continue;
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
            return new Class<?>[] { Sf.displayControlClass(), SurfaceControl.class };
        } catch (Exception e) {
            return new Class<?>[] { SurfaceControl.class };
        }
    }
}

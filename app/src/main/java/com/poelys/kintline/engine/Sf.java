// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.IBinder;
import android.view.Surface;
import android.view.SurfaceControl;

import java.lang.reflect.Method;

/**
 * SurfaceFlinger access for the privileged engine process. Everything here is a hidden API,
 * reached by reflection.
 */
final class Sf {
    private Sf() {}

    private static Class<?> displayControl;
    private static Method setProjection;
    private static Method setLayerStack;

    @android.annotation.SuppressLint("BlockedPrivateApi") // runs in the engine (app_process), not the app
    private static Class<?> displayControl() throws Exception {
        if (displayControl != null) return displayControl;
        // Android 14+ keeps physical display tokens in services.jar (DisplayControl).
        Class<?> clf = Class.forName("com.android.internal.os.ClassLoaderFactory");
        Method create = null;
        for (Method m : clf.getDeclaredMethods()) {
            if (m.getName().equals("createClassLoader") && m.getParameterTypes().length == 7
                    && m.getParameterTypes()[0] == String.class) {
                create = m;
                break;
            }
        }
        if (create == null) throw new IllegalStateException("ClassLoaderFactory.createClassLoader not found");
        create.setAccessible(true);
        ClassLoader cl = (ClassLoader) create.invoke(null, "/system/framework/services.jar", null, null,
                ClassLoader.getSystemClassLoader(), 0, true, null);
        Class<?> dc = cl.loadClass("com.android.server.display.DisplayControl");
        Method load = Runtime.class.getDeclaredMethod("loadLibrary0", Class.class, String.class);
        load.setAccessible(true);
        load.invoke(Runtime.getRuntime(), dc, "android_servers");
        displayControl = dc;
        return dc;
    }

    /** Token of the built-in panel (the first physical display SurfaceFlinger reports). */
    /** DisplayControl from services.jar (Android 14+); throws on older versions. */
    static Class<?> displayControlClass() throws Exception {
        return displayControl();
    }

    static IBinder builtInToken() throws Exception {
        try {
            Class<?> dc = displayControl();
            long[] ids = (long[]) dc.getMethod("getPhysicalDisplayIds").invoke(null);
            return (IBinder) dc.getMethod("getPhysicalDisplayToken", long.class).invoke(null, ids[0]);
        } catch (ClassNotFoundException e) {
            // Android 11-13: the same calls live on SurfaceControl.
            long[] ids = (long[]) SurfaceControl.class.getMethod("getPhysicalDisplayIds").invoke(null);
            return (IBinder) SurfaceControl.class.getMethod("getPhysicalDisplayToken", long.class).invoke(null, ids[0]);
        }
    }

    static void setProjection(SurfaceControl.Transaction t, IBinder token, int rotation, Rect layerStack, Rect display) {
        try {
            if (setProjection == null) {
                setProjection = SurfaceControl.Transaction.class.getMethod("setDisplayProjection",
                        IBinder.class, int.class, Rect.class, Rect.class);
            }
            setProjection.invoke(t, token, rotation, layerStack, display);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static void setLayerStack(SurfaceControl.Transaction t, SurfaceControl sc, int layerStack) {
        try {
            if (setLayerStack == null) {
                setLayerStack = SurfaceControl.Transaction.class.getMethod("setLayerStack",
                        SurfaceControl.class, int.class);
            }
            setLayerStack.invoke(t, sc, layerStack);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A top-level layer the engine owns and draws into with a software canvas. */
    static final class Layer {
        final SurfaceControl sc;
        final Surface surface;
        final int w, h;

        Layer(String name, int w, int h, int layerStack, int z) {
            this.w = w;
            this.h = h;
            sc = new SurfaceControl.Builder()
                    .setName(name)
                    .setBufferSize(w, h)
                    .setFormat(PixelFormat.RGBA_8888)
                    .setOpaque(false) // see-through where a background video plays
                    .build();
            surface = new Surface(sc);
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            setLayerStack(t, sc, layerStack);
            t.setLayer(sc, z);
            t.setVisibility(sc, false);
            t.apply();
        }

        void draw(android.graphics.Bitmap b) {
            android.graphics.Canvas c = surface.lockCanvas(null);
            try {
                c.drawBitmap(b, null, new android.graphics.Rect(0, 0, w, h), null);
            } finally {
                surface.unlockCanvasAndPost(c);
            }
        }

        void release() {
            try {
                SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                t.setVisibility(sc, false);
                t.apply();
                surface.release();
                sc.release();
            } catch (RuntimeException e) {
                Log.w("layer release: " + e);
            }
        }
    }
}

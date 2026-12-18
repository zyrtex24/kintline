// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceControl;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.poelys.kintline.shared.Conf;
import com.poelys.kintline.shared.Proto;

/**
 * Moves the whole OS off the dead sidebar and puts a panel there.
 *
 * How the shift works with root:
 *  1. "wm size" makes the logical display as large as the healthy area, so every app, the
 *     status bar, the keyboard and the lock screen lay out at a 1:1 scale.
 *  2. The display projection (which part of the panel the OS is drawn on) is set directly in
 *     SurfaceFlinger, so that area lands next to the sidebar instead of in the center. The input
 *     dispatcher takes its transform from SurfaceFlinger, so touches keep lining up.
 *  3. The layer-stack rect is widened over the sidebar so the engine's own panel layer shows there.
 *
 * The system's touch filter still assumes centered content and ignores new touches that begin
 * outside it. The engine sees those in the raw touch stream and replays them (dead-zone fill).
 *
 * Safety: the engine owns an OFF button at the far end of the sidebar (hold to turn off) that works
 * even when the app is gone; a crash or SIGTERM restores the normal screen; nothing is written
 * to system partitions, so a reboot always gets the phone back.
 */
final class Engine implements Link.Handler, TouchReader.Sink, ImeWatcher.Callback {
    private static final long SQUEEZE_MS = 320, STRETCH_MS = 220, SETTLE_MS = 420, FADE_MS = 180, HOLD_OFF_MS = 700;

    private final File dir;
    private final ExecutorService anim = Executors.newSingleThreadExecutor(r -> new Thread(r, "anim"));
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "timer"));
    private final Object lock = new Object();

    private volatile Conf conf;
    private IBinder token;
    private Link link;
    private TouchReader touch;

    // Guarded by `lock`.
    private Geometry geo;
    private Geometry.Proj cur;
    private Sf.Layer layer;
    private Bitmap frame;
    private float panelAlpha;
    private boolean enabled; // shift applied (or being applied)
    private boolean stretched; // keyboard "full" mode currently active
    private boolean animating;
    private boolean screenOn = true;
    private boolean dozing; // the screen shows the Always On Display
    private Bitmap aodFrame; // the app's dim sidebar for it
    private long dozeSince; // when the Always On Display came on (uptime ms)
    private long holdStart; // OFF button press time, 0 when not held
    private ScheduledFuture<?> holdTicker;

    private volatile boolean imeVisible;
    private volatile boolean quit;
    private VideoBg video;
    private volatile Recorder recorder;
    private volatile String recordingOutputPath;
    private volatile boolean hot; // Android says the phone is warm: no video
    private String backScaleKey; // the back-gesture setting we widened, if any
    private String backScaleOrig;

    /** Shell commands that undo our system changes; the start script runs them if the engine dies. */
    static final File UNDO = new File("/data/local/tmp/kintline-undo.sh");

    Engine(File dir) {
        this.dir = dir;
    }

    void run() throws Exception {
        conf = Conf.load(dir);
        token = Sf.builtInToken();
        link = new Link(conf.port, this);
        link.start();
        touch = TouchReader.open(this);
        if (touch != null) touch.start();
        else Log.w("no touchscreen found; panel taps and dead-zone fill are off");
        if (!new ImeWatcher(this).start()) Log.w("keyboard mode switching is off");

        Log.i("engine up, " + Sys.display() + ", sidebar=" + conf.strip + " band=" + conf.band + " @" + conf.ref
                + " " + conf.edge + " enabled=" + conf.enabled);
        if (conf.enabled && conf.isConfigured()) runAnim(this::enable);
        else Log.i("waiting for the app (not calibrated, or switched off)");

        long lastAssert = 0;
        Sys.Disp last = null;
        while (!quit) {
            // Cheap check of the display state; slower while the screen is off so the phone can idle.
            SystemClock.sleep(screenOn ? 100 : 250);
            if (shuttingDown()) {
                // Power off / reboot: put the screen back now so the phone starts up normal.
                Log.i("phone is shutting down, restoring");
                restoreNow();
                System.exit(0);
            }
            kickApp();
            Sys.Disp d;
            try {
                d = Sys.display();
            } catch (RuntimeException e) {
                continue;
            }
            synchronized (lock) {
                if (!enabled || animating) {
                    last = d;
                    continue;
                }
                boolean on = d.state == Sys.STATE_ON, doze = Sys.dozing(d.state);
                if (on != screenOn || doze != dozing) {
                    if (doze && !dozing) {
                        dozeSince = SystemClock.uptimeMillis();
                        if (aodFrame != null) {
                            aodFrame.recycle(); // from last time: wait for a fresh one from the app
                            aodFrame = null;
                        }
                    }
                    screenOn = on;
                    dozing = doze;
                    if (on) drawPanel(); // the layer may still hold the dim sidebar
                    showPanel(panelUp() && !stretched);
                    if (video != null) {
                        if (on && !hot) video.play();
                        else video.park();
                        video.setVisible(on); // nothing under the dim sidebar
                    }
                    sendGeometry();
                }
                if (geo == null || d.rotation != geo.rotation || d.natW != geo.natW || d.natH != geo.natH) {
                    Log.i("display changed: " + d);
                    relayout(d);
                    last = d;
                    continue;
                }
                long now = SystemClock.uptimeMillis();
                if (!d.sameAs(last) || now - lastAssert > 2000) {
                    // Something else (or nothing) touched the display: put our projection back.
                    if (d.logicalW != geo.ui.width() || d.logicalH != geo.ui.height()) {
                        Log.i("logical size changed under us (" + d + "), re-forcing");
                        forceSize(geo);
                    }
                    apply(cur);
                    lastAssert = now;
                }
            }
            last = d;
        }
    }

    // ---------------------------------------------------------------- transitions (anim thread)

    private void runAnim(Runnable r) {
        anim.execute(() -> {
            try {
                r.run();
            } catch (RuntimeException e) {
                Log.e("transition", e);
            }
        });
    }

    /**
     * Off -> on. Changing the OS size makes Android blank the screen while every app re-lays
     * itself out, so the change happens under a screenshot (like Android's rotation animation):
     * the picture squeezes beside the sidebar as the panel slides in, then cross-fades into the
     * real, re-laid-out UI.
     */
    private void enable() {
        Sys.Disp d = Sys.display();
        Geometry g = new Geometry(conf, d.rotation, d.natW, d.natH);
        synchronized (lock) {
            if (enabled || g.strip <= 0) return;
            animating = true;
            geo = g;
            screenOn = d.state == Sys.STATE_ON;
        }
        Sf.Layer cover = null;
        try {
            Bitmap shot = screenOn ? Shot.capture() : null;
            synchronized (lock) {
                rebuildLayer(d.layerStack);
                panelAlpha = 0f;
                if (shot != null) {
                    cover = new Sf.Layer("KintlineCover", shot.getWidth(), shot.getHeight(), d.layerStack, Integer.MAX_VALUE - 4);
                    cover.draw(shot);
                    SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                    place(t, cover, g.identity(), full(g));
                    t.setVisibility(cover.sc, true);
                    t.apply();
                }
            }
            forceSize(g);
            waitForLogical(g.ui.width(), g.ui.height());
            long switched = SystemClock.uptimeMillis();
            synchronized (lock) {
                SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                Geometry.Proj p = g.shifted();
                Sf.setProjection(t, token, p.rotation, p.layerStack, p.display);
                if (cover != null) place(t, cover, p, full(g));
                cur = p;
                placePanel(t, 1f);
                t.apply();
                enabled = true;
                stretched = false;
            }
            sendGeometry();
            long start = SystemClock.uptimeMillis();
            while (true) {
                float t01 = Math.min(1f, (SystemClock.uptimeMillis() - start) / (float) SQUEEZE_MS);
                float e = ease(t01);
                synchronized (lock) {
                    SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                    Geometry.Proj p = g.shifted();
                    Sf.setProjection(t, token, p.rotation, p.layerStack, p.display); // beats a late system projection
                    if (cover != null) place(t, cover, p, mix(full(g), new RectF(g.ui), e));
                    panelAlpha = e;
                    placePanel(t, 1f - e);
                    t.apply();
                }
                if (t01 >= 1f) break;
                SystemClock.sleep(8);
            }
            if (cover != null) fadeOut(cover, switched);
            else synchronized (lock) { apply(g.shifted()); }
        } finally {
            if (cover != null) cover.release();
            synchronized (lock) {
                animating = false;
            }
        }
        Log.i("shift on: " + cur);
        synchronized (lock) {
            if (video != null && screenOn && !hot) video.play();
        }
        widenBackGesture(g); // slow (reads SystemUI's dump), so after the animation
        if (imeVisible && Conf.KEYBOARD_FULL.equals(conf.keyboard)) setStretched(true);
    }

    /** On -> off: the reverse. The OS picture spreads back over the sidebar as the panel slides out. */
    private void disable() {
        Geometry g;
        boolean wasStretched;
        synchronized (lock) {
            if (!enabled) return;
            animating = true;
            g = geo;
            wasStretched = stretched;
        }
        Sf.Layer cover = null;
        try {
            Bitmap shot = screenOn ? Shot.capture() : null;
            Rect from = wasStretched ? new Rect(0, 0, g.ow, g.oh) : new Rect(g.ui);
            if (shot != null && !wasStretched && shot.getWidth() == g.ow && shot.getHeight() == g.oh) {
                Bitmap ui = Bitmap.createBitmap(shot, g.ui.left, g.ui.top, g.ui.width(), g.ui.height());
                shot.recycle();
                shot = ui;
            }
            Geometry.Proj idn = g.identity();
            synchronized (lock) {
                if (shot != null) {
                    cover = new Sf.Layer("KintlineCover", shot.getWidth(), shot.getHeight(), Sys.display().layerStack,
                            Integer.MAX_VALUE - 4);
                    cover.draw(shot);
                    SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                    place(t, cover, cur, new RectF(from));
                    t.setVisibility(cover.sc, true);
                    t.apply();
                }
            }
            Sys.exec("wm", "size", "reset");
            waitForLogical(g.ow, g.oh);
            long switched = SystemClock.uptimeMillis();
            synchronized (lock) {
                SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                Sf.setProjection(t, token, idn.rotation, idn.layerStack, idn.display);
                cur = idn;
                if (cover != null) place(t, cover, idn, new RectF(from));
                stretched = false;
                placePanel(t, wasStretched ? 1f : 0f);
                t.apply();
            }
            long start = SystemClock.uptimeMillis();
            while (true) {
                float t01 = Math.min(1f, (SystemClock.uptimeMillis() - start) / (float) SQUEEZE_MS);
                float e = ease(t01);
                synchronized (lock) {
                    SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                    Sf.setProjection(t, token, idn.rotation, idn.layerStack, idn.display);
                    if (cover != null) place(t, cover, idn, mix(new RectF(from), full(g), e));
                    if (!wasStretched) {
                        panelAlpha = 1f - e;
                        placePanel(t, e);
                    }
                    t.apply();
                }
                if (t01 >= 1f) break;
                SystemClock.sleep(8);
            }
            if (cover != null) fadeOut(cover, switched);
            synchronized (lock) {
                apply(idn);
                enabled = false;
                releaseVideo();
                if (layer != null) layer.release();
                layer = null;
            }
            restoreBackGesture();
            UNDO.delete();
            sendGeometry();
        } finally {
            if (cover != null) cover.release();
            synchronized (lock) {
                animating = false;
            }
        }
        Log.i("shift off");
    }

    /** Keyboard "full" mode: no size change, so a pure projection animation is enough. */
    private void setStretched(boolean on) {
        Geometry g;
        synchronized (lock) {
            if (!enabled || stretched == on || geo == null) return;
            animating = true;
            g = geo;
        }
        try {
            Geometry.Proj a = on ? g.shifted() : g.stretched(), b = on ? g.stretched() : g.shifted();
            if (!on) {
                synchronized (lock) {
                    stretched = false;
                }
            }
            long start = SystemClock.uptimeMillis();
            while (true) {
                float t01 = Math.min(1f, (SystemClock.uptimeMillis() - start) / (float) STRETCH_MS);
                float e = ease(t01);
                synchronized (lock) {
                    SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                    Geometry.Proj p = a.lerp(b, e);
                    Sf.setProjection(t, token, p.rotation, p.layerStack, p.display);
                    cur = p;
                    panelAlpha = on ? 1f - e : e;
                    placePanel(t, on ? e : 1f - e);
                    t.apply();
                }
                if (t01 >= 1f) break;
                SystemClock.sleep(8);
            }
            synchronized (lock) {
                stretched = on;
                apply(b);
                showPanel(!on && screenOn);
            }
            sendGeometry();
        } finally {
            synchronized (lock) {
                animating = false;
            }
        }
    }

    /** Waits until the apps have had time to redraw at the new size, then fades the cover away. */
    private void fadeOut(Sf.Layer cover, long switchedAt) {
        long settle = switchedAt + SETTLE_MS - SystemClock.uptimeMillis();
        if (settle > 0) SystemClock.sleep(settle);
        long start = SystemClock.uptimeMillis();
        while (true) {
            float t01 = Math.min(1f, (SystemClock.uptimeMillis() - start) / (float) FADE_MS);
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            t.setAlpha(cover.sc, 1f - t01);
            t.apply();
            if (t01 >= 1f) break;
            SystemClock.sleep(8);
        }
    }

    private static RectF full(Geometry g) {
        return new RectF(0, 0, g.ow, g.oh);
    }

    private static RectF mix(RectF a, RectF b, float t) {
        return new RectF(a.left + (b.left - a.left) * t, a.top + (b.top - a.top) * t,
                a.right + (b.right - a.right) * t, a.bottom + (b.bottom - a.bottom) * t);
    }

    /** Puts a layer's whole buffer over oriented panel rect `r`, given the projection in force. */
    private static void place(SurfaceControl.Transaction t, Sf.Layer l, Geometry.Proj p, RectF r) {
        float kx = (float) p.layerStack.width() / p.display.width();
        float ky = (float) p.layerStack.height() / p.display.height();
        t.setPosition(l.sc, p.layerStack.left + (r.left - p.display.left) * kx,
                p.layerStack.top + (r.top - p.display.top) * ky);
        t.setScale(l.sc, r.width() / l.w * kx, r.height() / l.h * ky);
    }

    /** Rotation or resolution change: no animation, the system is already redrawing everything. */
    private void relayout(Sys.Disp d) {
        Geometry g = new Geometry(conf, d.rotation, d.natW, d.natH);
        boolean sizeChanged = geo == null || g.logicalNatW() != geo.logicalNatW() || g.logicalNatH() != geo.logicalNatH();
        geo = g;
        if (sizeChanged) forceSize(g);
        apply(stretched ? g.stretched() : g.shifted());
        rebuildLayer(d.layerStack);
        panelAlpha = 1f;
        SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        placePanel(t, 0f);
        t.apply();
        sendGeometry();
        /** The back-gesture gap moves with the sidebar (right edge upright, left edge upside down,
         *  none sideways): put the user's setting back, then widen whichever side needs it now.
         */
        runAnim(() -> { // slow (reads SystemUI's dump): off the display thread
            boolean on;
            synchronized (lock) {
                on = enabled;
            }
            if (!on) return;
            restoreBackGesture();
            widenBackGesture(g);
        });
    }

    private static float ease(float t) { // ease-out cubic
        float u = 1f - t;
        return 1f - u * u * u;
    }

    // ---------------------------------------------------------------- display + panel (hold lock)

    private void apply(Geometry.Proj p) {
        SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        Sf.setProjection(t, token, p.rotation, p.layerStack, p.display);
        Recorder r = recorder;
        if (r != null && !r.done()) r.project(t, p);
        t.apply();
        cur = p;
    }

    private static String captureTimestamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(new Date());
    }
    
    private static File captureOutput(String directory, String prefix, String extension) {
        File folder = new File(directory);
        if (!folder.exists() && !folder.mkdirs()) {
            throw new IllegalStateException("Cannot create capture folder: " + directory);
        }
    
        String base = prefix + "_" + captureTimestamp();
        File output = new File(folder, base + extension);
    
        int suffix = 1;
        while (output.exists()) {
            output = new File(folder, base + "_" + suffix++ + extension);
        }
    
        return output;
    }

    private void startRecording(String args) {
        try {
            int last = args.lastIndexOf('|');
            int secondLast = last < 0 ? -1 : args.lastIndexOf('|', last - 1);
    
            if (secondLast < 0 || last < 0) {
                throw new IllegalArgumentException("Invalid recording settings");
            }
    
            String directory = args.substring(0, secondLast);
            int resolution = Integer.parseInt(args.substring(secondLast + 1, last));
            int fps = Integer.parseInt(args.substring(last + 1));
    
            if (fps != 24 && fps != 30 && fps != 45
                    && fps != 60 && fps != 90 && fps != 120) fps = 30;
    
            synchronized (lock) {
                Recorder old = recorder;
                if (old != null && !old.done()) {
                    Log.w("recording is already running");
                    return;
                }
    
                File output = captureOutput(directory, "kintline_srecorder", ".mp4");
    
                Sys.Disp d = Sys.display();
                /** Kintline reduces DisplayInfo.logicalWidth while its sidebar is active.
                 *  The projection's layer stack still spans the complete oriented panel,
                 *  so size the recorder from the full display mode instead.
                 */
                boolean sideways = (d.rotation & 1) == 1;
                int fullW = Math.max(2, sideways ? d.natH : d.natW);
                int fullH = Math.max(2, sideways ? d.natW : d.natH);

                int targetShortEdge = resolution == 1 ? 1080
                        : resolution == 2 ? 864
                        : resolution == 3 ? 720
                        : resolution == 4 ? 576 : 0;

                int w = fullW;
                int h = fullH;

                if (targetShortEdge > 0) {
                    float scale = Math.min(1f,
                            targetShortEdge / (float) Math.min(fullW, fullH));
                    w = Math.round(fullW * scale);
                    h = Math.round(fullH * scale);
                }

                w = Math.max(2, w & ~1);
                h = Math.max(2, h & ~1);

                Log.i("recording request: resolution=" + resolution
                        + ", reducedLogical=" + d.logicalW + "x" + d.logicalH
                        + ", fullPanel=" + fullW + "x" + fullH
                        + ", encoder target=" + w + "x" + h + ", fps=" + fps);

                Geometry.Proj projection = cur;
                if (projection == null) {
                    projection = new Geometry.Proj(
                            d.rotation,
                            new Rect(0, 0, fullW, fullH),
                            new Rect(0, 0, w, h));
                }
    
                recorder = Recorder.start(
                        w, h, fps, output.getAbsolutePath(), projection);
                        recordingOutputPath = output.getAbsolutePath();
            }
    
            link.sendStatus("recording_started");
    
        } catch (Exception e) {
            Log.w("recording failed: " + e);
            link.sendStatus("recording_failed");
        }
    }

    private void waitForRecordingStop(Recorder r, String path) {
        if (r == null || r.done()) {
            if (path != null) {
                link.sendStatus("media:video/mp4|" + path);
            }
            link.sendStatus("recording_stopped");
            return;
        }
    
        timer.schedule(
                () -> waitForRecordingStop(r, path),
                50,
                TimeUnit.MILLISECONDS
        );
    }

    private void saveInternalScreenshot(String directory) {
        Bitmap bitmap = null;
    
        try {
            File folder = new File(directory);
    
            if (!folder.exists() && !folder.mkdirs()) {
                throw new IllegalStateException("Cannot create screenshot directory");
            }
    
            if (!folder.isDirectory() || !folder.canWrite()) {
                throw new IllegalStateException("Screenshot directory is not writable");
            }
    
            bitmap = Shot.capture();
    
            if (bitmap == null) {
                throw new IllegalStateException("Screen capture returned no image");
            }
    
            String stamp = new SimpleDateFormat(
                    "yyyyMMdd_HHmmss", Locale.US).format(new Date());
    
            File output = new File(folder, "kintline_screenshot_" + stamp + ".png");
    
            for (int i = 1; output.exists(); i++) {
                output = new File(folder,
                        "kintline_screenshot_" + stamp + "_" + i + ".png");
            }
    
            try (FileOutputStream stream = new FileOutputStream(output)) {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                    throw new IllegalStateException("PNG compression failed");
                }
                stream.flush();
            }
    
            Log.i("internal screenshot saved: " + output);
            link.sendStatus("media:image/png|" + output.getAbsolutePath());
            link.sendStatus("screenshot_taken");
    
        } catch (Exception e) {
            Log.w("internal screenshot failed: " + e);
            link.sendStatus("screenshot_failed");
    
        } finally {
            if (bitmap != null && !bitmap.isRecycled()) {
                bitmap.recycle();
            }
        }
    }

    private long lastAppKick = -60_000;

    /** Starts the app's panel service if nobody is connected (it draws the sidebar's content). */
    private void kickApp() {
        if (!conf.enabled || !conf.isConfigured()) return;
        long now = SystemClock.uptimeMillis();
        if (link.connected() || now - lastAppKick < 60_000) return;
        lastAppKick = now;
        Sys.execAsync("am", "start-foreground-service", "-n", Conf.PACKAGE + "/.app.PanelService");
    }

    private long lastShutdownCheck;

    private boolean shuttingDown() {
        long now = SystemClock.uptimeMillis();
        if (now - lastShutdownCheck < 300) return false;
        lastShutdownCheck = now;
        try {
            Object v = Refl.callStatic(Class.forName("android.os.SystemProperties"), "get", "sys.shutdown.requested");
            return v != null && !v.toString().isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    private void forceSize(Geometry g) {
        writeUndo();
        Sys.exec("wm", "size", g.logicalNatW() + "x" + g.logicalNatH());
    }

    private void writeUndo() {
        StringBuilder sb = new StringBuilder("wm size reset\n");
        if (backScaleKey != null) {
            sb.append("settings ").append(backScaleOrig == null || backScaleOrig.equals("null")
                    ? "delete secure " + backScaleKey : "put secure " + backScaleKey + " " + backScaleOrig).append('\n');
        }
        try (java.io.FileWriter w = new java.io.FileWriter(UNDO)) {
            w.write(sb.toString());
        } catch (java.io.IOException e) {
            Log.w("undo journal: " + e);
        }
    }

    /**
     * New touches that start in the band the system ignores are handed back to it once they
     * cross into its frame, i.e. a little way in from the screen edge. Widen the system back
     * gesture on that side so an edge swipe still counts as "back" (same setting as the
     * sensitivity slider; restored on turn-off).
     */
    private void widenBackGesture(Geometry g) {
        if ((g.rotation & 1) == 1 || !conf.isVertical()) return;
        int gapRight = g.ui.right - g.touchFrame.right, gapLeft = g.touchFrame.left - g.ui.left;
        int gap = Math.max(gapLeft, gapRight);
        if (gap <= 0) return;
        String key = gapRight >= gapLeft ? "back_gesture_inset_scale_right" : "back_gesture_inset_scale_left";
        String orig = Sys.exec("settings", "get", "secure", key).trim();
        float scale0 = 1f;
        try {
            scale0 = Float.parseFloat(orig);
        } catch (NumberFormatException ignored) {
        }
        int width = edgeWidth(key.endsWith("right"));
        float base = width > 0 ? width / scale0 : 78f * g.natW / 1080f;
        float need = (gap + Math.max(24, gap / 3f)) / base;
        if (need <= scale0) return;
        backScaleKey = key;
        backScaleOrig = orig;
        writeUndo();
        Sys.exec("settings", "put", "secure", key, String.format(java.util.Locale.US, "%.2f", need));
        Log.i("back gesture " + key + ": " + orig + " -> " + need + " (gap " + gap + "px, base " + base + "px)");
    }

    private void restoreBackGesture() {
        if (backScaleKey == null) return;
        if (backScaleOrig == null || backScaleOrig.equals("null")) Sys.exec("settings", "delete", "secure", backScaleKey);
        else Sys.exec("settings", "put", "secure", backScaleKey, backScaleOrig);
        backScaleKey = null;
    }

    /** Current back-gesture edge width in px, from SystemUI's dump (0 if unknown). */
    private static int edgeWidth(boolean right) {
        String key = right ? "mEdgeWidthRight=" : "mEdgeWidthLeft=";
        String dump = Sys.exec("dumpsys", "activity", "service", "com.android.systemui");
        int i = dump.indexOf(key);
        if (i < 0) return 0;
        int j = i + key.length(), k = j;
        while (k < dump.length() && Character.isDigit(dump.charAt(k))) k++;
        try {
            return Integer.parseInt(dump.substring(j, k));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void waitForLogical(int w, int h) {
        long until = SystemClock.uptimeMillis() + 2000;
        while (SystemClock.uptimeMillis() < until) {
            Sys.Disp d = Sys.display();
            if (d.logicalW == w && d.logicalH == h) return;
            SystemClock.sleep(4);
        }
        Log.w("logical size did not become " + w + "x" + h);
    }

    private void rebuildLayer(int layerStack) {
        releaseVideo();
        if (layer != null) layer.release();
        layer = new Sf.Layer("KintlinePanel", geo.panel.width(), geo.panel.height(), layerStack, Integer.MAX_VALUE - 16);
        SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        placePanel(t, 1f);
        t.apply();
        attachVideo();
        drawPanel();
    }

    /**
     * (Re)creates the background video under the panel, if one is set. The old one stays underneath
     * until the new one has drawn its first frame, so switching videos never shows a gap. Caller
     * holds the lock.
     */
    private void attachVideo() {
        VideoBg old = video;
        video = null;
        if (old != null) old.sendBack();
        if (layer != null && geo != null && !conf.video.isEmpty() && !hot) {
            video = VideoBg.attach(layer.sc, conf.video, videoRect(), conf.videoPos, conf.videoLoop, geo.rotation);
            if (video != null && screenOn && enabled && !animating) video.play();
            if (video != null && !screenOn) video.setVisible(false);
        }
        if (old != null) retire(old, video);
    }

    private void releaseVideo() {
        if (video != null) {
            VideoBg v = video;
            video = null;
            retire(v, null);
        }
    }

    /**
     * Stops a video on a thread of its own: stopping a decoder can take a few hundred ms, too long to
     * hold the lock (the screen-state checks and the dim sidebar wait on it). With a successor, first
     * waits (at most 1 s) for that one to be on screen.
     */
    private static void retire(VideoBg old, VideoBg next) {
        Thread t = new Thread(() -> {
            if (next != null) next.awaitFirstFrame(1000);
            old.release();
        }, "video-retire");
        t.setDaemon(true);
        t.start();
    }

    /** The sidebar minus the line band, panel-local: where the picture or video goes. */
    private Rect videoRect() {
        Rect r = new Rect(0, 0, geo.panel.width(), geo.panel.height());
        switch (geo.uiSide) {
            case Proto.SIDE_RIGHT: r.right -= geo.band; break;
            case Proto.SIDE_LEFT: r.left += geo.band; break;
            case Proto.SIDE_BOTTOM: r.bottom -= geo.band; break;
            default: r.top += geo.band;
        }
        return r;
    }

    /** Positions the panel under the projection in force; `hidden` 0 = in place, 1 = off the edge. */
    private void placePanel(SurfaceControl.Transaction t, float hidden) {
        if (layer == null || geo == null || cur == null) return;
        RectF r = new RectF(geo.panel);
        float off = hidden * geo.strip;
        switch (geo.uiSide) { // slide toward the panel's outer edge
            case Proto.SIDE_RIGHT: r.offset(-off, 0); break;
            case Proto.SIDE_LEFT: r.offset(off, 0); break;
            case Proto.SIDE_BOTTOM: r.offset(0, -off); break;
            default: r.offset(0, off);
        }
        place(t, layer, cur, r);
        t.setAlpha(layer.sc, panelAlpha);
        t.setVisibility(layer.sc, panelUp() && panelAlpha > 0f && (!stretched || animating));
    }

    /**
     * Whether the panel should show: the screen is on, or it shows the Always On Display and the
     * app has sent the dim sidebar for it. Caller holds the lock.
     */
    private boolean panelUp() {
        return screenOn || (dozing && conf.aod && aodFrame != null);
    }

    private void showPanel(boolean show) {
        if (layer == null) return;
        SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        t.setVisibility(layer.sc, show);
        t.apply();
    }

    /** OFF button square, panel-local: bottom end of a vertical sidebar, right end of a horizontal one. */
    private RectF offRect(int w, int h) {
        int z = Math.min(w, h);
        return h >= w ? new RectF(0, h - z, w, h) : new RectF(w - z, 0, w, h);
    }

    private void drawPanel() {
        if (layer == null || geo == null) return;
        Bitmap src = screenOn ? frame : aodFrame; // screen off: only ever the dim sidebar
        if (!screenOn && src == null) return;
        Canvas c;
        try {
            c = layer.surface.lockCanvas(null);
        } catch (RuntimeException e) {
            Log.w("lockCanvas: " + e);
            return;
        }
        try {
            c.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR);
            if (src != null && src.getWidth() == layer.w && src.getHeight() == layer.h) {
                c.drawBitmap(src, 0, 0, null);
            } else if (screenOn) {
                drawFallback(c, layer.w, layer.h);
            }
            if (screenOn && src == null) drawOffButton(c, layer.w, layer.h);
        } finally {
            layer.surface.unlockCanvasAndPost(c);
        }
    }

    /** Shown until the app connects: plain black, the line itself is the only accent. */
    private void drawFallback(Canvas c, int w, int h) {
        if (video == null) c.drawColor(Color.BLACK);
        else c.drawColor(0x8C000000); // let the video show, darkened
    }

    /** Power symbol as a 7x7 dot matrix, like the sidebar's clock. */
    private static final String[] POWER = {
            "...#...",
            ".#.#.#.",
            "#..#..#",
            "#.....#",
            "#.....#",
            ".#...#.",
            "..###..",
    };

    /**
     * The OFF button: a small, faint dot-matrix power symbol that stays out of the way. While it is
     * held, its dots light up from the bottom in the accent color; when all are lit, the sidebar turns off.
     */
    private void drawOffButton(Canvas c, int w, int h) {
        RectF z = offRect(w, h);
        float inset = geo.band; // keep it out of the line band
        switch (geo.uiSide) {
            case Proto.SIDE_RIGHT: z.right -= inset; break;
            case Proto.SIDE_LEFT: z.left += inset; break;
            case Proto.SIDE_BOTTOM: z.bottom -= inset; break;
            default: z.top += inset;
        }
        float pitch = Math.min(z.width(), z.height()) * 0.062f;
        float r = pitch * 0.3f;
        float x0 = z.centerX() - pitch * 3, y0 = z.centerY() - pitch * 3;
        float progress = holdStart == 0 ? 0f
                : Math.min(1f, (SystemClock.uptimeMillis() - holdStart) / (float) HOLD_OFF_MS);
        int total = 0;
        for (String row : POWER) for (int i = 0; i < row.length(); i++) if (row.charAt(i) == '#') total++;
        int lit = (int) Math.ceil(progress * total);
        int accent = conf.accent | 0xff000000;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int n = 0;
        for (int row = POWER.length - 1; row >= 0; row--) { // light up from the bottom
            for (int col = 0; col < 7; col++) {
                if (POWER[row].charAt(col) != '#') continue;
                p.setColor(n < lit ? accent : 0x40FFFFFF);
                c.drawCircle(x0 + col * pitch, y0 + row * pitch, n < lit ? r * 1.15f : r, p);
                n++;
            }
        }
    }

    private void sendGeometry() {
        Geometry g;
        boolean on, shiftOn, aod;
        synchronized (lock) {
            g = geo;
            on = screenOn;
            shiftOn = enabled && !stretched;
            aod = !on && dozing && conf.aod && shiftOn;
        }
        if (g == null || link == null) return;
        link.sendGeometry(g.panel.width(), g.panel.height(), g.uiSide, g.rotation, on, shiftOn,
                Math.min(g.panel.width(), g.panel.height()), g.band, aod);
    }

    // ---------------------------------------------------------------- OFF button

    private void holdDown() {
        synchronized (lock) {
            holdStart = SystemClock.uptimeMillis();
            drawPanel();
            if (holdTicker != null) holdTicker.cancel(false);
            holdTicker = timer.scheduleAtFixedRate(this::holdTick, 30, 30, TimeUnit.MILLISECONDS);
        }
    }

    private void holdTick() {
        boolean fire;
        synchronized (lock) {
            if (holdStart == 0) return;
            fire = SystemClock.uptimeMillis() - holdStart >= HOLD_OFF_MS;
            drawPanel();
            if (fire) holdRelease();
        }
        if (fire) turnOffByUser();
    }

    private void holdRelease() {
        synchronized (lock) {
            holdStart = 0;
            if (holdTicker != null) holdTicker.cancel(false);
            holdTicker = null;
            drawPanel();
        }
    }

    private void turnOffByUser() {
        Log.i("OFF button held: turning the shift off");
        conf.enabled = false;
        if (link != null) link.sendTurnedOff();
        runAnim(this::disable);
    }

    // ---------------------------------------------------------------- touch routing (touch thread)

    private static final boolean DEBUG_TOUCH = false;
    private static final int ROUTE_NONE = 0, ROUTE_PANEL = 1, ROUTE_FILL = 2, ROUTE_NATIVE = 3, ROUTE_OFF = 4;
    private int route = ROUTE_NONE;
    private int primaryId = -1;
    private long downTime;
    private float lastX, lastY; // panel-local or logical, depending on route

    @Override
    public void onTouchFrame(int count, int[] ids, float[] xs, float[] ys) {
        Geometry g;
        Geometry.Proj p;
        boolean panelLive, on;
        synchronized (lock) {
            g = geo;
            p = cur;
            on = enabled;
            panelLive = enabled && !stretched && !animating && screenOn;
            if (touch != null && g != null) {
                touch.natW = g.natW;
                touch.natH = g.natH;
            }
        }
        if (count == 0) {
            finishGesture();
            return;
        }
        if (g == null || p == null || (!on && route == ROUTE_NONE)) return;

        if (route == ROUTE_NONE) {
            primaryId = ids[0];
            float[] o = g.toOriented(xs[0], ys[0]);
            if (DEBUG_TOUCH) Log.i("down nat=" + (int) xs[0] + "," + (int) ys[0] + " o=" + (int) o[0] + "," + (int) o[1]
                    + " frame=" + g.touchFrame.toShortString() + " panel=" + g.panel.toShortString());
            if (panelLive && g.panel.contains((int) o[0], (int) o[1])) {
                lastX = o[0] - g.panel.left;
                lastY = o[1] - g.panel.top;
                if (offRect(g.panel.width(), g.panel.height()).contains(lastX, lastY)) {
                    route = ROUTE_OFF;
                    holdDown();
                } else {
                    route = ROUTE_PANEL;
                    link.sendTouch(MotionEvent.ACTION_DOWN, lastX, lastY);
                }
            } else if (conf.deadZone && on && !g.touchFrame.contains((int) o[0], (int) o[1])) {
                float[] l = p.toLogical(o[0], o[1]);
                if (l[0] >= 0 && l[1] >= 0 && l[0] < g.ui.width() && l[1] < g.ui.height()) {
                    route = ROUTE_FILL;
                    downTime = SystemClock.uptimeMillis();
                    lastX = l[0];
                    lastY = l[1];
                    Sys.touch(MotionEvent.ACTION_DOWN, downTime, lastX, lastY);
                    if (DEBUG_TOUCH) Log.i("fill down at logical " + (int) lastX + "," + (int) lastY);
                } else {
                    route = ROUTE_NATIVE;
                }
            } else {
                route = ROUTE_NATIVE;
            }
            return;
        }

        int i = indexOf(primaryId, count, ids);
        if (i < 0) { // primary finger lifted while others stay down
            finishGesture();
            route = ROUTE_NATIVE;
            return;
        }
        float[] o = g.toOriented(xs[i], ys[i]);
        if (route == ROUTE_OFF) {
            if (!g.panel.contains((int) o[0], (int) o[1])) { // slid off the button: cancel
                holdRelease();
                route = ROUTE_NATIVE;
            }
        } else if (route == ROUTE_PANEL) {
            lastX = o[0] - g.panel.left;
            lastY = o[1] - g.panel.top;
            link.sendTouch(MotionEvent.ACTION_MOVE, lastX, lastY);
        } else if (route == ROUTE_FILL) {
            if (count > 1 || g.touchFrame.contains((int) o[0], (int) o[1])) {
                // The system picks the touch up from here on; hand it over.
                Sys.touch(MotionEvent.ACTION_CANCEL, downTime, lastX, lastY);
                route = ROUTE_NATIVE;
                return;
            }
            float[] l = p.toLogical(o[0], o[1]);
            lastX = l[0];
            lastY = l[1];
            Sys.touch(MotionEvent.ACTION_MOVE, downTime, lastX, lastY);
        }
    }

    private void finishGesture() {
        if (route == ROUTE_PANEL) link.sendTouch(MotionEvent.ACTION_UP, lastX, lastY);
        else if (route == ROUTE_FILL) Sys.touch(MotionEvent.ACTION_UP, downTime, lastX, lastY);
        else if (route == ROUTE_OFF) holdRelease();
        route = ROUTE_NONE;
        primaryId = -1;
    }

    private static int indexOf(int id, int count, int[] ids) {
        for (int i = 0; i < count; i++) if (ids[i] == id) return i;
        return -1;
    }

    // ---------------------------------------------------------------- keyboard (SF callback thread)

    @Override
    public void onImeVisible(boolean visible) {
        imeVisible = visible;
        if (!Conf.KEYBOARD_FULL.equals(conf.keyboard)) return;
        runAnim(() -> setStretched(visible));
    }

    // ---------------------------------------------------------------- app link (link thread)

    @Override
    public String token() {
        return conf.token;
    }

    @Override
    public void onConnected() {
        Log.i("app connected");
        sendGeometry();
    }

    @Override
    public void onDisconnected() {
        if (link.connected()) return; // a short command connection ended; the panel's is still up
        Log.i("app disconnected");
        synchronized (lock) {
            if (frame != null) frame.recycle();
            frame = null;
            drawPanel();
        }
    }

    @Override
    public void onFrame(int w, int h, byte[] rgba) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.copyPixelsFromBuffer(ByteBuffer.wrap(rgba));
        synchronized (lock) {
            if (frame != null) frame.recycle();
            frame = b;
            drawPanel();
        }
    }

    @Override
    public void onAodFrame(int w, int h, byte[] rgba) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.copyPixelsFromBuffer(ByteBuffer.wrap(rgba));
        synchronized (lock) {
            if (aodFrame != null) aodFrame.recycle();
            aodFrame = b;
            if (screenOn || !dozing || !enabled || animating) return;
            drawPanel(); // picture first, then show it
            showPanel(panelUp() && !stretched);
        }
        // The display only takes new pictures while drawing (DOZE), not once it has frozen (DOZE_SUSPEND).
        int state = -1;
        try {
            state = Sys.display().state;
        } catch (RuntimeException ignored) {
        }
        Log.i("dim sidebar up, " + (SystemClock.uptimeMillis() - dozeSince) + " ms into Always On Display, display "
                + (state == Sys.STATE_DOZE ? "drawing" : state == Sys.STATE_DOZE_SUSPEND ? "frozen (shows at its next refresh)" : "state " + state));
    }

    @Override
    public void onAction(String a) {
        switch (a) {
            case Proto.A_BACK: Sys.key(KeyEvent.KEYCODE_BACK); break;
            case Proto.A_HOME: Sys.key(KeyEvent.KEYCODE_HOME); break;
            case Proto.A_RECENTS: Sys.key(KeyEvent.KEYCODE_APP_SWITCH); break;
            case Proto.A_SCREENSHOT: Sys.key(KeyEvent.KEYCODE_SYSRQ); break;
            case Proto.A_LOCK: Sys.key(KeyEvent.KEYCODE_SLEEP); break;
            case Proto.A_WAKE: Sys.key(KeyEvent.KEYCODE_WAKEUP); break;
            case Proto.A_NOTIFICATIONS: Sys.execAsync("cmd", "statusbar", "expand-notifications"); break;
            case Proto.A_QUICK_SETTINGS: Sys.execAsync("cmd", "statusbar", "expand-settings"); break;
            case Proto.A_RECORD_STOP: {
                Recorder r = recorder;
                String path = recordingOutputPath;
            
                if (r != null && !r.done()) {
                    r.stop();
                    waitForRecordingStop(r, path);
                }
                break;
            }
            case Proto.A_THERMAL_HOT:
                synchronized (lock) {
                    if (!hot) Log.i("phone is warm: video off");
                    hot = true;
                    releaseVideo();
                    drawPanel();
                }
                break;
            case Proto.A_THERMAL_OK:
                synchronized (lock) {
                    if (hot) {
                        Log.i("phone cooled down");
                        hot = false;
                        attachVideo();
                        drawPanel();
                    }
                }
                break;
            default:
                if (a.startsWith("capture-shot:")) {
                    saveInternalScreenshot(a.substring("capture-shot:".length()));
                    break;
                }
                if (a.startsWith("record-start:")) {
                    startRecording(a.substring("record-start:".length()));
                    break;
                }
                if (a.startsWith(Proto.A_QS)) {
                    quickSetting(a.substring(Proto.A_QS.length()));
                } else if (a.startsWith(Proto.A_NOTIFICATION)) {
                    String key = a.substring(Proto.A_NOTIFICATION.length());
                    if (!key.isEmpty() && key.length() <= 4096) {
                        new Thread(() -> {
                            String component = Conf.PACKAGE + "/.app.NotificationLaunchActivity";
                            String output = Sys.exec(
                                    "am", "start", "--user", "0", "-n", component,
                                    "--es", "notification_key", key
                            );
                            if (output.startsWith("error:") || output.contains("Error:")
                                    || output.contains("Exception")) {
                                Log.w("Could not start notification dispatcher for key " + key + "\n" + output);
                            } else {
                                Log.i("Started notification dispatcher for key " + key + "\n" + output);
                            }
                        }, "notification-dispatcher").start();
                    } else {
                        Log.w("Ignored invalid notification key");
                    }
                } else if (a.startsWith(Proto.A_LAUNCH)) {
                    String pkg = a.substring(Proto.A_LAUNCH.length());
                    if (pkg.matches("[A-Za-z0-9_.]+")) {
                        new Thread(() -> {
                            String resolved = Sys.exec(
                                    "cmd", "package", "resolve-activity", "--brief",
                                    "--user", "0",
                                    "-a", "android.intent.action.MAIN",
                                    "-c", "android.intent.category.LAUNCHER",
                                    "-p", pkg
                            );

                            String component = null;

                            for (String line : resolved.split("\n")) {
                                line = line.trim();
                                if (line.startsWith(pkg + "/")) {
                                    component = line;
                                    break;
                                }
                            }

                            if (component == null) {
                                Log.w("Could not resolve launcher for " + pkg + ": " + resolved);
                                return;
                            }

                            String output = Sys.exec(
                                    "am", "start", "--user", "0", "-n", component
                            );

                            Log.i("Launched " + pkg + " using " + component + "\n" + output);
                        }, "launch-app").start();
                    }
                } else {
                    Log.w("unknown action " + a);
                }
        }
    }

    /**
     * Quick-settings toggles for the sidebar's Quick settings theme. Only this fixed list of commands
     * can run; the tile name picks one, nothing from the message reaches a shell.
     */
    private static void quickSetting(String s) {
        int i = s.lastIndexOf(':');
        if (i < 0) return;
        String tile = s.substring(0, i);
        boolean on = s.substring(i + 1).equals("on");
        String[] cmd;
        switch (tile) {
            case "wifi": cmd = new String[] {"cmd", "wifi", "set-wifi-enabled", on ? "enabled" : "disabled"}; break;
            case "bluetooth": cmd = new String[] {"cmd", "bluetooth_manager", on ? "enable" : "disable"}; break;
            case "data": cmd = new String[] {"svc", "data", on ? "enable" : "disable"}; break;
            case "airplane": cmd = new String[] {"cmd", "connectivity", "airplane-mode", on ? "enable" : "disable"}; break;
            case "location": cmd = new String[] {"cmd", "location", "set-location-enabled", on ? "true" : "false"}; break;
            case "dnd": cmd = new String[] {"cmd", "notification", "set_dnd", on ? "priority" : "off"}; break;
            case "rotate": cmd = new String[] {"settings", "put", "system", "accelerometer_rotation", on ? "1" : "0"}; break;
            case "saver": cmd = new String[] {"cmd", "power", "set-mode", on ? "1" : "0"}; break;
            case "autobright": cmd = new String[] {"settings", "put", "system", "screen_brightness_mode", on ? "1" : "0"}; break;
            default:
                Log.w("unknown quick setting " + tile);
                return;
        }
        Sys.execAsync(cmd);
    }

    @Override
    public void onPause() {
        runAnim(this::disable);
    }

    @Override
    public void onReload() {
        runAnim(() -> {
            Conf old = conf;
            Conf next = Conf.load(dir);
            boolean layoutChanged = !next.edge.equals(old.edge) || next.strip != old.strip
                    || next.ref != old.ref || next.band != old.band;
            boolean wasOn;
            synchronized (lock) {
                wasOn = enabled;
            }
            if (wasOn && (layoutChanged || !next.enabled)) disable();
            boolean videoChanged = !next.video.equals(old.video);
            boolean videoMoved = next.videoPos != old.videoPos, loopChanged = next.videoLoop != old.videoLoop;
            conf = next;
            synchronized (lock) {
                if (enabled && layer != null) {
                    if (videoChanged) attachVideo();
                    else if (video != null) {
                        if (videoMoved) {
                            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                            video.place(t, videoRect(), conf.videoPos);
                            t.apply();
                        }
                        if (loopChanged) { // same video: no restart
                            video.setLoop(conf.videoLoop);
                            if (conf.videoLoop && screenOn && !hot) video.play();
                        }
                    }
                    drawPanel();
                }
            }
            if (conf.enabled && conf.isConfigured()) {
                enable();
            }
            if (imeVisible) setStretched(Conf.KEYBOARD_FULL.equals(conf.keyboard));
        });
    }

    @Override
    public void onQuit() {
        runAnim(() -> {
            disable();
            quit = true;
            Log.i("quit requested");
            System.exit(0);
        });
    }

    @Override
    public void onRestoreNow() {
        Log.i("phone shutting down: restoring now");
        restoreNow();
        System.exit(0);
    }

    // ---------------------------------------------------------------- emergency restore

    /** Called on SIGTERM, a crash, or shutdown: put the screen back without animating. */
    void restoreNow() {
        try {
            boolean wasOn;
            synchronized (lock) {
                releaseVideo();
                if (layer != null) layer.release();
                layer = null;
                wasOn = enabled || cur != null;
            }
            if (!wasOn) return;
            Sys.exec("wm", "size", "reset");
            SystemClock.sleep(250);
            Sys.Disp d = Sys.display();
            Geometry g = new Geometry(conf, d.rotation, d.natW, d.natH);
            synchronized (lock) {
                apply(g.identity());
                enabled = false;
            }
            restoreBackGesture();
            UNDO.delete();
            Log.i("restored the normal screen");
        } catch (Throwable t) {
            Log.e("restore", t);
        }
    }
}

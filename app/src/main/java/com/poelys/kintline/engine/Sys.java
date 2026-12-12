// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/** Display info, input injection and shell commands, running with root privileges. */
final class Sys {
    private Sys() {}

    static final int STATE_ON = 2; // android.view.Display.STATE_ON
    static final int STATE_DOZE = 3, STATE_DOZE_SUSPEND = 4; // Always On Display: drawing, frozen

    /** The screen shows the Always On Display (in either of its states). */
    static boolean dozing(int state) {
        return state == STATE_DOZE || state == STATE_DOZE_SUSPEND;
    }

    /** What the engine needs to know about the built-in display at one moment. */
    static final class Disp {
        int rotation, natW, natH, logicalW, logicalH, state, layerStack;

        boolean sameAs(Disp o) {
            return o != null && rotation == o.rotation && natW == o.natW && natH == o.natH
                    && logicalW == o.logicalW && logicalH == o.logicalH && layerStack == o.layerStack;
        }

        @Override
        public String toString() {
            return "rot=" + rotation + " panel=" + natW + "x" + natH + " logical=" + logicalW + "x" + logicalH
                    + " state=" + state;
        }
    }

    private static Object dmg;

    static Disp display() {
        try {
            if (dmg == null) {
                dmg = Refl.callStatic(Class.forName("android.hardware.display.DisplayManagerGlobal"), "getInstance");
            }
            Object info = Refl.call(dmg, "getDisplayInfo", 0);
            Disp d = new Disp();
            d.rotation = (Integer) Refl.get(info, "rotation");
            d.logicalW = (Integer) Refl.get(info, "logicalWidth");
            d.logicalH = (Integer) Refl.get(info, "logicalHeight");
            d.state = (Integer) Refl.get(info, "state");
            d.layerStack = (Integer) Refl.get(info, "layerStack");
            android.view.Display.Mode mode = (android.view.Display.Mode) Refl.call(info, "getMode");
            d.natW = mode.getPhysicalWidth();
            d.natH = mode.getPhysicalHeight();
            if (d.natW > d.natH && (d.rotation == 0 || d.rotation == 2) && d.logicalW < d.logicalH) {
                // Modes are reported in the panel's natural orientation; guard against odd vendors.
                int t = d.natW; d.natW = d.natH; d.natH = t;
            }
            return d;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object inputManager;

    private static Object im() throws ReflectiveOperationException {
        if (inputManager == null) {
            try {
                inputManager = Refl.callStatic(Class.forName("android.hardware.input.InputManagerGlobal"), "getInstance");
            } catch (ClassNotFoundException e) { // Android 13 and older
                inputManager = Refl.callStatic(Class.forName("android.hardware.input.InputManager"), "getInstance");
            }
        }
        return inputManager;
    }

    static boolean inject(android.view.InputEvent ev) {
        try {
            return (Boolean) Refl.call(im(), "injectInputEvent", ev, 0 /* INJECT_INPUT_EVENT_MODE_ASYNC */);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w("inject failed: " + e);
            return false;
        }
    }

    /** Injects one touchscreen event in logical display coordinates. */
    static void touch(int action, long downTime, float x, float y) {
        MotionEvent ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0);
        ev.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        // Injection is in logical coordinates only when the display is named explicitly.
        Refl.call(ev, "setDisplayId", 0);
        inject(ev);
        ev.recycle();
    }

    static void key(int code) {
        long now = SystemClock.uptimeMillis();
        KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, 0,
                KeyCharacterMapVirtual(), 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD);
        KeyEvent up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP);
        inject(down);
        inject(up);
    }

    private static int KeyCharacterMapVirtual() {
        return android.view.KeyCharacterMap.VIRTUAL_KEYBOARD;
    }

    /** Runs a shell command with the engine's privileges and returns its output. */
    static String exec(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
            }
            int exitCode = p.waitFor();
            return "exit=" + exitCode + "\n" + sb;
        } catch (Exception e) {
            return "error: " + e;
        }
    }

    static void execAsync(String... cmd) {
        new Thread(() -> {
            exec(cmd);
        }, "exec").start();
    }
}

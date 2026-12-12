// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/**
 * Reads the touchscreen's raw evdev stream with the engine's privileged access. The system keeps
 * receiving the same events: this reader never grabs the device, it only watches.
 *
 * Multi-touch protocol B. Coordinates are converted to natural panel pixels before the router
 * sees them.
 */
final class TouchReader extends Thread {
    interface Sink {
        /** One report: active pointers as natural panel pixels, in slot order. */
        void onTouchFrame(int count, int[] ids, float[] xs, float[] ys);
    }

    private static final int EV_SYN = 0, EV_ABS = 3, SYN_REPORT = 0;
    private static final int ABS_MT_SLOT = 0x2f, ABS_MT_POSITION_X = 0x35, ABS_MT_POSITION_Y = 0x36,
            ABS_MT_TRACKING_ID = 0x39;
    private static final int SLOTS = 16;

    private final Sink sink;
    private final String path;
    private final int minX, maxX, minY, maxY;
    volatile int natW = 1, natH = 1;

    private TouchReader(Sink sink, String path, int[] range) {
        super("touch");
        setDaemon(true);
        this.sink = sink;
        this.path = path;
        minX = range[0]; maxX = range[1]; minY = range[2]; maxY = range[3];
    }

    /** Finds the built-in touchscreen: a direct-input device with multi-touch X, not a pen. */
    static TouchReader open(Sink sink) {
        String best = fromSysfs();
        if (best == null) {
            // Some vendors' SELinux policy (e.g. Samsung S21 FE) denies the engine access to sysfs,
            // while getevent -p may still expose the device information.
            best = fromGetevent(Sys.exec("getevent", "-p"));
            if (best != null) Log.i("touchscreen found via getevent -p (sysfs not readable)");
        }
        if (best == null) return null;
        int[] range = axisRange(Sys.exec("getevent", "-p", best));
        Log.i("touchscreen " + best + " x=" + range[0] + ".." + range[1] + " y=" + range[2] + ".." + range[3]);
        return new TouchReader(sink, best, range);
    }

    private static String fromSysfs() {
        File[] devs = new File("/sys/class/input").listFiles();
        if (devs == null) return null;
        String best = null;
        int bestScore = -1;
        for (File d : devs) {
            String n = d.getName();
            if (!n.startsWith("event")) continue;
            String name = read(new File(d, "device/name")).toLowerCase(Locale.US);
            long props = parseHexLow(read(new File(d, "device/properties")));
            if ((props & 0x2) == 0) continue; // INPUT_PROP_DIRECT
            if (!hasBit(read(new File(d, "device/capabilities/abs")), ABS_MT_POSITION_X)) continue;
            if (name.contains("pen") || name.contains("stylus") || name.contains("wacom")) continue;
            int score = name.contains("touch") ? 2 : 1;
            if (score > bestScore) {
                bestScore = score;
                best = "/dev/input/" + n;
            }
        }
        return best;
    }

    /**
     * Same choice as {@link #fromSysfs}, made from the output of {@code getevent -p}: one block per
     * device, starting with "add device N: /dev/input/eventN".
     */
    static String fromGetevent(String out) {
        String best = null;
        int bestScore = -1;
        String[] blocks = out.split("add device ");
        for (int b = 1; b < blocks.length; b++) {
            String block = blocks[b];
            int colon = block.indexOf(':'), nl = block.indexOf('\n');
            if (colon < 0 || (nl >= 0 && colon > nl)) continue;
            String node = block.substring(colon + 1, nl < 0 ? block.length() : nl).trim();
            if (!node.startsWith("/dev/input/")) continue;
            if (!block.contains("INPUT_PROP_DIRECT")) continue;
            if (axisLine(block, "0035") == null) continue; // ABS_MT_POSITION_X
            String name = quoted(block, "name:").toLowerCase(Locale.US);
            if (name.contains("pen") || name.contains("stylus") || name.contains("wacom")) continue;
            int score = name.contains("touch") ? 2 : 1;
            if (score > bestScore) {
                bestScore = score;
                best = node;
            }
        }
        return best;
    }

    /** {minX, maxX, minY, maxY} of the multi-touch axes, from {@code getevent -p <device>}. */
    static int[] axisRange(String out) {
        int[] r = {0, 4095, 0, 4095};
        String x = axisLine(out, "0035"), y = axisLine(out, "0036");
        if (x != null) { r[0] = num(x, "min ", r[0]); r[1] = num(x, "max ", r[1]); }
        if (y != null) { r[2] = num(y, "min ", r[2]); r[3] = num(y, "max ", r[3]); }
        return r;
    }

    /**
     * The ABS line for one axis code, or null. The first axis shares its line with the section
     * header ("ABS (0003): 0035  : value 0, min 0, max 4095, ..."), so a prefix ending in ':' is
     * skipped before comparing.
     */
    private static String axisLine(String out, String code) {
        boolean inAbs = false;
        for (String line : out.split("\n")) {
            String t = line.trim();
            if (t.startsWith("ABS (")) {
                inAbs = true;
                t = t.substring(t.indexOf(':') + 1).trim();
            } else if (t.matches("^[A-Z]+ \\([0-9a-fA-F]{4}\\):.*") || t.startsWith("input props")) {
                inAbs = false; // another event type's section
            }
            if (inAbs && t.startsWith(code) && t.contains("max ")) return t;
        }
        return null;
    }

    private static String quoted(String block, String key) {
        for (String line : block.split("\n")) {
            String t = line.trim();
            if (!t.startsWith(key)) continue;
            int a = t.indexOf('"'), b = t.lastIndexOf('"');
            return a >= 0 && b > a ? t.substring(a + 1, b) : t.substring(key.length()).trim();
        }
        return "";
    }

    @Override
    public void run() {
        int[] ids = new int[SLOTS], xs = new int[SLOTS], ys = new int[SLOTS];
        java.util.Arrays.fill(ids, -1);
        int slot = 0;
        int[] outIds = new int[SLOTS];
        float[] outX = new float[SLOTS], outY = new float[SLOTS];
        byte[] buf = new byte[24 * 64];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        try (FileInputStream in = new FileInputStream(path)) {
            while (!isInterrupted()) {
                int n = in.read(buf);
                if (n <= 0) break;
                for (int off = 0; off + 24 <= n; off += 24) {
                    int type = bb.getShort(off + 16) & 0xffff;
                    int code = bb.getShort(off + 18) & 0xffff;
                    int value = bb.getInt(off + 20);
                    if (type == EV_ABS) {
                        if (code == ABS_MT_SLOT) slot = Math.max(0, Math.min(SLOTS - 1, value));
                        else if (code == ABS_MT_TRACKING_ID) ids[slot] = value;
                        else if (code == ABS_MT_POSITION_X) xs[slot] = value;
                        else if (code == ABS_MT_POSITION_Y) ys[slot] = value;
                    } else if (type == EV_SYN && code == SYN_REPORT) {
                        int c = 0;
                        float sx = (float) natW / (maxX - minX + 1), sy = (float) natH / (maxY - minY + 1);
                        for (int s = 0; s < SLOTS; s++) {
                            if (ids[s] < 0) continue;
                            outIds[c] = ids[s];
                            outX[c] = (xs[s] - minX) * sx;
                            outY[c] = (ys[s] - minY) * sy;
                            c++;
                        }
                        try {
                            sink.onTouchFrame(c, outIds, outX, outY);
                        } catch (RuntimeException e) {
                            Log.e("touch router", e);
                        }
                    }
                }
            }
        } catch (IOException e) {
            Log.e("touch read " + path, e);
        }
    }

    private static int num(String s, String key, int fallback) {
        int i = s.indexOf(key);
        if (i < 0) return fallback;
        int j = i + key.length(), k = j;
        while (k < s.length() && (Character.isDigit(s.charAt(k)) || s.charAt(k) == '-')) k++;
        try {
            return Integer.parseInt(s.substring(j, k));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String read(File f) {
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    private static long parseHexLow(String s) {
        String[] w = s.trim().split("\\s+");
        try {
            return Long.parseLong(w[w.length - 1], 16);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Capability bitmaps are space-separated longs, most significant word first. */
    private static boolean hasBit(String bitmap, int bit) {
        String[] w = bitmap.trim().split("\\s+");
        int word = bit / 64, idx = w.length - 1 - word;
        if (idx < 0) return false;
        try {
            long v = Long.parseUnsignedLong(w[idx], 16);
            return (v & (1L << (bit % 64))) != 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}

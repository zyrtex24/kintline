// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.shared;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Properties;

/**
 * Settings shared by the app (writes them) and the engine (reads them).
 *
 * The file lives in the app's external files dir, e.g.
 * /sdcard/Android/data/com.poelys.kintline/files/kintline.conf, which the app can write without any
 * permission and the root engine can read. Other apps cannot read it.
 */
public final class Conf {
    public static final String PACKAGE = "com.poelys.kintline";
    public static final String FILE = "kintline.conf";
    public static final String DEFAULT_DIR = "/sdcard/Android/data/" + PACKAGE + "/files";

    /** Which physical edge (in the phone's natural, upright orientation) the dead sidebar is on. */
    public static final String EDGE_LEFT = "left";
    public static final String EDGE_RIGHT = "right";
    public static final String EDGE_TOP = "top";
    public static final String EDGE_BOTTOM = "bottom";

    public String token = "";
    public int port = 47474;

    /** Shared abstract Unix-domain socket name used by the app and its engine. */
    public static String socketName(int port) {
        return "kintline_" + port;
    }
    public String edge = EDGE_LEFT;
    /** sidebar thickness in pixels, measured when the panel was {@link #ref} pixels across. */
    public int strip = 0;
    /** Panel width (left/right edge) or height (top/bottom edge) in px when {@link #strip} was measured. */
    public int ref = 0;
    /**
     * Thickness of the band holding the line(s), at the inner end of the sidebar, in px at {@link #ref}.
     * Calibration: "lines start" marker = sidebar - band, "lines end" marker = sidebar.
     */
    public int band = 0;
    /** Fill gestures that start in the band the system's touch filter ignores. */
    public boolean deadZone = true;
    /** ARGB accent, defaults to a bright "line green". */
    public int accent = 0xFF39FF5A;
    /** Whether the user wants the shift on. The sidebar's OFF button and the app's switch flip it. */
    public boolean enabled = true;
    /** "compact": keyboard stays beside the sidebar. "full": the screen widens while typing. */
    public String keyboard = KEYBOARD_COMPACT;

    /** Optional video behind the sidebar (a file the engine can read), "" for none. */
    public String video = "";
    /** Which part of the video the sidebar shows, 0-100 along its long side. */
    public int videoPos = 50;
    /** Loop while the screen is on, instead of playing once per wake-up. */
    public boolean videoLoop = false;
    /** A dim sidebar on the Always On Display, when the phone shows one. */
    public boolean aod = true;

    public static final String KEYBOARD_COMPACT = "compact";
    public static final String KEYBOARD_FULL = "full";

    public boolean isVertical() {
        return EDGE_LEFT.equals(edge) || EDGE_RIGHT.equals(edge);
    }

    /** Calibrated, and the sidebar is a sane size: at least 1% and at most 40% of the panel. */
    public boolean isConfigured() {
        return strip > 0 && ref > 0 && strip * 100 >= ref && strip * 100 <= ref * 40;
    }

    /** sidebar thickness scaled to the panel's current resolution (users may switch FHD/QHD). */
    public int stripFor(int across) {
        if (!isConfigured()) return 0;
        return Math.round(strip * (float) across / ref);
    }

    /** Line band thickness scaled the same way, never more than the sidebar. */
    public int bandFor(int across) {
        if (!isConfigured()) return 0;
        return Math.min(stripFor(across), Math.round(Math.max(0, band) * (float) across / ref));
    }

    public static Conf load(File dir) {
        Conf c = new Conf();
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(new File(dir, FILE))) {
            p.load(in);
        } catch (IOException e) {
            return c;
        }
        c.token = p.getProperty("token", c.token);
        c.port = intOf(p, "port", c.port);
        c.edge = p.getProperty("edge", c.edge);
        c.strip = intOf(p, "strip", c.strip);
        c.ref = intOf(p, "ref", c.ref);
        c.band = intOf(p, "band", c.band);
        c.enabled = Boolean.parseBoolean(p.getProperty("enabled", String.valueOf(c.enabled)));
        c.keyboard = KEYBOARD_FULL.equals(p.getProperty("keyboard")) ? KEYBOARD_FULL : KEYBOARD_COMPACT;
        c.deadZone = Boolean.parseBoolean(p.getProperty("deadzone", String.valueOf(c.deadZone)));
        c.video = p.getProperty("video", "").trim();
        c.videoPos = intOf(p, "videopos", c.videoPos);
        c.videoLoop = Boolean.parseBoolean(p.getProperty("videoloop", "false"));
        c.aod = Boolean.parseBoolean(p.getProperty("aod", "true"));
        try {
            c.accent = (int) Long.parseLong(p.getProperty("accent", Integer.toHexString(c.accent)), 16);
        } catch (NumberFormatException ignored) {
        }
        return c;
    }

    public void save(File dir) throws IOException {
        Properties p = new Properties();
        p.setProperty("token", token);
        p.setProperty("port", String.valueOf(port));
        p.setProperty("edge", edge);
        p.setProperty("strip", String.valueOf(strip));
        p.setProperty("ref", String.valueOf(ref));
        p.setProperty("band", String.valueOf(band));
        p.setProperty("deadzone", String.valueOf(deadZone));
        p.setProperty("enabled", String.valueOf(enabled));
        p.setProperty("keyboard", keyboard);
        p.setProperty("accent", Integer.toHexString(accent));
        p.setProperty("video", video == null ? "" : video);
        p.setProperty("videopos", String.valueOf(videoPos));
        p.setProperty("videoloop", String.valueOf(videoLoop));
        p.setProperty("aod", String.valueOf(aod));
        dir.mkdirs();
        File tmp = new File(dir, FILE + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            p.store(out, "Kintline settings (written by the app, read by the engine)");
        }
        if (!tmp.renameTo(new File(dir, FILE))) throw new IOException("rename failed");
    }

    private static int intOf(Properties p, String k, int def) {
        try {
            return Integer.parseInt(p.getProperty(k, String.valueOf(def)).trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.shared;

/**
 * Wire protocol between the app and the engine over a local abstract Unix-domain socket.
 * Every message is one type byte followed by a payload written with DataOutputStream.
 */
public final class Proto {
    private Proto() {}

    // app -> engine
    /** UTF token. Must be the first message; the engine drops the connection otherwise. */
    public static final byte HELLO = 'H';
    /** int width, int height, int byteCount, RGBA_8888 bytes (row-packed, no stride). */
    public static final byte FRAME = 'F';
    /** Same as FRAME: the dim sidebar for the Always On Display. Sent only while GEOMETRY says aod. */
    public static final byte FRAME_AOD = 'D';
    /** UTF action name, see {@link #A_BACK} and friends. */
    public static final byte ACTION = 'A';
    /** Undo the shift temporarily (calibration screen). */
    public static final byte PAUSE = 'P';
    /** Re-read kintline.conf and apply it (also ends a pause). */
    public static final byte RELOAD = 'R';
    /** Restore the normal screen and exit. */
    public static final byte QUIT = 'Q';
    /** Phone is shutting down: restore instantly (no animation) so it boots back to normal. */
    public static final byte RESTORE_NOW = 'X';

    /**
     * What this build speaks. The engine runs from its own copy of the app, so after an app update
     * it can be older than the app: the app reads its VERSION and talks the engine's language.
     * 1: no VERSION message. 2: VERSION, GEOMETRY ends with aod, FRAME_AOD.
     */
    public static final int PROTOCOL = 2;

    // engine -> app
    /** int protocol: the engine's first message (from protocol 2 on). */
    public static final byte VERSION = 'V';
    /**
     * int panelW, int panelH, int uiSide, int rotation, boolean screenOn, boolean shiftOn,
     * int offZone (px at the far end of the sidebar that the engine keeps for its OFF button),
     * int band (px of the line band along the UI-side edge; keep content out of it),
     * boolean aod (protocol 2: the screen is on the Always On Display and wants the dim sidebar).
     */
    public static final byte GEOMETRY = 'G';
    /** int action (MotionEvent.ACTION_*), float x, float y in panel pixels. */
    public static final byte TOUCH = 'T';
    /** UTF status line. */
    public static final byte STATUS = 'S';
    /** The user held the sidebar's OFF button: the shift is now off (the engine keeps running). */
    public static final byte TURNED_OFF = 'O';

    /** Which side of the panel faces the UI (where the line is). Panel-local, as the user sees it. */
    public static final int SIDE_LEFT = 0, SIDE_TOP = 1, SIDE_RIGHT = 2, SIDE_BOTTOM = 3;

    public static final String A_BACK = "back";
    public static final String A_HOME = "home";
    public static final String A_RECENTS = "recents";
    public static final String A_NOTIFICATIONS = "notifications";
    public static final String A_QUICK_SETTINGS = "quicksettings";
    public static final String A_SCREENSHOT = "screenshot";
    public static final String A_LOCK = "lock";
    /** The phone is warm: stop anything optional (video). */
    public static final String A_THERMAL_HOT = "thermal:hot";
    /** Cooled down again. */
    public static final String A_THERMAL_OK = "thermal:ok";
    /** "record:" + seconds: film the panel, sidebar included, to /data/local/tmp/kintline-demo.mp4 (for demos). */
    public static final String A_RECORD = "record:";
    public static final String A_RECORD_STOP = "record-stop";
    /** "launch:" + package name. */
    public static final String A_LAUNCH = "launch:";
    /** "notification:" + notification key: ask the root engine to open the visible dispatcher. */
    public static final String A_NOTIFICATION = "notification:";
    /** "qs:" + tile + ":on" or ":off": a quick setting the app may not change itself (see Engine.quickSetting). */
    public static final String A_QS = "qs:";
    /** Turn the screen on, so the sidebar can flash for a message that came in while it was off. */
    public static final String A_WAKE = "wake";
}

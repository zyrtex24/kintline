// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.view.Display;
import android.view.WindowManager;
import android.graphics.ImageDecoder;
import android.net.Uri;

import com.poelys.kintline.shared.Conf;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * App-side settings. Everything the engine needs goes into the shared {@link Conf} file; panel
 * look and buttons only matter to the app and live in SharedPreferences.
 */
public final class Settings {
    private Settings() {}

    public static final String[] ALL_BUTTONS = {
            "back", "home", "recents", "notifications", "quicksettings","screenshot",
            "screenrecord","playpause", "volup", "voldown", "lock"};
    private static final String DEFAULT_BUTTONS = "notifications,home,recents,screenshot";

    /** Line green, paper white, signal orange, amber, ice blue, alarm red. */
    public static final int[] ACCENTS = {0xFF39FF5A, 0xFFEDEDED, 0xFFFF6B1A, 0xFFFFC23D, 0xFF5CD6FF, 0xFFFF3B30};

    public static File dir(Context c) {
        File d = c.getExternalFilesDir(null);
        if (d == null) d = new File(Conf.DEFAULT_DIR);
        d.mkdirs();
        return d;
    }

    /** Loads the shared config, creating it (with a fresh random token) on first run. */
    public static Conf conf(Context c) {
        File d = dir(c);
        Conf conf = Conf.load(d);
        if (conf.token.isEmpty()) {
            byte[] b = new byte[16];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            conf.token = sb.toString();
            if (!new File(d, Conf.FILE).exists()) conf.enabled = false; // nothing calibrated yet
            save(c, conf);
        }
        return conf;
    }

    public static void save(Context c, Conf conf) {
        try {
            conf.save(dir(c));
        } catch (IOException e) {
            android.util.Log.w("Kintline", "saving settings failed", e);
        }
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("panel", Context.MODE_PRIVATE);
    }

    // ---------------------------------------------------------------- screen capture

    private static final String DEFAULT_CAPTURE_PATH =
        "/storage/emulated/0/Pictures/Kintline";

    public static String capturePath(Context c) {
        return prefs(c).getString("capture_path", DEFAULT_CAPTURE_PATH);
    }

    public static void setCapturePath(Context c, String path) {
        if (path != null && !path.trim().isEmpty()) {
            prefs(c).edit().putString("capture_path", path.trim()).apply();
        }
    }

    public static int captureResolution(Context c) {
        return prefs(c).getInt("capture_resolution", 0);
    }

    public static void setCaptureResolution(Context c, int value) {
        prefs(c).edit().putInt("capture_resolution",
                Math.max(0, Math.min(4, value))).apply();
    }

    public static int captureFps(Context c) {
        return prefs(c).getInt("capture_fps", 30);
    }

    public static void setCaptureFps(Context c, int value) {
        if (value == 24 || value == 30 || value == 45
                || value == 60 || value == 90 || value == 120) {
            prefs(c).edit().putInt("capture_fps", value).apply();
        }
    }

    /** Frame rates the device advertises for AVC at the selected recording size. */
    public static int[] captureFpsOptions(Context c) {
        Point size = new Point();
        try {
            WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            Display display = wm.getDefaultDisplay();
            display.getRealSize(size);
        } catch (RuntimeException ignored) {
        }
        int w = Math.max(2, size.x);
        int h = Math.max(2, size.y);
        if (w == 2 && h == 2) {
            android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
            w = Math.max(2, dm.widthPixels);
            h = Math.max(2, dm.heightPixels);
        }

        int resolution = captureResolution(c);
        int shortEdge = resolution == 1 ? 1080
                : resolution == 2 ? 864
                : resolution == 3 ? 720
                : resolution == 4 ? 576 : 0;
        if (shortEdge > 0) {
            float scale = Math.min(1f, shortEdge / (float) Math.min(w, h));
            w = Math.max(2, Math.round(w * scale) & ~1);
            h = Math.max(2, Math.round(h * scale) & ~1);
        } else {
            w &= ~1;
            h &= ~1;
        }

        int[] candidates = {24, 30, 45, 60, 90, 120};
        java.util.ArrayList<Integer> supported = new java.util.ArrayList<>();
        try {
            MediaCodecInfo[] codecs = new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos();
            for (int fps : candidates) {
                boolean found = false;
                for (MediaCodecInfo codec : codecs) {
                    if (!codec.isEncoder()) continue;
                    for (String type : codec.getSupportedTypes()) {
                        if (!MediaFormat.MIMETYPE_VIDEO_AVC.equalsIgnoreCase(type)) continue;
                        try {
                            MediaCodecInfo.VideoCapabilities vc = codec
                                    .getCapabilitiesForType(type).getVideoCapabilities();
                            if (vc != null && (vc.areSizeAndRateSupported(w, h, fps)
                                    || vc.areSizeAndRateSupported(h, w, fps))) {
                                found = true;
                                break;
                            }
                        } catch (RuntimeException ignored) {
                        }
                    }
                    if (found) break;
                }
                if (found) supported.add(fps);
            }
        } catch (RuntimeException ignored) {
        }

        if (supported.isEmpty()) {
            return new int[]{24, 30, 60};
        }
        int[] result = new int[supported.size()];
        for (int i = 0; i < result.length; i++) result[i] = supported.get(i);
        return result;
    }

    // Whether the Apps widget should display full-color launcher artwork or monochrome glyphs.
    public static boolean useLauncherAppIcons(Context c) {
        return prefs(c).getBoolean("use_launcher_app_icons", false);
    }

    public static void setUseLauncherAppIcons(Context c, boolean enabled) {
        prefs(c).edit().putBoolean("use_launcher_app_icons", enabled).apply();
    }

    /** User-defined accent swatches, stored as comma-separated six-digit RGB values. */
    public static List<Integer> customAccents(Context c) {
        String raw = prefs(c).getString("custom_accents", "");
        List<Integer> colors = new ArrayList<>();
        for (String item : raw.split(",")) {
            try {
                if (!item.trim().isEmpty()) colors.add(0xFF000000 | (Integer.parseInt(item.trim(), 16) & 0xFFFFFF));
            } catch (NumberFormatException ignored) { }
        }
        return colors;
    }

    public static void setCustomAccents(Context c, List<Integer> colors) {
        StringBuilder raw = new StringBuilder();
        for (int color : colors) {
            if (raw.length() > 0) raw.append(',');
            raw.append(String.format(java.util.Locale.US, "%06X", color & 0xFFFFFF));
        }
        prefs(c).edit().putString("custom_accents", raw.toString()).apply();
    }

    public static List<String> buttons(Context c) {
        String s = prefs(c).getString("buttons", DEFAULT_BUTTONS);
        List<String> out = new ArrayList<>();
        for (String b : s.split(",")) if (!b.isEmpty() && Arrays.asList(ALL_BUTTONS).contains(b)) out.add(b);
        return out;
    }

    public static void setButtons(Context c, List<String> buttons) {
        prefs(c).edit().putString("buttons", String.join(",", buttons)).apply();
    }

    // Per-element size adjustments are additive offsets, not scale factors.
    // Values are stored as user-entered offsets such as "+2dp", "-1dp", or "0".
    public static String sizeAdjustment(Context c, String key) {
        return prefs(c).getString("size_adjust_" + key, "0dp");
    }
    public static void setSizeAdjustment(Context c, String key, String value) {
        prefs(c).edit().putString("size_adjust_" + key, value == null ? "0dp" : value.trim()).apply();
    }
    public static float sizeAdjustmentDp(Context c, String key) {
        String value = sizeAdjustment(c, key).trim().toLowerCase(java.util.Locale.ROOT);
        try {
            String number = value.replaceAll("dp$", "").trim();
            float amount = Float.parseFloat(number);
            if (!Float.isFinite(amount)) return 0f;
            return amount * c.getResources().getDisplayMetrics().density;
        } catch (RuntimeException ignored) {
            return 0f;
        }
    }

    public static float appIconAdjustmentDp(Context c) { return sizeAdjustmentDp(c, "app_icons"); }
    public static float controlAdjustmentDp(Context c) { return sizeAdjustmentDp(c, "controls"); }
    public static float clockAdjustmentDp(Context c) { return sizeAdjustmentDp(c, "clock"); }
    public static float batteryAdjustmentDp(Context c) { return sizeAdjustmentDp(c, "battery"); }
    public static float notificationAdjustmentDp(Context c) { return sizeAdjustmentDp(c, "notification"); }
    public static float playerTextAdjustmentDp(Context c) { return sizeAdjustmentDp(c, "player_text"); }

    /** Whether the sidebar shows messages (the Messages block is on it). */
    public static boolean showNotifications(Context c) {
        return blocks(c).contains("notifications");
    }

    // ---------------------------------------------------------------- sidebar themes

    /** What the sidebar is: clock and buttons, a music player, app shortcuts, or quick settings. */
    public static final String LAYOUT_CLASSIC = "classic", LAYOUT_PLAYER = "player", LAYOUT_APPS = "apps", LAYOUT_QUICK = "quick", LAYOUT_FULL = "full";
    public static final String[] LAYOUTS = {LAYOUT_CLASSIC, LAYOUT_PLAYER, LAYOUT_APPS, LAYOUT_QUICK, LAYOUT_FULL};

    public static String layout(Context c) {
        String l = prefs(c).getString("layout", LAYOUT_CLASSIC);
        return Arrays.asList(LAYOUTS).contains(l) || l.equals(LAYOUT_CUSTOM) ? l : LAYOUT_CLASSIC;
    }

    /** The blocks a sidebar can be built from. */
    public static final String[] ALL_BLOCKS = {"clock", "date", "battery", "notifications", "player", "apps", "tiles", "buttons", "line", "space"};
    public static final String LAYOUT_CUSTOM = "custom";

    public static String blockLabel(String id) {
        switch (id) {
            case "clock": return "Clock";
            case "date": return "Date";
            case "battery": return "Battery";
            case "notifications": return "Notif";
            case "player": return "Player";
            case "apps": return "Apps";
            case "tiles": return "QS Tiles";
            case "buttons": return "Buttons";
            case "line": return "Line";
            case "space": return "Space";
            default: return id;
        }
    }

    /** The blocks each theme starts from. */
    public static String preset(String layout) {
        switch (layout) {
            case LAYOUT_PLAYER: return "clock,date,battery,space,player";
            case LAYOUT_APPS: return "clock,date,battery,space,apps";
            case LAYOUT_QUICK: return "clock,date,battery,space,tiles";
            case LAYOUT_FULL: return "notifications,line,clock,date,battery,line,player,line,tiles,line,buttons,line,apps,line";
            default: return "clock,date,battery,player,buttons";
        }
    }

    /** The sidebar's blocks, top to bottom (or left to right). */
    public static List<String> blocks(Context c) {
        String s = prefs(c).getString("blocks", null);
        if (s == null) s = preset(layout(c));
        List<String> out = new ArrayList<>();
        for (String b : s.split(",")) if (Arrays.asList(ALL_BLOCKS).contains(b)) out.add(b);
        return out;
    }

    /** Saves an arrangement. It keeps a theme's name while it matches that theme, otherwise it is "custom". */
    public static void setBlocks(Context c, List<String> blocks) {
        String s = String.join(",", blocks);
        String layout = LAYOUT_CUSTOM;
        for (String l : LAYOUTS) if (preset(l).equals(s)) layout = l;
        prefs(c).edit().putString("blocks", s).putString("layout", layout).apply();
    }

    public static void applyPreset(Context c, String layout) {
        prefs(c).edit().putString("layout", layout).putString("blocks", preset(layout)).apply();
    }

    public static final String[] ALL_TILES = {
            "wifi", "bluetooth", "data", "airplane", "location", "dnd", "rotate", "saver", "autobright", "torch"};
    private static final String DEFAULT_TILES = "airplane,data,wifi,bluetooth,location,torch";

    public static List<String> tiles(Context c) {
        SharedPreferences p = prefs(c);
        List<String> out = new ArrayList<>();

        for (String t : p.getString("tiles", DEFAULT_TILES).split(",")) {
            if (Arrays.asList(ALL_TILES).contains(t) && !out.contains(t)) {
                out.add(t);
            }
        }

        return out;
    }

    public static void setTiles(Context c, List<String> tiles) {
        prefs(c).edit().putString("tiles", String.join(",", tiles)).apply();
    }

    public static final int MAX_APPS = 10;

    /** Apps on the Apps sidebar, in order. Until the user picks, the phone's own dialer, messages, camera and browser. */
    public static List<String> apps(Context c) {
        String s = prefs(c).getString("apps", null);
        if (s == null) return defaultApps(c);
        List<String> out = new ArrayList<>();
        for (String p : s.split(",")) if (!p.isEmpty()) out.add(p);
        return out;
    }

    public static void setApps(Context c, List<String> apps) {
        prefs(c).edit().putString("apps", String.join(",", apps)).apply();
    }

    private static List<String> defaultApps(Context c) {
        android.content.pm.PackageManager pm = c.getPackageManager();
        android.content.Intent[] probes = {
                new android.content.Intent(android.content.Intent.ACTION_DIAL),
                new android.content.Intent(android.content.Intent.ACTION_SENDTO, Uri.parse("smsto:")),
                new android.content.Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
                new android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://example.com")),
                new android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_APP_GALLERY),
                new android.content.Intent(android.provider.Settings.ACTION_SETTINGS)};
        List<String> out = new ArrayList<>();
        for (android.content.Intent i : probes) {
            try {
                android.content.pm.ResolveInfo ri = pm.resolveActivity(i, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals("android") || out.contains(pkg) || pm.getLaunchIntentForPackage(pkg) == null) continue;
                out.add(pkg);
            } catch (RuntimeException ignored) {
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- miscellaneous

    /** Empty means every media app is eligible. */
    static List<String> mediaApps(Context c) {
        String raw = prefs(c).getString("media_apps", "");
        List<String> out = new ArrayList<>();
        if (!raw.isEmpty()) for (String pkg : raw.split(",")) if (!pkg.isEmpty()) out.add(pkg);
        return out;
    }

    static void setMediaApps(Context c, List<String> apps) {
        prefs(c).edit().putString("media_apps", String.join(",", apps)).apply();
    }

    /** Flash the sidebar when a message comes in. */
    public static boolean flashMessages(Context c) {
        return prefs(c).getBoolean("flash", true);
    }

    public static void setFlashMessages(Context c, boolean on) {
        prefs(c).edit().putBoolean("flash", on).apply();
    }

    /** Also turn the screen on for a message (it shows the lock screen; Android turns it off again as usual). */
    public static boolean wakeForMessages(Context c) {
        return prefs(c).getBoolean("flashwake", true);
    }

    public static void setWakeForMessages(Context c, boolean on) {
        prefs(c).edit().putBoolean("flashwake", on).apply();
    }

    public static boolean use24h(Context c) {
        return android.text.format.DateFormat.is24HourFormat(c);
    }

    // ---------------------------------------------------------------- sidebar background images

    /**
     * Imported pictures and videos. They live in the app's own external folder, which other apps
     * cannot read but the engine can (it plays videos itself, with the hardware decoder).
     */
    public static File backgroundDir(Context c) {
        File d = c.getExternalFilesDir("backgrounds");
        if (d == null) d = new File(c.getFilesDir(), "backgrounds");
        d.mkdirs();
        return d;
    }

    public static boolean isVideo(File f) {
        return f != null && f.getName().startsWith("vid_");
    }

    public static final long MAX_VIDEO_BYTES = 200L * 1024 * 1024;

    /** Copies a picked video as-is. Returns null if it fails or is too big. */
    public static File importVideo(Context c, Uri uri) {
        File f = new File(backgroundDir(c), "vid_" + System.currentTimeMillis() + ".mp4");
        try (java.io.InputStream in = c.getContentResolver().openInputStream(uri);
             OutputStream o = new FileOutputStream(f)) {
            if (in == null) return null;
            byte[] buf = new byte[1 << 16];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_VIDEO_BYTES) throw new IOException("video too big");
                o.write(buf, 0, n);
            }
            return f;
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("Kintline", "importing a video failed", e);
            f.delete();
            return null;
        }
    }

    /**
     * Puts the chosen background into the engine's config (videos are played by the engine).
     * Returns true if the config changed and the engine should reload.
     */
    public static boolean applyBackground(Context c, Conf conf) {
        File f = background(c);
        String video = isVideo(f) ? f.getAbsolutePath() : "";
        int pos = backgroundPosition(c, f);
        boolean loop = videoLoop(c);
        if (video.equals(conf.video) && (video.isEmpty() || (pos == conf.videoPos && loop == conf.videoLoop))) return false;
        conf.video = video;
        conf.videoPos = pos;
        conf.videoLoop = loop;
        save(c, conf);
        return true;
    }

    public static boolean videoLoop(Context c) {
        return prefs(c).getBoolean("videoloop", false);
    }

    public static void setVideoLoop(Context c, boolean on) {
        prefs(c).edit().putBoolean("videoloop", on).apply();
    }

    public static List<File> backgrounds(Context c) {
        File[] fs = backgroundDir(c).listFiles((dir, name) -> name.endsWith(".jpg") || name.startsWith("vid_"));
        List<File> out = new ArrayList<>();
        if (fs != null) out.addAll(Arrays.asList(fs));
        out.sort((a, b) -> a.getName().compareTo(b.getName()));
        return out;
    }

    /** Copies a picked image into the app, at most 1600 px on its long side. Returns null on failure. */
    public static File importBackground(Context c, Uri uri) {
        try {
            Bitmap b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.getContentResolver(), uri), (dec, info, src) -> {
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                float k = Math.min(1f, 1600f / Math.max(w, h));
                dec.setTargetSize(Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)));
                dec.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
            File f = new File(backgroundDir(c), "bg_" + System.currentTimeMillis() + "_" + (int) (Math.random() * 1000) + ".jpg");
            try (OutputStream o = new FileOutputStream(f)) {
                b.compress(Bitmap.CompressFormat.JPEG, 92, o);
            }
            b.recycle();
            return f;
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("Kintline", "importing a background failed", e);
            return null;
        }
    }

    /** The selected background image, or null for plain black. */
    public static File background(Context c) {
        String name = prefs(c).getString("bg", "");
        if (name.isEmpty()) return null;
        File f = new File(backgroundDir(c), name);
        return f.exists() ? f : null;
    }

    /** Saved at once (not in the background), so the choice survives the phone sleeping or restarting right after. */
    public static void setBackground(Context c, File f) {
        prefs(c).edit().putString("bg", f == null ? "" : f.getName()).remove("bgrotate").commit();
    }

    public static void deleteBackground(Context c, File f) {
        File cur = background(c);
        if (cur != null && cur.equals(f)) setBackground(c, null);
        prefs(c).edit().remove("bgpos_" + f.getName()).apply();
        f.delete();
    }

    /** How much to darken the image so the clock and buttons stay readable, 0-90 %. */
    public static int backgroundDim(Context c) {
        return prefs(c).getInt("bgdim", 55); // dark by default: dark OLED pixels draw less power and stay cooler
    }

    public static void setBackgroundDim(Context c, int pct) {
        prefs(c).edit().putInt("bgdim", Math.max(0, Math.min(90, pct))).apply();
    }

    /** Which part of the image the sidebar shows, 0-100 % across the image (50 = centre). */
    public static int backgroundPosition(Context c, File f) {
        return f == null ? 50 : prefs(c).getInt("bgpos_" + f.getName(), 50);
    }

    public static void setBackgroundPosition(Context c, File f, int pct) {
        if (f != null) prefs(c).edit().putInt("bgpos_" + f.getName(), Math.max(0, Math.min(100, pct))).apply();
    }

}

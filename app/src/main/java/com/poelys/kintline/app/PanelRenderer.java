// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.TextPaint;
import android.text.TextUtils;

import com.poelys.kintline.shared.Proto;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Draws the sidebar as a stack of blocks the user arranges: clock, date, battery, messages, a music
 * player, app shortcuts, quick settings, buttons and empty space. Mostly black; the accent color
 * marks what is on. Stacks top to bottom on a vertical sidebar and left to right on a horizontal one.
 */
final class PanelRenderer {
    /** A tappable area. */
    static final class Hit {
        final RectF r;
        final String id; // button id, "notif:<key>", "ticker", "app:<pkg>", "qs:<tile>" or "media:<what>"

        Hit(RectF r, String id) {
            this.r = r;
            this.id = id;
        }
    }

    /** What is playing, for the player block. */
    static final class Media {
        String pkg = "", title = "", artist = "", app = "";
        Bitmap art;
        boolean playing;
    }

    /** An app on the apps block, its icon already drawn small (in white if the app has a monochrome icon). */
    static final class App {
        String pkg, label;
        Bitmap icon;
        boolean mono;
        boolean launcher;
    }

    private final Resources resources;
    private final Typeface widgetTypeface;

    // Widget geometry is calibrated to a 100px sidebar and stays fixed as the sidebar changes width.
    private static final float BASE_BAR = 100f;
    private static final float BASE_ICON = BASE_BAR * 0.4f;
    private static final float BASE_CELL = BASE_ICON / 0.6f;
    // Widget typography is calibrated once and is identical in portrait and landscape.
    private static final float CLOCK_TEXT = BASE_BAR * 0.30f;
    private static final float DATE_TEXT = BASE_BAR * 0.20f;
    private static final float BATTERY_TEXT = BASE_BAR * 0.20f;
    private static final float TICKER_TEXT = BASE_BAR * 0.20f;
    private static final float SEPARATOR_STROKE = 4f;

    PanelRenderer(Context context) {
        resources = context.getResources();
        widgetTypeface = resources.getFont(com.poelys.kintline.R.font.jetbrains_mono_nl_regular);
    }

    // Inputs.
    int accent = 0xFF39FF5A;
    List<String> blocks = new ArrayList<>(Arrays.asList("clock", "date", "battery", "notifications", "buttons"));
    List<String> buttons = new ArrayList<>();
    List<App> apps = new ArrayList<>();
    List<String> tiles = new ArrayList<>();
    Set<String> tilesOn = new HashSet<>();
    Media media;
    List<NotifListener.Item> notifications = new ArrayList<>();
    boolean use24h = true;
    int battery = -1;
    boolean charging;
    boolean torchOn;
    boolean recording;
    int tickerIndex;
    String pressed; // hit id under the finger
    /** 0..1 while the sidebar flashes for a new message. */
    float flash;
    /** Optional sidebar background (already scaled/cropped to the panel by {@link #setBackground}). */
    private Bitmap bgSource, bgScaled;
    private int bgDim = 45, bgPos = 50;
    private String bgKey = "";
    /** A video plays under the panel (drawn by the engine): leave its area see-through, only darkened. */
    boolean videoUnder;
    // Additive per-element adjustments in physical pixels; zero preserves original dimensions.
    float appIconAdjustment, controlAdjustment, clockAdjustment, batteryAdjustment;
    float notificationAdjustment, playerTextAdjustment;

    final List<Hit> hits = new ArrayList<>();

    // Edit mode: the sidebar is being arranged from the Customize page, right on the edge.
    boolean editing;
    int selected = -1;     // block index the user tapped
    int dragBlock = -1;    // block being dragged
    boolean dragOut;       // dragged off the sidebar: let go to remove it
    String dragKind;       // list block whose item is being dragged ("apps", "tiles", "buttons")
    int dragItem = -1;
    /** Where each block and each list item landed in the last frame. */
    final List<RectF> blockRects = new ArrayList<>();
    final List<int[]> itemKeys = new ArrayList<>(); // {block index, item index}
    final List<RectF> itemRects = new ArrayList<>();
    private boolean lastVertical = true;

    // Neutral widget marks are alpha variants of the selected accent, not fixed white/grey.
    private int dimInk() { return (accent & 0x00FFFFFF) | 0x33000000; }
    private int midInk() { return (accent & 0x00FFFFFF) | 0x99000000; }
    private int foregroundInk() { return (accent & 0x00FFFFFF) | 0xE6000000; }

    Bitmap render(EngineLink.Geometry g, Bitmap reuse) {
        Bitmap b = reuse != null && reuse.getWidth() == g.w && reuse.getHeight() == g.h
                ? reuse : Bitmap.createBitmap(g.w, g.h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.BLACK, PorterDuff.Mode.SRC);
        hits.clear();
        blockRects.clear();
        itemKeys.clear();
        itemRects.clear();
        // Content area: the sidebar minus the line band (UI side) and the engine's OFF square.
        RectF a = new RectF(0, 0, g.w, g.h);
        float band = g.band + Math.max(4, g.band * 0.5f);
        RectF img = new RectF(a); // the image stops where the line band starts
        switch (g.uiSide) {
            case Proto.SIDE_RIGHT: a.right -= band; img.right -= g.band; break;
            case Proto.SIDE_LEFT: a.left += band; img.left += g.band; break;
            case Proto.SIDE_BOTTOM: a.bottom -= band; img.bottom -= g.band; break;
            default: a.top += band; img.top += g.band;
        }
        bgRotation = g.rotation & 3;
        if (videoUnder) {
            c.save();
            c.clipRect(img);
            c.drawColor(Color.argb(Math.round(bgDim * 2.55f), 0, 0, 0), PorterDuff.Mode.SRC);
            c.restore();
        } else {
            drawBackground(c, img);
        }
        if (flash > 0) drawFlash(c, img, g.uiSide);
        drawKillSwitch(c, g);
        boolean v = g.vertical();
        lastVertical = v;
        if (v) a.bottom -= g.offZone;
        else a.right -= g.offZone;
        layout(c, a, v);
        return b;
    }

    /** The engine still owns the OFF-zone gesture; this drawable is its app-rendered visual. */
    private void drawKillSwitch(Canvas c, EngineLink.Geometry g) {
        if (g.offZone <= 0) return;
        RectF z = g.vertical()
                ? new RectF(0, g.h - g.offZone, g.w, g.h)
                : new RectF(g.w - g.offZone, 0, g.w, g.h);
        switch (g.uiSide) {
            case Proto.SIDE_RIGHT: z.right -= g.band; break;
            case Proto.SIDE_LEFT: z.left += g.band; break;
            case Proto.SIDE_BOTTOM: z.bottom -= g.band; break;
            default: z.top += g.band;
        }
        float size = Math.min(Math.min(z.width(), z.height()) * 0.78f,
                Math.max(1f, BASE_ICON + controlAdjustment));
        Drawable icon = resources.getDrawable(com.poelys.kintline.R.drawable.killswitch, null).mutate();
        icon.setTint(foregroundInk());
        int half = Math.round(size / 2f);
        int cx = Math.round(z.centerX()), cy = Math.round(z.centerY());
        icon.setBounds(cx - half, cy - half, cx + half, cy + half);
        icon.draw(c);
    }

    // ---------------------------------------------------------------- Always On Display

    /** Small moves for the dim sidebar, one every few minutes, so nothing stays lit on the same pixels. */
    private static final int[][] AOD_SHIFTS = {{0, 0}, {1, 1}, {-1, 2}, {0, 3}, {1, -1}, {-1, -2}, {0, -3}, {-1, 1}};
    private static final int AOD_ICONS = 4;

    private static int aodShift() {
        return (int) ((System.currentTimeMillis() / 300_000L) % AOD_SHIFTS.length);
    }

    /** What the dim sidebar shows, as a string: it is redrawn and sent only when this changes. */
    String aodKey(EngineLink.Geometry g) {
        StringBuilder k = new StringBuilder();
        k.append(g.w).append('x').append(g.h).append('/').append(g.uiSide).append('/').append(g.band)
                .append('/').append(accent).append('/').append(blocks).append('/').append(aodShift())
                .append('/').append(dayName()).append(dayOfMonth())
                .append('/').append(battery < 0 ? -1 : Math.round(battery / 20f)).append(charging).append(lowBattery());
        for (String pkg : aodApps()) k.append('/').append(pkg);
        return k.toString();
    }

    /**
     * The sidebar on the Always On Display: black, dim, nothing to tap. Only what stays right while the
     * screen sits frozen between refreshes: the date, the battery and which apps have messages
     * (icons only, never the text: anyone can see a locked phone). The phone's own clock keeps the
     * time; the sidebar couldn't without waking the phone every minute. Shows only what the user put
     * on their sidebar.
     */
    Bitmap renderAod(EngineLink.Geometry g, Bitmap reuse) {
        Bitmap b = reuse != null && reuse.getWidth() == g.w && reuse.getHeight() == g.h
                ? reuse : Bitmap.createBitmap(g.w, g.h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.BLACK, PorterDuff.Mode.SRC);
        hits.clear();
        blockRects.clear();
        itemKeys.clear();
        itemRects.clear();
        RectF a = new RectF(0, 0, g.w, g.h);
        float band = g.band + Math.max(4, g.band * 0.5f);
        switch (g.uiSide) {
            case Proto.SIDE_RIGHT: a.right -= band; break;
            case Proto.SIDE_LEFT: a.left += band; break;
            case Proto.SIDE_BOTTOM: a.bottom -= band; break;
            default: a.top += band;
        }
        boolean v = g.vertical();
        float s = BASE_BAR;
        int[] sh = AOD_SHIFTS[aodShift()];
        float across = sh[0] * s * 0.02f, along = sh[1] * s * 0.08f;
        if (v) a.offset(across, along);
        else a.offset(along, across);

        int grey = (accent & 0x00FFFFFF) | 0x73000000;
        boolean showDate = blocks.contains("date") || blocks.contains("clock");
        boolean showBattery = blocks.contains("battery") && battery >= 0;
        List<String> apps = blocks.contains("notifications") ? aodApps() : new ArrayList<>();
        float pos = (v ? a.top : a.left) + s * 0.3f;
        float mid = v ? a.centerX() : a.centerY();

        if (showDate) {
            TextPaint tp = text(DATE_TEXT, grey, false);
            String day = dayOfMonth();
            if (v) {
                c.drawText(dayName(), mid, pos + tp.getTextSize(), tp);
                pos += tp.getTextSize() * 1.6f;
                c.drawText(day, mid, pos + tp.getTextSize(), tp);
                pos += tp.getTextSize() * 1.7f + s * 0.35f;
            } else {
                tp.setTextAlign(Paint.Align.LEFT);
                c.drawText(dayName(), pos, mid + tp.getTextSize() * 0.35f, tp);
                pos += tp.measureText(dayName()) + s * 0.15f;
                c.drawText(day, pos, mid + tp.getTextSize() * 0.35f, tp);
                pos += tp.measureText(day) + s * 0.4f;
            }
        }
        if (showBattery) {
            String label = (lowBattery() ? "!" : charging ? "+" : "") + battery + "%";
            int batteryInk = charging ? 0xFF39FF5A : lowBattery() ? 0xFFFF3B30 : grey;
            TextPaint tp = text(BATTERY_TEXT, batteryInk, false);
            if (v) {
                c.drawText(label, mid, pos + tp.getTextSize(), tp);
                pos += tp.getTextSize() * 1.8f + s * 0.35f;
            } else {
                tp.setTextAlign(Paint.Align.LEFT);
                c.drawText(label, pos, mid + (tp.ascent() + tp.descent()) * -0.5f, tp);
                pos += tp.measureText(label) + s * 0.4f;
            }
        }
        if (!apps.isEmpty()) {
            float ic = BASE_ICON, gap = BASE_CELL;
            int shown = Math.min(AOD_ICONS, apps.size());
            for (int i = 0; i < shown; i++) {
                NotifListener.Item n = firstFrom(apps.get(i));
                float cx = v ? mid : pos + gap / 2, cy = v ? pos + gap / 2 : mid;
                if (n != null && n.icon != null) {
                    Drawable m = n.icon.mutate();
                    m.setColorFilter(new PorterDuffColorFilter(grey, PorterDuff.Mode.SRC_IN));
                    int h2 = Math.round(ic / 2);
                    m.setBounds(Math.round(cx) - h2, Math.round(cy) - h2, Math.round(cx) + h2, Math.round(cy) + h2);
                    m.draw(c);
                } else {
                    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                    p.setColor(grey);
                    c.drawCircle(cx, cy, ic * 0.15f, p);
                }
                pos += gap;
            }
            int more = apps.size() - shown;
            if (more > 0) {
                TextPaint tp = text(BASE_BAR * 0.13f, grey, false);
                if (v) c.drawText("+" + more, mid, pos + tp.getTextSize(), tp);
                else {
                    tp.setTextAlign(Paint.Align.LEFT);
                    c.drawText("+" + more, pos, mid + tp.getTextSize() * 0.35f, tp);
                }
            }
        }
        return b;
    }

    /** The apps with messages, newest first, each once. */
    private List<String> aodApps() {
        List<String> out = new ArrayList<>();
        for (NotifListener.Item n : notifications) if (!out.contains(n.pkg)) out.add(n.pkg);
        return out;
    }

    private NotifListener.Item firstFrom(String pkg) {
        for (NotifListener.Item n : notifications) if (n.pkg.equals(pkg)) return n;
        return null;
    }

    private boolean lowBattery() {
        return battery >= 0 && battery <= 15 && !charging;
    }

    private static String dayName() {
        return String.format(Locale.getDefault(), "%ta", Calendar.getInstance()).toUpperCase(Locale.getDefault());
    }

    private static String dayOfMonth() {
        return String.format(Locale.US, "%02d", Calendar.getInstance().get(Calendar.DAY_OF_MONTH));
    }

    /** Sets (or clears, with null) the background image file, how much to darken it and which part to show. */
    void setBackground(java.io.File f, int dimPct, int posPct) {
        videoUnder = Settings.isVideo(f);
        if (videoUnder) f = null;
        String key = f == null ? "" : f.getAbsolutePath() + ":" + f.lastModified();
        if (!key.equals(bgKey)) {
            if (bgSource != null) bgSource.recycle();
            bgSource = f == null ? null : android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
            bgKey = bgSource == null ? "" : key;
            dropScaled();
        }
        if (dimPct != bgDim || posPct != bgPos) dropScaled();
        bgDim = dimPct;
        if (!videoUnder) bgPos = posPct;
    }

    /** The screen's rotation: pictures turn with it, so they stay put on the physical sidebar. */
    private int bgRotation;

    private void dropScaled() {
        if (bgScaled != null) bgScaled.recycle();
        bgScaled = null;
    }

    /**
     * Centre-crops the image into `r` (shifted by the position setting) and darkens it. The crop is made
     * for the sidebar as it sits on the panel, then turned with the screen.
     */
    private void drawBackground(Canvas c, RectF r) {
        if (bgSource == null || r.width() < 1 || r.height() < 1) return;
        boolean sideways = bgRotation == 1 || bgRotation == 3;
        int w = Math.round(sideways ? r.height() : r.width()), h = Math.round(sideways ? r.width() : r.height());
        if (bgScaled == null || bgScaled.getWidth() != w || bgScaled.getHeight() != h) {
            if (bgScaled != null) bgScaled.recycle();
            bgScaled = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas bc = new Canvas(bgScaled);
            bc.drawBitmap(bgSource, crop(bgSource, w, h, bgPos / 100f), new RectF(0, 0, w, h),
                    new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG));
            bc.drawColor(Color.argb(Math.round(bgDim * 2.55f), 0, 0, 0));
        }
        c.save();
        switch (bgRotation) {
            case 1: c.translate(r.left, r.bottom); c.rotate(-90); break; // panel top now points left
            case 2: c.translate(r.right, r.bottom); c.rotate(180); break;
            case 3: c.translate(r.right, r.top); c.rotate(90); break;    // panel top now points right
            default: c.translate(r.left, r.top);
        }
        c.drawBitmap(bgScaled, 0, 0, null);
        c.restore();
    }

    /** The part of `src` that fills a w x h box, slid by `t` (0..1) along the axis that is cut. */
    private static Rect crop(Bitmap src, float w, float h, float t) {
        float sw = src.getWidth(), sh = src.getHeight();
        float k = Math.max(w / sw, h / sh);
        float cw = w / k, ch = h / k;
        float sx = (sw - cw) * t, sy = (sh - ch) * t;
        return new Rect(Math.round(sx), Math.round(sy), Math.round(sx + cw), Math.round(sy + ch));
    }

    /** A new message: a wash of the accent color, strongest at the line and fading across the sidebar. */
    private void drawFlash(Canvas c, RectF r, int uiSide) {
        int rgb = accent & 0x00FFFFFF;
        int near = rgb | (Math.round(230 * flash) << 24), far = rgb | (Math.round(60 * flash) << 24);
        float x0 = r.left, y0 = r.top, x1 = r.left, y1 = r.top;
        switch (uiSide) {
            case Proto.SIDE_RIGHT: x0 = r.right; x1 = r.left; break;
            case Proto.SIDE_LEFT: x0 = r.left; x1 = r.right; break;
            case Proto.SIDE_BOTTOM: y0 = r.bottom; y1 = r.top; break;
            default: y0 = r.top; y1 = r.bottom;
        }
        Paint p = new Paint();
        p.setShader(new LinearGradient(x0, y0, x1, y1, near, far, Shader.TileMode.CLAMP));
        c.drawRect(r, p);
    }

    // ---------------------------------------------------------------- block layout

    static boolean isList(String id) {
        return id.equals("apps") || id.equals("tiles") || id.equals("buttons");
    }

    /** Blocks that take a share of whatever room is left. */
    static boolean isFlexible(String id) {
        return id.equals("notifications") || id.equals("space") || id.equals("player");
    }

    /** Weighted expansion: keep the player useful without letting it consume notification space. */
    private static float flexWeight(String id) {
        switch (id) {
            case "player": return 1.0f;
            case "notifications": return 1.0f;
            case "space": return 0.6f;
            default: return 0f;
        }
    }

    /**
     * Stacks fixed-size widgets along the sidebar. Lists keep their calibrated cell size and omit items
     * that do not fit; messages, the player and spaces share the remaining length.
     */
    private void layout(Canvas c, RectF a, boolean v) {
        float s = BASE_BAR;
        float start = v ? a.top + s * 0.3f : a.left + s * 0.4f;
        float end = v ? a.bottom - s * 0.08f : a.right - s * 0.2f;
        float preferredGap = s * (v ? 0.25f : 0.3f);
        int n = blocks.size();
        float[] len = new float[n];
        float lists = 0, fixed = 0;
        float totalFlexWeight = 0f;
        for (int i = 0; i < n; i++) {
            String id = blocks.get(i);
            len[i] = measure(id, s, v);
            if (isList(id)) lists += len[i];
            else fixed += len[i];
            totalFlexWeight += flexWeight(id);
        }

        float totalGap = 0f;
        for (int i = 0; i < n - 1; i++) {
            boolean leftSep = blocks.get(i).equals("separator");
            boolean rightSep = blocks.get(i + 1).equals("separator");

            totalGap += (!leftSep && !rightSep)
                    ? preferredGap
                    : preferredGap / 2f;
        }

        float gap = preferredGap;

        if (totalGap > 0 && fixed + lists * 0.55f > end - start) {
            gap = Math.max(0f, Math.min(preferredGap,
                    (end - start - fixed - lists * 0.55f) /
                    (totalGap / preferredGap)));
        }

        float room = end - start - totalGap * (gap / preferredGap);
        // List cells never shrink with the bar. Items that do not fit are simply not drawn.
        float listScale = 1f;
        float extra = Math.max(0, room - fixed - lists * listScale);
        float pos = start;
        for (int i = 0; i < n; i++) {
            String id = blocks.get(i);
            float weight = flexWeight(id);
            float share = totalFlexWeight > 0f ? extra * (weight / totalFlexWeight) : 0f;
            float l = (isList(id) ? len[i] * listScale : len[i]) + share;
            float to = Math.min(end, pos + l);
            RectF r = v ? new RectF(a.left, pos, a.right, to) : new RectF(pos, a.top, to, a.bottom);
            blockRects.add(r);
            if (to - pos > 1) {
                currentBlock = i;
                block(c, id, r, v, listScale);
                if (editing) editFrame(c, id, i, r, v, s);
            }
            pos += l;

            if (i < n - 1) {
                boolean leftSep = id.equals("separator");
                boolean rightSep = blocks.get(i + 1).equals("separator");

                pos += (!leftSep && !rightSep)
                        ? gap
                        : gap / 2f;
            }
        }
    }

    private int currentBlock;

    /** While editing: a hairline round every block, the chosen one in the accent color (red when it will be removed). */
    private void editFrame(Canvas c, String id, int i, RectF r, boolean v, float s) {
        boolean hot = i == selected || i == dragBlock;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, s * (hot ? 0.022f : 0.012f)));
        p.setColor(hot ? (i == dragBlock && dragOut ? 0xFFFF3B30 : accent) : 0x47FFFFFF);
        float in = s * 0.04f;
        RectF o = new RectF(r.left + in, r.top - s * 0.08f, r.right - in, r.bottom + s * 0.08f);
        if (!v) o = new RectF(r.left - s * 0.08f, r.top + in, r.right + s * 0.08f, r.bottom - in);
        c.drawRoundRect(o, s * 0.05f, s * 0.05f, p);
        boolean empty = id.equals("space") || (id.equals("notifications") && notifications.isEmpty())
                || (id.equals("battery") && battery < 0);
        if (empty || (i == dragBlock && dragOut)) {
            String label = i == dragBlock && dragOut ? "REMOVE" : Settings.blockLabel(id).toUpperCase(Locale.ROOT);
            TextPaint tp = text(s * 0.12f, hot ? p.getColor() : midInk(), true);
            if (v) {
                c.save();
                c.translate(r.centerX(), r.centerY());
                c.rotate(-90);
                c.drawText(label, 0, tp.getTextSize() * 0.35f, tp);
                c.restore();
            } else {
                c.drawText(label, r.centerX(), r.centerY() + tp.getTextSize() * 0.35f, tp);
            }
        }
    }

    /** The block under (x, y), or -1. */
    int blockAt(float x, float y) {
        for (int i = 0; i < blockRects.size(); i++) {
            RectF r = blockRects.get(i);
            float pad = (lastVertical ? r.width() : r.height()) * 0.12f;
            boolean in = lastVertical ? y >= r.top - pad && y <= r.bottom + pad : x >= r.left - pad && x <= r.right + pad;
            if (in) return i;
        }
        return -1;
    }

    /** {block, item} under (x, y), or null. */
    int[] itemAt(float x, float y) {
        for (int i = 0; i < itemRects.size(); i++) if (itemRects.get(i).contains(x, y)) return itemKeys.get(i);
        return null;
    }

    /** Where the dragged block goes for a finger at `pos` along the sidebar. */
    int blockSlot(float pos, int dragged) {
        int slot = 0;
        for (int i = 0; i < blockRects.size(); i++) {
            if (i == dragged) continue;
            RectF r = blockRects.get(i);
            if ((lastVertical ? r.centerY() : r.centerX()) < pos) slot++;
        }
        return slot;
    }

    /** Where the dragged item goes inside its block. */
    int itemSlot(int block, int dragged, float pos) {
        int slot = 0;
        for (int i = 0; i < itemRects.size(); i++) {
            int[] k = itemKeys.get(i);
            if (k[0] != block || k[1] == dragged) continue;
            RectF r = itemRects.get(i);
            if ((lastVertical ? r.centerY() : r.centerX()) < pos) slot++;
        }
        return slot;
    }

    /** Length of a block along the sidebar. */
    private float measure(String id, float s, boolean v) {
        if (editing && (id.equals("space") || id.equals("notifications"))) return s * 0.7f; // something to grab
        switch (id) {
            case "clock": {
                TextPaint cp = text(Math.max(1f, CLOCK_TEXT + clockAdjustment), accent, false);
                return v ? cp.getTextSize() * 2.25f : cp.measureText("0000");
            }
            case "date": return v ? Math.max(1f, DATE_TEXT + clockAdjustment) * 2.4f
                    : text(Math.max(1f, DATE_TEXT + clockAdjustment), accent, false).measureText("WWW 00");
            case "battery": return v ? Math.max(1f, BATTERY_TEXT + batteryAdjustment) * 1.8f
                    : text(Math.max(1f, BATTERY_TEXT + batteryAdjustment), accent, false).measureText("!100%");
            case "separator": return editing ? 8f : SEPARATOR_STROKE;
            case "player": return v
                    ? Math.max(1f, BASE_BAR * 0.24f + playerTextAdjustment) * 2f
                            + BASE_BAR * 0.15f + BASE_BAR * 0.8f + BASE_BAR * 0.12f + BASE_CELL * 3f
                    : Math.max(1f, BASE_BAR * 0.24f + playerTextAdjustment) * 2f
                            + BASE_BAR * 0.2f + BASE_BAR * 0.8f + BASE_BAR * 0.12f + BASE_CELL * 3f;
            case "apps": return apps.size() * contentCell(id, s, v, appIconAdjustment);
            case "tiles": return tiles.size() * contentCell(id, s, v, controlAdjustment);
            case "buttons": return buttons.size() * contentCell(id, s, v, controlAdjustment);
            default: return 0; // messages and spaces only take what is left
        }
    }

    /** Keep app, quick-setting and button cells at their original size; only grow for large adjustments. */
    private static float contentCell(String kind, float s, boolean v, float adjustmentDp) {
        float base = BASE_CELL;
        float safeFraction = 0.84f;
        float requestedGlyph = Math.max(1f, BASE_ICON + adjustmentDp);
        return Math.max(base, requestedGlyph / safeFraction);
    }

    private void block(Canvas c, String id, RectF r, boolean v, float listScale) {
        switch (id) {
            case "clock": clock(c, r, v); break;
            case "date": date(c, r, v); break;
            case "battery": battery(c, r, v); break;
            case "notifications": messages(c, r, v); break;
            case "player": player(c, r, v); break;
            case "apps":
            case "tiles":
            case "buttons": list(c, id, r, v, listScale); break;
            case "separator": separator(c, r, v); break;
            default: break; // space
        }
    }

    // ---------------------------------------------------------------- blocks

    /** A hairline divider between neighbouring widgets; it occupies only its stroke width. */
    private void separator(Canvas c, RectF r, boolean v) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(midInk());
        p.setStrokeWidth(SEPARATOR_STROKE);
        p.setStrokeCap(Paint.Cap.SQUARE);
        if (v) {
            float inset = r.width() * 0.22f;
            c.drawLine(r.left + inset, r.centerY(), r.right - inset, r.centerY(), p);
        } else {
            float inset = r.height() * 0.22f;
            c.drawLine(r.centerX(), r.top + inset, r.centerX(), r.bottom - inset, p);
        }
    }

    private void clock(Canvas c, RectF r, boolean v) {
        Calendar now = Calendar.getInstance();
        int hour = now.get(Calendar.HOUR_OF_DAY);
        if (!use24h) hour = hour % 12 == 0 ? 12 : hour % 12;
        String value = String.format(Locale.US, v ? "%02d:%02d" : "%02d%02d", hour, now.get(Calendar.MINUTE));
        float size = Math.max(1f, CLOCK_TEXT + clockAdjustment);
        TextPaint tp = text(size, accent, false);
        if (v) {
            String[] parts = value.split(":");
            c.drawText(parts[0], r.centerX(), r.centerY() - tp.getTextSize() * 0.12f, tp);
            c.drawText(parts[1], r.centerX(), r.centerY() + tp.getTextSize() * 1.05f, tp);
        } else {
            c.drawText(value, r.centerX(), r.centerY() + (tp.ascent() + tp.descent()) * -0.5f, tp);
        }
    }

    private void date(Canvas c, RectF r, boolean v) {
        Calendar now = Calendar.getInstance();
        String day = String.format(Locale.getDefault(), "%ta", now).toUpperCase(Locale.getDefault());
        String date = String.format(Locale.US, "%02d", now.get(Calendar.DAY_OF_MONTH));
        float size = Math.max(1f, DATE_TEXT + clockAdjustment);
        TextPaint tp = text(size, accent, false);
        if (v) {
            c.drawText(day, r.centerX(), r.top + tp.getTextSize(), tp);
            c.drawText(date, r.centerX(), r.top + tp.getTextSize() * 2.25f, tp);
        } else {
            tp.setTextAlign(Paint.Align.LEFT);
            c.drawText(day + " " + date, r.left, r.centerY() + (tp.ascent() + tp.descent()) * -0.5f, tp);
        }
    }

    private void battery(Canvas c, RectF r, boolean v) {
        if (battery < 0) return;
        boolean low = lowBattery();
        String label = (low ? "!" : charging ? "+" : "") + battery + "%";
        int color = charging ? 0xFF39FF5A : low ? 0xFFFF3B30 : accent;
        float size = Math.max(1f, BATTERY_TEXT + batteryAdjustment);
        TextPaint tp = text(size, color, false);
        if (v) {
            c.drawText(label, r.centerX(), r.centerY() + (tp.ascent() + tp.descent()) * -0.5f, tp);
        } else {
            tp.setTextAlign(Paint.Align.LEFT);
            c.drawText(label, r.left, r.centerY() + (tp.ascent() + tp.descent()) * -0.5f, tp);
        }
    }

    /** Notification icons, then the latest message running along the sidebar. */
    private void messages(Canvas c, RectF r, boolean v) {
        if (notifications.isEmpty()) return;
        float s = BASE_BAR;
        float ic = Math.max(BASE_CELL, Math.max(1f, BASE_ICON + appIconAdjustment) / 0.84f);
        float room = v ? r.height() : r.width();
        if (room < ic) return;
        int max = (int) Math.max(1, Math.min(6, room * 0.45f / ic));
        float pos = v ? r.top : r.left;
        for (int i = 0; i < Math.min(max, notifications.size()); i++) {
            NotifListener.Item n = notifications.get(i);
            RectF ir = v ? new RectF(r.left, pos, r.right, pos + ic) : new RectF(pos, r.top, pos + ic, r.bottom);
            icon(c, n, ir, Math.max(1f, (BASE_ICON + appIconAdjustment) * 0.84f), "notif:" + n.key);
            pos += ic;
        }
        int extra = notifications.size() - max;
        if (extra > 0) {
            TextPaint et = text(Math.max(1f, s * 0.14f + notificationAdjustment), accent, false);
            if (v) {
                c.drawText("+" + extra, r.centerX(), pos + et.getTextSize(), et);
                pos += et.getTextSize() * 1.6f;
            } else {
                et.setTextAlign(Paint.Align.LEFT);
                c.drawText("+" + extra, pos, r.centerY() + et.getTextSize() * 0.35f, et);
                pos += et.measureText("+00") + s * 0.1f;
            }
        }
        pos += s * 0.15f;
        NotifListener.Item t = tickerItem();
        if (t == null) return;
        if (v && r.bottom - pos > s * 1.2f) {
            verticalText(c, new RectF(r.left, pos, r.right, r.bottom), t.title.isEmpty() ? t.text : t.title,
                    t.title.isEmpty() ? "" : t.text, "notiftext:" + t.key, notificationAdjustment, notificationAdjustment);
        } else if (!v && r.right - pos > s * 2) {
            horizontalText(c, new RectF(pos, r.top, r.right, r.bottom), t.title, t.text, "notiftext:" + t.key, notificationAdjustment, notificationAdjustment);
        }
    }

    /** Cover art, title and artist, and previous / play-pause / next. */
    private void player(Canvas c, RectF r, boolean v) {
        String title = media != null && !media.title.isEmpty() ? media.title : "Nothing Playing";
        String sub = media == null ? "" : media.artist.isEmpty() ? media.app : media.artist;
        boolean playing = media != null && media.playing;
        if (v) {
            float s = r.width(), pad = s * 0.1f, side = s - 2 * pad;
            float controlsHeight = BASE_CELL * 3f;
            float controlsTop = r.bottom - controlsHeight;
            transport(c, new RectF(r.left, controlsTop, r.right, r.bottom), true, playing);
            float artBottom = controlsTop - BASE_BAR * 0.12f;
            side = Math.min(side, Math.max(1f, artBottom - r.top - BASE_BAR * 0.2f));
            RectF art = new RectF(r.centerX() - side / 2f, artBottom - side,
                    r.centerX() + side / 2f, artBottom);
            art(c, art);
            hits.add(new Hit(art, "media:open"));
            RectF t = new RectF(r.left, r.top, r.right, art.top - BASE_BAR * 0.15f);
            if (t.height() > BASE_BAR * 0.45f) verticalText(c, t, title, sub, "media:open", playerTextAdjustment, playerTextAdjustment);
        } else {
            float s = r.height(), side = s * 0.8f;
            float cell = BASE_CELL;
            float controlsLeft = r.right - cell * 3f;
            transport(c, new RectF(controlsLeft, r.top, r.right, r.bottom), false, playing);

            float artRight = controlsLeft - BASE_BAR * 0.12f;
            side = Math.min(side, Math.max(1f, artRight - r.left - BASE_BAR * 0.2f));
            RectF art = new RectF(artRight - side, r.centerY() - side / 2,
                    artRight, r.centerY() + side / 2);
            art(c, art);
            hits.add(new Hit(art, "media:open"));
            RectF t = new RectF(r.left, r.top, art.left - BASE_BAR * 0.2f, r.bottom);
            if (t.width() > BASE_BAR) horizontalTextRight(c, t, title, sub, "media:open",
                    playerTextAdjustment, playerTextAdjustment);
        }
    }

    private void art(Canvas c, RectF r) {
        float radius = Math.min(r.width(), r.height()) * 0.075f;
        Path clip = new Path();
        clip.addRoundRect(r, radius, radius, Path.Direction.CW);
        c.save();
        c.clipPath(clip);
        if (media != null && media.art != null) {
            c.drawBitmap(media.art, crop(media.art, r.width(), r.height(), 0.5f), r,
                    new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG));
        } else {
            Drawable placeholder = resources.getDrawable(
                    com.poelys.kintline.R.drawable.player_emptycover, null).mutate();
            placeholder.setTint(dimInk());
            placeholder.setBounds(Math.round(r.left), Math.round(r.top),
                    Math.round(r.right), Math.round(r.bottom));
            placeholder.draw(c);
        }
        c.restore();
    }

    private void transport(Canvas c, RectF r, boolean v, boolean playing) {
        String[] ids = {"media:prev", "media:toggle", "media:next"};
        String[] glyphs = {"prev", playing ? "pause" : "play", "next"};
        float cell = (v ? r.height() : r.width()) / 3;
        for (int i = 0; i < 3; i++) {
            RectF cr = v ? new RectF(r.left, r.top + i * cell, r.right, r.top + (i + 1) * cell)
                    : new RectF(r.left + i * cell, r.top, r.left + (i + 1) * cell, r.bottom);
            float side = Math.min(cr.width(), cr.height());
            boolean down = ids[i].equals(pressed);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            if (down) {
                p.setColor((accent & 0x00FFFFFF) | 0x33000000);
                c.drawCircle(cr.centerX(), cr.centerY(), side * 0.42f, p);
            }
            Glyphs.draw(resources, c, glyphs[i], cr.centerX(), cr.centerY(), Math.max(1f, BASE_ICON + controlAdjustment),
                    i == 1 || down ? accent : foregroundInk(), false);
            hits.add(new Hit(cr, ids[i]));
        }
    }

    private void list(Canvas c, String kind, RectF r, boolean v, float scale) {
        float s = BASE_BAR;
        float contentAdjustment = kind.equals("apps") ? appIconAdjustment : controlAdjustment;
        float cell = contentCell(kind, s, v, contentAdjustment) * scale;
        int n = kind.equals("apps") ? apps.size() : kind.equals("tiles") ? tiles.size() : buttons.size();
        for (int i = 0; i < n; i++) {
            RectF cr = v ? new RectF(r.left, r.top + i * cell, r.right, r.top + (i + 1) * cell)
                    : new RectF(r.left + i * cell, r.top, r.left + (i + 1) * cell, r.bottom);
            if ((v ? cr.bottom : cr.right) > (v ? r.bottom : r.right) + 1) break; // out of room
            itemKeys.add(new int[] {currentBlock, i});
            itemRects.add(cr);
            if (editing && kind.equals(dragKind) && i == dragItem) {
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor((accent & 0x00FFFFFF) | 0x40000000);
                float in = Math.min(cr.width(), cr.height()) * 0.08f;
                c.drawRoundRect(new RectF(cr.left + in, cr.top + in, cr.right - in, cr.bottom - in), in, in, p);
            }
            float side = Math.min(cr.width(), cr.height());
            switch (kind) {
                case "apps": app(c, apps.get(i), cr, Math.max(1f, BASE_ICON + appIconAdjustment)); break;
                case "tiles": tile(c, tiles.get(i), cr); break;
                default: button(c, buttons.get(i), cr, BASE_ICON);
            }
        }
    }

    // ---------------------------------------------------------------- pieces

    private void pressedDisc(Canvas c, RectF r, String hit) {
        if (!hit.equals(pressed)) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor((accent & 0x00FFFFFF) | 0x33000000);
        c.drawCircle(r.centerX(), r.centerY(), Math.min(r.width(), r.height()) * 0.42f, p);
    }

    private void button(Canvas c, String id, RectF r, float size) {
        boolean down = id.equals(pressed);
        boolean active = (id.equals("torch") && torchOn)
                || (id.equals("screenrecord") && recording);
        pressedDisc(c, r, id);
        // Match the Player widget: show pause while media is playing, otherwise show play.
        String glyph = id.equals("playpause")
                ? (media != null && media.playing ? "pause" : "play") : id;
        Glyphs.draw(resources, c, glyph, r.centerX(), r.centerY(), Math.max(1f, size + controlAdjustment),
                down || active ? accent : foregroundInk(), active);
        hits.add(new Hit(r, id));
    }

    private void app(Canvas c, App app, RectF r, float size) {
        String hit = "app:" + app.pkg;
        boolean down = hit.equals(pressed);
        pressedDisc(c, r, hit);
        if (app.icon != null) {
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            if (app.mono) p.setColorFilter(new PorterDuffColorFilter(down ? accent : foregroundInk(), PorterDuff.Mode.SRC_IN));
            else if (!app.launcher) p.setAlpha(down ? 255 : 215);
            float h = size / 2;
            c.drawBitmap(app.icon, null, new RectF(r.centerX() - h, r.centerY() - h, r.centerX() + h, r.centerY() + h), p);
        }
        hits.add(new Hit(r, hit));
    }

    /** A square quick-settings tile with an icon only; labels are intentionally omitted. */
    private void tile(Canvas c, String id, RectF r) {
        boolean actionTile = id.equals("screenshot");
        boolean on = !actionTile && (id.equals("torch") ? torchOn : tilesOn.contains(id));
        String hit = "qs:" + id;
        boolean down = hit.equals(pressed);
        float side = Math.min(r.width(), r.height());
        // QS tiles use the same bare-icon treatment as Buttons: no enabled-state
        // plate or outline. The supplied On/Off artwork communicates toggle state.
        pressedDisc(c, r, hit);
        float iconScale = 1f;
        // Compensate for the artwork's differing visual bounds, not the user's size
        // adjustment, so all icons remain visually balanced at every setting.
        if (id.equals("wifi") || id.equals("bluetooth") || id.equals("data")) {
            iconScale = 0.92f;
        } else if (id.equals("torch") || id.equals("autobright") || id.equals("saver")) {
            iconScale = 1.08f;
        }
        float iconSize = Math.max(1f, (BASE_ICON + controlAdjustment) * iconScale);
        Glyphs.draw(resources, c, Glyphs.quickSettingGlyph(id, on),
                r.centerX(), r.centerY(), iconSize,
                down || (on && id.equals("torch")) ? accent : foregroundInk(),
                on && id.equals("torch"));
        hits.add(new Hit(r, hit));
    }

    private void icon(Canvas c, NotifListener.Item n, RectF r, float size, String hitId) {
        pressedDisc(c, r, hitId);
        Drawable d = n.icon;
        if (d != null) {
            Drawable m = d.mutate();
            m.setColorFilter(new PorterDuffColorFilter(foregroundInk(), PorterDuff.Mode.SRC_IN));
            int s2 = Math.round(size / 2);
            m.setBounds(Math.round(r.centerX()) - s2, Math.round(r.centerY()) - s2,
                    Math.round(r.centerX()) + s2, Math.round(r.centerY()) + s2);
            m.draw(c);
        } else {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(foregroundInk());
            c.drawCircle(r.centerX(), r.centerY(), size * 0.2f, p);
        }
        hits.add(new Hit(r, hitId));
    }

    private NotifListener.Item tickerItem() {
        if (notifications.isEmpty()) return null;
        return notifications.get(Math.floorMod(tickerIndex, Math.min(notifications.size(), 5)));
    }

    /** Two lines of text across the sidebar, each running bottom-to-top. */
    private void verticalText(Canvas c, RectF r, String first, String second, String hitId,
                              float firstScale, float secondScale) {
        boolean down = hitId.equals(pressed);
        TextPaint tp = text(Math.max(1f, TICKER_TEXT + firstScale), accent, false);
        tp.setTextAlign(Paint.Align.LEFT);
        TextPaint dim = text(Math.max(1f, TICKER_TEXT + secondScale), accent, false);
        dim.setTextAlign(Paint.Align.LEFT);
        float len = r.height() - BASE_BAR * 0.2f;
        String l1, l2;
        if (second == null || second.isEmpty()) {
            // One long text: wrap it onto the second line using the first field's own size.
            String all = TextUtils.ellipsize(first.replace('\n', ' '), tp, len * 2, TextUtils.TruncateAt.END).toString();
            int cut = tp.breakText(all, true, len, null);
            l1 = all.substring(0, cut);
            l2 = all.substring(cut).trim();
        } else {
            l1 = TextUtils.ellipsize(first.replace('\n', ' '), tp, len, TextUtils.TruncateAt.END).toString();
            l2 = second.replace('\n', ' ');
        }
        c.save();
        c.translate(r.centerX(), r.bottom);
        c.rotate(-90);
        float lineGap = Math.max(tp.getTextSize(), dim.getTextSize()) * 1.15f;
        float base = l2.isEmpty() ? tp.getTextSize() * 0.35f : -lineGap * 0.15f;
        c.drawText(l1, 0, base, tp);
        if (!l2.isEmpty()) {
            c.drawText(TextUtils.ellipsize(l2, dim, len, TextUtils.TruncateAt.END).toString(), 0,
                    base + lineGap, dim);
        }
        c.restore();
        hits.add(new Hit(r, hitId));
    }

    private void horizontalText(Canvas c, RectF r, String first, String second, String hitId,
                                float firstScale, float secondScale) {
        boolean down = hitId.equals(pressed);
        TextPaint tp = text(Math.max(1f, TICKER_TEXT + firstScale), accent, false);
        tp.setTextAlign(Paint.Align.LEFT);
        TextPaint dim = text(Math.max(1f, TICKER_TEXT + secondScale), accent, false);
        dim.setTextAlign(Paint.Align.LEFT);
        String a = TextUtils.ellipsize(first == null ? "" : first, tp, r.width(), TextUtils.TruncateAt.END).toString();
        String b = TextUtils.ellipsize(second == null ? "" : second.replace('\n', ' '), dim, r.width(), TextUtils.TruncateAt.END).toString();
        float gap = Math.max(tp.getTextSize(), dim.getTextSize());
        float textCenter = r.centerY() + r.height() * 0.055f;
        c.drawText(a, r.left, textCenter - gap * 0.55f, tp);
        c.drawText(b, r.left, textCenter + gap * 0.75f, dim);
        hits.add(new Hit(r, hitId));
    }

    private void horizontalTextRight(Canvas c, RectF r, String first, String second, String hitId,
                                     float firstScale, float secondScale) {
        TextPaint tp = text(Math.max(1f, TICKER_TEXT + firstScale), accent, false);
        tp.setTextAlign(Paint.Align.RIGHT);
        TextPaint dim = text(Math.max(1f, TICKER_TEXT + secondScale), accent, false);
        dim.setTextAlign(Paint.Align.RIGHT);
        String a = TextUtils.ellipsize(first == null ? "" : first, tp, r.width(), TextUtils.TruncateAt.START).toString();
        String b = TextUtils.ellipsize(second == null ? "" : second.replace('\n', ' '), dim,
                r.width(), TextUtils.TruncateAt.START).toString();
        float gap = Math.max(tp.getTextSize(), dim.getTextSize());
        float textCenter = r.centerY();
        if (b.isEmpty()) {
            Paint.FontMetrics fm = tp.getFontMetrics();
            float baseline = textCenter - (fm.ascent + fm.descent) / 2f;
            c.drawText(a, r.right, baseline, tp);
        } else {
            c.drawText(a, r.right, textCenter - gap * 0.55f, tp);
            c.drawText(b, r.right, textCenter + gap * 0.75f, dim);
        }
        hits.add(new Hit(r, hitId));
    }

    private TextPaint text(float size, int color, boolean bold) {
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        tp.setTextSize(size);
        tp.setColor(color);
        tp.setTypeface(Typeface.create(widgetTypeface, bold ? Typeface.BOLD : Typeface.NORMAL));
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setLetterSpacing(0.05f);
        return tp;
    }

    String hitAt(float x, float y) {
        for (Hit h : hits) if (h.r.contains(x, y)) return h.id;
        return null;
    }

    NotifListener.Item currentTicker() {
        return tickerItem();
    }
}

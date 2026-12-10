// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.poelys.kintline.shared.Conf;
import com.poelys.kintline.shared.Proto;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Settings and status. Every change is saved to the shared config and the engine reloads it. */
public final class MainActivity extends Activity {
    private static final int REQ_IMAGES = 10;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private Conf conf;
    private boolean engineAlive;
    private boolean busy;

    private LinearLayout content;
    private TextView status;
    private Switch enabledSwitch;
    private LinearLayout bgThumbs;
    private SeekBar bgPos;
    private TextView notifAccess;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        conf = Settings.conf(this);
        Starter.writeScript(this);
        build();
    }

    @Override
    protected void onResume() {
        super.onResume();
        conf = Settings.conf(this);
        build();
        poll.run();
    }

    @Override
    protected void onPause() {
        super.onPause();
        main.removeCallbacks(poll);
    }

    @Override
    protected void onDestroy() {
        io.shutdown();
        super.onDestroy();
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            io.execute(() -> {
                boolean alive = PanelService.engineConnected || EngineLink.alive(conf);
                main.post(() -> {
                    if (alive != engineAlive) {
                        engineAlive = alive;
                        if (alive) PanelService.start(MainActivity.this);
                    }
                    updateStatus();
                });
            });
            main.postDelayed(this, 1500);
        }
    };

    // ---------------------------------------------------------------- layout

    private LinearLayout root;
    // Keep the settings page at its current position when a colour selection rebuilds its views.
    private ScrollView pageScroll;

    private void build() {
        final int previousScrollY = pageScroll == null ? 0 : pageScroll.getScrollY();
        Ui.apply(this);
        conf = Settings.conf(this);
        ScrollView scroll = new ScrollView(this);
        pageScroll = scroll;
        scroll.setBackgroundColor(Ui.BG);
        scroll.setFillViewport(true);
        root = Ui.column(this);
        scroll.addView(root);
        content = Ui.column(this);
        int side = Ui.dp(this, 22);
        content.setPadding(side, Ui.dp(this, 36), side, Ui.dp(this, 48));
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(scroll);
        // Rebuilding after the picker commits a colour must not send the user back to the top.
        // Restore after layout so the ScrollView has its updated content and scroll range.
        scroll.post(() -> scroll.scrollTo(0, previousScrollY));

        sectionNo = 0;
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(Ui.maxWidth(this), ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(content, clp);
        header();
        statusCard();
        stripCard();
        contentSizeCard();
        backgroundCard();
        colourCard();
        messagesCard();
        keyboardCard();
        advanced();
        TextView foot = Ui.mono(this, "KINTLINE " + version() + " · OPEN SOURCE · BY POELYS", 10, Ui.FAINT);
        foot.setLetterSpacing(0.16f);
        foot.setPadding(0, Ui.dp(this, 8), 0, 0);
        content.addView(foot);
        updateStatus();
    }

    private int sectionNo;

    private LinearLayout section(String label) {
        return section(label, content);
    }

    private LinearLayout section(String label, LinearLayout into) {
        sectionNo++;
        LinearLayout sec = Ui.section(this, String.format("%02d", sectionNo), label, conf.accent);
        into.addView(sec);
        return Ui.body(sec);
    }

    /** The wordmark. */
    private void header() {
        LinearLayout words = Ui.column(this);
        LinearLayout r = Ui.row(this);
        r.setGravity(Gravity.BOTTOM);
        TextView word = Ui.text(this, "kintline", 40, Ui.TEXT, Ui.SANS_LIGHT);
        word.setLetterSpacing(-0.02f);
        r.addView(word);
        View line = new View(this);
        line.setBackgroundColor(Ui.ink(conf.accent));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Math.max(2, Ui.dp(this, 1.5f)), Ui.dp(this, 34));
        lp.leftMargin = Ui.dp(this, 10);
        lp.bottomMargin = Ui.dp(this, 4);
        r.addView(line, lp);
        words.addView(r);
        TextView tag = Ui.mono(this, "A STRIP FOR THE BROKEN EDGE", 11, Ui.FAINT);
        tag.setLetterSpacing(0.18f);
        tag.setPadding(0, Ui.dp(this, 10), 0, 0);
        words.addView(tag);
        words.setPadding(0, 0, 0, Ui.dp(this, 30));
        content.addView(words);
    }

    private TextView statusText;
    private View statusLamp;
    private LinearLayout startBox;

    private void statusCard() {
        LinearLayout c = section("Status");
        LinearLayout lampRow = Ui.row(this);
        statusLamp = Ui.lamp(this, Ui.FAINT);
        lampRow.addView(statusLamp);
        statusText = Ui.mono(this, "", 12, Ui.TEXT);
        statusText.setLetterSpacing(0.1f);
        lampRow.addView(statusText);
        lampRow.setPadding(0, 0, 0, Ui.dp(this, 10));
        c.addView(lampRow);
        status = Ui.body(this, "");
        enabledSwitch = Ui.toggle(this, "Strip on", conf.enabled, conf.accent);
        enabledSwitch.setOnCheckedChangeListener((v, on) -> {
            if (busy) return;
            if (on && !conf.isConfigured()) {
                v.setChecked(false);
                startActivity(new Intent(this, CalibrateActivity.class));
                return;
            }
            apply(k -> k.enabled = on);
        });
        c.addView(enabledSwitch);
        c.addView(status);
        if (!conf.isConfigured()) {
            c.addView(Ui.button(this, "Calibrate the line", conf.accent, true, v -> startActivity(new Intent(this, CalibrateActivity.class))));
        }
        // Engine off: one line and a way in; the details are folded away.
        startBox = Ui.column(this);
        startBox.setPadding(0, Ui.dp(this, 6), 0, 0);
        LinearLayout details = Ui.column(this);
        details.setVisibility(View.GONE);
        startBox.addView(Ui.button(this, "How to start it", conf.accent, true, v -> {
            details.setVisibility(details.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        }));
        details.setPadding(0, Ui.dp(this, 18), 0, 0);
        startSteps(details);
        startBox.addView(details);
        c.addView(startBox);
    }

    /** How to start the engine: USB debugging and one command (or root). */
    private void startSteps(LinearLayout c) {
        c.addView(Ui.body(this, "Moving the whole screen needs a permission Android gives only to a computer "
                + "(USB debugging) or root. Start the engine once after each restart:"));
        String[] steps = {"Developer options → USB debugging on", "Connect to a computer with adb", "Run:"};
        for (int i = 0; i < steps.length; i++) {
            TextView t = Ui.text(this, (i + 1) + "   " + steps[i], 14, Ui.TEXT, Ui.SANS);
            t.setPadding(0, 0, 0, Ui.dp(this, 8));
            c.addView(t);
        }
        c.addView(Ui.command(this, Starter.adbCommand(this), conf.accent));
        c.addView(Ui.gap(this, 12));
        LinearLayout r = Ui.row(this);
        r.addView(Ui.button(this, "Copy", conf.accent, false, v -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Kintline", Starter.adbCommand(this)));
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        }));
        if (Starter.hasRoot()) {
            r.addView(Ui.gap(this, 10));
            r.addView(Ui.button(this, "Start with root", conf.accent, true, v -> {
                Toast.makeText(this, "Starting…", Toast.LENGTH_SHORT).show();
                io.execute(() -> {
                    String out = Starter.startWithRoot(this);
                    main.post(() -> Toast.makeText(this, out, Toast.LENGTH_LONG).show());
                });
            }));
        }
        c.addView(r);
        c.addView(Ui.gap(this, 14));
        c.addView(Ui.body(this, "No computer? Any adb shell on the phone works too (wireless debugging with "
                + "Shizuku's rish or LADB): sh " + Starter.scriptPathForShell(this)));
        c.addView(Ui.body(this, "Keep USB debugging on while you use Kintline: switching it off makes Android stop the engine."));
    }

    /** What is on the strip, and the way to arrange it. */
    private void stripCard() {
        LinearLayout c = section("Strip");
        List<String> blocks = Settings.blocks(this);
        List<String> names = new ArrayList<>();
        for (String b : blocks) names.add(Settings.blockLabel(b));
        String layout = Settings.layout(this);
        String theme = Settings.LAYOUT_CUSTOM.equals(layout) ? "Your own" : Character.toUpperCase(layout.charAt(0)) + layout.substring(1);
        c.addView(Ui.label(this, theme));
        TextView list = Ui.text(this, names.isEmpty() ? "Nothing yet" : String.join("  ·  ", names), 15, Ui.TEXT, Ui.SANS);
        list.setPadding(0, 0, 0, Ui.dp(this, 16));
        c.addView(list);
        c.addView(Ui.button(this, "Customize on the edge", conf.accent, true, v -> startActivity(new Intent(this, CustomizeActivity.class))));
        c.addView(Ui.gap(this, 14));
        Switch aod = Ui.toggle(this, "Dim strip on Always On Display", conf.aod, conf.accent);
        aod.setOnCheckedChangeListener((v, on) -> apply(k -> k.aod = on));
        c.addView(aod);
        TextView note = Ui.body(this, "When your phone's Always On Display is on: the date, battery and message icons, dimmed on black. "
                + "No pictures, video or buttons, and no message text. It changes only when something on it does.");
        note.setTextSize(12);
        c.addView(note);
    }

    /**
     * Each input field changes only the corresponding drawn icon or text field. The strip block
     * touch targets remain unchanged; list cells grow only when scaled artwork needs the room.
     */
    private void contentSizeCard() {
        LinearLayout c = section("Icon & text sizes");
        c.addView(Ui.body(this, "Enter an additive size adjustment in dp; positive values enlarge, negative values reduce, and 0 keeps the original size."));

        TextView iconHeading = Ui.label(this, "ICONS");
        iconHeading.setTextColor(conf.accent);
        iconHeading.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        c.addView(iconHeading);

        Switch launcherIcons = Ui.toggle(this, "Use Launcher app icons", Settings.useLauncherAppIcons(this), conf.accent);
        // Match the compact typography used by the individual size-setting labels.
        launcherIcons.setTextColor(Ui.FAINT);
        launcherIcons.setTextSize(11);
        launcherIcons.setTypeface(android.graphics.Typeface.MONOSPACE);
        launcherIcons.setLetterSpacing(0.14f);
        launcherIcons.setOnCheckedChangeListener((view, enabled) -> {
            Settings.setUseLauncherAppIcons(this, enabled);
            PanelService.refresh(this);
        });
        c.addView(launcherIcons);
        addSizeAdjustment(c, "App Icons", "app_icons");
        addSizeAdjustment(c, "QS & Buttons", "controls");

        TextView textHeading = Ui.label(this, "TEXT");
        textHeading.setTextColor(conf.accent);
        textHeading.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 4));
        c.addView(textHeading);
        addSizeAdjustment(c, "Clock & Date", "clock");
        addSizeAdjustment(c, "Battery Percent", "battery");
        addSizeAdjustment(c, "Notification Text", "notification");
        addSizeAdjustment(c, "Player Text", "player_text");
    }

    private void addSizeAdjustment(LinearLayout parent, String label, String key) {
        TextView title = Ui.label(this, label);
        title.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4));
        parent.addView(title);
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setTextSize(14);
        field.setTextColor(conf.accent);
        field.setHintTextColor(Ui.SUB);
        field.setHint("e.g. +2dp, -1dp, 0");
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        field.setText(Settings.sizeAdjustment(this, key));
        field.setSelectAllOnFocus(true);
        parent.addView(field, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 44)));

        Runnable save = () -> {
            String value = field.getText().toString().trim();
            if (value.isEmpty()) value = "0dp";
            if (value.matches("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)(dp)?")) {
                Settings.setSizeAdjustment(this, key, value);
                field.setError(null);
                PanelService.refresh(this);
            } else {
                field.setError("Enter a number in dp, e.g. +2dp or -1dp");
            }
        };
        field.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) { save.run(); return true; }
            return false;
        });
        field.setOnFocusChangeListener((v, focused) -> { if (!focused) save.run(); });
    }

    /** Preset colours remain available; Custom adds a hue ring and an SV diamond. */
    private void colourCard() {
        LinearLayout c = section("Colour");
        c.addView(Ui.body(this, "Choose a preset or make a custom colour. Presets include paper white and line green."));

        LinearLayout swatches = Ui.row(this);
        swatches.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        for (int col : Settings.ACCENTS) {
            View d = new View(this);
            d.setBackground(Ui.rect(col, col == conf.accent ? Ui.TEXT : Ui.EDGE, col == conf.accent ? 2 : 1, 2, this));
            d.setContentDescription(String.format(java.util.Locale.US, "Preset colour #%06X", col & 0xFFFFFF));
            d.setOnClickListener(v -> {
                apply(k -> k.accent = col);
                build();
            });
            LinearLayout.LayoutParams swatchLp = new LinearLayout.LayoutParams(Ui.dp(this, 32), Ui.dp(this, 32));
            swatchLp.rightMargin = Ui.dp(this, 10);
            swatches.addView(d, swatchLp);
        }
        c.addView(swatches);
        c.addView(Ui.label(this, "Custom colour"));
        TextView hex = Ui.mono(this, String.format(java.util.Locale.US, "#%06X", conf.accent & 0xFFFFFF), 14, Ui.TEXT);
        hex.setGravity(Gravity.CENTER);
        HueWheel wheel = new HueWheel(this, conf.accent,
                colour -> hex.setText(String.format(java.util.Locale.US, "#%06X", colour & 0xFFFFFF)),
                colour -> {
                    apply(k -> k.accent = colour);
                });
        LinearLayout.LayoutParams wheelLp = new LinearLayout.LayoutParams(Ui.dp(this, 260), Ui.dp(this, 260));
        wheelLp.gravity = Gravity.CENTER_HORIZONTAL;
        wheelLp.topMargin = Ui.dp(this, 8);
        c.addView(wheel, wheelLp);
        c.addView(hex);
    }

    /**
     * Hue ring plus a diamond saturation/value field. Dragging is consumed by this view, and
     * config writes / engine reloads happen once on release rather than for every move event.
     */
    private static final class HueWheel extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.SweepGradient hueGradient;
        private float hue, saturation, value;
        private android.graphics.Bitmap fieldBitmap;
        private float bitmapHue = Float.NaN;
        private float cx, cy, radius, ringRadius, ringWidth, diamondRadius;
        private boolean tracking, dirty;
        private boolean trackingRing;
        private final java.util.function.IntConsumer preview;
        private final java.util.function.IntConsumer committed;

        HueWheel(android.content.Context context, int initial, java.util.function.IntConsumer preview,
                 java.util.function.IntConsumer committed) {
            super(context);
            this.preview = preview;
            this.committed = committed;
            float[] hsv = new float[3];
            Color.colorToHSV(initial, hsv);
            hue = hsv[0]; saturation = hsv[1]; value = hsv[2];
            hueGradient = new android.graphics.SweepGradient(0, 0, new int[] {
                    0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF,
                    0xFF0000FF, 0xFFFF00FF, 0xFFFF0000
            }, null);
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        }

        private void geometry() {
            cx = getWidth() / 2f; cy = getHeight() / 2f;
            radius = Math.min(cx, cy) * 0.94f;
            ringWidth = radius * 0.22f;
            ringRadius = radius - ringWidth * 0.55f;
            diamondRadius = radius * 0.57f;
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            geometry();
            canvas.save();
            canvas.translate(cx, cy);
            // Continuous full-spectrum hue ring.
            paint.setShader(hueGradient);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(ringWidth);
            canvas.drawCircle(0, 0, ringRadius, paint);
            paint.setShader(null);

            // Cache the SV bitmap by hue; dragging its selector does not rebuild the pixel field.
            if (fieldBitmap == null || Float.compare(bitmapHue, hue) != 0) {
                final int side = 181;
                int[] pixels = new int[side * side];
                float[] hsv = {hue, 0f, 1f};
                for (int y = 0; y < side; y++) {
                    for (int x = 0; x < side; x++) {
                        float nx = (x - (side - 1) / 2f) / ((side - 1) / 2f);
                        float ny = (y - (side - 1) / 2f) / ((side - 1) / 2f);
                        if (Math.abs(nx) + Math.abs(ny) > 1f) pixels[y * side + x] = Color.TRANSPARENT;
                        else {
                            hsv[1] = Math.max(0f, Math.min(1f, (nx + 1f) * 0.5f));
                            hsv[2] = Math.max(0f, Math.min(1f, (1f - ny) * 0.5f));
                            pixels[y * side + x] = Color.HSVToColor(hsv);
                        }
                    }
                }
                if (fieldBitmap != null) fieldBitmap.recycle();
                fieldBitmap = android.graphics.Bitmap.createBitmap(pixels, side, side, android.graphics.Bitmap.Config.ARGB_8888);
                bitmapHue = hue;
            }
            android.graphics.Path diamond = new android.graphics.Path();
            diamond.moveTo(0, -diamondRadius); diamond.lineTo(diamondRadius, 0);
            diamond.lineTo(0, diamondRadius); diamond.lineTo(-diamondRadius, 0); diamond.close();
            canvas.save(); canvas.clipPath(diamond);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawBitmap(fieldBitmap, null, new android.graphics.RectF(-diamondRadius, -diamondRadius, diamondRadius, diamondRadius), paint);
            canvas.restore();

            // White/black selector rings remain visible on both light and dark colors.
            float sx = (saturation * 2f - 1f) * diamondRadius;
            float sy = (1f - 2f * value) * diamondRadius;
            float shrink = Math.abs(sx) + Math.abs(sy);
            if (shrink > diamondRadius) { sx *= diamondRadius / shrink; sy *= diamondRadius / shrink; }
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(Ui.dp(getContext(), 3));
            paint.setColor(Color.BLACK); canvas.drawCircle(sx, sy, Ui.dp(getContext(), 11), paint);
            paint.setStrokeWidth(Ui.dp(getContext(), 2)); paint.setColor(Color.WHITE);
            canvas.drawCircle(sx, sy, Ui.dp(getContext(), 11), paint);

            float angle = (float) Math.toRadians(hue);
            float hx = (float) Math.cos(angle) * ringRadius;
            float hy = (float) Math.sin(angle) * ringRadius;
            paint.setStrokeWidth(Ui.dp(getContext(), 3)); paint.setColor(Color.BLACK);
            canvas.drawCircle(hx, hy, ringWidth * 0.34f, paint);
            paint.setStrokeWidth(Ui.dp(getContext(), 2)); paint.setColor(Color.WHITE);
            canvas.drawCircle(hx, hy, ringWidth * 0.34f, paint);
            canvas.restore();
        }

        private boolean isRingTouch(float x, float y) {
            float distance = (float) Math.hypot(x - cx, y - cy);
            float inner = ringRadius - ringWidth * 0.58f;
            float outer = ringRadius + ringWidth * 0.58f;
            return distance >= inner && distance <= outer;
        }

        private void updateFrom(float x, float y) {
            geometry();
            float dx = x - cx, dy = y - cy;
            if (trackingRing) {
                // Keep the gesture captured by the ring, even when the pointer leaves its bounds.
                hue = (float) ((Math.toDegrees(Math.atan2(dy, dx)) + 360.0) % 360.0);
            } else {
                // Keep the gesture captured by the diamond and clamp to its edge.
                float nx = dx / diamondRadius, ny = dy / diamondRadius;
                float total = Math.abs(nx) + Math.abs(ny);
                if (total > 1f) { nx /= total; ny /= total; }
                saturation = Math.max(0f, Math.min(1f, (nx + 1f) * 0.5f));
                value = Math.max(0f, Math.min(1f, (1f - ny) * 0.5f));
            }
            dirty = true;
            preview.accept(Color.HSVToColor(new float[] {hue, saturation, value}));
            invalidate();
        }

        @Override public boolean onTouchEvent(android.view.MotionEvent event) {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    geometry();
                    tracking = true; dirty = false;
                    trackingRing = isRingTouch(event.getX(), event.getY());
                    getParent().requestDisallowInterceptTouchEvent(true);
                    updateFrom(event.getX(), event.getY());
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (tracking) { updateFrom(event.getX(), event.getY()); return true; }
                    return false;
                case android.view.MotionEvent.ACTION_UP:
                    if (tracking) {
                        updateFrom(event.getX(), event.getY());
                        tracking = false;
                        getParent().requestDisallowInterceptTouchEvent(false);
                        if (dirty) committed.accept(Color.HSVToColor(new float[] {hue, saturation, value}));
                        performClick();
                        return true;
                    }
                    return false;
                case android.view.MotionEvent.ACTION_CANCEL:
                    tracking = false; dirty = false;
                    getParent().requestDisallowInterceptTouchEvent(false);
                    invalidate();
                    return true;
                default: return true;
            }
        }

        @Override public boolean performClick() { super.performClick(); return true; }

        @Override protected void onDetachedFromWindow() {
            if (fieldBitmap != null) { fieldBitmap.recycle(); fieldBitmap = null; }
            super.onDetachedFromWindow();
        }
    }

    private View stat(String label, String value) {
        LinearLayout col = Ui.column(this);
        col.addView(Ui.label(this, label));
        col.addView(Ui.mono(this, value, 18, Ui.TEXT));
        return col;
    }

    private void keyboardCard() {
        LinearLayout c = section("Keyboard");
        c.addView(Ui.body(this, "Compact keeps the keyboard beside the strip. Full widens the screen while you type."));
        c.addView(Ui.choices(this, new String[] {"Compact", "Full"}, Conf.KEYBOARD_FULL.equals(conf.keyboard) ? 1 : 0, conf.accent, i -> {
            apply(k -> k.keyboard = i == 1 ? Conf.KEYBOARD_FULL : Conf.KEYBOARD_COMPACT);
        }));
    }

    private void backgroundCard() {
        LinearLayout c = section("Background");
        c.addView(Ui.body(this, "Black, a picture or a vertical video, cropped to fit the strip. "
                + "A video plays once each time the screen turns on. Long-press to remove one."));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        bgThumbs = Ui.row(this);
        hs.addView(bgThumbs);
        c.addView(hs);
        fillThumbs();
        c.addView(Ui.gap(this, 10));
        LinearLayout adds = Ui.row(this);
        adds.addView(Ui.button(this, "+ Picture", conf.accent, false, v -> pick(false)));
        adds.addView(Ui.gap(this, 10));
        adds.addView(Ui.button(this, "+ Video", conf.accent, false, v -> pick(true)));
        c.addView(adds);

        File cur = Settings.background(this);
        c.addView(Ui.gap(this, 18));
        c.addView(Ui.label(this, "Darken"));
        c.addView(slider(Settings.backgroundDim(this), 90, v -> {
            Settings.setBackgroundDim(this, v);
            PanelService.refresh(this);
        }, null));
        c.addView(Ui.label(this, "Part shown"));
        bgPos = slider(Settings.backgroundPosition(this, cur), 100, v -> {
            Settings.setBackgroundPosition(this, Settings.background(this), v);
            if (!Settings.isVideo(Settings.background(this))) PanelService.refresh(this);
        }, v -> {
            if (Settings.isVideo(Settings.background(this))) backgroundChanged();
        });
        c.addView(bgPos);
        Switch loop = Ui.toggle(this, "Loop videos while the screen is on", Settings.videoLoop(this), conf.accent);
        loop.setOnCheckedChangeListener((v, on) -> {
            Settings.setVideoLoop(this, on);
            backgroundChanged();
        });
        c.addView(loop);
        TextView note = Ui.body(this, "Looping uses more battery. Kintline stops videos by itself if the phone gets warm.");
        note.setTextSize(12);
        c.addView(note);
    }

    /** The selected background changed: tell the panel and, for videos, the engine. */
    private void backgroundChanged() {
        conf = Settings.conf(this);
        boolean reload = Settings.applyBackground(this, conf);
        PanelService.refresh(this);
        if (reload) io.execute(() -> {
            if (!PanelService.command(Proto.RELOAD)) EngineLink.oneShot(conf, Proto.RELOAD);
        });
    }

    private void fillThumbs() {
        bgThumbs.removeAllViews();
        File cur = Settings.background(this);
        bgThumbs.addView(thumb(null, cur == null));
        for (File f : Settings.backgrounds(this)) bgThumbs.addView(thumb(f, f.equals(cur)));
    }

    private LinearLayout.LayoutParams thumbParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 112));
        lp.rightMargin = Ui.dp(this, 10);
        return lp;
    }

    private View thumb(File f, boolean selected) {
        FrameLayout fr = new FrameLayout(this);
        fr.setBackground(Ui.rect(Ui.BG, selected ? Ui.ink(conf.accent) : Ui.EDGE, selected ? 2 : 1, 2, this));
        int p = Ui.dp(this, selected ? 4 : 3);
        fr.setPadding(p, p, p, p);
        if (f == null) {
            TextView t = Ui.mono(this, "NONE", 10, Ui.FAINT);
            t.setGravity(Gravity.CENTER);
            fr.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            fr.setContentDescription("Plain black");
        } else {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            fr.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            boolean video = Settings.isVideo(f);
            io.execute(() -> {
                Bitmap bm = null;
                try {
                    if (video) {
                        bm = android.media.ThumbnailUtils.createVideoThumbnail(f, new android.util.Size(240, 480), null);
                    } else {
                        BitmapFactory.Options o = new BitmapFactory.Options();
                        o.inSampleSize = 8;
                        bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                    }
                } catch (Exception ignored) {
                }
                Bitmap shown = bm;
                main.post(() -> iv.setImageBitmap(shown));
            });
            if (video) {
                TextView tag = Ui.mono(this, "▶", 10, Ui.TEXT);
                tag.setTextColor(Color.WHITE);
                tag.setBackgroundColor(0xB3000000);
                tag.setPadding(Ui.dp(this, 4), Ui.dp(this, 1), Ui.dp(this, 4), Ui.dp(this, 1));
                fr.addView(tag, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.START));
            }
            fr.setContentDescription(video ? "Video" : "Picture");
            fr.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this)
                        .setMessage("Remove this from Kintline? (The original in your gallery stays.)")
                        .setPositiveButton("Remove", (d, w) -> {
                            Settings.deleteBackground(this, f);
                            backgroundChanged();
                            fillThumbs();
                        })
                        .setNegativeButton("Keep", null)
                        .show();
                return true;
            });
        }
        fr.setOnClickListener(v -> {
            Settings.setBackground(this, f);
            if (bgPos != null) bgPos.setProgress(Settings.backgroundPosition(this, f));
            backgroundChanged();
            fillThumbs();
        });
        fr.setLayoutParams(thumbParams());
        return fr;
    }

    private static final int REQ_VIDEO = 11;

    private void pick(boolean video) {
        Intent i;
        if (Build.VERSION.SDK_INT >= 33) {
            i = new Intent(MediaStore.ACTION_PICK_IMAGES);
            i.setType(video ? "video/*" : "image/*");
            if (!video) i.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 10);
        } else {
            i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType(video ? "video/*" : "image/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, !video);
        }
        try {
            startActivityForResult(i, video ? REQ_VIDEO : REQ_IMAGES);
        } catch (RuntimeException e) {
            Toast.makeText(this, "No picker found", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if ((req != REQ_IMAGES && req != REQ_VIDEO) || res != RESULT_OK || data == null) return;
        boolean video = req == REQ_VIDEO;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        Toast.makeText(this, video ? "Adding the video…" : "Adding " + uris.size() + (uris.size() == 1 ? " picture" : " pictures"),
                Toast.LENGTH_SHORT).show();
        io.execute(() -> {
            File last = null;
            for (Uri u : uris) {
                File f = video ? Settings.importVideo(this, u) : Settings.importBackground(this, u);
                if (f != null) last = f;
            }
            File chosen = last;
            main.post(() -> {
                if (chosen != null) {
                    Settings.setBackground(this, chosen);
                    if (bgPos != null) bgPos.setProgress(50);
                    backgroundChanged();
                } else {
                    Toast.makeText(this, video ? "Couldn't add that video (200 MB at most)" : "Couldn't add that picture",
                            Toast.LENGTH_LONG).show();
                }
                fillThumbs();
            });
        });
    }

    private void messagesCard() {
        LinearLayout c = section("Messages");
        Switch flash = Ui.toggle(this, "Flash the strip for new messages", Settings.flashMessages(this), conf.accent);
        Switch wake = Ui.toggle(this, "Also when the screen is off", Settings.wakeForMessages(this), conf.accent);
        flash.setOnCheckedChangeListener((v, on) -> {
            Settings.setFlashMessages(this, on);
            wake.setEnabled(on);
        });
        wake.setOnCheckedChangeListener((v, on) -> Settings.setWakeForMessages(this, on));
        wake.setEnabled(Settings.flashMessages(this));
        c.addView(flash);
        c.addView(wake);
        TextView note = Ui.body(this, "Silent chats and Do not disturb are respected. With the screen off, the screen comes on "
                + "for the flash and goes off again as usual, at most twice a minute.");
        note.setTextSize(12);
        note.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        c.addView(note);
        notifAccess = Ui.mono(this, "", 11, Ui.ink(conf.accent));
        notifAccess.setLetterSpacing(0.1f);
        notifAccess.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        c.addView(notifAccess);
    }

    /** Calibration, the engine and the safety net: folded away until asked for. */
    private void advanced() {
        View rule = new View(this);
        rule.setBackgroundColor(Ui.RULE);
        content.addView(rule, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 1))));
        LinearLayout body = Ui.column(this);
        body.setVisibility(View.VISIBLE);
        TextView head = Ui.mono(this, "ADVANCED", 11, Ui.SUB);
        head.setLetterSpacing(0.18f);
        head.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 26));
        content.addView(head);
        content.addView(body);

        LinearLayout line = section("Line", body);
        if (conf.isConfigured()) {
            LinearLayout grid = Ui.row(this);
            grid.addView(stat("Edge", conf.edge.toUpperCase()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            grid.addView(stat("Strip", conf.strip + " px"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            grid.addView(stat("Lines", Math.max(1, conf.band) + " px"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            grid.setPadding(0, 0, 0, Ui.dp(this, 16));
            line.addView(grid);
        }
        line.addView(Ui.button(this, conf.isConfigured() ? "Calibrate again" : "Calibrate", conf.accent, false,
                v -> startActivity(new Intent(this, CalibrateActivity.class))));

        startSteps(section("Engine", body));

        LinearLayout safe = section("If something looks wrong", body);
        safe.addView(Ui.body(this, "Hold the power dots at the end of the strip for a second and the screen goes back to normal. "
                + "Kintline also restores the screen by itself if it stops, crashes, or the phone shuts down. "
                + "From a computer, this always works:"));
        safe.addView(Ui.command(this, "adb shell wm size reset", conf.accent));
        safe.addView(Ui.gap(this, 12));
        safe.addView(Ui.button(this, "Stop the engine", conf.accent, false, v -> io.execute(() -> {
            String result;
            if (Starter.hasRoot()) {
                result = Starter.stopWithRoot();
            } else {
                boolean ok = PanelService.command(Proto.QUIT) || EngineLink.oneShot(conf, Proto.QUIT);
                result = ok ? "Stop requested; screen restoration may take a moment" : "The engine is not running";
            }
            String message = result;
            main.post(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
        })));

        LinearLayout priv = section("Privacy", body);
        priv.addView(Ui.body(this, "Kintline collects nothing. No accounts, analytics, ads or tracking, and no backups to "
                + "the cloud. Notifications are shown on the strip and kept only in memory. Your pictures and videos "
                + "stay in Kintline's own folder on this phone."));
    }

    // ---------------------------------------------------------------- state

    private void updateStatus() {
        if (status == null) return;
        EngineLink.Geometry g = PanelService.lastGeometry;
        String head, s;
        int lamp;
        if (!engineAlive && BootReceiver.screenLeftNarrowed(this)) {
            head = "ENGINE OFF · SCREEN STILL NARROWED";
            s = "The engine stopped while the strip was on (a restart, or USB debugging switched off). Start it again, "
                    + "or restore the normal screen from a computer: adb shell wm size reset";
            lamp = 0xFFFF3B30;
        } else if (!engineAlive) {
            head = "ENGINE OFF";
            s = "Start it once after each restart.";
            lamp = 0xFFFF3B30;
        } else if (!conf.isConfigured()) {
            head = "ENGINE ON · NOT CALIBRATED";
            s = "Show Kintline where the line is.";
            lamp = 0xFFFFC23D;
        } else if (!conf.enabled) {
            head = "ENGINE ON · STRIP OFF";
            s = "The screen is its normal size.";
            lamp = 0xFFFFC23D;
        } else if (g != null && !g.shiftOn) {
            head = "ENGINE ON · PAUSED";
            s = "Full-width keyboard is up.";
            lamp = conf.accent;
        } else {
            head = "ENGINE ON · STRIP ON";
            s = "Everything is running.";
            lamp = conf.accent;
        }
        statusText.setText(head);
        statusLamp.setBackgroundColor(lamp);
        status.setText(s);
        if (enabledSwitch != null && enabledSwitch.isChecked() != conf.enabled) {
            busy = true;
            enabledSwitch.setChecked(conf.enabled);
            busy = false;
        }
        if (startBox != null) startBox.setVisibility(engineAlive ? View.GONE : View.VISIBLE);
        if (notifAccess != null) {
            boolean has = NotifListener.hasAccess(this);
            notifAccess.setText(has ? "" : "→ ALLOW NOTIFICATION ACCESS");
            notifAccess.setVisibility(has ? View.GONE : View.VISIBLE);
            notifAccess.setOnClickListener(v -> startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")));
        }
    }

    /**
     * Changes one thing in the config and asks the engine to apply it. Always starts from the file,
     * since the strip's OFF button and the notification can change it while this screen is open.
     */
    private void apply(java.util.function.Consumer<Conf> change) {
        if (busy) return;
        conf = Settings.conf(this);
        int previousAccent = conf.accent;
        change.accept(conf);
        Settings.applyBackground(this, conf);
        if (previousAccent != conf.accent) recolourAccentViews(root, previousAccent, conf.accent);
        Settings.save(this, conf);
        PanelService.refresh(this);
        io.execute(() -> {
            if (!PanelService.command(Proto.RELOAD)) EngineLink.oneShot(conf, Proto.RELOAD);
        });
        updateStatus();
    }

    /**
     * Re-tints the existing settings hierarchy in place. This keeps the current scroll surface
     * attached, avoiding a one-frame jump to the top when the accent is changed.
     */
    private void recolourAccentViews(View view, int oldAccent, int newAccent) {
        if (view == null || oldAccent == newAccent) return;
        int oldInk = Ui.ink(oldAccent), newInk = Ui.ink(newAccent);
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            int current = text.getCurrentTextColor();
            if (current == oldAccent) text.setTextColor(newAccent);
            else if (current == oldInk) text.setTextColor(newInk);
        }
        if (view instanceof SeekBar) {
            SeekBar bar = (SeekBar) view;
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(newAccent));
            bar.setThumbTintList(android.content.res.ColorStateList.valueOf(newAccent));
        } else if (view instanceof Switch) {
            Switch toggle = (Switch) view;
            int[][] states = {{android.R.attr.state_checked}, {}};
            toggle.setTrackTintList(new android.content.res.ColorStateList(states,
                    new int[] {newAccent, Ui.TRACK}));
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++)
                recolourAccentViews(group.getChildAt(i), oldAccent, newAccent);
        }
    }

    private interface IntSink {
        void set(int v);
    }

    private SeekBar slider(int value, int max, IntSink sink, IntSink onRelease) {
        SeekBar s = new SeekBar(this);
        s.setMax(max);
        s.setProgress(value);
        s.setProgressTintList(android.content.res.ColorStateList.valueOf(conf.accent));
        s.setThumbTintList(android.content.res.ColorStateList.valueOf(conf.accent));
        s.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.EDGE));
        s.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 16));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int v, boolean fromUser) {
                if (fromUser) sink.set(v);
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {}

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                if (onRelease != null) onRelease.set(sb.getProgress());
            }
        });
        return s;
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }
}

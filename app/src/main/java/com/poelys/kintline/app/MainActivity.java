// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Vibrator;
import android.os.VibrationEffect;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.text.InputType;
import android.text.InputFilter;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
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
    private static final int REQ_CAPTURE_FOLDER = 12;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private Conf conf;
    private boolean engineAlive;
    private boolean busy;
    // Rebuild the Activity after the engine restores the full display dimensions.
    private boolean rebuildAfterDisplayRestore;
    // Track the actual display aspect independently of engine process state: the user can
    // turn the sidebar off while the engine remains alive.
    private Boolean lastDisplayNarrowed;

    private LinearLayout content;
    private TextView status;
    private Ui.CustomSwitch enabledSwitch;
    private LinearLayout bgThumbs;
    private Slider bgPos;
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
        // Establish the display state before laying out this visible Activity so the poller
        // can detect a later sidebar-off transition even if the engine stays running.
        lastDisplayNarrowed = BootReceiver.screenLeftNarrowed(this);
        conf = Settings.conf(this);
        build();
        // Re-attempt media-session access after returning from Android's notification-access screen.
        PanelService.refresh(this);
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
                boolean displayNarrowed = BootReceiver.screenLeftNarrowed(MainActivity.this);
                main.post(() -> {
                    boolean wasAlive = engineAlive;
                    Boolean previousDisplayNarrowed = lastDisplayNarrowed;
                    engineAlive = alive;
                    lastDisplayNarrowed = displayNarrowed;
                    if (!wasAlive && alive) {
                        rebuildAfterDisplayRestore = false;
                        PanelService.start(MainActivity.this);
                    }

                    /** If the engine stops while its sidebar is still enabled, wait for its
                     * shutdown guardian to restore the full display before rebuilding.
                     */
                    if (wasAlive && !alive && conf.enabled) {
                        rebuildAfterDisplayRestore = true;
                    }

                    /** While the engine stays up, only a real sidebar-driven resolution change
                     *  needs a rebuild. Starting the engine by itself never does.
                     */
                    boolean sidebarResolutionChanged = wasAlive && alive
                            && previousDisplayNarrowed != null
                            && previousDisplayNarrowed != displayNarrowed;
                    boolean displayRestoredAfterStop = rebuildAfterDisplayRestore && !displayNarrowed;
                    if (sidebarResolutionChanged || displayRestoredAfterStop) {
                        rebuildAfterDisplayRestore = false;
                        recreate();
                        return;
                    }
                    updateStatus();
                });
            });
            main.postDelayed(this, 1500);
        }
    };

    // ---------------------------------------------------------------- layout

    private LinearLayout root;
    // Keep the settings page at its current position when a color selection rebuilds its views.
    private ScrollView pageScroll;

    private void build() {
        final int previousScrollY = pageScroll == null ? 0 : pageScroll.getScrollY();

        Ui.apply(this);
        conf = Settings.conf(this);

        // Keep the ScrollView itself alive across rebuilds. Only its content is replaced.
        if (pageScroll == null) {
            pageScroll = new ScrollView(this);
            pageScroll.setBackgroundColor(Ui.BG);
            pageScroll.setFillViewport(true);
            pageScroll.setOnApplyWindowInsetsListener((v, insets) -> {
                v.setPadding(0, insets.getSystemWindowInsetTop(), 0,
                        insets.getSystemWindowInsetBottom());
                return insets;
            });
            setContentView(pageScroll);
        }

        root = Ui.column(this);
        content = Ui.column(this);
        int side = Ui.dp(this, 22);
        content.setPadding(side, Ui.dp(this, 36), side, Ui.dp(this, 48));

        sectionNo = 0;
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                Ui.maxWidth(this), ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(content, clp);

        header();
        statusCard();
        stripCard();
        contentSizeCard();
        backgroundCard();
        colorCard();
        captureCard();
        messagesCard();
        keyboardCard();
        advanced();

        TextView foot = Ui.mono(this,
                "KINTLINE " + version() + " • OPEN SOURCE • BY POELYS",
                10, Ui.FAINT);
        foot.setLetterSpacing(0.16f);
        foot.setPadding(0, Ui.dp(this, 8), 0, 0);
        content.addView(foot);

        /** Replace the content, then restore the offset at pre-draw time.
         *  At this point the new child has been measured, so scrollTo() won't
         *  be clamped to the old (now empty) scroll range. This runs before the
         *  frame is drawn, avoiding a visible jump to the top.
         */
        pageScroll.removeAllViews();
        pageScroll.addView(root);

        pageScroll.getViewTreeObserver().addOnPreDrawListener(
                new android.view.ViewTreeObserver.OnPreDrawListener() {
                    private boolean restored;

                    @Override
                    public boolean onPreDraw() {
                        if (!restored) {
                            restored = true;

                            /** Remove from the CURRENT observer. Replacing the child can
                             *  cause Android to replace the ViewTreeObserver; removing this
                             *  listener from a stale observer can leave it running every frame.
                             */
                            android.view.ViewTreeObserver currentObserver =
                                    pageScroll.getViewTreeObserver();
                            if (currentObserver.isAlive()) {
                                currentObserver.removeOnPreDrawListener(this);
                            }

                            pageScroll.scrollTo(0, previousScrollY);
                        }
                        return true;
                    }
                });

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
        lp.bottomMargin = Ui.dp(this, 7);
        r.addView(line, lp);
        words.addView(r);
        TextView tag = Ui.mono(this, "A SIDEBAR FOR THE BROKEN EDGE", 11, Ui.ink(conf.accent));
        tag.setLetterSpacing(0.18f);
        tag.setPadding(0, Ui.dp(this, 10), 0, 0);
        words.addView(tag);
        words.setPadding(0, 0, 0, Ui.dp(this, 30));
        content.addView(words);
    }

    private TextView statusText;
    private View statusLamp;
    private LinearLayout startBox;
    private boolean lastRootAvailable;
    private boolean actionsBuilt;
    private boolean actionEngineState;
    private int actionAccent;

    private void statusCard() {
        // build() replaces the view hierarchy; the new action container must be populated again.
        actionsBuilt = false;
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
        enabledSwitch = Ui.toggle(this, "Enable Sidebar", conf.enabled, conf.accent);
        enabledSwitch.setTextSize(14);
        enabledSwitch.setOnCheckedChangeListener((v, on) -> {
            if (busy) return;

            if (on && !conf.isConfigured()) {
                busy = true;
                v.setChecked(false);
                busy = false;

                applyAndBuild(k -> k.enabled = false);

                startActivity(new Intent(this, CalibrateActivity.class));
                return;
            }

            applyAndBuild(k -> k.enabled = on);
        });
        c.addView(enabledSwitch);
        c.addView(status);
        startBox = Ui.column(this);
        startBox.setPadding(0, Ui.dp(this, 6), 0, 0);
        c.addView(startBox);
    }

    private void rebuildEngineActions(boolean rootAvailable) {
        startBox.removeAllViews();
        if (!rootAvailable) {
            Button unavailable = Ui.button(this, "Get Root Access", 0xFFFF3B30, true, v -> {
                unavailableRootAttempt();
            });
            startBox.addView(unavailable, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            startBox.addView(Ui.gap(this, 6));
        }
        LinearLayout row = Ui.row(this);
        Button start = Ui.button(this, "Start", conf.accent, rootAvailable && !engineAlive, v -> {
            Toast.makeText(this, "Starting…", Toast.LENGTH_SHORT).show();
            io.execute(() -> {
                String result = Starter.startWithRoot(this);
                boolean started = result.contains("Kintline engine started")
                        || result.contains("Kintline engine is already running");
                boolean needsCalibration = started && !Settings.conf(this).isConfigured();
                boolean ready = !needsCalibration;
                if (needsCalibration) {
                    Conf current = Settings.conf(this);
                    for (int i = 0; i < 50; i++) {
                        if (EngineLink.alive(current)) {
                            ready = true;
                            break;
                        }
                        try {
                            Thread.sleep(100);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
                final boolean openCalibration = needsCalibration && ready;
                final boolean calibrationTimedOut = needsCalibration && !ready;
                main.post(() -> {
                    Toast.makeText(this, result, Toast.LENGTH_LONG).show();
                });
            });
        });
        Button stop = Ui.button(this, "Stop", conf.accent, rootAvailable && engineAlive, v -> {
            io.execute(() -> {
                String result = Starter.stopWithRoot();
                main.post(() -> {
                    Toast.makeText(this, result, Toast.LENGTH_LONG).show();
                });
            });
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(start, half);
        row.addView(Ui.gap(this, 8));
        row.addView(stop, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        startBox.addView(row);
    }

    private void unavailableRootAttempt() {
        io.execute(() -> {
            boolean granted = Starter.requestRoot();
            main.post(() -> {
                if (!granted) Toast.makeText(this, "Unable to get Root", Toast.LENGTH_SHORT).show();
                updateStatus();
            });
        });
    }

    /** What is on the sidebar, and the way to arrange it. */
    private void stripCard() {
        LinearLayout c = section("Widgets");
        List<String> blocks = Settings.blocks(this);
        List<String> names = new ArrayList<>();
        for (String b : blocks) names.add(Settings.blockLabel(b));
        String layout = Settings.layout(this);
        String theme = Settings.LAYOUT_CUSTOM.equals(layout) ? "Custom layout" : Character.toUpperCase(layout.charAt(0)) + layout.substring(1);
        c.addView(Ui.label(this, theme));
        TextView list = Ui.text(this, names.isEmpty() ? "Empty" : String.join(" • ", names), 11, conf.accent, Ui.SANS);
        list.setPadding(0, 0, 0, Ui.dp(this, 12));
        c.addView(list);
        c.addView(Ui.button(this, "Customize Widgets", conf.accent, true, v -> startActivity(new Intent(this, CustomizeActivity.class))));
        c.addView(Ui.gap(this, 12));
        Ui.CustomSwitch aod = Ui.toggle(this, "Dim sidebar on AOD", conf.aod, conf.accent);
        aod.setLetterSpacing(0.14f);
        aod.setOnCheckedChangeListener((v, on) ->
                applyAndBuild(k -> k.aod = on));
        c.addView(aod);
        TextView note = Ui.body(this, "When your phone's Always On Display is on: the date, battery and message icons, dimmed on black. "
                + "No pictures, video or buttons, and no message text. It changes only when something on it does.");
        note.setTextSize(12);
        note.setTextColor(Ui.FAINT);
        c.addView(note);
    }

    /**
     * Each input field changes only the corresponding drawn icon or text field. The sidebar block
     * touch targets remain unchanged; list cells grow only when scaled artwork needs the room.
     */
    private void contentSizeCard() {
        LinearLayout c = section("Icon & Text Sizes");
        c.addView(Ui.body(this, "Adjust the size with positive or negative numbers, start with single digit numbers!"
                + " Positive numbers increase & Negative numbers reduce size, 0 = original size."));

        TextView iconHeading = Ui.label(this, "ICONS");
        iconHeading.setTextColor(conf.accent);
        iconHeading.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        c.addView(iconHeading);

        Ui.CustomSwitch launcherIcons = Ui.toggle(this, "Colored App Icons", Settings.useLauncherAppIcons(this), conf.accent);
        launcherIcons.setLetterSpacing(0.14f);
        launcherIcons.setOnCheckedChangeListener((view, enabled) -> {
            Settings.setUseLauncherAppIcons(this, enabled);
            PanelService.refresh(this);
            build();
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
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 3));

        TextView title = Ui.label(this, label);
        title.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        title.setPadding(0, 0, Ui.dp(this, 8), 0);
        row.addView(title, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1f));

        FrameLayout fieldBox = new FrameLayout(this);
        fieldBox.setBackground(Ui.rect(Ui.WELL, Ui.RULE, 1, 2, this));
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setTextSize(14);
        field.setTextColor(Ui.TEXT);
        field.setIncludeFontPadding(false);
        field.setMinHeight(0);
        field.setMinimumHeight(0);
        field.setHintTextColor(Ui.SUB);
        field.setHint("0");
        field.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        field.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED
                | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        field.setSelectAllOnFocus(true);
        String stored = Settings.sizeAdjustment(this, key).trim().replaceFirst("(?i)dp$", "");
        field.setText(stored.isEmpty() ? "0" : stored);
        field.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 36), 0);
        field.setBackgroundColor(Color.TRANSPARENT);
        field.setFilters(new InputFilter[] { new InputFilter.LengthFilter(8) });
        FrameLayout.LayoutParams inputLp = new FrameLayout.LayoutParams(-1, -1);
        fieldBox.addView(field, inputLp);

        TextView unit = Ui.body(this, "dp");
        unit.setTextColor(conf.accent);
        // Remove Ui.body()'s paragraph bottom padding; otherwise "dp" sits too high
        // and its descenders/bottom pixels can be clipped inside the compact field.
        unit.setIncludeFontPadding(false);
        unit.setPadding(0, 0, 0, 0);
        unit.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams unitLp = new FrameLayout.LayoutParams(Ui.dp(this, 20), -1,
                Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        unitLp.rightMargin = Ui.dp(this, 10);
        fieldBox.addView(unit, unitLp);
        row.addView(fieldBox, new LinearLayout.LayoutParams(Ui.dp(this, 68), Ui.dp(this, 28)));
        parent.addView(row, new LinearLayout.LayoutParams(-1, Ui.dp(this, 40)));

        Runnable save = () -> {
            String value = field.getText().toString().trim();
            if (value.isEmpty() || value.equals("+") || value.equals("-") || value.equals(".")) value = "0";
            if (value.matches("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)")) {
                Settings.setSizeAdjustment(this, key, value + "dp");
                field.setError(null);
                PanelService.refresh(this);
            } else {
                field.setError("Enter a number, eg. +2 or -1");
            }
        };
        field.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) { save.run(); return true; }
            return false;
        });
        field.setOnFocusChangeListener((v, focused) -> { if (!focused) save.run(); });
    }

    /** Accent editor: built-in/custom swatches, editable HEX and synchronised HSL controls. */
    private void colorCard() {
        LinearLayout c = section("Color");
        LinearLayout top = Ui.row(this);
        LinearLayout presetColumn = Ui.column(this);
        presetColumn.addView(Ui.label(this, "Color Presets"));
        LinearLayout presets = Ui.row(this);
        for (int color : Settings.ACCENTS) {
            View swatch = colorSwatch(color, color == conf.accent);
            swatch.setOnClickListener(v -> apply(k -> k.accent = color));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 32), Ui.dp(this, 32));
            lp.rightMargin = Ui.dp(this, 7);
            presets.addView(swatch, lp);
        }
        presetColumn.addView(presets);
        top.addView(presetColumn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout hexColumn = Ui.column(this);
        hexColumn.addView(Ui.label(this, "Color HEX"));
        FrameLayout hexBox = new FrameLayout(this);
        hexBox.setBackground(Ui.rect(Ui.WELL, Ui.RULE, 1, 2, this));
        TextView hexPrefix = Ui.body(this, "#");
        hexPrefix.setTextColor(conf.accent);
        // Ui.body() normally adds a large bottom padding for paragraph spacing.
        // This is a compact inline prefix, so remove that padding and centre its font box.
        hexPrefix.setIncludeFontPadding(false);
        hexPrefix.setPadding(0, 0, 0, 0);
        hexPrefix.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams prefixLp = new FrameLayout.LayoutParams(Ui.dp(this, 20), -1, Gravity.LEFT | Gravity.CENTER_VERTICAL);
        prefixLp.leftMargin = Ui.dp(this, 12);
        hexBox.addView(hexPrefix, prefixLp);
        EditText hex = new EditText(this);
        hex.setSingleLine(true);
        hex.setText(String.format(java.util.Locale.US, "%06X", conf.accent & 0xFFFFFF));
        hex.setTextSize(14);
        hex.setTextColor(Ui.TEXT);
        hex.setIncludeFontPadding(false);
        hex.setMinHeight(0);
        hex.setMinimumHeight(0);
        hex.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        // Keep a normal text keyboard so A-F are available; filter input to hexadecimal only.
        hex.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        hex.setFilters(new InputFilter[] {
                new InputFilter.LengthFilter(6),
                (source, start, end, dest, dstart, dend) -> {
                    StringBuilder accepted = new StringBuilder();
                    for (int i = start; i < end; i++) {
                        char ch = source.charAt(i);
                        if ((ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'F') || (ch >= 'a' && ch <= 'f')) accepted.append(ch);
                    }
                    return accepted.length() == end - start ? null : accepted.toString();
                }
        });
        hex.setImeOptions(EditorInfo.IME_ACTION_DONE);
        hex.setPadding(Ui.dp(this, 27), 0, Ui.dp(this, 6), 0);
        hex.setBackgroundColor(Color.TRANSPARENT);
        FrameLayout.LayoutParams hexLp = new FrameLayout.LayoutParams(-1, -1);
        hexBox.addView(hex, hexLp);
        hexColumn.addView(hexBox, new LinearLayout.LayoutParams(Ui.dp(this, 86), Ui.dp(this, 32)));
        hexColumn.setTranslationX(-Ui.dp(this, 6));
        top.addView(hexColumn);
        c.addView(top);

        LinearLayout hsl = Ui.column(this);
        TextView hslTitle = Ui.label(this, "Hue, Saturation & Luminance");
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(-1, -2);
        titleLp.topMargin = Ui.dp(this, 18);
        hsl.addView(hslTitle, titleLp);

        float[] initial = colorToHsl(conf.accent);
        final float[] values = {initial[0], initial[1], initial[2]};
        final ColorSlider[] bars = new ColorSlider[3];
        final EditText[] numberFields = new EditText[3];
        final boolean[] syncing = {false};

        Runnable syncUi = () -> {
            syncing[0] = true;
            int color = hslToColor(values[0], values[1], values[2]);
            hex.setText(String.format(java.util.Locale.US, "%06X", color & 0xFFFFFF));
            for (int i = 0; i < 3; i++) {
                bars[i].setValue(values[i] / (i == 0 ? 360f : 100f));
                bars[i].setGradient(sliderGradient(i, values));
                if (!numberFields[i].hasFocus()) numberFields[i].setText(String.valueOf(Math.round(values[i])));
            }
            syncing[0] = false;
        };
        java.util.function.IntConsumer updatecolor = color -> {
            int opaque = 0xFF000000 | (color & 0xFFFFFF);
            float[] hslValues = colorToHsl(opaque);
            values[0] = hslValues[0]; values[1] = hslValues[1]; values[2] = hslValues[2];
            syncUi.run();
        };
        Runnable commit = () -> {
            int color = hslToColor(values[0], values[1], values[2]);
            apply(k -> k.accent = color);
        };

        for (int i = 0; i < 3; i++) {
            final int index = i;
            LinearLayout line = Ui.row(this);
            ColorSlider bar = new ColorSlider(this, values[i] / (i == 0 ? 360f : 100f), sliderGradient(i, values), fraction -> {
                // Keep the three HSL components independent while dragging. Converting the
                // intermediate RGB color back to HSL here quantises the untouched channels.
                values[index] = fraction * (index == 0 ? 360f : 100f);
                int color = hslToColor(values[0], values[1], values[2]);
                hex.setText(String.format(java.util.Locale.US, "%06X", color & 0xFFFFFF));
                for (int j = 0; j < 3; j++) {
                    bars[j].setGradient(sliderGradient(j, values));
                    if (!numberFields[j].hasFocus()) numberFields[j].setText(String.valueOf(Math.round(values[j])));
                }
            }, () -> commit.run());
            bars[i] = bar;
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(0, Ui.dp(this, 34), 1f);
            line.addView(bar, barLp);
            EditText number = new EditText(this);
            numberFields[i] = number;
            number.setSingleLine(true);
            number.setText(String.valueOf(Math.round(values[i])));
            number.setTextSize(13);
            number.setTextColor(Ui.SUB);
            number.setGravity(Gravity.CENTER);
            number.setInputType(InputType.TYPE_CLASS_NUMBER);
            number.setImeOptions(EditorInfo.IME_ACTION_DONE);
            number.setPadding(0, 0, 0, 0);
            number.setBackgroundColor(Color.TRANSPARENT);
            line.addView(number, new LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 34)));
            Runnable saveNumber = () -> {
                if (syncing[0]) return;
                String raw = number.getText().toString().trim();
                try {
                    int parsed = Integer.parseInt(raw);
                    values[index] = Math.max(0, Math.min(index == 0 ? 360 : 100, parsed));
                    syncUi.run();
                    number.setText(String.valueOf(Math.round(values[index])));
                    commit.run();
                } catch (NumberFormatException ignored) {
                    number.setError("Enter a number");
                }
            };
            number.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_DONE) { saveNumber.run(); return true; }
                return false;
            });
            number.setOnFocusChangeListener((v, focused) -> { if (!focused) saveNumber.run(); });
            hsl.addView(line);
        }
        c.addView(hsl);

        Runnable applyHex = () -> {
            String raw = hex.getText().toString().trim();
            if (raw.matches("(?i)[0-9a-f]{6}")) {
                int color = 0xFF000000 | Integer.parseInt(raw, 16);
                updatecolor.accept(color);
                commit.run();
                hex.setError(null);
            } else {
                hex.setError("Enter a valid code");
            }
        };
        hex.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) { applyHex.run(); return true; }
            return false;
        });
        hex.setOnFocusChangeListener((v, focused) -> { if (!focused) applyHex.run(); });

    TextView customTitle = Ui.label(this, "Custom Presets");
        LinearLayout.LayoutParams customTitleLp = new LinearLayout.LayoutParams(-1, -2);
        customTitleLp.topMargin = Ui.dp(this, 12);
        c.addView(customTitle, customTitleLp);
        LinearLayout customRow = Ui.row(this);
        final Runnable[] refreshCustom = new Runnable[1];
        refreshCustom[0] = () -> {
            customRow.removeAllViews();
            for (int color : Settings.customAccents(this)) {
                View swatch = colorSwatch(color, color == conf.accent);
                final boolean[] overwritten = {false};
                final boolean[] deleted = {false};
                final Runnable[] overwriteTask = new Runnable[1];
                final Runnable[] deleteTask = new Runnable[1];

                overwriteTask[0] = () -> {
                    if (!swatch.isAttachedToWindow() || deleted[0]) return;
                    List<Integer> list = Settings.customAccents(MainActivity.this);
                    int at = customRow.indexOfChild(swatch);
                    if (at < 0 || at >= list.size()) return;
                    int current = hslToColor(values[0], values[1], values[2]);
                    list.set(at, current);
                    Settings.setCustomAccents(MainActivity.this, list);
                    overwritten[0] = true;
                    swatch.setBackground(Ui.rect(current, Ui.EDGE, 1, 3, MainActivity.this));
                    presetVibrate(swatch, 45);
                    Toast.makeText(MainActivity.this, "Custom preset overwritten", Toast.LENGTH_SHORT).show();
                };
                deleteTask[0] = () -> {
                    if (!swatch.isAttachedToWindow() || deleted[0]) return;
                    List<Integer> list = Settings.customAccents(MainActivity.this);
                    int at = customRow.indexOfChild(swatch);
                    if (at < 0 || at >= list.size()) return;
                    list.remove(at);
                    Settings.setCustomAccents(MainActivity.this, list);
                    deleted[0] = true;
                    presetVibrate(swatch, 90);
                    refreshCustom[0].run();
                    Toast.makeText(MainActivity.this, "Custom preset deleted", Toast.LENGTH_SHORT).show();
                };

                swatch.setOnTouchListener((view, event) -> {
                    switch (event.getAction()) {
                        case android.view.MotionEvent.ACTION_DOWN:
                            overwritten[0] = false;
                            deleted[0] = false;
                            main.postDelayed(overwriteTask[0], 550);
                            main.postDelayed(deleteTask[0], 1350);
                            return true;
                        case android.view.MotionEvent.ACTION_UP:
                            main.removeCallbacks(overwriteTask[0]);
                            main.removeCallbacks(deleteTask[0]);
                            if (!overwritten[0] && !deleted[0]) {
                                List<Integer> list = Settings.customAccents(MainActivity.this);
                                int at = customRow.indexOfChild(swatch);
                                if (at >= 0 && at < list.size()) {
                                    updatecolor.accept(list.get(at));
                                    commit.run();
                                }
                            }
                            return true;
                        case android.view.MotionEvent.ACTION_CANCEL:
                            main.removeCallbacks(overwriteTask[0]);
                            main.removeCallbacks(deleteTask[0]);
                            return true;
                        default:
                            return true;
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 32), Ui.dp(this, 32));
                lp.rightMargin = Ui.dp(this, 7);
                customRow.addView(swatch, lp);
            }
            TextView add = Ui.mono(this, "+", 24, Ui.FAINT);
            add.setGravity(Gravity.CENTER);
            add.setBackground(Ui.rect(Color.TRANSPARENT, Ui.TEXT, 1.5f, 3, this));
            add.setOnClickListener(v -> {
                List<Integer> list = Settings.customAccents(this);
                if (list.size() >= 12) {
                    Toast.makeText(this, "Max presets reached!", Toast.LENGTH_SHORT).show();
                    return;
                }
                list.add(hslToColor(values[0], values[1], values[2]));
                Settings.setCustomAccents(this, list);
                refreshCustom[0].run();
            });
            LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(Ui.dp(this, 32), Ui.dp(this, 32));
            customRow.addView(add, addLp);
        };
        c.addView(customRow);
        refreshCustom[0].run();
        TextView note = Ui.body(this, "Press + to add current color. Tap to apply it. Hold for 0.5s to overwrite it. "
                + "Hold for 1.5s to delete it. Upto 12 presets.");
        note.setTextSize(12);
        note.setTextColor(Ui.FAINT);
        note.setPadding(0, Ui.dp(this, 10), 0, 0);
        c.addView(note);
    }

    /** Distinct short/long haptic confirmation for custom-preset hold actions. */
    private void presetVibrate(View view, long durationMs) {
        try {
            Vibrator vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (vibrator == null || !vibrator.hasVibrator()) {
                view.performHapticFeedback(durationMs >= 80
                        ? android.view.HapticFeedbackConstants.LONG_PRESS
                        : android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                return;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(durationMs);
            }
        } catch (SecurityException ignored) {
            view.performHapticFeedback(durationMs >= 80
                    ? android.view.HapticFeedbackConstants.LONG_PRESS
                    : android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        }
    }

    private View colorSwatch(int color, boolean selected) {
        View swatch = new View(this);
        swatch.setBackground(Ui.rect(color, selected ? Ui.TEXT : Ui.EDGE, selected ? 2 : 1, 3, this));
        swatch.setContentDescription(String.format(java.util.Locale.US, "Color #%06X", color & 0xFFFFFF));
        return swatch;
    }

    private int[] sliderGradient(int index, float[] hsl) {
        if (index == 0) return new int[] {0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFF0000};
        if (index == 1) return new int[] {hslToColor(hsl[0], 0, hsl[2]), hslToColor(hsl[0], 100, hsl[2])};
        return new int[] {hslToColor(hsl[0], hsl[1], 0), hslToColor(hsl[0], hsl[1], 50), hslToColor(hsl[0], hsl[1], 100)};
    }

    private static int hslToColor(float h, float s, float l) {
        h = ((h % 360f) + 360f) % 360f; s = Math.max(0, Math.min(100, s)) / 100f; l = Math.max(0, Math.min(100, l)) / 100f;
        float c = (1f - Math.abs(2f * l - 1f)) * s;
        float x = c * (1f - Math.abs((h / 60f) % 2f - 1f));
        float m = l - c / 2f;
        float r = 0, g = 0, b = 0;
        if (h < 60) { r = c; g = x; } else if (h < 120) { r = x; g = c; }
        else if (h < 180) { g = c; b = x; } else if (h < 240) { g = x; b = c; }
        else if (h < 300) { r = x; b = c; } else { r = c; b = x; }
        return Color.rgb(Math.round((r + m) * 255), Math.round((g + m) * 255), Math.round((b + m) * 255));
    }

    private static float[] colorToHsl(int color) {
        float r = Color.red(color) / 255f, g = Color.green(color) / 255f, b = Color.blue(color) / 255f;
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        float delta = max - min, h = 0, l = (max + min) / 2f, s = 0;
        if (delta != 0) {
            s = delta / (1f - Math.abs(2f * l - 1f));
            if (max == r) h = 60f * (((g - b) / delta) % 6f);
            else if (max == g) h = 60f * ((b - r) / delta + 2f);
            else h = 60f * ((r - g) / delta + 4f);
        }
        if (h < 0) h += 360f;
        return new float[] {h, s * 100f, l * 100f};
    }

    private static final class ColorSlider extends View {
        interface Change { void onChange(float value); }
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float value;
        private int[] colors;
        private final Change change;
        private final Runnable release;
        private boolean tracking;
        ColorSlider(android.content.Context context, float value, int[] colors, Change change, Runnable release) {
            super(context); this.value = value; this.colors = colors; this.change = change; this.release = release;
        }
        void setValue(float value) { this.value = Math.max(0, Math.min(1, value)); invalidate(); }
        void setGradient(int[] colors) { this.colors = colors; invalidate(); }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float pad = Ui.dp(getContext(), 2), y = Ui.dp(getContext(), 10), h = Ui.dp(getContext(), 10);
            android.graphics.RectF rect = new android.graphics.RectF(pad, y, getWidth() - pad, y + h);
            paint.setShader(new android.graphics.LinearGradient(rect.left, 0, rect.right, 0, colors, null, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, h / 2, h / 2, paint); paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(Ui.dp(getContext(), 1)); paint.setColor(0xFFE8E8E8); canvas.drawRoundRect(rect, h / 2, h / 2, paint); paint.setStyle(Paint.Style.FILL);
            // Keep the triangle fully inside the view at both slider endpoints.
            float halfThumb = Ui.dp(getContext(), 7);
            float x = rect.left + value * rect.width();
            x = Math.max(halfThumb, Math.min(getWidth() - halfThumb, x));
            android.graphics.Path thumb = new android.graphics.Path();
            thumb.moveTo(x, y + h - Ui.dp(getContext(), 1)); thumb.lineTo(x - Ui.dp(getContext(), 7), y + h + Ui.dp(getContext(), 9)); thumb.lineTo(x + Ui.dp(getContext(), 7), y + h + Ui.dp(getContext(), 9)); thumb.close();
            paint.setColor(0xFFD8D8D8); canvas.drawPath(thumb, paint);
        }

        private void move(float x) {
            float fraction = Math.max(0, Math.min(1, (x - Ui.dp(getContext(), 2)) / Math.max(1, getWidth() - Ui.dp(getContext(), 4))));
            value = fraction; change.onChange(value); invalidate();
        }

        @Override public boolean onTouchEvent(android.view.MotionEvent event) {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN: tracking = true; getParent().requestDisallowInterceptTouchEvent(true); move(event.getX()); return true;
                case android.view.MotionEvent.ACTION_MOVE: if (tracking) { move(event.getX()); return true; } return false;
                case android.view.MotionEvent.ACTION_UP: if (tracking) { move(event.getX()); tracking = false; getParent().requestDisallowInterceptTouchEvent(false); release.run(); performClick(); return true; } return false;
                case android.view.MotionEvent.ACTION_CANCEL: tracking = false; getParent().requestDisallowInterceptTouchEvent(false); return true;
                default: return true;
            }
        }
        @Override public boolean performClick() { super.performClick(); return true; }
    }

    private View stat(String label, String value) {
        LinearLayout col = Ui.column(this);
        col.addView(Ui.label(this, label));
        col.addView(Ui.mono(this, value, 18, Ui.TEXT));
        return col;
    }

    private void keyboardCard() {
        LinearLayout c = section("Keyboard");
        c.addView(Ui.body(this, "Compact keeps the keyboard beside the sidebar. Full widens the screen while you type."));
        c.addView(Ui.choices(this, new String[] {"Compact", "Full"}, Conf.KEYBOARD_FULL.equals(conf.keyboard) ? 1 : 0, conf.accent, i -> {
            apply(k -> k.keyboard = i == 1 ? Conf.KEYBOARD_FULL : Conf.KEYBOARD_COMPACT);
        }));
    }

    private void backgroundCard() {
        LinearLayout c = section("Background");
        c.addView(Ui.body(this, "Black, a picture or a vertical video, cropped to fit the sidebar. "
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
        c.addView(Ui.label(this, "Dimming Amount"));
        c.addView(slider(Settings.backgroundDim(this), 90, v -> {
            Settings.setBackgroundDim(this, v);
            PanelService.refresh(this);
        }, null));
        c.addView(Ui.label(this, "Part Shown"));
        bgPos = slider(Settings.backgroundPosition(this, cur), 100, v -> {
            Settings.setBackgroundPosition(this, Settings.background(this), v);
            if (!Settings.isVideo(Settings.background(this))) PanelService.refresh(this);
        }, v -> {
            if (Settings.isVideo(Settings.background(this))) backgroundChanged();
        });
        c.addView(bgPos);
        Ui.CustomSwitch loop = Ui.toggle(this, "Loop video when screen is on", Settings.videoLoop(this), conf.accent);
        loop.setLetterSpacing(0.14f);
        loop.setOnCheckedChangeListener((v, on) -> {
            Settings.setVideoLoop(this, on);
            backgroundChanged();
            build();
        });
        c.addView(loop);
        TextView note = Ui.body(this, "Looping uses more battery. Kintline stops videos by itself if the phone gets warm.");
        note.setTextSize(12);
        note.setTextColor(Ui.FAINT);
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

        if (req == REQ_CAPTURE_FOLDER) {
            if (res != RESULT_OK || data == null || data.getData() == null) return;

            Uri tree = data.getData();

            try {
                String documentId = DocumentsContract.getTreeDocumentId(tree);
                int separator = documentId.indexOf(':');

                if (separator < 0
                        || !documentId.substring(0, separator).equalsIgnoreCase("primary")) {
                    Toast.makeText(this,
                            "Please select a folder in internal shared storage",
                            Toast.LENGTH_LONG).show();
                    return;
                }

                String relative = documentId.substring(separator + 1);

                if (relative.contains("..")) {
                    Toast.makeText(this, "Invalid folder", Toast.LENGTH_SHORT).show();
                    return;
                }

                String path = "/storage/emulated/0";
                if (!relative.isEmpty()) path += "/" + relative;

                Settings.setCapturePath(this, path);

                Toast.makeText(this, "Save location updated", Toast.LENGTH_SHORT).show();
                build();

            } catch (RuntimeException e) {
                Toast.makeText(this, "Couldn't read selected folder",
                        Toast.LENGTH_LONG).show();
            }
            return;
        }

        if ((req != REQ_IMAGES && req != REQ_VIDEO)
                || res != RESULT_OK || data == null) return;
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

    // ---------------------------------------------------------------- screen capture

    private void captureCard() {
        LinearLayout c = section("Screen Capture");

        TextView locationLabel = Ui.label(this, "Save Location");
        c.addView(locationLabel);

        FrameLayout locationBox = new FrameLayout(this);
        locationBox.setBackground(Ui.rect(Ui.WELL, Ui.RULE, 1, 2, this));
        TextView location = Ui.text(this, Settings.capturePath(this), 11, conf.accent, Ui.MONO);
        location.setLetterSpacing(0.14f);
        location.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        location.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 10), 0);
        locationBox.addView(location, new FrameLayout.LayoutParams(-1, -1));
        locationBox.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            try {
                startActivityForResult(intent, REQ_CAPTURE_FOLDER);
            } catch (RuntimeException e) {
                Toast.makeText(this, "Couldn't open folder picker",
                        Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams locationLp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 36));
        locationLp.topMargin = Ui.dp(this, 6);
        c.addView(locationBox, locationLp);

        LinearLayout resolutionRow = new LinearLayout(this);
        resolutionRow.setOrientation(LinearLayout.HORIZONTAL);
        resolutionRow.setGravity(Gravity.CENTER_VERTICAL);
        resolutionRow.setPadding(0, Ui.dp(this, 12), 0, 0);
        TextView resolutionLabel = Ui.label(this, "Resolution");
        resolutionRow.addView(resolutionLabel, new LinearLayout.LayoutParams(0, Ui.dp(this, 30), 1f));
        FrameLayout resolutionBox = new FrameLayout(this);
        resolutionBox.setBackground(Ui.rect(Ui.WELL, Ui.RULE, 1, 2, this));
        String[] resolutionChoices = {"Native", "1080p", "864p", "720p", "576p"};
        int selectedResolution = Math.max(0, Math.min(4, Settings.captureResolution(this)));
        TextView resolution = Ui.text(this, resolutionChoices[selectedResolution],
                11, conf.accent, Ui.MONO);
        resolution.setLetterSpacing(0.14f);
        resolution.setGravity(Gravity.CENTER);
        resolutionBox.addView(resolution, new FrameLayout.LayoutParams(-1, -1));
        resolutionRow.addView(resolutionBox, new LinearLayout.LayoutParams(Ui.dp(this, 86), Ui.dp(this, 30)));
        resolutionRow.setOnClickListener(v ->
                new AlertDialog.Builder(this)
                        .setTitle("Screen Recording Resolution")
                        .setSingleChoiceItems(
                                resolutionChoices,
                                selectedResolution,
                                (dialog, which) -> {
                                    Settings.setCaptureResolution(this, which);
                                    dialog.dismiss();
                                    build();
                                })
                        .setNegativeButton("Cancel", null)
                        .show());
        c.addView(resolutionRow, new LinearLayout.LayoutParams(-1, Ui.dp(this, 46)));

        int[] fpsChoices = Settings.captureFpsOptions(this);
        int fps = Settings.captureFps(this);
        boolean fpsAvailable = false;
        for (int candidate : fpsChoices) if (candidate == fps) fpsAvailable = true;
        if (!fpsAvailable) {
            fps = fpsChoices[0];
            Settings.setCaptureFps(this, fps);
        }
        LinearLayout frameRateRow = new LinearLayout(this);
        frameRateRow.setOrientation(LinearLayout.HORIZONTAL);
        frameRateRow.setGravity(Gravity.CENTER_VERTICAL);
        frameRateRow.setPadding(0, Ui.dp(this, 8), 0, 0);
        TextView frameRateLabel = Ui.label(this, "Frame Rate");
        frameRateRow.addView(frameRateLabel, new LinearLayout.LayoutParams(0, Ui.dp(this, 30), 1f));
        FrameLayout frameRateBox = new FrameLayout(this);
        frameRateBox.setBackground(Ui.rect(Ui.WELL, Ui.RULE, 1, 2, this));
        TextView frameRate = Ui.text(this, fps + "fps", 11, conf.accent, Ui.MONO);
        frameRate.setLetterSpacing(0.14f);
        frameRate.setGravity(Gravity.CENTER);
        frameRateBox.addView(frameRate, new FrameLayout.LayoutParams(-1, -1));
        frameRateRow.addView(frameRateBox, new LinearLayout.LayoutParams(Ui.dp(this, 86), Ui.dp(this, 30)));
        frameRateRow.setOnClickListener(v -> {
            int[] available = Settings.captureFpsOptions(this);
            String[] choices = new String[available.length];
            int selected = 0;
            for (int i = 0; i < available.length; i++) {
                choices[i] = available[i] + "fps";
                if (available[i] == Settings.captureFps(this)) selected = i;
            }

            new AlertDialog.Builder(this)
                    .setTitle("Screen Recording Frame Rate")
                    .setSingleChoiceItems(choices, selected, (dialog, which) -> {
                        Settings.setCaptureFps(this, available[which]);
                        dialog.dismiss();
                        build();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });
        c.addView(frameRateRow, new LinearLayout.LayoutParams(-1, Ui.dp(this, 42)));

        TextView note = Ui.body(this, "Choose where to save internal screenshots and screen records. "
                + "Tapping Screenshot triggers system screenshot & Holding triggers "
                + "internal screenshot, internal includes the sidebar.");
        note.setTextSize(12);
        note.setTextColor(Ui.FAINT);
        note.setPadding(0, Ui.dp(this, 10), 0, 0);
        c.addView(note);
    }

    private void messagesCard() {
        LinearLayout c = section("Messages");
        Ui.CustomSwitch flash = Ui.toggle(this, "Flash sidebar for notifications", Settings.flashMessages(this), conf.accent);
        flash.setLetterSpacing(0.14f);
        Ui.CustomSwitch wake = Ui.toggle(this, "Also when the screen is off", Settings.wakeForMessages(this), conf.accent);
        flash.setOnCheckedChangeListener((v, on) -> {
            Settings.setFlashMessages(this, on);
            wake.setEnabled(on);
            build();
        });
        wake.setLetterSpacing(0.14f);
        wake.setOnCheckedChangeListener((v, on) -> {
            Settings.setWakeForMessages(this, on);
            build();
        });
        wake.setEnabled(Settings.flashMessages(this));
        c.addView(flash);
        c.addView(wake);
        TextView note = Ui.body(this, "Silent chats and Do not disturb are respected. With the screen off, the screen comes on "
                + "for the flash and goes off again as usual, at most twice a minute.");
        note.setTextSize(12);
        note.setTextColor(Ui.FAINT);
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
        TextView head = Ui.mono(this, "ADVANCED", 12, Ui.SUB);
        head.setLetterSpacing(0.18f);
        head.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 26));
        content.addView(head);
        content.addView(body);

        LinearLayout line = section("Line", body);
        if (conf.isConfigured()) {
            LinearLayout grid = Ui.row(this);
            grid.addView(stat("Edge", conf.edge.toUpperCase()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            grid.addView(stat("Width", conf.strip + "px"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            grid.addView(stat("Lines", Math.max(1, conf.band) + "px"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            grid.setPadding(0, 0, 0, Ui.dp(this, 16));
            line.addView(grid);
        }
        line.addView(Ui.button(this, conf.isConfigured() ? "Recalibrate" : "Calibrate", conf.accent, false,
                v -> startActivity(new Intent(this, CalibrateActivity.class))));

        LinearLayout engine = section("Engine", body);
        engine.addView(Ui.body(this, "Kintline requires root access to move the Android screen and run its engine. "
                + "If root is not detected, tap 'Get Root Access' to request permission; once granted, tap 'Start'. "
                + "Kintline can then start the engine automatically after each reboot. "));

        LinearLayout safe = section("If something looks wrong", body);
        safe.addView(Ui.body(this, "Hold the power dots at the end of the sidebar for a second and the screen goes back to normal. "
                + "Kintline also restores the screen by itself if it stops, crashes, or the phone shuts down. "
                + "If the screen remains narrowed, use the 'Stop' button; the engine's recovery journal restores it."));
        
        LinearLayout priv = section("Privacy", body);
        priv.addView(Ui.body(this, "Kintline collects nothing. No accounts, analytics, ads or tracking, and no backups to "
                + "the cloud. Notifications are shown on the sidebar and kept only in memory. Your pictures and videos "
                + "stay in Kintline's own folder on this phone."));
    }

    // ---------------------------------------------------------------- state

    private void updateStatus() {
        if (status == null) return;
        EngineLink.Geometry g = PanelService.lastGeometry;
        String head, s;
        int lamp;
        if (!engineAlive && BootReceiver.screenLeftNarrowed(this)) {
            head = "ENGINE OFF • SCREEN STILL NARROWED";
            s = "The engine stopped while the sidebar was on. Start it again to restore the screen.";
            lamp = 0xFFFF3B30;
        } else if (!engineAlive) {
            head = "ENGINE OFF";
            s = "Press the Start button below.";
            lamp = 0xFFFF3B30;
        } else if (!conf.isConfigured()) {
            head = "ENGINE ON • NOT CALIBRATED";
            s = "Enable Sidebar to calibrate.";
            lamp = 0xFFFFC23D;
        } else if (!conf.enabled) {
            head = "ENGINE ON • SIDEBAR OFF";
            s = "The screen is its normal size.";
            lamp = 0xFFFFC23D;
        } else if (g != null && !g.shiftOn) {
            head = "ENGINE ON • PAUSED";
            s = "Full-width keyboard is up.";
            lamp = conf.accent;
        } else {
            head = "ENGINE ON • SIDEBAR ON";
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
        if (startBox != null) {
            boolean rootAvailable = Starter.hasRoot();
            if (!actionsBuilt || rootAvailable != lastRootAvailable || actionEngineState != engineAlive
                    || actionAccent != conf.accent) {
                rebuildEngineActions(rootAvailable);
                lastRootAvailable = rootAvailable;
                actionEngineState = engineAlive;
                actionAccent = conf.accent;
                actionsBuilt = true;
            }
        }
        if (notifAccess != null) {
            boolean has = NotifListener.hasAccess(this);
            notifAccess.setText(has ? "" : "→ ALLOW NOTIFICATION ACCESS");
            notifAccess.setVisibility(has ? View.GONE : View.VISIBLE);
            notifAccess.setOnClickListener(v -> startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")));
        }
    }

    /**
     * Changes one thing in the config and asks the engine to apply it. Always starts from the file,
     * since the sidebar's OFF button and the notification can change it while this screen is open.
     */
    private void apply(java.util.function.Consumer<Conf> change) {
        apply(change, false);
    }

    private void applyAndBuild(java.util.function.Consumer<Conf> change) {
        apply(change, true);
    }

    private void apply(
            java.util.function.Consumer<Conf> change,
            boolean rebuild
    ) {
        if (busy) return;

        conf = Settings.conf(this);

        int previousAccent = conf.accent;

        change.accept(conf);

        boolean accentChanged = previousAccent != conf.accent;

        Settings.applyBackground(this, conf);
        Settings.save(this, conf);

        PanelService.refresh(this);

        io.execute(() -> {
            if (!PanelService.command(Proto.RELOAD)) {
                EngineLink.oneShot(conf, Proto.RELOAD);
            }
        });

        if (rebuild || accentChanged) {
            build();
        } else {
            updateStatus();
        }
    }

    private interface IntSink {
        void set(int v);
    }

    private Slider slider(int value, int max, IntSink sink, IntSink onRelease) {
        return new Slider(value, max, sink, onRelease);
    }

    /**
     * Custom background slider. The square thumb is kept fully inside the view at
     * both endpoints, unlike the platform SeekBar thumb which can be clipped.
     */
    private final class Slider extends View {
        private final int max;
        private final IntSink sink;
        private final IntSink onRelease;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float thumbSize;
        private final float trackHeight;
        private int progress;
        private boolean tracking;

        Slider(int value, int max, IntSink sink, IntSink onRelease) {
            super(MainActivity.this);
            this.max = Math.max(1, max);
            this.progress = Math.max(0, Math.min(this.max, value));
            this.sink = sink;
            this.onRelease = onRelease;
            thumbSize = Ui.dp(MainActivity.this, 12);
            trackHeight = Math.max(1f, Ui.dp(MainActivity.this, 2));
            trackPaint.setStrokeWidth(trackHeight);
            trackPaint.setStrokeCap(Paint.Cap.SQUARE);
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            setContentDescription("Slider");
        }

        // Programmatic equivalent of SeekBar.setProgress(); does not invoke
        // the user-change callback, matching the old widget's behavior.
        void setProgress(int value) {
            progress = Math.max(0, Math.min(max, value));
            invalidate();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int desiredHeight = Ui.dp(MainActivity.this, 52);
            int height = resolveSize(desiredHeight, heightMeasureSpec);
            int width = MeasureSpec.getSize(widthMeasureSpec);
            setMeasuredDimension(width, height);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float half = thumbSize / 2f;
            float left = half;
            float right = Math.max(left, getWidth() - half);
            float cy = getHeight() / 2f;
            float fraction = progress / (float) max;
            float thumbX = left + (right - left) * fraction;

            trackPaint.setColor(Ui.EDGE);
            canvas.drawRect(left, cy - trackHeight / 2f,
                    right, cy + trackHeight / 2f, trackPaint);

            trackPaint.setColor(conf.accent);
            if (thumbX > left) {
                canvas.drawRect(left, cy - trackHeight / 2f,
                        thumbX, cy + trackHeight / 2f, trackPaint);
            }

            thumbPaint.setColor(conf.accent);
            canvas.drawRect(thumbX - half, cy - half,
                    thumbX + half, cy + half, thumbPaint);
        }

        private void updateFromTouch(float x) {
            float half = thumbSize / 2f;
            float left = half;
            float right = Math.max(left, getWidth() - half);
            float fraction = right == left ? 0f
                    : Math.max(0f, Math.min(1f, (x - left) / (right - left)));
            int next = Math.round(fraction * max);
            if (next != progress) {
                progress = next;
                sink.set(progress);
                invalidate();
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    tracking = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    updateFromTouch(event.getX());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (tracking) updateFromTouch(event.getX());
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (tracking && onRelease != null) onRelease.set(progress);
                    tracking = false;
                    performClick();
                    return true;
            }
            return true;
        }

        @Override
        public boolean performClick() {
            super.performClick();
            return true;
        }
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.poelys.kintline.shared.Conf;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Arranging the sidebar happens on the sidebar itself: while this page is open the edge is in edit mode.
 * Tap a block there to choose it, drag it to move it, drag it off the edge to remove it, drag an app,
 * tile or button inside its block to reorder it. This page holds what the edge can't: themes to start
 * from, blocks to add, and the chosen block's options.
 */
public final class CustomizeActivity extends Activity implements PanelService.EditListener {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private Conf conf;
    private LinearLayout content;
    private LinearLayout options;
    private ScrollView pageScroll;
    private int selected = -1;
    private String selectedBlockId;
    private final List<String[]> availableApps = new ArrayList<>(); // {label, package}
    private boolean appsLoaded;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
    }

    @Override
    protected void onResume() {
        super.onResume();
        PanelService.edit(this);
        refreshApps();
        build();
    }

    @Override
    protected void onPause() {
        PanelService.edit(null);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        io.shutdown();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- sidebar events (main thread)

    @Override
    public void onBlockSelected(int index, String id) {
        runOnUiThread(() -> {
            // A drag/reorder can report the already-selected block again at its new index.
            // Update its position without rebuilding the options view.
            boolean sameBlock = id != null && id.equals(selectedBlockId);
            selected = index;
            selectedBlockId = id;
            if (!sameBlock) {
                fillOptions();
            }
        });
    }

    @Override
    public void onStripChanged() {
        runOnUiThread(() -> {
            List<String> blocks = Settings.blocks(this);

            if (selectedBlockId != null) {
                selected = blocks.indexOf(selectedBlockId);
                if (selected < 0) {
                    selectedBlockId = null;
                    build();
                    return;
                }

                // Reordering apps in the sidebar does not change this options list.
                if ("apps".equals(selectedBlockId)) return;
            } else if (selected >= blocks.size()) {
                selected = -1;
            }

            build();
        });
    }

    // ---------------------------------------------------------------- layout

    private int sectionNo;

    private void build() {
        Ui.apply(this);
        conf = Settings.conf(this);

        final int previousScrollY =
                pageScroll == null ? 0 : pageScroll.getScrollY();

        if (pageScroll == null) {
            pageScroll = new ScrollView(this);
            pageScroll.setBackgroundColor(Ui.BG);
            pageScroll.setFillViewport(true);

            pageScroll.setOnApplyWindowInsetsListener((v, insets) -> {
                v.setPadding(
                        0,
                        insets.getSystemWindowInsetTop(),
                        0,
                        insets.getSystemWindowInsetBottom()
                );
                return insets;
            });

            setContentView(pageScroll);
        }

        content = Ui.column(this);

        int side = Ui.dp(this, 22);
        content.setPadding(
                side,
                Ui.dp(this, 30),
                side,
                Ui.dp(this, 40)
        );

        pageScroll.removeAllViews();

        pageScroll.addView(
                content,
                new android.widget.FrameLayout.LayoutParams(
                        Ui.maxWidth(this),
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER_HORIZONTAL
                )
        );

        sectionNo = 0;

        TextView title = Ui.text(this, "Customize", 34, Ui.TEXT, Ui.SANS_LIGHT);
        content.addView(title);
        boolean live = PanelService.running() && conf.enabled;
        TextView how = Ui.mono(this, live
                ? "TAP A BLOCK ON THE SIDEBAR TO CHOOSE IT.\nDRAG IT TO MOVE IT. DRAG IT OFF THE EDGE TO REMOVE IT.\nDRAG AN APP, TILE OR BUTTON TO REORDER IT."
                : "TURN THE SIDEBAR ON TO ARRANGE IT RIGHT ON THE EDGE.\nUNTIL THEN, USE MOVE AND REMOVE BUTTONS BELOW.", 10.5f, Ui.ink(conf.accent));
        how.setLetterSpacing(0.12f);
        how.setLineSpacing(0, 1.5f);
        how.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 26));
        content.addView(how);

        themeSection();
        addSection();
        options = Ui.column(this);
        content.addView(options);
        fillOptions();

        content.addView(Ui.gap(this, 8));
        content.addView(Ui.button(this, "Done", conf.accent, true, v -> finish()));
        
        if (previousScrollY > 0) {
            pageScroll.getViewTreeObserver().addOnPreDrawListener(
                    new android.view.ViewTreeObserver.OnPreDrawListener() {
                        @Override
                        public boolean onPreDraw() {
                            android.view.ViewTreeObserver observer =
                                    pageScroll.getViewTreeObserver();

                            if (observer.isAlive()) {
                                observer.removeOnPreDrawListener(this);
                            }

                            pageScroll.scrollTo(0, previousScrollY);
                            return true;
                        }
                    }
            );
        }
    }

    private LinearLayout section(String label) {
        sectionNo++;
        LinearLayout sec = Ui.section(this, String.format(Locale.US, "%02d", sectionNo), label, conf.accent);
        content.addView(sec);
        return Ui.body(sec);
    }

    private void themeSection() {
        LinearLayout c = section("Start from");
        String layout = Settings.layout(this);
        String[] names = {"Classic", "Player", "Apps", "Quick", "Full"};
        int sel = java.util.Arrays.asList(Settings.LAYOUTS).indexOf(layout);
        c.addView(Ui.choices(this, names, sel, conf.accent, i -> {
            Settings.applyPreset(this, Settings.LAYOUTS[i]);
            selected = -1;
            selectedBlockId = null;
            PanelService.select(-1);
            changed();
        }));
        TextView note = Ui.body(this, Settings.LAYOUT_CUSTOM.equals(layout)
                ? "Your own arrangement. Picking a theme replaces it."
                : "A starting point. Change anything; it becomes your own setup.");
        note.setTextSize(12);
        note.setPadding(0, Ui.dp(this, 10), 0, 0);
        c.addView(note);
    }

    private void addSection() {
        LinearLayout c = section("Add to the sidebar");
        List<String> blocks = Settings.blocks(this);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = Ui.row(this);
        for (String id : Settings.ALL_BLOCKS) {
            if (blocks.contains(id) && !id.equals("space") && !id.equals("line")) continue;
            row.addView(Ui.button(this, "+ " + Settings.blockLabel(id), conf.accent, false, v -> {
                List<String> now = Settings.blocks(this);
                int at = selected >= 0 && selected < now.size() ? selected + 1 : now.size();
                now.add(at, id);
                Settings.setBlocks(this, now);
                selected = at;
                selectedBlockId = id;
                PanelService.select(at);
                changed();
            }));
            row.addView(Ui.gap(this, 8));
        }
        if (row.getChildCount() == 0) {
            c.addView(Ui.body(this, "Everything is on the sidebar."));
            return;
        }
        hs.addView(row);
        c.addView(hs);
    }

    /** Saved a change: redraw the sidebar & the page. */
    private void changed() {
        PanelService.refresh(this);
        build();
    }

    // ---------------------------------------------------------------- the chosen block

    private void fillOptions() {
        options.removeAllViews();
        List<String> blocks = Settings.blocks(this);
        if (selected < 0 || selected >= blocks.size()) {
            LinearLayout sec = Ui.section(this, String.format(Locale.US, "%02d", sectionNo + 1), "Active widgets", conf.accent);
            options.addView(sec);
            Ui.body(sec).addView(Ui.body(this, "Tap a widget on the sidebar to show its settings."));
            listAll(Ui.body(sec), blocks);
            return;
        }
        String id = blocks.get(selected);
        LinearLayout sec = Ui.section(this, String.format(Locale.US, "%02d", sectionNo + 1), Settings.blockLabel(id), conf.accent);
        options.addView(sec);
        LinearLayout c = Ui.body(sec);
        switch (id) {
            case "clock": clockOptions(c); break;
            case "date": c.addView(Ui.body(this, "The day and date, in your phone's language.")); break;
            case "battery": c.addView(Ui.body(this, "Charge percentage. Turns red when low & green when charging.")); break;
            case "notifications": accessOptions(c, "Icons of your notifications, then the latest message. Tap an icon to select it, "
                    + "tap the message to open the app."); break;
            case "player":
                accessOptions(c, "Title, cover and controls of whatever is playing. Tap to open the app.");
                mediaAppsOptions(c);
                break;
            case "apps": appsOptions(c); break;
            case "tiles": tilesOptions(c); break;
            case "buttons": buttonsOptions(c); break;
            case "line": c.addView(Ui.body(this, "A thin line, a nice separator.")); break;
            default: c.addView(Ui.body(this, "Empty room. Put it between blocks to push them apart."));
        }
        c.addView(Ui.gap(this, 16));
        LinearLayout r = Ui.row(this);
        r.addView(Ui.button(this, "↑ Move", conf.accent, false, v -> moveSelected(-1)));
        r.addView(Ui.gap(this, 8));
        r.addView(Ui.button(this, "↓ Move", conf.accent, false, v -> moveSelected(1)));
        r.addView(Ui.gap(this, 8));
        r.addView(Ui.button(this, "Remove", conf.accent, false, v -> {
            List<String> now = Settings.blocks(this);
            now.remove(selected);
            Settings.setBlocks(this, now);
            selected = -1;
            selectedBlockId = null;
            PanelService.select(-1);
            changed();
        }));
        c.addView(r);
    }

    /** Without the sidebar on, the order as a list (tap one to choose it). */
    private void listAll(LinearLayout c, List<String> blocks) {
        for (int i = 0; i < blocks.size(); i++) {
            final int idx = i;
            TextView t = Ui.mono(this, String.format(Locale.US, "%02d  %s", i + 1, Settings.blockLabel(blocks.get(i)).toUpperCase(Locale.ROOT)),
                    12, Ui.TEXT);
            t.setLetterSpacing(0.12f);
            t.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
            t.setOnClickListener(v -> {
                selected = idx;
                selectedBlockId = blocks.get(idx);
                PanelService.select(idx);
                fillOptions();
            });
            c.addView(t);
        }
    }

    private void moveSelected(int d) {
        List<String> now = Settings.blocks(this);
        int to = selected + d;
        if (to < 0 || to >= now.size()) return;

        String movingId = now.get(selected);
        now.add(to, now.remove(selected));
        Settings.setBlocks(this, now);
        selected = to;
        selectedBlockId = movingId;
        PanelService.select(to);
        PanelService.refresh(this);

        // The Apps options view is unchanged when its widget is moved.
        if (!"apps".equals(movingId)) {
            fillOptions();
        }
    }

    private void clockOptions(LinearLayout c) {
        c.addView(Ui.body(this, "Simple vertical clock (horizontal in landscape), hour format follows system setting."));
        c.addView(Ui.body(this, "Change the color in the Color section in main settings."));
    }

    private void accessOptions(LinearLayout c, String what) {
        c.addView(Ui.body(this, what));
        if (!NotifListener.hasAccess(this)) {
            c.addView(Ui.button(this, "Allow notification access", conf.accent, true,
                    v -> startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))));
            TextView n = Ui.body(this, "Android asks once. It stays on this phone; Kintline sends nothing anywhere.");
            n.setTextSize(12);
            n.setPadding(0, Ui.dp(this, 10), 0, 0);
            c.addView(n);
        }
    }

    private void tilesOptions(LinearLayout c) {
        c.addView(Ui.body(this, "Tap a tile on the sidebar to toggle it. Drag tiles on the sidebar to reorder them."));
        List<String> on = Settings.tiles(this);
        for (String id : Settings.ALL_TILES) {
            CheckBox cb = check(Glyphs.label(id), on.contains(id));
            cb.setOnCheckedChangeListener((v, checked) -> {
                List<String> now = Settings.tiles(this);
                if (checked && !now.contains(id)) now.add(id);
                if (!checked) now.remove(id);
                Settings.setTiles(this, now);
                PanelService.refresh(this);
            });
            c.addView(cb);
        }
    }

    private void buttonsOptions(LinearLayout c) {
        c.addView(Ui.body(this, "Drag buttons on the sidebar to reorder them."));
        List<String> on = Settings.buttons(this);
        for (String id : Settings.ALL_BUTTONS) {
            CheckBox cb = check(Glyphs.label(id), on.contains(id));
            cb.setOnCheckedChangeListener((v, checked) -> {
                List<String> now = Settings.buttons(this);
                if (checked && !now.contains(id)) now.add(id);
                if (!checked) now.remove(id);
                Settings.setButtons(this, now);
                PanelService.refresh(this);
            });
            c.addView(cb);
        }
    }

    private void refreshApps() {
        io.execute(() -> {
            PackageManager pm = getPackageManager();
            Intent launcher = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER);

            List<String[]> found = new ArrayList<>(); // {label, package}
            for (ResolveInfo ri : pm.queryIntentActivities(launcher, 0)) {
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(getPackageName())) continue;

                boolean duplicate = false;
                for (String[] app : found) {
                    if (app[1].equals(pkg)) {
                        duplicate = true;
                        break;
                    }
                }

                if (!duplicate) {
                    found.add(new String[] {ri.loadLabel(pm).toString(), pkg});
                }
            }

            // Keep one permanent alphabetical order; selection never affects sorting.
            found.sort((a, b) -> {
                int byLabel = a[0].compareToIgnoreCase(b[0]);
                return byLabel != 0 ? byLabel : a[1].compareTo(b[1]);
            });

            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;

                availableApps.clear();
                availableApps.addAll(found);
                appsLoaded = true;

                // Refresh whichever widget's app catalogue is currently visible.
                if (("apps".equals(selectedBlockId) || "player".equals(selectedBlockId)) && options != null) {
                    fillOptions();
                }
            });
        });
    }

    private void appsOptions(LinearLayout c) {
        c.addView(Ui.body(this, "Up to " + Settings.MAX_APPS + ". Drag them on the sidebar to reorder them."));
        LinearLayout list = Ui.column(this);
        c.addView(list);

        if (!appsLoaded) {
            list.addView(Ui.mono(this, "LOADING APPS…", 11, Ui.FAINT));
            return;
        }

        List<String> chosen = Settings.apps(this);
        for (String[] app : availableApps) {
            CheckBox cb = check(app[0], chosen.contains(app[1]));
            cb.setOnCheckedChangeListener((v, checked) -> {
                List<String> now = Settings.apps(this);
                if (checked && !now.contains(app[1])) {
                    if (now.size() >= Settings.MAX_APPS) {
                        v.setChecked(false);
                        return;
                    }
                    now.add(app[1]);
                }
                if (!checked) now.remove(app[1]);
                Settings.setApps(this, now);
                PanelService.refresh(this);
            });
            list.addView(cb);
        }
    }

    private void mediaAppsOptions(LinearLayout c) {
        c.addView(Ui.gap(this, 12));
        c.addView(Ui.body(this, "Media Apps"));
        c.addView(Ui.body(this, "Select specific apps to show in the sidebar, select none to allow any app to be shown."));
        LinearLayout list = Ui.column(this);
        c.addView(list);

        if (!appsLoaded) {
            list.addView(Ui.mono(this, "LOADING APPS…", 11, Ui.FAINT));
            return;
        }

        List<String> chosen = Settings.mediaApps(this);
        for (String[] app : availableApps) {
            String label = app[0], pkg = app[1];
            CheckBox cb = check(label, chosen.contains(pkg));
            cb.setOnCheckedChangeListener((v, checked) -> {
                List<String> now = Settings.mediaApps(this);
                if (checked && !now.contains(pkg)) now.add(pkg);
                if (!checked) now.remove(pkg);
                Settings.setMediaApps(this, now);
                PanelService.refresh(this);
            });
            list.addView(cb);
        }
    }

    private CheckBox check(String label, boolean on) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setTextColor(Ui.TEXT);
        cb.setTypeface(Ui.SANS);
        cb.setChecked(on);
        cb.setGravity(Gravity.CENTER_VERTICAL);
        cb.setButtonTintList(android.content.res.ColorStateList.valueOf(conf.accent));
        cb.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 44)));
        return cb;
    }
}

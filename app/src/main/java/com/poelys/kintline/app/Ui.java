// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.CompoundButton;
import android.widget.TextView;

/**
 * The look: an instrument panel. Pure black, hairline rules instead of cards, numbered mono
 * labels, square corners, and one color, the line's own green. Black in dark mode, paper in light
 * mode (the sidebar itself is always black).
 */
final class Ui {
    private Ui() {}

    static int BG, RULE, EDGE, TEXT, SUB, FAINT, WELL, RIPPLE, TRACK;
    static boolean light;

    static {
        palette(false);
    }

    /** Picks the palette for the phone's dark or light mode and colors the system bars to match. */
    static void apply(Activity a) {
        loadFont(a);
        int night = a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        palette(night != Configuration.UI_MODE_NIGHT_YES);
        Window w = a.getWindow();
        w.getDecorView(); // makes the window's views now, so its insets controller exists
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);
        WindowInsetsController ic = w.getInsetsController();
        int both = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        if (ic != null) ic.setSystemBarsAppearance(light ? both : 0, both);
    }

    /** Always dark (the calibration screen). */
    static void dark(Context c) {
        loadFont(c);
        palette(false);
    }

    private static void palette(boolean l) {
        light = l;
        if (l) {
            BG = 0xFFF7F7F5; RULE = 0xFFE3E3DF; EDGE = 0xFFC4C4BE; TEXT = 0xFF121212; SUB = 0xFF5C5C5C;
            FAINT = 0xFF8E8E8E; WELL = 0xFFEEEEEA; RIPPLE = 0x22000000; TRACK = 0xFFCFCFCA;
        } else {
            BG = 0xFF000000; RULE = 0xFF1C1C1C; EDGE = 0xFF363636; TEXT = 0xFFEDEDED; SUB = 0xFF8A8A8A;
            FAINT = 0xFF676767; WELL = 0xFF080808; RIPPLE = 0x22FFFFFF; TRACK = 0xFF2A2A2A;
        }
    }

    /** The accent as text or a thin line. On paper a bright accent can't be read, so it is darkened. */
    static int ink(int accent) {
        if (!light) return accent;
        float k = 0.48f;
        int r = Math.round(((accent >> 16) & 0xFF) * k), g = Math.round(((accent >> 8) & 0xFF) * k), b = Math.round((accent & 0xFF) * k);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** Widest the page gets (landscape, tablets): lines stay readable and buttons don't stretch. */
    static int maxWidth(Context c) {
        return Math.min(c.getResources().getDisplayMetrics().widthPixels, dp(c, 640));
    }

    // All app UI text uses the supplied JetBrains Mono NL font, regardless of the old
    // semantic typography role (mono, sans, light or medium).
    static Typeface MONO = Typeface.MONOSPACE;
    static Typeface SANS = MONO;
    static Typeface SANS_LIGHT = MONO;
    static Typeface SANS_MEDIUM = MONO;

    private static void loadFont(Context c) {
        Typeface font = c.getResources().getFont(com.poelys.kintline.R.font.jetbrains_mono_nl_regular);
        MONO = font;
        SANS = font;
        SANS_LIGHT = font;
        SANS_MEDIUM = font;
    }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable rect(int fill, int stroke, float strokeDp, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (stroke != 0) d.setStroke(Math.max(1, dp(c, strokeDp)), stroke);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    /** A numbered section: hairline on top, "02  KEYBOARD" label, then whatever is added to it. */
    static LinearLayout section(Context c, String number, String label, int accent) {
        LinearLayout outer = column(c);
        View rule = new View(c);
        rule.setBackgroundColor(RULE);
        outer.addView(rule, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1))));
        LinearLayout body = column(c);
        body.setPadding(0, dp(c, 18), 0, dp(c, 26));
        SpannableStringBuilder sb = new SpannableStringBuilder(number + "   " + label.toUpperCase());
        sb.setSpan(new ForegroundColorSpan(ink(accent)), 0, number.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView t = mono(c, sb, 13, ink(accent));
        t.setLetterSpacing(0.18f);
        t.setPadding(0, 0, 0, dp(c, 14));
        body.addView(t);
        outer.addView(body);
        outer.setTag(body);
        return outer;
    }

    /** The content column of a {@link #section}. */
    static LinearLayout body(LinearLayout section) {
        return (LinearLayout) section.getTag();
    }

    static TextView text(Context c, CharSequence s, float sp, int color, Typeface tf) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(tf);
        t.setLineSpacing(0, 1.2f);
        t.setIncludeFontPadding(false);
        return t;
    }

    static TextView mono(Context c, CharSequence s, float sp, int color) {
        TextView t = text(c, s, sp, color, MONO);
        t.setLetterSpacing(0.04f);
        return t;
    }

    static TextView body(Context c, CharSequence s) {
        TextView t = text(c, s, 14, SUB, SANS);
        t.setPadding(0, 0, 0, dp(c, 14));
        return t;
    }

    static TextView label(Context c, CharSequence s) {
        TextView t = mono(c, s.toString().toUpperCase(), 11, SUB);
        t.setLetterSpacing(0.14f);
        t.setPadding(0, dp(c, 4), 0, dp(c, 8));
        return t;
    }

    static Button button(Context c, CharSequence s, int accent, boolean primary, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(s.toString().toUpperCase());
        b.setAllCaps(false);
        b.setTypeface(MONO);
        b.setLetterSpacing(0.12f);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTextColor(primary ? Color.BLACK : TEXT);
        b.setStateListAnimator(null);
        GradientDrawable bg = primary ? rect(accent, light ? ink(accent) : 0, 1, 2, c) : rect(BG, EDGE, 1, 2, c);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x33000000 : RIPPLE), bg, null));
        int ph = dp(c, 16);
        b.setPadding(ph, 0, ph, 0);
        b.setMinHeight(dp(c, 46));
        b.setMinimumHeight(dp(c, 46));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setOnClickListener(l);
        return b;
    }

    /** A square, keyboard-accessible toggle with the same checked/listener behavior as a switch. */
    static final class CustomSwitch  extends CompoundButton {
        private final Paint paint = new Paint();
        private final int accent;
        private final int accentOutline;

        CustomSwitch (Context c, int accent) {
            super(c);
            this.accent = accent;
            this.accentOutline = blendWithWhite(accent);
            setButtonDrawable((android.graphics.drawable.Drawable) null);
            setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            setPadding(0, dp(c, 8), dp(c, 58), dp(c, 8));
            setMinHeight(dp(c, 48));
            setMinimumHeight(dp(c, 48));
            setClickable(true);
            setFocusable(true);
            paint.setStyle(Paint.Style.FILL);
            paint.setAntiAlias(false);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);

            float density = getResources().getDisplayMetrics().density;

            // Track: exactly 2:1.
            float indicatorSize = 18f * density;
            float trackWidth = indicatorSize * 2f;
            float trackHeight = indicatorSize;

            float right = getWidth() - dp(getContext(), 2);
            float centerY = getHeight() / 2f;

            float left = right - trackWidth;
            float top = centerY - trackHeight / 2f;

            // Track background.
            paint.setColor(0xFF4E4E4E);
            canvas.drawRect(
                    left, top,
                    right, top + trackHeight,
                    paint
            );

            boolean checked = isChecked();

            int fill = checked ? accent : 0xFF8E8E8E;
            int outline = checked ? accentOutline : 0xFFDDDDDD;

            // Indicator: exactly 1:1, same height as track.
            float indicatorLeft = checked ? right - indicatorSize : left;
            float indicatorTop = top;

            // Full-size outline.
            paint.setColor(outline);
            canvas.drawRect(
                    indicatorLeft,
                    indicatorTop,
                    indicatorLeft + indicatorSize,
                    indicatorTop + indicatorSize,
                    paint
            );

            // Inset fill.
            paint.setColor(fill);

            float inset = Math.max(1f, density);

            canvas.drawRect(
                    indicatorLeft + inset,
                    indicatorTop + inset,
                    indicatorLeft + indicatorSize - inset,
                    indicatorTop + indicatorSize - inset,
                    paint
            );
        }

        private static int blendWithWhite(int color) {
            int r = (Color.red(color) + 255) / 2;
            int g = (Color.green(color) + 255) / 2;
            int b = (Color.blue(color) + 255) / 2;
            return Color.rgb(r, g, b);
        }
    }

    static CustomSwitch  toggle(Context c, CharSequence s, boolean on, int accent) {
        CustomSwitch  sw = new CustomSwitch (c, accent);
        sw.setText(s.toString().toUpperCase());
        sw.setTextColor(SUB);
        sw.setTypeface(MONO);
        sw.setTextSize(11);
        sw.setChecked(on);
        return sw;
    }

    static View gap(Context c, int dp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, dp), dp(c, dp)));
        return v;
    }

    /** A segmented control: square segments in a hairline frame, the chosen one filled. */
    static LinearLayout choices(Context c, String[] labels, int selected, int accent, java.util.function.IntConsumer onPick) {
        LinearLayout r = row(c);
        r.setBackground(rect(BG, EDGE, 1, 2, c));
        int p = Math.max(1, dp(c, 1));
        r.setPadding(p, p, p, p);
        TextView[] bs = new TextView[labels.length];
        final int[] sel = {selected};
        Runnable repaint = () -> {
            for (int i = 0; i < bs.length; i++) {
                boolean on = i == sel[0];
                bs[i].setBackgroundColor(on ? accent : Color.TRANSPARENT);
                bs[i].setTextColor(on ? Color.BLACK : SUB);
            }
        };
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView b = mono(c, labels[i].toUpperCase(), 12, SUB);
            b.setLetterSpacing(0.12f);
            b.setGravity(Gravity.CENTER);
            b.setMinHeight(dp(c, 42));
            b.setOnClickListener(v -> {
                sel[0] = idx;
                repaint.run();
                onPick.accept(idx);
            });
            bs[i] = b;
            r.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        repaint.run();
        return r;
    }

    /** A small square status lamp. */
    static View lamp(Context c, int color) {
        View v = new View(c);
        v.setBackgroundColor(color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, 8), dp(c, 8));
        lp.rightMargin = dp(c, 10);
        v.setLayoutParams(lp);
        return v;
    }
}

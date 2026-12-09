// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/** Line icons for the quick buttons, drawn in a box of side `s` centred on (cx, cy). */
final class Glyphs {
    private Glyphs() {}

    static String label(String id) {
        switch (id) {
            case "back": return "Back";
            case "home": return "Home";
            case "recents": return "Recent apps";
            case "notifications": return "Notifications";
            case "quicksettings": return "Quick settings";
            case "screenshot": return "Screenshot";
            case "torch": return "Flashlight";
            case "playpause": return "Play / pause";
            case "volup": return "Volume up";
            case "voldown": return "Volume down";
            case "lock": return "Lock screen";
            case "wifi": return "Wi-Fi";
            case "bluetooth": return "Bluetooth";
            case "data": return "Mobile data";
            case "airplane": return "Airplane mode";
            case "location": return "Location";
            case "dnd": return "Do not disturb";
            case "rotate": return "Auto-rotate";
            case "saver": return "Power saving";
            case "autobright": return "Auto brightness";
            default: return id;
        }
    }

    static void draw(Canvas c, String id, float cx, float cy, float s, int color, boolean active) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, s * 0.085f));
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        float h = s / 2f;
        Path path = new Path();
        switch (id) {
            case "back":
                path.moveTo(cx + h * 0.3f, cy - h * 0.7f);
                path.lineTo(cx - h * 0.4f, cy);
                path.lineTo(cx + h * 0.3f, cy + h * 0.7f);
                c.drawPath(path, p);
                break;
            case "home":
                c.drawCircle(cx, cy, h * 0.62f, p);
                break;
            case "recents":
                c.drawRoundRect(new RectF(cx - h * 0.55f, cy - h * 0.55f, cx + h * 0.55f, cy + h * 0.55f), h * 0.18f, h * 0.18f, p);
                break;
            case "notifications":
                path.moveTo(cx - h * 0.6f, cy + h * 0.35f);
                path.lineTo(cx + h * 0.6f, cy + h * 0.35f);
                path.moveTo(cx - h * 0.45f, cy + h * 0.35f);
                path.lineTo(cx - h * 0.45f, cy - h * 0.1f);
                path.arcTo(new RectF(cx - h * 0.45f, cy - h * 0.65f, cx + h * 0.45f, cy + h * 0.25f), 180, 180);
                path.lineTo(cx + h * 0.45f, cy + h * 0.35f);
                c.drawPath(path, p);
                c.drawLine(cx - h * 0.15f, cy + h * 0.62f, cx + h * 0.15f, cy + h * 0.62f, p);
                break;
            case "quicksettings": {
                float g = h * 0.12f, b = h * 0.62f;
                for (int i = 0; i < 4; i++) {
                    float x0 = i % 2 == 0 ? cx - b : cx + g, y0 = i < 2 ? cy - b : cy + g;
                    c.drawRoundRect(new RectF(x0, y0, x0 + b - g, y0 + b - g), h * 0.1f, h * 0.1f, p);
                }
                break;
            }
            case "screenshot": {
                float a = h * 0.65f, l = h * 0.3f;
                for (int sx = -1; sx <= 1; sx += 2) {
                    for (int sy = -1; sy <= 1; sy += 2) {
                        path.moveTo(cx + sx * a, cy + sy * (a - l));
                        path.lineTo(cx + sx * a, cy + sy * a);
                        path.lineTo(cx + sx * (a - l), cy + sy * a);
                    }
                }
                c.drawPath(path, p);
                break;
            }
            case "torch":
                path.moveTo(cx + h * 0.15f, cy - h * 0.75f);
                path.lineTo(cx - h * 0.4f, cy + h * 0.1f);
                path.lineTo(cx + h * 0.02f, cy + h * 0.1f);
                path.lineTo(cx - h * 0.15f, cy + h * 0.75f);
                path.lineTo(cx + h * 0.4f, cy - h * 0.1f);
                path.lineTo(cx - h * 0.02f, cy - h * 0.1f);
                path.close();
                if (active) {
                    p.setStyle(Paint.Style.FILL_AND_STROKE);
                }
                c.drawPath(path, p);
                break;
            case "playpause":
                path.moveTo(cx - h * 0.62f, cy - h * 0.5f);
                path.lineTo(cx + h * 0.05f, cy);
                path.lineTo(cx - h * 0.62f, cy + h * 0.5f);
                path.close();
                c.drawPath(path, p);
                c.drawLine(cx + h * 0.3f, cy - h * 0.45f, cx + h * 0.3f, cy + h * 0.45f, p);
                c.drawLine(cx + h * 0.6f, cy - h * 0.45f, cx + h * 0.6f, cy + h * 0.45f, p);
                break;
            case "volup":
            case "voldown":
                path.moveTo(cx - h * 0.7f, cy - h * 0.2f);
                path.lineTo(cx - h * 0.4f, cy - h * 0.2f);
                path.lineTo(cx - h * 0.05f, cy - h * 0.5f);
                path.lineTo(cx - h * 0.05f, cy + h * 0.5f);
                path.lineTo(cx - h * 0.4f, cy + h * 0.2f);
                path.lineTo(cx - h * 0.7f, cy + h * 0.2f);
                path.close();
                c.drawPath(path, p);
                c.drawLine(cx + h * 0.25f, cy, cx + h * 0.7f, cy, p);
                if (id.equals("volup")) c.drawLine(cx + h * 0.475f, cy - h * 0.225f, cx + h * 0.475f, cy + h * 0.225f, p);
                break;
            case "lock":
                c.drawRoundRect(new RectF(cx - h * 0.5f, cy - h * 0.05f, cx + h * 0.5f, cy + h * 0.65f), h * 0.12f, h * 0.12f, p);
                c.drawArc(new RectF(cx - h * 0.32f, cy - h * 0.62f, cx + h * 0.32f, cy + h * 0.1f), 180, 180, false, p);
                c.drawLine(cx - h * 0.32f, cy - h * 0.26f, cx - h * 0.32f, cy - h * 0.05f, p);
                c.drawLine(cx + h * 0.32f, cy - h * 0.26f, cx + h * 0.32f, cy - h * 0.05f, p);
                break;
            case "wifi": {
                float by = cy + h * 0.5f;
                for (int i = 1; i <= 3; i++) {
                    float r = h * 0.34f * i;
                    c.drawArc(new RectF(cx - r, by - r, cx + r, by + r), -135, 90, false, p);
                }
                Paint f = new Paint(p);
                f.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, by - h * 0.02f, h * 0.09f, f);
                break;
            }
            case "bluetooth":
                path.moveTo(cx - h * 0.42f, cy - h * 0.36f);
                path.lineTo(cx + h * 0.4f, cy + h * 0.36f);
                path.lineTo(cx, cy + h * 0.76f);
                path.lineTo(cx, cy - h * 0.76f);
                path.lineTo(cx + h * 0.4f, cy - h * 0.36f);
                path.lineTo(cx - h * 0.42f, cy + h * 0.36f);
                c.drawPath(path, p);
                break;
            case "data":
                for (int d = -1; d <= 1; d += 2) {
                    float x = cx + d * h * 0.28f, tip = cy + d * -h * 0.62f, tail = cy - d * -h * 0.62f;
                    c.drawLine(x, tail, x, tip, p);
                    path.moveTo(x - h * 0.2f, tip - d * -h * 0.22f);
                    path.lineTo(x, tip);
                    path.lineTo(x + h * 0.2f, tip - d * -h * 0.22f);
                }
                c.drawPath(path, p);
                break;
            case "airplane":
                c.drawLine(cx, cy - h * 0.78f, cx, cy + h * 0.6f, p);
                path.moveTo(cx - h * 0.78f, cy + h * 0.18f);
                path.lineTo(cx, cy - h * 0.22f);
                path.lineTo(cx + h * 0.78f, cy + h * 0.18f);
                path.moveTo(cx - h * 0.32f, cy + h * 0.76f);
                path.lineTo(cx, cy + h * 0.56f);
                path.lineTo(cx + h * 0.32f, cy + h * 0.76f);
                c.drawPath(path, p);
                break;
            case "location": {
                float r = h * 0.46f, top = cy - h * 0.22f;
                path.addArc(new RectF(cx - r, top - r, cx + r, top + r), 150, 240);
                path.lineTo(cx, cy + h * 0.78f);
                path.close();
                c.drawPath(path, p);
                c.drawCircle(cx, top, h * 0.14f, p);
                break;
            }
            case "dnd":
                c.drawCircle(cx, cy, h * 0.66f, p);
                c.drawLine(cx - h * 0.34f, cy, cx + h * 0.34f, cy, p);
                break;
            case "rotate": {
                float r = h * 0.58f;
                c.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r), -60, 290, false, p);
                float ax = cx + r * (float) Math.cos(Math.toRadians(-60)), ay = cy + r * (float) Math.sin(Math.toRadians(-60));
                path.moveTo(ax - h * 0.3f, ay - h * 0.04f);
                path.lineTo(ax, ay);
                path.lineTo(ax + h * 0.04f, ay - h * 0.3f);
                c.drawPath(path, p);
                break;
            }
            case "saver":
                c.drawRoundRect(new RectF(cx - h * 0.36f, cy - h * 0.56f, cx + h * 0.36f, cy + h * 0.74f), h * 0.1f, h * 0.1f, p);
                c.drawLine(cx - h * 0.14f, cy - h * 0.74f, cx + h * 0.14f, cy - h * 0.74f, p);
                c.drawLine(cx - h * 0.16f, cy + h * 0.09f, cx + h * 0.16f, cy + h * 0.09f, p);
                c.drawLine(cx, cy - h * 0.07f, cx, cy + h * 0.25f, p);
                break;
            case "autobright": {
                c.drawCircle(cx, cy, h * 0.3f, p);
                for (int i = 0; i < 8; i++) {
                    double t = Math.PI / 4 * i;
                    float co = (float) Math.cos(t), si = (float) Math.sin(t);
                    c.drawLine(cx + co * h * 0.5f, cy + si * h * 0.5f, cx + co * h * 0.72f, cy + si * h * 0.72f, p);
                }
                break;
            }
            case "prev":
            case "next": {
                float d = id.equals("next") ? 1 : -1;
                c.drawLine(cx + d * h * 0.55f, cy - h * 0.5f, cx + d * h * 0.55f, cy + h * 0.5f, p);
                path.moveTo(cx - d * h * 0.5f, cy - h * 0.5f);
                path.lineTo(cx + d * h * 0.3f, cy);
                path.lineTo(cx - d * h * 0.5f, cy + h * 0.5f);
                path.close();
                c.drawPath(path, p);
                break;
            }
            case "play":
                path.moveTo(cx - h * 0.38f, cy - h * 0.6f);
                path.lineTo(cx + h * 0.6f, cy);
                path.lineTo(cx - h * 0.38f, cy + h * 0.6f);
                path.close();
                if (active) p.setStyle(Paint.Style.FILL_AND_STROKE);
                c.drawPath(path, p);
                break;
            case "pause":
                if (active) p.setStyle(Paint.Style.FILL_AND_STROKE);
                c.drawRoundRect(new RectF(cx - h * 0.5f, cy - h * 0.58f, cx - h * 0.14f, cy + h * 0.58f), h * 0.06f, h * 0.06f, p);
                c.drawRoundRect(new RectF(cx + h * 0.14f, cy - h * 0.58f, cx + h * 0.5f, cy + h * 0.58f), h * 0.06f, h * 0.06f, p);
                break;
            default:
                c.drawCircle(cx, cy, h * 0.2f, p);
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import android.graphics.Rect;

import com.poelys.kintline.shared.Conf;
import com.poelys.kintline.shared.Proto;

/**
 * All the rectangles for one display state.
 *
 * Coordinates are "oriented": physical panel pixels as the user currently sees them, which is
 * the space SurfaceFlinger's display rect and the touch pipeline use. "Natural" means the panel
 * held in its default upright orientation, which is where the user calibrated the line.
 */
final class Geometry {
    final int rotation;
    final int natW, natH;
    /** Panel size in the current orientation. */
    final int ow, oh;
    final int strip;
    /** Line band thickness at the UI-side edge of the panel. */
    final int band;
    /** Where the OS is drawn (oriented). */
    final Rect ui;
    /** The dead sidebar, where the panel lives (oriented). */
    final Rect panel;
    /** The rect the system's touch filter accepts new touches in (it assumes centered content). */
    final Rect touchFrame;
    /** Which side of the panel faces the UI, panel-local. */
    final int uiSide;

    Geometry(Conf conf, int rotation, int natW, int natH) {
        this.rotation = rotation;
        this.natW = natW;
        this.natH = natH;
        boolean odd = (rotation & 1) == 1;
        ow = odd ? natH : natW;
        oh = odd ? natW : natH;
        strip = conf.stripFor(conf.isVertical() ? natW : natH);
        band = conf.bandFor(conf.isVertical() ? natW : natH);

        Rect uiNat, panelNat;
        switch (conf.edge) {
            case Conf.EDGE_RIGHT:
                uiNat = new Rect(0, 0, natW - strip, natH);
                panelNat = new Rect(natW - strip, 0, natW, natH);
                break;
            case Conf.EDGE_TOP:
                uiNat = new Rect(0, strip, natW, natH);
                panelNat = new Rect(0, 0, natW, strip);
                break;
            case Conf.EDGE_BOTTOM:
                uiNat = new Rect(0, 0, natW, natH - strip);
                panelNat = new Rect(0, natH - strip, natW, natH);
                break;
            default:
                uiNat = new Rect(strip, 0, natW, natH);
                panelNat = new Rect(0, 0, strip, natH);
        }
        ui = toOriented(uiNat);
        panel = toOriented(panelNat);

        int lw = ui.width(), lh = ui.height();
        int fl = (ow - lw) / 2, ft = (oh - lh) / 2; // same integer math as LogicalDisplay
        touchFrame = new Rect(fl, ft, fl + lw, ft + lh);

        if (ui.left >= panel.right) uiSide = Proto.SIDE_RIGHT;
        else if (ui.right <= panel.left) uiSide = Proto.SIDE_LEFT;
        else if (ui.top >= panel.bottom) uiSide = Proto.SIDE_BOTTOM;
        else uiSide = Proto.SIDE_TOP;
    }

    /** Logical display size to force, in natural orientation ("wm size"). */
    int logicalNatW() {
        return (rotation & 1) == 1 ? ui.height() : ui.width();
    }

    int logicalNatH() {
        return (rotation & 1) == 1 ? ui.width() : ui.height();
    }

    /** Natural panel pixel -> oriented pixel, for Surface.ROTATION_0..270. */
    float[] toOriented(float px, float py) {
        switch (rotation) {
            case 1: return new float[] {py, natW - px};
            case 2: return new float[] {natW - px, natH - py};
            case 3: return new float[] {natH - py, px};
            default: return new float[] {px, py};
        }
    }

    Rect toOriented(Rect r) {
        float[] a = toOriented(r.left, r.top);
        float[] b = toOriented(r.right, r.bottom);
        return new Rect(Math.round(Math.min(a[0], b[0])), Math.round(Math.min(a[1], b[1])),
                Math.round(Math.max(a[0], b[0])), Math.round(Math.max(a[1], b[1])));
    }

    /** The finished, shifted state: OS 1:1 in {@link #ui}, panel visible in {@link #panel}. */
    Proj shifted() {
        return new Proj(rotation,
                new Rect(-ui.left, -ui.top, ow - ui.left, oh - ui.top),
                new Rect(0, 0, ow, oh));
    }

    /** Keyboard "full" mode: the same logical OS stretched over the whole panel. */
    Proj stretched() {
        return new Proj(rotation, new Rect(0, 0, ui.width(), ui.height()), new Rect(0, 0, ow, oh));
    }

    /** Full-size OS squeezed into {@link #ui}: the first half of the switch-on animation. */
    Proj squeezed() {
        return new Proj(rotation, new Rect(0, 0, ow, oh), new Rect(ui));
    }

    /** What the system shows with no override and no forced size. */
    Proj identity() {
        return new Proj(rotation, new Rect(0, 0, ow, oh), new Rect(0, 0, ow, oh));
    }

    /** A display projection: layer-stack rect mapped onto an oriented display rect. */
    static final class Proj {
        final int rotation;
        final Rect layerStack, display;

        Proj(int rotation, Rect layerStack, Rect display) {
            this.rotation = rotation;
            this.layerStack = layerStack;
            this.display = display;
        }

        Proj lerp(Proj to, float t) {
            return new Proj(to.rotation, mix(layerStack, to.layerStack, t), mix(display, to.display, t));
        }

        /** Oriented display point -> logical (layer-stack) point under this projection. */
        float[] toLogical(float ox, float oy) {
            float sx = (float) layerStack.width() / display.width();
            float sy = (float) layerStack.height() / display.height();
            return new float[] {layerStack.left + (ox - display.left) * sx, layerStack.top + (oy - display.top) * sy};
        }

        boolean same(Proj o) {
            return o != null && rotation == o.rotation && layerStack.equals(o.layerStack) && display.equals(o.display);
        }

        private static Rect mix(Rect a, Rect b, float t) {
            return new Rect(Math.round(a.left + (b.left - a.left) * t), Math.round(a.top + (b.top - a.top) * t),
                    Math.round(a.right + (b.right - a.right) * t), Math.round(a.bottom + (b.bottom - a.bottom) * t));
        }

        @Override
        public String toString() {
            return "rot" + rotation + " " + layerStack.toShortString() + "->" + display.toShortString();
        }
    }
}

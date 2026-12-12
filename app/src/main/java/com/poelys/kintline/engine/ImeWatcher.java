// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import android.graphics.Rect;
import android.view.InputWindowHandle;
import android.window.WindowInfosListener;

/**
 * Tells the engine when the on-screen keyboard appears or goes away, from SurfaceFlinger's
 * window list (event driven; needs ACCESS_SURFACE_FLINGER in the engine process).
 */
final class ImeWatcher extends WindowInfosListener {
    interface Callback {
        void onImeVisible(boolean visible);
    }

    private static final int TYPE_INPUT_METHOD = 2011;
    private static final int NOT_VISIBLE = Refl.staticInt("android.os.InputConfig", "NOT_VISIBLE", 1 << 1);

    private final Callback callback;
    private boolean last;

    ImeWatcher(Callback callback) {
        this.callback = callback;
    }

    boolean start() {
        try {
            Refl.call(this, "register");
            return true;
        } catch (RuntimeException | LinkageError e) {
            Log.w("keyboard watcher unavailable: " + e);
            return false;
        }
    }

    @Override
    public void onWindowInfosChanged(InputWindowHandle[] handles, WindowInfosListener.DisplayInfo[] displays) {
        boolean visible = false;
        for (InputWindowHandle h : handles) {
            try {
                if ((Integer) Refl.get(h, "layoutParamsType") != TYPE_INPUT_METHOD) continue;
                if ((Integer) Refl.get(h, "displayId") != 0) continue;
                if (((Integer) Refl.get(h, "inputConfig") & NOT_VISIBLE) != 0) continue;
                Rect f = (Rect) Refl.get(h, "frame");
                if (f.height() > 0) {
                    visible = true;
                    break;
                }
            } catch (RuntimeException ignored) {
            }
        }
        if (visible != last) {
            last = visible;
            callback.onImeVisible(visible);
        }
    }
}

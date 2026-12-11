// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import com.poelys.kintline.R;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/** Vector icons used by the buttons, quick-settings and player widgets. */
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

    /** Select the supplied On/Off artwork for a quick-setting tile. */
    static String quickSettingGlyph(String id, boolean on) {
        if ("screenshot".equals(id)) return "screenshot";
        String suffix = on ? "_on" : "_off";
        switch (id) {
            case "wifi": case "bluetooth": case "data": case "airplane":
            case "location": case "dnd": case "rotate": case "saver":
            case "autobright": case "torch":
                return "qs_" + id + suffix;
            default: return id;
        }
    }

    static void draw(Resources resources, Canvas c, String id, float cx, float cy, float size,
                     int color, boolean active) {
        int resource;
        switch (id) {
            case "back": resource = R.drawable.button_back; break;
            case "home": resource = R.drawable.button_home; break;
            case "recents": resource = R.drawable.button_recents; break;
            case "notifications": resource = R.drawable.button_notificationpanel; break;
            case "quicksettings": resource = R.drawable.button_qspanel; break;
            case "screenshot": resource = R.drawable.button_screenshot; break;
            case "torch": resource = active ? R.drawable.button_flashlighton : R.drawable.button_flashlightoff; break;
            case "qs_wifi_on": resource = R.drawable.qs_wifi_on; break;
            case "qs_wifi_off": resource = R.drawable.qs_wifi_off; break;
            case "qs_bluetooth_on": resource = R.drawable.qs_bluetooth_on; break;
            case "qs_bluetooth_off": resource = R.drawable.qs_bluetooth_off; break;
            case "qs_data_on": resource = R.drawable.qs_mobiledata_on; break;
            case "qs_data_off": resource = R.drawable.qs_mobiledata_off; break;
            case "qs_airplane_on": resource = R.drawable.qs_airplanemode_on; break;
            case "qs_airplane_off": resource = R.drawable.qs_airplanemode_off; break;
            case "qs_location_on": resource = R.drawable.qs_location_on; break;
            case "qs_location_off": resource = R.drawable.qs_location_off; break;
            case "qs_dnd_on": resource = R.drawable.qs_donotdisturb_on; break;
            case "qs_dnd_off": resource = R.drawable.qs_donotdisturb_off; break;
            case "qs_rotate_on": resource = R.drawable.qs_autorotate_on; break;
            case "qs_rotate_off": resource = R.drawable.qs_autorotate_off; break;
            case "qs_saver_on": resource = R.drawable.qs_batterysaver_on; break;
            case "qs_saver_off": resource = R.drawable.qs_batterysaver_off; break;
            case "qs_autobright_on": resource = R.drawable.qs_autobrightness_on; break;
            case "qs_autobright_off": resource = R.drawable.qs_autobrightness_off; break;
            case "qs_torch_on": resource = R.drawable.qs_flashlight_on; break;
            case "qs_torch_off": resource = R.drawable.qs_flashlight_off; break;
            case "volup": resource = R.drawable.button_volumeup; break;
            case "voldown": resource = R.drawable.button_volumedown; break;
            case "lock": resource = R.drawable.button_lockscreen; break;
            case "prev": resource = R.drawable.player_prev; break;
            case "next": resource = R.drawable.player_next; break;
            case "play": resource = R.drawable.player_paused; break;
            case "pause": resource = R.drawable.player_playing; break;
            default: return;
        }
        Drawable icon = resources.getDrawable(resource, null).mutate();
        icon.setTint(color);
        int half = Math.round(size / 2f);
        icon.setBounds(Math.round(cx) - half, Math.round(cy) - half,
                Math.round(cx) + half, Math.round(cy) + half);
        icon.draw(c);
    }
}

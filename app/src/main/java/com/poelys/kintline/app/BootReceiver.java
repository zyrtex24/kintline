// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.view.Display;

/** After a restart, stop the engine and restore the normal display without reopening the sidebar. */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        PendingResult r = goAsync();
        new Thread(() -> {
            try {
                String command = "PIDS=$(pidof kintline_engine); "
                        + "if [ -n \"$PIDS\" ]; then kill -KILL $PIDS 2>/dev/null; fi; "
                        + "if [ -f /data/local/tmp/kintline-undo.sh ]; then "
                        + "sh /data/local/tmp/kintline-undo.sh && rm -f /data/local/tmp/kintline-undo.sh; "
                        + "fi";
                Process p = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
                p.getInputStream().readAllBytes();
                p.waitFor();
            } catch (Exception e) {
                android.util.Log.w("Kintline", "boot recovery failed", e);
            }
            // A reboot is a deliberate recovery boundary: never restart the engine here.
            if (screenLeftNarrowed(c) && !EngineLink.alive(Settings.conf(c))) notifyNarrowed(c);
            r.finish();
        }).start();
    }

    static boolean screenLeftNarrowed(Context c) {
        Display d = c.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        if (d == null) return false;
        Point real = new Point();
        d.getRealSize(real);
        Display.Mode m = d.getMode();
        int a = Math.min(real.x, real.y), b = Math.max(real.x, real.y);
        int pa = Math.min(m.getPhysicalWidth(), m.getPhysicalHeight()), pb = Math.max(m.getPhysicalWidth(), m.getPhysicalHeight());
        // Resolution switches (FHD/QHD) scale both sides alike; a strip removes from one side only.
        return Math.abs(a * pb - b * pa) > pb; // aspect differs by more than ~1 px
    }

    private static void notifyNarrowed(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel("alerts", "Kintline alerts", NotificationManager.IMPORTANCE_HIGH);
        nm.createNotificationChannel(ch);
        PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        nm.notify(2, new Notification.Builder(c, "alerts")
                .setSmallIcon(com.poelys.kintline.R.drawable.ic_stat)
                .setContentTitle("Screen is still narrowed")
                .setContentText("Open Kintline and start the engine to restore the strip")
                .setStyle(new Notification.BigTextStyle().bigText("The phone restarted while Kintline was on. "
                        + "Open Kintline and start the engine to restore the strip."))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
    }
}

// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * Short-lived transparent Activity used as a visible BAL handoff for sidebar notification taps.
 * It retrieves the original PendingIntent from NotificationListenerService rather than replacing
 * it with the app's launcher Intent, preserving notification deep links.
 */
public final class NotificationLaunchActivity extends Activity {
    static final String EXTRA_KEY = "notification_key";
    private static final long LAUNCH_TIMEOUT_MS = 2500L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String notificationKey;
    private boolean attempted;
    private boolean sent;
    private boolean dismissed;

    private final Runnable timeout = () -> {
        // A BAL_BLOCK does not throw from PendingIntent.send(). If no target takes focus, leave
        // the notification intact and close this dispatcher quietly.
        Log.w("Kintline", "Notification target did not take focus; keeping notification " + notificationKey);
        overridePendingTransition(0, 0);
        finish();
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        overridePendingTransition(0, 0);
        notificationKey = getIntent().getStringExtra(EXTRA_KEY);
        if (notificationKey == null || notificationKey.isEmpty()) {
            Log.w("Kintline", "Notification dispatcher started without a notification key");
            overridePendingTransition(0, 0);
            finish();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !attempted && !isFinishing()) dispatchOriginalIntent();
    }

    private void dispatchOriginalIntent() {
        attempted = true;
        PendingIntent pendingIntent = NotifListener.activeContentIntent(notificationKey);
        if (pendingIntent == null) {
            Log.w("Kintline", "No active contentIntent for notification: " + notificationKey);
            overridePendingTransition(0, 0);
            finish();
            return;
        }

        try {
            ActivityOptions options = ActivityOptions.makeBasic();
            if (Build.VERSION.SDK_INT >= 34) {
                int mode = ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED;
                if (Build.VERSION.SDK_INT >= 36) {
                    // Resolve API 36's stricter mode reflectively to keep older compile SDKs working.
                    try {
                        mode = ActivityOptions.class
                                .getField("MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE")
                                .getInt(null);
                    } catch (ReflectiveOperationException ignored) {
                        // Keep the Android 14/15 mode if running on a preview or unusual build.
                    }
                }
                options.setPendingIntentBackgroundActivityStartMode(mode);
            }

            // Set this before send(): a successful activity handoff can pause us immediately.
            sent = true;
            pendingIntent.send(this, 0, null, null, null, null, options.toBundle());
            Log.i("Kintline", "Sent original notification PendingIntent from visible dispatcher; creator="
                    + pendingIntent.getCreatorPackage() + ", key=" + notificationKey);
            if (!dismissed) handler.postDelayed(timeout, LAUNCH_TIMEOUT_MS);
        } catch (PendingIntent.CanceledException | RuntimeException e) {
            sent = false;
            Log.e("Kintline", "Could not send notification PendingIntent for " + notificationKey, e);
            overridePendingTransition(0, 0);
            finish();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (sent && !dismissed) {
            dismissed = true;
            NotifListener.dismissNotification(notificationKey);
            Log.i("Kintline", "Dismissed notification after dispatcher lost focus: " + notificationKey);
            handler.removeCallbacks(timeout);
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(timeout);
        super.onDestroy();
    }
}

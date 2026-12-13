// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Feeds the panel with current notifications. Nothing leaves the phone: the list lives in memory
 * and is drawn on the strip only.
 */
public final class NotifListener extends NotificationListenerService {
    /** One notification as the panel shows it. */
    public static final class Item {
        public String key, pkg, title, text;
        public Drawable icon;
        public PendingIntent contentIntent;
        public long when;
    }

    public interface Watcher {
        void onNotifications(List<Item> items);

        /** A new message came in that the phone alerts for (not silent, not blocked by Do not disturb). */
        default void onMessage() {}
    }

    private static final List<Watcher> WATCHERS = new CopyOnWriteArrayList<>();
    private static volatile List<Item> current = Collections.emptyList();
    private static volatile NotifListener instance;

    public static void watch(Watcher w) {
        WATCHERS.add(w);
        w.onNotifications(current);
    }

    public static void unwatch(Watcher w) {
        WATCHERS.remove(w);
    }

    public static boolean hasAccess(Context c) {
        String flat = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return flat != null && flat.contains(new ComponentName(c, NotifListener.class).flattenToString());
    }

    /** The app that posted a notification, or null if it is gone. */
    public static String packageOf(String key) {
        for (Item i : current) if (i.key.equals(key)) return i.pkg;
        return null;
    }

    @Override
    public void onListenerConnected() {
        instance = this;
        refresh();
    }

    @Override
    public void onListenerDisconnected() {
        if (instance == this) instance = null;
        current = Collections.emptyList();
        publish();
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn, RankingMap rankings) {
        refresh();
        if (isNewMessage(sbn, rankings)) for (Watcher w : WATCHERS) w.onMessage();
    }

    /** Last message time per conversation we flashed for, so edits and re-posts don't flash again. */
    private final java.util.Map<String, Long> flashed = new java.util.HashMap<>();

    private boolean isNewMessage(StatusBarNotification sbn, RankingMap rankings) {
        Notification n = sbn.getNotification();
        if (sbn.getPackageName().equals(getPackageName())) return false;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0 || sbn.isOngoing()) return false;
        Ranking r = new Ranking();
        boolean ranked = rankings != null && rankings.getRanking(sbn.getKey(), r);
        if (ranked && (!r.matchesInterruptionFilter() || r.isSuspended()
                || r.getImportance() < android.app.NotificationManager.IMPORTANCE_DEFAULT)) {
            return false; // silent, or held back by Do not disturb
        }
        boolean message = Notification.CATEGORY_MESSAGE.equals(n.category)
                || n.extras.containsKey(Notification.EXTRA_MESSAGES)
                || (ranked && r.isConversation());
        if (!message) return false;
        Long last = flashed.get(sbn.getKey());
        if (last != null && ((n.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0 || last == n.when)) return false;
        if (flashed.size() > 200) flashed.clear();
        flashed.put(sbn.getKey(), n.when);
        return true;
    }

    @Override
    public void onNotificationRankingUpdate(RankingMap rankings) {
        refresh(); // e.g. the user just made an app silent
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        flashed.remove(sbn.getKey());
        refresh();
    }

    private void refresh() {
        StatusBarNotification[] all;
        try {
            all = getActiveNotifications();
        } catch (RuntimeException e) {
            return;
        }
        RankingMap rankings;
        try {
            rankings = getCurrentRanking();
        } catch (RuntimeException e) {
            rankings = null;
        }
        Ranking r = new Ranking();
        List<Item> items = new ArrayList<>();
        if (all != null) {
            for (StatusBarNotification sbn : all) {
                Notification n = sbn.getNotification();
                if (!worthShowing(sbn, rankings, r)) continue;
                Bundle x = n.extras;
                Item it = new Item();
                it.key = sbn.getKey();
                it.pkg = sbn.getPackageName();
                it.contentIntent = n.contentIntent;
                it.title = str(x.getCharSequence(Notification.EXTRA_TITLE));
                CharSequence big = x.getCharSequence(Notification.EXTRA_BIG_TEXT);
                it.text = str(big != null ? big : x.getCharSequence(Notification.EXTRA_TEXT));
                it.when = sbn.getPostTime();
                Icon icon = n.getSmallIcon();
                try {
                    it.icon = icon != null ? icon.loadDrawable(createPackageContextSafe(sbn.getPackageName())) : null;
                } catch (RuntimeException e) {
                    it.icon = null;
                }
                items.add(it);
            }
        }
        items.sort((a, b) -> Long.compare(b.when, a.when));
        current = Collections.unmodifiableList(items);
        publish();
    }

    /**
     * What the Messages block shows: roughly what Android puts in the status bar. Notifications that
     * alert (or calls), not silent ones; not media players (the Player block has those); not the
     * phone's own notices (charging, USB debugging, Samsung's Now Bar copies of what is playing).
     */
    private boolean worthShowing(StatusBarNotification sbn, RankingMap rankings, Ranking r) {
        Notification n = sbn.getNotification();
        String pkg = sbn.getPackageName();
        if (pkg.equals(getPackageName()) || pkg.equals("android") || pkg.equals("com.android.systemui")) return false;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return false;
        boolean call = Notification.CATEGORY_CALL.equals(n.category);
        if (sbn.isOngoing() && !call) return false;
        if (Notification.CATEGORY_TRANSPORT.equals(n.category) || n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return false;
        if (!call && rankings != null && rankings.getRanking(sbn.getKey(), r)
                && r.getImportance() < android.app.NotificationManager.IMPORTANCE_DEFAULT) return false;
        return true;
    }

    private Context createPackageContextSafe(String pkg) {
        try {
            return createPackageContext(pkg, 0);
        } catch (Exception e) {
            return this;
        }
    }

    private static void publish() {
        for (Watcher w : WATCHERS) w.onNotifications(current);
    }

    private static String str(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }

    public static PendingIntent activeContentIntent(String key) {
        NotifListener service = instance;
        if (service == null || key == null) return null;

        try {
            StatusBarNotification[] active = service.getActiveNotifications();

            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    if (key.equals(sbn.getKey())) {
                        PendingIntent pi =
                                sbn.getNotification().contentIntent;

                        return pi;
                    }
                }
            }
        } catch (RuntimeException e) {
            android.util.Log.w("Kintline",
                    "Could not retrieve active notification intent", e);
        }

        return null;
    }
    
    public static void dismissNotification(String key) {
        NotifListener service = instance;
        if (service == null || key == null) return;

        try {
            service.cancelNotification(key);
        } catch (RuntimeException e) {
            android.util.Log.e(
                    "Kintline",
                    "Could not dismiss notification: " + key,
                    e
            );
        }
    }
}

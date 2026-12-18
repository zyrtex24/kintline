// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Follows whatever is playing, for the Player theme. Android lets a notification listener see media
 * sessions, so this works once notification access is on; without it the buttons still send media keys.
 */
final class MediaWatch implements MediaSessionManager.OnActiveSessionsChangedListener {
    interface Sink {
        void onMedia(PanelRenderer.Media m);
    }

    private final Context c;
    private final Handler h;
    private final Sink sink;
    private MediaSessionManager msm;
    private MediaController ctl;
    private final List<MediaController> sessions = new ArrayList<>();
    private final Map<MediaController, MediaController.Callback> callbacks = new HashMap<>();
    private boolean started;
    private boolean requested;
    private final Runnable retry = this::tryStart;

    MediaWatch(Context c, Handler h, Sink sink) {
        this.c = c;
        this.h = h;
        this.sink = sink;
    }

    void start() {
        requested = true;
        tryStart();
        selectSession();
    }

    void refreshSelection() {
        selectSession();
    }

    /** Notification-listener access can be granted while the panel service is already running.
     * Keep retrying after a permission failure instead of leaving media detection permanently off. */
    private void tryStart() {
        if (!requested || started) return;
        msm = c.getSystemService(MediaSessionManager.class);
        ComponentName me = new ComponentName(c, NotifListener.class);
        try {
            if (msm == null) throw new IllegalStateException("MediaSessionManager unavailable");
            msm.addOnActiveSessionsChangedListener(this, me, h);
            started = true;
            onActiveSessionsChanged(msm.getActiveSessions(me));
        } catch (SecurityException | NullPointerException | IllegalStateException e) {
            if (started && msm != null) {
                try { msm.removeOnActiveSessionsChangedListener(this); } catch (RuntimeException ignored) {}
            }
            started = false; // notification access is not available yet
            scheduleRetry();
        }
    }

    private void scheduleRetry() {
        if (requested && !started) {
            h.removeCallbacks(retry);
            h.postDelayed(retry, 3000);
        }
    }

    void stop() {
        requested = false;
        h.removeCallbacks(retry);
        if (started) {
            started = false;
            try {
                msm.removeOnActiveSessionsChangedListener(this);
            } catch (RuntimeException ignored) {
            }
        }
        sessions.clear();
        for (Map.Entry<MediaController, MediaController.Callback> entry : callbacks.entrySet()) {
            entry.getKey().unregisterCallback(entry.getValue());
        }
        callbacks.clear();
        use(null);
    }

    @Override
    public void onActiveSessionsChanged(List<MediaController> list) {
        List<MediaController> updated = list == null
                ? new ArrayList<>() : new ArrayList<>(list);

        // Keep a callback on every active session, not just the one currently displayed.
        for (MediaController old : new ArrayList<>(sessions)) {
            if (!updated.contains(old)) {
                MediaController.Callback callback = callbacks.remove(old);
                if (callback != null) old.unregisterCallback(callback);
            }
        }
        for (MediaController current : updated) {
            if (!callbacks.containsKey(current)) {
                MediaController.Callback callback = callbackFor(current);
                callbacks.put(current, callback);
                current.registerCallback(callback, h);
            }
        }
        sessions.clear();
        sessions.addAll(updated);
        selectSession();
    }

    /** Prefer active playback; retain the current session if all sessions are paused. */
    private void selectSession() {
        MediaController pick = null;
        List<String> allowed = Settings.mediaApps(c);
        for (MediaController session : sessions) {
            if (!allowed.isEmpty() && !allowed.contains(session.getPackageName())) continue;
            PlaybackState state = session.getPlaybackState();
            if (state != null && isPlaying(state)) {
                pick = session;
                break;
            }
        }

        if (pick == null && ctl != null && sessions.contains(ctl)
                && (allowed.isEmpty() || allowed.contains(ctl.getPackageName()))) {
            pick = ctl;
        }
        if (pick == null) {
            for (MediaController session : sessions) {
                if (allowed.isEmpty() || allowed.contains(session.getPackageName())) {
                    pick = session;
                    break;
                }
            }
        }
        use(pick);
    }

    private void use(MediaController m) {
        if (ctl == m || (ctl != null && m != null
                && ctl.getSessionToken().equals(m.getSessionToken()))) {
            publish();
            return;
        }
        ctl = m;
        lastArtSource = null;
        lastArt = null;
        publish();
    }

    private MediaController.Callback callbackFor(MediaController owner) {
        return new MediaController.Callback() {
            @Override
            public void onPlaybackStateChanged(PlaybackState state) {
                selectSession();
            }

            @Override
            public void onMetadataChanged(MediaMetadata metadata) {
                if (ctl == owner) publish();
            }

            @Override
            public void onSessionDestroyed() {
                MediaController.Callback callback = callbacks.remove(owner);
                if (callback != null) owner.unregisterCallback(callback);
                sessions.remove(owner);
                selectSession();
            }
        };
    }

    private Bitmap lastArtSource, lastArt;

    private void publish() {
        if (ctl == null) {
            sink.onMedia(null);
            return;
        }
        PanelRenderer.Media m = new PanelRenderer.Media();
        m.pkg = ctl.getPackageName();
        MediaMetadata md = ctl.getMetadata();
        if (md != null) {
            m.title = first(md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE), md.getString(MediaMetadata.METADATA_KEY_TITLE));
            m.artist = first(md.getString(MediaMetadata.METADATA_KEY_ARTIST), md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE),
                    md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST));
            Bitmap art = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (art == null) art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (art == null) art = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            if (art != lastArtSource) {
                lastArtSource = art;
                lastArt = art == null ? null : shrink(art, 360);
            }
            m.art = lastArt;
        }
        try {
            PackageManager pm = c.getPackageManager();
            m.app = pm.getApplicationLabel(pm.getApplicationInfo(m.pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            m.app = "";
        }
        PlaybackState s = ctl.getPlaybackState();
        m.playing = s != null && isPlaying(s);
        sink.onMedia(m);
    }

    void prev() {
        if (ctl != null) ctl.getTransportControls().skipToPrevious();
        else key(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
    }

    void next() {
        if (ctl != null) ctl.getTransportControls().skipToNext();
        else key(KeyEvent.KEYCODE_MEDIA_NEXT);
    }

    void toggle() {
        if (ctl == null) {
            key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
            return;
        }
        PlaybackState s = ctl.getPlaybackState();
        if (s != null && isPlaying(s)) ctl.getTransportControls().pause();
        else ctl.getTransportControls().play();
    }

    private void key(int code) {
        AudioManager am = c.getSystemService(AudioManager.class);
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0));
    }

    private static boolean isPlaying(PlaybackState s) {
        int st = s.getState();
        return st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING;
    }

    private static Bitmap shrink(Bitmap b, int max) {
        int w = b.getWidth(), hh = b.getHeight();
        if (w <= max && hh <= max) return b;
        float k = max / (float) Math.max(w, hh);
        try {
            return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(w * k)), Math.max(1, Math.round(hh * k)), true);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String first(String... s) {
        for (String x : s) if (x != null && !x.trim().isEmpty()) return x.trim();
        return "";
    }
}

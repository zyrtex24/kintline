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

import java.util.List;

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
        use(null);
    }

    @Override
    public void onActiveSessionsChanged(List<MediaController> list) {
        MediaController pick = null;
        if (list != null) {
            for (MediaController m : list) {
                PlaybackState s = m.getPlaybackState();
                if (s != null && isPlaying(s)) {
                    pick = m;
                    break;
                }
            }
            if (pick == null && !list.isEmpty()) pick = list.get(0);
        }
        use(pick);
    }

    private void use(MediaController m) {
        if (ctl != null && m != null && ctl.getSessionToken().equals(m.getSessionToken())) {
            publish();
            return;
        }
        if (ctl != null) ctl.unregisterCallback(cb);
        ctl = m;
        if (ctl != null) ctl.registerCallback(cb, h);
        publish();
    }

    private final MediaController.Callback cb = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            publish();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            publish();
        }

        @Override
        public void onSessionDestroyed() {
            use(null);
        }
    };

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

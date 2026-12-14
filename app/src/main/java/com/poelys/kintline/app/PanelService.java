// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.app.ActivityOptions;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.media.MediaScannerConnection;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.MotionEvent;

import com.poelys.kintline.shared.Conf;
import com.poelys.kintline.shared.Proto;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Draws the sidebar's content and handles its taps. Runs while the engine is up: the engine starts
 * it, and it stops itself a little while after the engine goes away.
 */
public final class PanelService extends Service implements EngineLink.Listener, NotifListener.Watcher, MediaWatch.Sink {
    static final String ACTION_REFRESH = "com.poelys.kintline.REFRESH";
    private static final String CHANNEL = "status";
    private static final int NOTIF_ID = 1;
    private static final long IDLE_STOP_MS = 30_000;

    private static volatile PanelService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private final AtomicBoolean sending = new AtomicBoolean();
    private PanelRenderer renderer;

    private Conf conf;
    private EngineLink link;
    private EngineLink.Geometry geo;
    private Bitmap bitmap, aodBitmap;
    private byte[] pixels;
    /** What the last dim Always On Display sidebar showed; a new one goes out only when this changes. */
    private String aodSent;
    private boolean renderQueued;
    private String downHit;
    private boolean internalRecording;
    private boolean longPressTriggered;

    private final Runnable longPressAction = () -> {
        if (downHit == null || renderer.pressed == null
                || !downHit.equals(renderer.pressed)) return;

        longPressTriggered = true;
        fireLongPress(downHit);
    };
    private String selectedNotif;
    private long lastConnected = SystemClock.uptimeMillis();
    private boolean lastScreenOn = true;
    private String torchCamera;
    private CameraManager cameras;
    private boolean hot; // Android reports the phone as warm: optional work stops
    private PowerManager.OnThermalStatusChangedListener thermal;

    private final MediaWatch mediaWatch = new MediaWatch(this, main, this);
    private final java.util.Map<String, PanelRenderer.App> appCache = new java.util.HashMap<>();
    private boolean cachedLauncherIconMode;
    private long flashStart = -1, pendingFlashAt, lastWake;

    /** The Customize page, while it is open: the sidebar is in edit mode and tells it what was tapped. */
    interface EditListener {
        void onBlockSelected(int index, String id);

        void onStripChanged();
    }

    private static EditListener editor;
    private float downX, downY;
    private int downBlock = -1, downItemBlock = -1, downItem = -1;
    private boolean dragging;

    /** Engine state as the service last heard it, for the main screen. */
    static volatile EngineLink.Geometry lastGeometry;
    static volatile boolean engineConnected;

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        renderer = new PanelRenderer(this);
        conf = Settings.conf(this);
        startInForeground();
        link = new EngineLink(conf, this);
        loadSettings();

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_BATTERY_CHANGED);
        f.addAction(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        f.addAction(Intent.ACTION_SHUTDOWN);
        f.addAction(android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION);
        f.addAction(android.location.LocationManager.MODE_CHANGED_ACTION);
        f.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        f.addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED);
        registerReceiver(receiver, f);

        cameras = getSystemService(CameraManager.class);
        try {
            for (String id : cameras.getCameraIdList()) {
                Boolean flash = cameras.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = cameras.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(flash) && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    torchCamera = id;
                    break;
                }
            }
            cameras.registerTorchCallback(torchCallback, main);
        } catch (CameraAccessException | RuntimeException ignored) {
        }
        NotifListener.watch(this);
        android.content.ContentResolver cr = getContentResolver();
        for (android.net.Uri u : new android.net.Uri[] {
                android.provider.Settings.Global.getUriFor(android.provider.Settings.Global.BLUETOOTH_ON),
                android.provider.Settings.Global.getUriFor(android.provider.Settings.Global.AIRPLANE_MODE_ON),
                android.provider.Settings.Global.getUriFor("mobile_data"),
                android.provider.Settings.System.getUriFor(android.provider.Settings.System.ACCELEROMETER_ROTATION),
                android.provider.Settings.System.getUriFor(android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE)}) {
            cr.registerContentObserver(u, false, tileObserver);
        }
        // Heat guard: when Android says the phone is getting warm, stop the video and the message
        // rotation until it cools down. The sidebar itself is mostly black, which costs nothing on OLED.
        PowerManager pm = getSystemService(PowerManager.class);
        thermal = status -> {
            boolean h = status >= PowerManager.THERMAL_STATUS_MODERATE;
            if (h == hot) return;
            hot = h;
            link.action(h ? Proto.A_THERMAL_HOT : Proto.A_THERMAL_OK);
        };
        pm.addThermalStatusListener(getMainExecutor(), thermal);
        hot = pm.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_MODERATE;
        main.postDelayed(idleCheck, IDLE_STOP_MS);
        main.postDelayed(ticker, 6000);
    }

    @Override
    public void onStatus(String status) {
        main.post(() -> {
            if (status.startsWith("media:")) {
                String data = status.substring("media:".length());
                int separator = data.indexOf('|');
            
                if (separator > 0) {
                    String mimeType = data.substring(0, separator);
                    String path = data.substring(separator + 1);
            
                    MediaScannerConnection.scanFile(
                            this,
                            new String[]{path},
                            new String[]{mimeType},
                            (scannedPath, uri) -> {
                                if (uri != null) {
                                    android.util.Log.i(
                                            "Kintline",
                                            "Media indexed: " + scannedPath);
                                } else {
                                    android.util.Log.w(
                                            "Kintline",
                                            "Media scan failed: " + scannedPath);
                                }
                            }
                    );
                }
            
                return;
            }
            switch (status) {
                case "recording_started":
                    internalRecording = true;
                    renderer.recording = true;
                    captureHaptic("recording_started");
                    break;
    
                case "recording_stopped":
                    internalRecording = false;
                    renderer.recording = false;
                    captureHaptic("recording_stopped");
                    break;
    
                case "screenshot_taken":
                    captureHaptic("screenshot");
                    break;
    
                case "recording_failed":
                    internalRecording = false;
                    renderer.recording = false;
                    captureHaptic("failed");
                    break;
    
                case "screenshot_failed":
                    captureHaptic("failed");
                    break;
            }
    
            requestRender();
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent != null ? intent.getAction() : null;
        if (ACTION_REFRESH.equals(a)) {
            loadSettings();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        instance = null;
        engineConnected = false;
        NotifListener.unwatch(this);
        mediaWatch.stop();
        try {
            getContentResolver().unregisterContentObserver(tileObserver);
        } catch (RuntimeException ignored) {
        }
        try {
            getSystemService(PowerManager.class).removeThermalStatusListener(thermal);
        } catch (RuntimeException ignored) {
        }
        try {
            unregisterReceiver(receiver);
        } catch (RuntimeException ignored) {
        }
        try {
            cameras.unregisterTorchCallback(torchCallback);
        } catch (RuntimeException ignored) {
        }
        main.removeCallbacksAndMessages(null);
        link.close();
        sender.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** Starts (or pokes) the service from the app. */
    static void start(Context c) {
        try {
            c.startForegroundService(new Intent(c, PanelService.class));
        } catch (RuntimeException e) {
            android.util.Log.w("Kintline", "could not start the panel service", e);
        }
    }

    /** Settings changed in the app: redraw with them. */
    static void refresh(Context c) {
        PanelService s = instance;
        if (s != null) s.loadSettings();
    }

    /** Sends a command through the live connection if there is one. Returns false if not. */
    static boolean command(byte type) {
        PanelService s = instance;
        if (s == null || !s.link.connected()) return false;
        s.link.command(type);
        return true;
    }

    /** Saves a change to the engine's config and asks it to reload (from any screen of the app). */
    static void changeConf(Context c, java.util.function.Consumer<Conf> change) {
        Conf k = Settings.conf(c);
        change.accept(k);
        Settings.applyBackground(c, k);
        Settings.save(c, k);
        refresh(c);
        new Thread(() -> {
            if (!command(Proto.RELOAD)) EngineLink.oneShot(k, Proto.RELOAD);
        }).start();
    }

    /** Puts the sidebar in edit mode (or takes it out, with null). */
    static void edit(EditListener l) {
        editor = l;
        PanelService s = instance;
        if (s == null) return;
        s.main.post(() -> {
            s.renderer.editing = l != null;
            s.renderer.selected = -1;
            s.renderer.dragBlock = -1;
            s.renderer.dragItem = -1;
            s.requestRender();
        });
    }

    static boolean running() {
        return instance != null;
    }

    /** Selects a block from the Customize page (-1 for none). */
    static void select(int index) {
        PanelService s = instance;
        if (s == null) return;
        s.main.post(() -> {
            s.renderer.selected = index;
            s.requestRender();
        });
    }

    private void loadSettings() {
        conf = Settings.conf(this);
        renderer.accent = conf.accent;
        renderer.blocks = Settings.blocks(this);
        renderer.buttons = Settings.buttons(this);
        renderer.tiles = Settings.tiles(this);
        renderer.use24h = Settings.use24h(this);
        // Apply additive dp offsets; zero preserves each element's original dimensions.
        renderer.appIconAdjustment = Settings.appIconAdjustmentDp(this);
        renderer.controlAdjustment = Settings.controlAdjustmentDp(this);
        renderer.clockAdjustment = Settings.clockAdjustmentDp(this);
        renderer.batteryAdjustment = Settings.batteryAdjustmentDp(this);
        renderer.notificationAdjustment = Settings.notificationAdjustmentDp(this);
        renderer.playerTextAdjustment = Settings.playerTextAdjustmentDp(this);
        if (renderer.selected >= renderer.blocks.size()) renderer.selected = -1;
        if (renderer.blocks.contains("apps")) loadApps();
        if (renderer.blocks.contains("player") || renderer.buttons.contains("playpause")) mediaWatch.start();
        else mediaWatch.stop();
        if (renderer.blocks.contains("tiles")) readTiles();
        File bg = Settings.background(this);
        renderer.setBackground(bg, Settings.backgroundDim(this), Settings.backgroundPosition(this, bg));
        if (Settings.applyBackground(this, conf) && link != null) link.command(Proto.RELOAD);
        updateNotification();
        requestRender();
    }

    // ---------------------------------------------------------------- blocks

    private void loadApps() {
        boolean launcherIcons = Settings.useLauncherAppIcons(this);
        if (launcherIcons != cachedLauncherIconMode) {
            appCache.clear();
            cachedLauncherIconMode = launcherIcons;
        }
        List<PanelRenderer.App> list = new ArrayList<>();
        for (String pkg : Settings.apps(this)) {
            PanelRenderer.App a = appCache.get(pkg);
            if (a == null) {
                a = appFor(this, pkg, launcherIcons);
                if (a == null) continue; // uninstalled
                appCache.put(pkg, a);
            }
            list.add(a);
        }
        renderer.apps = list;
    }

    /** An app's icon, small: its monochrome layer in white when it has one, else the icon in grey. */
    static PanelRenderer.App appFor(Context c, String pkg, boolean launcherIcons) {
        android.content.pm.PackageManager pm = c.getPackageManager();
        try {
            android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if (pm.getLaunchIntentForPackage(pkg) == null) return null;
            android.graphics.drawable.Drawable d = pm.getApplicationIcon(ai);
            PanelRenderer.App a = new PanelRenderer.App();
            a.pkg = pkg;
            a.label = pm.getApplicationLabel(ai).toString();
            int size = 144;
            Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(b);
            if (launcherIcons) {
                a.launcher = true;
                d.setBounds(0, 0, size, size);
                d.draw(cv);
            } else {
                android.graphics.drawable.Drawable mono = Build.VERSION.SDK_INT >= 33 && d instanceof android.graphics.drawable.AdaptiveIconDrawable
                        ? ((android.graphics.drawable.AdaptiveIconDrawable) d).getMonochrome() : null;
                if (mono != null) {
                    int out = size / 4; // the layer is 108 dp with a 72 dp visible middle
                    mono.setBounds(-out, -out, size + out, size + out);
                    mono.draw(cv);
                    a.mono = true;
                } else {
                    android.graphics.ColorMatrix gray = new android.graphics.ColorMatrix();
                    gray.setSaturation(0);
                    d.setColorFilter(new android.graphics.ColorMatrixColorFilter(gray));
                    d.setBounds(0, 0, size, size);
                    d.draw(cv);
                    d.setColorFilter(null);
                }
            }
            a.icon = b;
            return a;
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException e) {
            return null;
        }
    }

    private void readTiles() {
        if (!renderer.blocks.contains("tiles")) return;
        java.util.Set<String> now = QuickTiles.read(this);
        if (now.equals(renderer.tilesOn)) return;
        renderer.tilesOn = now;
        requestRender();
    }

    private final android.database.ContentObserver tileObserver = new android.database.ContentObserver(main) {
        @Override
        public void onChange(boolean selfChange) {
            readTiles();
        }
    };

    @Override
    public void onMedia(PanelRenderer.Media m) {
        renderer.media = m;
        requestRender();
    }

    // ---------------------------------------------------------------- message flash

    @Override
    public void onMessage() {
        main.post(this::messageArrived);
    }

    private void messageArrived() {
        if (hot || !Settings.flashMessages(this) || conf == null || !conf.enabled || !link.connected()) return;
        long now = SystemClock.uptimeMillis();
        if (geo != null && geo.screenOn) {
            startFlash();
            return;
        }
        // Screen off: flash as soon as it comes on. Turning it on ourselves is optional, and at most
        // twice a minute so a busy group chat can't keep the screen (and the phone) warm.
        pendingFlashAt = now;
        if (Settings.wakeForMessages(this) && now - lastWake > 30_000) {
            lastWake = now;
            wakeUnlessCovered();
        }
    }

    /**
     * Turns the screen on for the flash, unless the proximity sensor is covered (pocket, bag, face
     * down): lighting a screen nobody can see only costs battery and warmth.
     */
    private void wakeUnlessCovered() {
        android.hardware.SensorManager sm = getSystemService(android.hardware.SensorManager.class);
        android.hardware.Sensor prox = sm == null ? null : sm.getDefaultSensor(android.hardware.Sensor.TYPE_PROXIMITY);
        if (prox == null) {
            link.action(Proto.A_WAKE);
            return;
        }
        final boolean[] done = {false};
        android.hardware.SensorEventListener l = new android.hardware.SensorEventListener() {
            @Override
            public void onSensorChanged(android.hardware.SensorEvent e) {
                if (done[0]) return;
                done[0] = true;
                sm.unregisterListener(this);
                boolean covered = e.values[0] < Math.min(prox.getMaximumRange(), 5f);
                if (!covered) link.action(Proto.A_WAKE);
                else pendingFlashAt = SystemClock.uptimeMillis(); // flash when the user takes it out and the screen comes on
            }

            @Override
            public void onAccuracyChanged(android.hardware.Sensor sensor, int accuracy) {}
        };
        sm.registerListener(l, prox, android.hardware.SensorManager.SENSOR_DELAY_NORMAL, main);
        main.postDelayed(() -> { // no reading in time: show it anyway
            if (done[0]) return;
            done[0] = true;
            sm.unregisterListener(l);
            link.action(Proto.A_WAKE);
        }, 600);
    }

    private void startFlash() {
        pendingFlashAt = 0;
        selectedNotif = null;
        renderer.tickerIndex = 0; // show the new message
        flashStart = SystemClock.uptimeMillis();
        main.removeCallbacks(flashTick);
        flashTick.run();
    }

    /** Two quick pulses, about a second in all. */
    private final Runnable flashTick = new Runnable() {
        @Override
        public void run() {
            float t = (SystemClock.uptimeMillis() - flashStart) / 1000f;
            float f = Math.max(pulse(t), 0.7f * pulse(t - 0.42f));
            renderer.flash = t > 1.2f ? 0 : f;
            requestRender();
            if (t <= 1.2f) main.postDelayed(this, 33);
        }
    };

    private static float pulse(float t) {
        if (t < 0) return 0;
        if (t < 0.06f) return t / 0.06f;
        return (float) Math.exp(-(t - 0.06f) / 0.13f);
    }

    // ---------------------------------------------------------------- notification

    private void startInForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Kintline status", NotificationManager.IMPORTANCE_MIN);
        ch.setDescription("Shown while Kintline is drawing the sidebar");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private Notification buildNotification() {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        boolean connected = link != null && link.connected();
        boolean on = conf != null && conf.enabled;
        // Android 13+ shows this only if notifications are allowed, and Kintline never asks for that,
        // so normally nobody sees it. It exists because a foreground service must have one.
        String text = !connected ? "Waiting for the engine" : on ? "Sidebar is on" : "Sidebar is off";
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(com.poelys.kintline.R.drawable.ic_stat)
                .setContentTitle("Kintline")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
                .build();
    }

    private String shownNotification = "";

    /** Re-posts the status notification only when what it says changes (cheap for the system). */
    private void updateNotification() {
        String key = (link != null && link.connected()) + "/" + (conf != null && conf.enabled);
        if (key.equals(shownNotification)) return;
        shownNotification = key;
        try {
            getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification());
        } catch (RuntimeException ignored) {
        }
    }

    // ---------------------------------------------------------------- engine events

    @Override
    public void onEngine(boolean connected) {
        engineConnected = connected;
        if (connected) {
            lastConnected = SystemClock.uptimeMillis();
            link.action(hot ? Proto.A_THERMAL_HOT : Proto.A_THERMAL_OK);
        } else {
            lastGeometry = null;
            geo = null;
        }
        updateNotification();
    }

    @Override
    public void onGeometry(EngineLink.Geometry g) {
        if (g.aod && (geo == null || !geo.aod)) aodSent = null; // the engine wants a fresh dim sidebar
        boolean wokeUp = g.screenOn && !lastScreenOn;
        lastScreenOn = g.screenOn;
        geo = g;
        lastGeometry = g;
        if (wokeUp) {
            if (pendingFlashAt != 0 && SystemClock.uptimeMillis() - pendingFlashAt < 10_000) main.postDelayed(this::startFlash, 250);
            pendingFlashAt = 0;
            readTiles();
        }
        updateNotification();
        requestRender();
    }

    @Override
    public void onTurnedOff() {
        conf = Settings.conf(this);
        conf.enabled = false;
        Settings.save(this, conf);
        updateNotification();
    }

    @Override
    public void onTouch(int action, float x, float y) {
        if (renderer.editing) {
            main.removeCallbacks(longPressAction);
            editTouch(action, x, y);
            return;
        }

        String hit = renderer.hitAt(x, y);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                main.removeCallbacks(longPressAction);
                downHit = hit;
                longPressTriggered = false;
                renderer.pressed = hit;

                if (hit != null) {
                    haptic();
                    requestRender();

                    if (hit.equals("screenshot")) {
                        main.postDelayed(longPressAction, 300);
                    }
                }
                break;

            case MotionEvent.ACTION_MOVE:
                if (renderer.pressed != null && !renderer.pressed.equals(hit)) {
                    main.removeCallbacks(longPressAction);
                    renderer.pressed = null;
                    requestRender();
                }
                break;

            case MotionEvent.ACTION_UP:
                main.removeCallbacks(longPressAction);

                if (!longPressTriggered && downHit != null
                        && downHit.equals(hit) && renderer.pressed != null) {
                    fire(downHit);
                }

                renderer.pressed = null;
                downHit = null;
                longPressTriggered = false;
                requestRender();
                break;

            default:
                main.removeCallbacks(longPressAction);
                renderer.pressed = null;
                downHit = null;
                longPressTriggered = false;
                requestRender();
        }
    }

    @Override
    public void onNotifications(List<NotifListener.Item> items) {
        main.post(() -> {
            renderer.notifications = new ArrayList<>(items);
            if (selectedNotif != null && NotifListener.packageOf(selectedNotif) == null) selectedNotif = null;
            requestRender();
        });
    }

    // ---------------------------------------------------------------- editing on the sidebar

    /** Tap a block to choose it; drag a block to move it, off the sidebar to remove it; drag an item to reorder it. */
    private void editTouch(int action, float x, float y) {
        EngineLink.Geometry g = geo;
        if (g == null) return;
        boolean v = g.vertical();
        float s = v ? g.w : g.h;
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                downX = x;
                downY = y;
                dragging = false;
                downBlock = renderer.blockAt(x, y);
                int[] item = renderer.itemAt(x, y);
                downItemBlock = item == null ? -1 : item[0];
                downItem = item == null ? -1 : item[1];
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (downBlock < 0) return;
                if (!dragging) {
                    if (Math.hypot(x - downX, y - downY) < s * 0.15f) return;
                    dragging = true;
                    haptic();
                    if (downItem >= 0) {
                        renderer.dragKind = renderer.blocks.get(downItemBlock);
                        renderer.dragItem = downItem;
                    } else {
                        renderer.dragBlock = downBlock;
                        renderer.selected = downBlock;
                    }
                }
                if (renderer.dragBlock >= 0) {
                    renderer.dragOut = v ? (x > g.w * 1.3f || x < -g.w * 0.3f) : (y > g.h * 1.3f || y < -g.h * 0.3f);
                    int to = renderer.blockSlot(v ? y : x, renderer.dragBlock);
                    if (to != renderer.dragBlock) {
                        move(renderer.blocks, renderer.dragBlock, to);
                        renderer.dragBlock = to;
                        renderer.selected = to;
                        haptic();
                    }
                } else if (renderer.dragItem >= 0) {
                    int block = renderer.blocks.indexOf(renderer.dragKind);
                    int to = renderer.itemSlot(block, renderer.dragItem, v ? y : x);
                    if (to != renderer.dragItem) {
                        switch (renderer.dragKind) {
                            case "apps": move(renderer.apps, renderer.dragItem, to); break;
                            case "tiles": move(renderer.tiles, renderer.dragItem, to); break;
                            default: move(renderer.buttons, renderer.dragItem, to);
                        }
                        renderer.dragItem = to;
                        haptic();
                    }
                }
                requestRender();
                break;
            }
            case MotionEvent.ACTION_UP: {
                if (dragging && renderer.dragBlock >= 0) {
                    if (renderer.dragOut) {
                        renderer.blocks.remove(renderer.dragBlock);
                        renderer.selected = -1;
                    }
                    Settings.setBlocks(this, renderer.blocks);
                    loadSettings();
                    if (editor != null) editor.onStripChanged();
                } else if (dragging && renderer.dragItem >= 0) {
                    switch (renderer.dragKind) {
                        case "apps": {
                            List<String> pkgs = new ArrayList<>();
                            for (PanelRenderer.App a : renderer.apps) pkgs.add(a.pkg);
                            Settings.setApps(this, pkgs);
                            break;
                        }
                        case "tiles": Settings.setTiles(this, renderer.tiles); break;
                        default: Settings.setButtons(this, renderer.buttons);
                    }
                    if (editor != null) editor.onStripChanged();
                } else if (!dragging && downBlock >= 0) {
                    renderer.selected = downBlock;
                    haptic();
                    if (editor != null) editor.onBlockSelected(downBlock, renderer.blocks.get(downBlock));
                }
                endDrag();
                break;
            }
            default:
                if (dragging) loadSettings(); // cancelled: back to what is saved
                endDrag();
        }
    }

    private void endDrag() {
        dragging = false;
        downBlock = downItem = downItemBlock = -1;
        renderer.dragBlock = -1;
        renderer.dragItem = -1;
        renderer.dragKind = null;
        renderer.dragOut = false;
        requestRender();
    }

    private static <T> void move(List<T> list, int from, int to) {
        if (from < 0 || from >= list.size()) return;
        T x = list.remove(from);
        list.add(Math.max(0, Math.min(list.size(), to)), x);
    }

    // ---------------------------------------------------------------- actions

    private void fireLongPress(String id) {
        if ("screenshot".equals(id)) {
            link.action("capture-shot:" + Settings.capturePath(this));
            requestRender();
        }
    }

    private void fire(String id) {
        if (id.startsWith("app:")) {
            open(id.substring(4));
            return;
        }
        if (id.startsWith("qs:")) {
            String tile = id.substring(3);
            if (tile.equals("screenshot")) link.action("screenshot");
            else toggleTile(tile);
            return;
        }
        if (id.startsWith("media:")) {
            switch (id.substring(6)) {
                case "prev": mediaWatch.prev(); break;
                case "next": mediaWatch.next(); break;
                case "toggle": mediaWatch.toggle(); break;
                default:
                    if (renderer.media != null) open(renderer.media.pkg);
            }
            return;
        }
        if (id.startsWith("notif:")) {
            String key = id.substring(6);
            selectedNotif = key;

            List<NotifListener.Item> n = renderer.notifications;
            for (int i = 0; i < n.size(); i++) {
                if (n.get(i).key.equals(key)) {
                    renderer.tickerIndex = i;
                    break;
                }
            }
            requestRender();
            return;
        }
        if (id.startsWith("notiftext:")) {
            openNotification(id.substring(10));
            return;
        }
        switch (id) {
            case "ticker": {
                NotifListener.Item t = renderer.currentTicker();
                if (t != null) openNotification(t.key);
                break;
            }
            case "torch":
                if (torchCamera != null) {
                    try {
                        cameras.setTorchMode(torchCamera, !renderer.torchOn);
                    } catch (CameraAccessException | RuntimeException ignored) {
                    }
                }
                break;
            case "playpause":
                mediaWatch.toggle();
                break;
            case "volup":
            case "voldown":
                getSystemService(AudioManager.class).adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        id.equals("volup") ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                break;
            case "screenrecord":
                if (internalRecording) {
                    link.action(Proto.A_RECORD_STOP);
                    internalRecording = false;
                } else {
                    String path = Settings.capturePath(this);
                    int resolution = Settings.captureResolution(this);
                    int fps = Settings.captureFps(this);

                    link.action("record-start:" + path + "|" + resolution + "|" + fps);
                    internalRecording = true;
                }

                requestRender();
                break;
            default:
                link.action(id); // back, home, recents, notifications, quicksettings, screenshot, lock
        }
    }

    private void toggleTile(String t) {
        if (t.equals("screenshot")) {
            link.action("screenshot");
            return;
        }
        if (t.equals("torch")) {
            fire("torch");
            return;
        }
        boolean on = !renderer.tilesOn.contains(t);
        java.util.Set<String> next = new java.util.HashSet<>(renderer.tilesOn);
        if (on) next.add(t);
        else next.remove(t);
        renderer.tilesOn = next; // show it right away; the real state follows
        requestRender();
        link.action(Proto.A_QS + t + ":" + (on ? "on" : "off"));
        main.postDelayed(this::readTiles, 900);
        main.postDelayed(this::readTiles, 2500);
    }

    private void open(String pkg) {
        if (pkg != null) link.action(Proto.A_LAUNCH + pkg);
    }

    private void openNotification(String key) {
        for (NotifListener.Item item : renderer.notifications) {
            if (!item.key.equals(key)) continue;

            PendingIntent intent = NotifListener.activeContentIntent(key);

            if (intent == null) {
                android.util.Log.w(
                        "Kintline",
                        "No active contentIntent for notification: " + item.pkg
                );
                return;
            }

            try {
                ActivityOptions options = ActivityOptions.makeBasic();

                if (Build.VERSION.SDK_INT >= 34) {
                    options.setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    );
                }

                intent.send(
                        this, 0, null, null, null, null, options.toBundle()
                );
                
                // Only dismiss after the notification intent was sent successfully.
                NotifListener.dismissNotification(key);

            } catch (PendingIntent.CanceledException e) {
                android.util.Log.w(
                        "Kintline",
                        "Notification PendingIntent cancelled; launching app: "
                                + item.pkg
                );

                // Use Kintline's existing root-based app launcher.
                open(item.pkg);

            } catch (RuntimeException e) {
                android.util.Log.e(
                        "Kintline",
                        "Could not open notification from " + item.pkg,
                        e
                );
            }

            return;
        }
    }

    private void haptic() {
        try {
            Vibrator v = getSystemService(Vibrator.class);
            if (v != null && v.hasVibrator()) v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK));
        } catch (RuntimeException ignored) {
        }
    }

    private void captureHaptic(String action) {
        try {
            Vibrator v = getSystemService(Vibrator.class);
            if (v == null || !v.hasVibrator()) return;
    
            long[] timings;
            int[] amplitudes;
    
            switch (action) {
                case "screenshot":
                    // One firm pulse
                    timings = new long[]{0, 110};
                    amplitudes = new int[]{0, 220};
                    break;
    
                case "recording_started":
                    // Two distinct pulses
                    timings = new long[]{0, 75, 90, 75};
                    amplitudes = new int[]{0, 230, 0, 230};
                    break;
    
                case "recording_stopped":
                    // One longer pulse
                    timings = new long[]{0, 190};
                    amplitudes = new int[]{0, 255};
                    break;
    
                case "failed":
                    // Three short warning pulses
                    timings = new long[]{0, 45, 55, 45, 55, 45};
                    amplitudes = new int[]{0, 180, 0, 180, 0, 180};
                    break;
    
                default:
                    return;
            }
    
            v.vibrate(VibrationEffect.createWaveform(
                    timings, amplitudes, -1));
    
        } catch (RuntimeException ignored) {
        }
    }

    // ---------------------------------------------------------------- drawing

    private void requestRender() {
        if (renderQueued) return;
        renderQueued = true;
        main.postDelayed(this::render, 16);
    }

    private void render() {
        renderQueued = false;
        EngineLink.Geometry g = geo;
        if (g == null || g.w <= 0 || g.h <= 0 || !link.connected()) return;
        final boolean aod = !g.screenOn && g.aod;
        if (!g.screenOn && !aod) return;
        if (sending.get()) {
            requestRender(); // previous frame still on its way; try again shortly
            return;
        }
        Bitmap b;
        if (aod) {
            // Every new picture costs a display refresh: only send one when something on it changed.
            String key = renderer.aodKey(g);
            if (key.equals(aodSent)) return;
            aodSent = key;
            b = aodBitmap = renderer.renderAod(g, aodBitmap);
        } else {
            b = bitmap = renderer.render(g, bitmap);
        }
        int n = g.w * g.h * 4;
        if (pixels == null || pixels.length != n) pixels = new byte[n];
        ByteBuffer buf = ByteBuffer.wrap(pixels);
        b.copyPixelsToBuffer(buf);
        final byte[] px = pixels;
        final int w = g.w, h = g.h;
        sending.set(true);
        sender.execute(() -> {
            boolean sent = link.sendFrame(w, h, px, aod);
            sending.set(false);
            if (!sent && aod) main.post(() -> aodSent = null);
        });
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            // Rotate the message shown on the sidebar, unless the user picked one.
            if (!hot && selectedNotif == null && renderer.notifications.size() > 1 && geo != null && geo.screenOn && geo.shiftOn) {
                renderer.tickerIndex++;
                requestRender();
            }
            main.postDelayed(this, 8000);
        }
    };

    private final Runnable idleCheck = new Runnable() {
        @Override
        public void run() {
            if (!link.connected() && SystemClock.uptimeMillis() - lastConnected > IDLE_STOP_MS) {
                stopSelf(); // no engine: nothing to draw. The engine starts us again when it comes up.
                return;
            }
            main.postDelayed(this, 10_000);
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (Intent.ACTION_SHUTDOWN.equals(a)) {
                // Phone is powering off: have the engine restore the screen right now.
                PendingResult r = goAsync();
                new Thread(() -> {
                    if (!command(Proto.RESTORE_NOW)) EngineLink.oneShot(conf, Proto.RESTORE_NOW);
                    SystemClock.sleep(600);
                    r.finish();
                }).start();
                return;
            }
            if (Intent.ACTION_BATTERY_CHANGED.equals(a)) {
                int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                int pct = level < 0 ? -1 : Math.round(level * 100f / Math.max(1, scale));
                boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
                if (pct == renderer.battery && charging == renderer.charging) return;
                renderer.battery = pct;
                renderer.charging = charging;
            }
            if (a != null && (a.equals(android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION)
                    || a.equals(android.location.LocationManager.MODE_CHANGED_ACTION)
                    || a.equals(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                    || a.equals(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED))) {
                readTiles();
                return;
            }
            if (Intent.ACTION_TIME_CHANGED.equals(a) || Intent.ACTION_TIMEZONE_CHANGED.equals(a)) {
                renderer.use24h = Settings.use24h(c);
            }
            requestRender();
        }
    };

    private final CameraManager.TorchCallback torchCallback = new CameraManager.TorchCallback() {
        @Override
        public void onTorchModeChanged(String cameraId, boolean enabled) {
            if (!cameraId.equals(torchCamera)) return;
            renderer.torchOn = enabled;
            requestRender();
        }
    };
}

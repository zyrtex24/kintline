// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.Looper;

import com.poelys.kintline.shared.Conf;
import com.poelys.kintline.shared.Proto;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** The app's end of the local unix-domain connection to the engine. Reconnects on its own. */
public final class EngineLink {
    public interface Listener {
        default void onEngine(boolean connected) {}
        default void onGeometry(Geometry g) {}
        default void onTouch(int action, float x, float y) {}
        default void onTurnedOff() {}
        default void onStatus(String status) {}
    }

    /** What the engine told us about the strip. */
    public static final class Geometry {
        public int w, h, uiSide, rotation, offZone, band;
        public boolean screenOn, shiftOn;
        /** The screen shows the Always On Display and the engine wants the dim strip for it. */
        public boolean aod;

        public boolean vertical() {
            return h >= w;
        }
    }

    private final Conf conf;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running = true;
    /** Protocol of the engine we are talking to (see {@link Proto#PROTOCOL}); 1 until it says. */
    private volatile int engineProtocol = 1;
    private volatile DataOutputStream out;
    private volatile LocalSocket socket;
    private volatile boolean connected;

    public EngineLink(Conf conf, Listener listener) {
        this.conf = conf;
        this.listener = listener;
        Thread t = new Thread(this::loop, "engine-link");
        t.setDaemon(true);
        t.start();
    }

    public boolean connected() {
        return connected;
    }

    private void loop() {
        while (running) {
            try (LocalSocket s = new LocalSocket()) {
                s.connect(new LocalSocketAddress(Conf.socketName(conf.port), LocalSocketAddress.Namespace.ABSTRACT));
                socket = s;
                DataOutputStream o = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 1 << 16));
                o.writeByte(Proto.HELLO);
                o.writeUTF(conf.token);
                o.flush();
                engineProtocol = 1;
                out = o;
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
                setConnected(true);
                read(in);
            } catch (IOException ignored) {
            } finally {
                out = null;
                socket = null;
                setConnected(false);
            }
            if (running) sleep(1500);
        }
    }

    private void read(DataInputStream in) throws IOException {
        while (running) {
            byte type = in.readByte();
            switch (type) {
                case Proto.VERSION:
                    engineProtocol = in.readInt();
                    break;
                case Proto.GEOMETRY: {
                    Geometry g = new Geometry();
                    g.w = in.readInt(); g.h = in.readInt(); g.uiSide = in.readInt(); g.rotation = in.readInt();
                    g.screenOn = in.readBoolean(); g.shiftOn = in.readBoolean();
                    g.offZone = in.readInt(); g.band = in.readInt();
                    if (engineProtocol >= 2) g.aod = in.readBoolean();
                    main.post(() -> listener.onGeometry(g));
                    break;
                }
                case Proto.TOUCH: {
                    int a = in.readInt();
                    float x = in.readFloat(), y = in.readFloat();
                    main.post(() -> listener.onTouch(a, x, y));
                    break;
                }
                case Proto.TURNED_OFF:
                    main.post(listener::onTurnedOff);
                    break;
                case Proto.STATUS: {
                    String status = in.readUTF();
                    main.post(() -> listener.onStatus(status));
                    break;
                }
                default:
                    throw new IOException("unknown message " + type);
            }
        }
    }

    private void setConnected(boolean c) {
        if (connected == c) return;
        connected = c;
        main.post(() -> listener.onEngine(c));
    }

    /** Sends a panel frame. Drops it if a previous one is still being written. */
    public boolean sendFrame(int w, int h, byte[] rgba, boolean aod) {
        DataOutputStream o = out;
        if (o == null || (aod && engineProtocol < 2)) return false;
        synchronized (this) {
            try {
                o.writeByte(aod ? Proto.FRAME_AOD : Proto.FRAME);
                o.writeInt(w);
                o.writeInt(h);
                o.writeInt(rgba.length);
                o.write(rgba);
                o.flush();
                return true;
            } catch (IOException e) {
                return false;
            }
        }
    }

    public void action(String a) {
        send(Proto.ACTION, a);
    }

    public void command(byte type) {
        send(type, null);
    }

    private void send(byte type, String arg) {
        DataOutputStream o = out;
        if (o == null) return;
        new Thread(() -> {
            synchronized (this) {
                try {
                    o.writeByte(type);
                    if (arg != null) o.writeUTF(arg);
                    o.flush();
                } catch (IOException ignored) {
                }
            }
        }, "engine-send").start();
    }

    public void close() {
        running = false;
        LocalSocket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** Connect, send one command, disconnect. Blocking; returns whether an engine answered. */
    public static boolean oneShot(Conf conf, byte type) {
        try (LocalSocket s = new LocalSocket()) {
            s.connect(new LocalSocketAddress(Conf.socketName(conf.port), LocalSocketAddress.Namespace.ABSTRACT));
            DataOutputStream o = new DataOutputStream(s.getOutputStream());
            o.writeByte(Proto.HELLO);
            o.writeUTF(conf.token);
            o.writeByte(type);
            o.flush();
            sleep(type == Proto.RESTORE_NOW ? 900 : 150); // give the engine time to act before we hang up
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Is an engine listening right now? */
    public static boolean alive(Conf conf) {
        try (LocalSocket s = new LocalSocket()) {
            s.connect(new LocalSocketAddress(Conf.socketName(conf.port), LocalSocketAddress.Namespace.ABSTRACT));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}

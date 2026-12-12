// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import java.io.File;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import com.poelys.kintline.shared.Conf;

/**
 * Engine entry point. Runs with root privileges via app_process:
 *
 *   CLASSPATH=$(pm path PACKAGE | cut -d: -f2) app_process /system/bin --nice-name=kintline_engine \
 *       com.poelys.kintline.engine.Main [config dir]
 *
 * The app writes start.sh with exactly this into its files dir.
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        File dir = new File(args.length > 0 ? args[0] : Conf.DEFAULT_DIR);
        Conf conf = Conf.load(dir);
        if (alreadyRunning(conf.port)) {
            Log.i("an engine is already running on port " + conf.port + "; exiting");
            return;
        }
        Engine engine = new Engine(dir);
        Runtime.getRuntime().addShutdownHook(new Thread(engine::restoreNow, "restore"));
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            Log.e("crash in " + t.getName(), e);
            engine.restoreNow();
            System.exit(1);
        });
        try {
            engine.run();
        } catch (Throwable e) {
            Log.e("engine stopped", e);
            engine.restoreNow();
            System.exit(1);
        }
    }

    private static boolean alreadyRunning(int port) {
        try (LocalSocket s = new LocalSocket()) {
            s.connect(new LocalSocketAddress(Conf.socketName(port), LocalSocketAddress.Namespace.ABSTRACT));
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}

package io.boolforge.thoriumsyncdesktop;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * Runtime configuration, read from a plain text file so it can be tweaked on the device
 * without rebuilding the module:
 *
 *   /data/data/org.chromium.thorium/files/thorium_sync_desktop.conf
 *
 * Supported keys (all optional):
 *   force_web_signin=true|false   force the web sign-in flow on "Add account" (default true)
 *   verbose=true|false            verbose logging (default true)
 */
final class Config {

    static final String CONF_NAME = "thorium_sync_desktop.conf";
    static final String CONF_PATH = "files/" + CONF_NAME;

    static boolean FORCE_WEB_SIGNIN = true;
    static boolean VERBOSE = true;

    private Config() {}

    static void load(Context ctx) {
        if (ctx == null) {
            return;
        }
        File f = new File(ctx.getFilesDir(), CONF_NAME);
        if (!f.exists()) {
            ThoriumSyncDesktop.verbose("config file absent, using defaults");
            return;
        }
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                switch (key) {
                    case "force_web_signin":
                        FORCE_WEB_SIGNIN = Boolean.parseBoolean(value);
                        break;
                    case "verbose":
                        VERBOSE = Boolean.parseBoolean(value);
                        break;
                    default:
                        ThoriumSyncDesktop.verbose("unknown config key: " + key);
                        break;
                }
            }
        } catch (Throwable t) {
            ThoriumSyncDesktop.log("config read failed: " + t);
        }
    }
}

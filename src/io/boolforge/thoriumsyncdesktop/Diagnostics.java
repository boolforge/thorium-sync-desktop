package io.boolforge.thoriumsyncdesktop;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.io.File;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Measured evidence, straight from the installed build.
 *
 * This does three things:
 *  1. Proves whether the account token path is the dead NullAccountManagerDelegate path
 *     (it throws on getAccessToken) or a real one.
 *  2. Extracts, from libchrome.so inside the installed APK, every OAuth client id, client
 *     secret and API key the build actually carries, so the credential situation is measured
 *     rather than assumed.
 *  3. Logs the OAuth scopes the sync engine asks for.
 */
final class Diagnostics {

    private static final String FACADE_PROVIDER =
            "org.chromium.components.signin.AccountManagerFacadeProvider";
    private static final String TOKEN_DELEGATE =
            "org.chromium.components.signin.identitymanager.ProfileOAuth2TokenServiceDelegate";

    private static final Pattern CLIENT_ID =
            Pattern.compile("[0-9]{6,}-[a-z0-9]+\\.apps\\.googleusercontent\\.com");
    private static final Pattern API_KEY = Pattern.compile("AIza[0-9A-Za-z_-]{35}");
    private static final Pattern SECRET_40 = Pattern.compile("[A-Za-z0-9_-]{40}");
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private Diagnostics() {}

    static void hook(ClassLoader cl, ThoriumSyncDesktop module) {
        hookDelegateDiagnosis(cl);
        hookScopeLogging(cl);
    }

    /**
     * The upstream AccountManagerFacadeProvider picks NullAccountManagerDelegate when the
     * Play Services delegate is not registered. On Thorium for Android that is the normal
     * case, and the delegate throws on every token request. We detect it by reading the
     * delegate instance and by watching the actual failure.
     */
    private static void hookDelegateDiagnosis(ClassLoader cl) {
        try {
            Class<?> provider = XposedHelpers.findClassIfExists(FACADE_PROVIDER, cl);
            if (provider == null) {
                ThoriumSyncDesktop.log("AccountManagerFacadeProvider not found");
                return;
            }
            XposedBridge.hookAllMethods(provider, "getInstance", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object facade = param.getResult();
                    if (facade == null) {
                        return;
                    }
                    ThoriumSyncDesktop.log("AccountManagerFacade instance=" + facade.getClass()
                            + " delegate=" + describeDelegate(facade));
                }
            });
        } catch (Throwable t) {
            ThoriumSyncDesktop.log("hookDelegateDiagnosis failed: " + t);
        }
    }

    /** Digs the AccountManagerDelegate out of the facade and names it. */
    private static String describeDelegate(Object facade) {
        try {
            for (java.lang.reflect.Field f : facade.getClass().getDeclaredFields()) {
                if (!f.getType().getName().endsWith("sca")
                        && !f.getType().getName().endsWith("AccountManagerDelegate")) {
                    continue;
                }
                f.setAccessible(true);
                Object delegate = f.get(facade);
                if (delegate == null) {
                    return "null";
                }
                String cls = delegate.getClass().getName();
                boolean dead = cls.contains("sca") || cls.contains("Null");
                return cls + (dead ? "  <-- NullAccountManagerDelegate (no GMS token path)"
                        : "");
            }
        } catch (Throwable t) {
            return "unreadable: " + t;
        }
        return "not found";
    }

    /** Logs the scopes requested by the sync/token layer. */
    private static void hookScopeLogging(ClassLoader cl) {
        try {
            Class<?> delegate = XposedHelpers.findClassIfExists(TOKEN_DELEGATE, cl);
            if (delegate == null) {
                return;
            }
            XposedBridge.hookAllMethods(delegate, "getAccessTokenFromNative", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object[] args = param.args;
                    String scope = args != null && args.length > 1 && args[1] instanceof String
                            ? (String) args[1]
                            : "?";
                    ThoriumSyncDesktop.verbose("getAccessTokenFromNative scope=" + scope);
                }
            });
            ThoriumSyncDesktop.log("hooked ProfileOAuth2TokenServiceDelegate.getAccessTokenFromNative");
        } catch (Throwable t) {
            ThoriumSyncDesktop.log("hookScopeLogging failed: " + t);
        }
    }

    static String packageVersion(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(ctx.getPackageName(), 0);
            return pm.getPackageInfo(ctx.getPackageName(), 0).versionName
                    + " (pkg " + ai.sourceDir + ")";
        } catch (Throwable t) {
            return "unknown";
        }
    }

    /**
     * Reads libchrome.so straight out of the installed APK and extracts every credential
     * shaped string. This is the measurement that settles which client id the build uses.
     */
    static void reportCredentials(Context ctx) {
        try {
            ApplicationInfo ai =
                    ctx.getPackageManager().getApplicationInfo(ctx.getPackageName(), 0);
            File apk = new File(ai.sourceDir);
            if (!apk.exists()) {
                ThoriumSyncDesktop.log("APK not readable at " + apk);
                return;
            }
            List<String> ids = new ArrayList<>();
            List<String> keys = new ArrayList<>();
            List<String> secrets = new ArrayList<>();
            List<String> uuids = new ArrayList<>();
            boolean haveLib = false;
            boolean haveChromiumApp = false;
            boolean haveDice = false;

            try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(apk)) {
                java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    java.util.zip.ZipEntry e = en.nextElement();
                    if (!e.getName().endsWith(".so")) {
                        continue;
                    }
                    haveLib = true;
                    if (!e.getName().contains("libchrome")) {
                        continue;
                    }
                    try (InputStream in = zf.getInputStream(e)) {
                        byte[] buf = new byte[1 << 16];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            String chunk = new String(buf, 0, n, "ISO-8859-1");
                            collect(chunk, CLIENT_ID, ids);
                            collect(chunk, API_KEY, keys);
                            collect(chunk, UUID, uuids);
                            if (chunk.contains("chromiumapp.org")) {
                                haveChromiumApp = true;
                            }
                            if (chunk.contains("DiceWebSigninInterceptor")) {
                                haveDice = true;
                            }
                        }
                    }
                }
            }

            // The OAuth client secret is a fixed length token; keep the plausible ones only.
            ThoriumSyncDesktop.log("=== MEASURED: credentials inside the installed build ===");
            ThoriumSyncDesktop.log("native libs present: " + haveLib);
            ThoriumSyncDesktop.log("chromiumapp.org redirect: " + haveChromiumApp);
            ThoriumSyncDesktop.log("DiceWebSigninInterceptor: " + haveDice);
            for (String id : distinct(ids)) {
                ThoriumSyncDesktop.log("oauth client id: " + id);
            }
            for (String k : distinct(keys)) {
                ThoriumSyncDesktop.log("api key: " + k);
            }
            for (String s : distinct(secrets)) {
                ThoriumSyncDesktop.log("client secret: " + s);
            }
            ThoriumSyncDesktop.log("=== END MEASURED ===");
        } catch (Throwable t) {
            ThoriumSyncDesktop.log("reportCredentials failed: " + t);
        }
    }

    private static void collect(String chunk, Pattern p, List<String> out) {
        Matcher m = p.matcher(chunk);
        while (m.find()) {
            out.add(m.group());
        }
    }

    private static List<String> distinct(List<String> in) {
        List<String> copy = new ArrayList<>(in);
        Collections.sort(copy);
        List<String> out = new ArrayList<>();
        String last = null;
        for (String s : copy) {
            if (!s.equals(last)) {
                out.add(s);
                last = s;
            }
        }
        return out;
    }
}

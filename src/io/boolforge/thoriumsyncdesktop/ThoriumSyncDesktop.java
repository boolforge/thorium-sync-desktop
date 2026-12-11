package io.boolforge.thoriumsyncdesktop;

import android.content.Context;

import java.lang.reflect.Method;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Thorium Sync Desktop - LSPosed module for Thorium for Android (org.chromium.thorium).
 *
 * What this module does:
 *  1. Forces the desktop-style WEB sign-in flow when the user starts "Add account",
 *     so a Google account can be added on devices without Play Services.
 *  2. Reports the OAuth client id, client secret and API key that the installed build
 *     actually carries, straight out of libchrome.so, so the real credential situation
 *     is measured instead of guessed.
 *  3. Logs the OAuth scopes that the sync engine requests.
 *
 * It does NOT recompile anything and it does NOT fabricate tokens.
 */
public final class ThoriumSyncDesktop implements IXposedHookLoadPackage {

    public static final String TAG = "[ThoriumSyncDesktop] ";

    private static final String TARGET_PKG = "org.chromium.thorium";
    private static final String SIGNIN_BRIDGE = "org.chromium.chrome.browser.signin.SigninBridge";
    private static final String FACADE_PROVIDER =
            "org.chromium.components.signin.AccountManagerFacadeProvider";
    private static final String TOKEN_DELEGATE =
            "org.chromium.components.signin.identitymanager.ProfileOAuth2TokenServiceDelegate";

    private Context mContext;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        final ClassLoader cl = lpparam.classLoader;
        XposedBridge.log(TAG + "loaded into " + lpparam.processName);

        hookContext(cl);
        ChromeSignin.hook(cl, this);
        Diagnostics.hook(cl, this);
    }

    /** Grabs the browser context so the module can read the APK and the on-disk config. */
    private void hookContext(ClassLoader cl) {
        try {
            Class<?> appClass =
                    XposedHelpers.findClassIfExists("android.app.Application", cl);
            if (appClass == null) {
                return;
            }
            XposedBridge.hookAllMethods(appClass, "attachBaseContext", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object app = param.thisObject;
                    if (app instanceof android.app.Application) {
                        mContext = ((android.app.Application) app).getApplicationContext();
                        onContextReady(mContext);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "context hook failed: " + t);
        }
    }

    private void onContextReady(Context ctx) {
        if (ctx == null) {
            return;
        }
        Config.load(ctx);
        XposedBridge.log(TAG + "package=" + ctx.getPackageName()
                + " version=" + Diagnostics.packageVersion(ctx)
                + " forceWebSignin=" + Config.FORCE_WEB_SIGNIN
                + " verbose=" + Config.VERBOSE);
        Diagnostics.reportCredentials(ctx);
    }

    Context context() {
        return mContext;
    }

    static void log(String msg) {
        XposedBridge.log(TAG + msg);
    }

    static void verbose(String msg) {
        if (Config.VERBOSE) {
            XposedBridge.log(TAG + msg);
        }
    }

    /** Kept for readability at the call sites that reflect over the Chromium classes. */
    static Method findMethod(Class<?> clazz, String name, Class<?>... params) {
        try {
            return clazz.getDeclaredMethod(name, params);
        } catch (Throwable t) {
            return null;
        }
    }
}

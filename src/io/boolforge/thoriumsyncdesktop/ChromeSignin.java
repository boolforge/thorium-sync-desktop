package io.boolforge.thoriumsyncdesktop;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Forces the desktop-style WEB sign-in flow.
 *
 * Thorium for Android is a Chromium build without Play Services, so its account picker
 * (AccountManagerFacade) is backed by NullAccountManagerDelegate: the GMS token path is
 * dead and every getAccessToken call throws
 * "NullAccountManagerDelegate does not implement getAccessToken".
 *
 * Chromium does however ship the full desktop web sign-in machinery: SigninBridge exposes
 * openAccountPickerBottomSheetForWebSignin(), the native side has DiceWebSigninInterceptor
 * and the chromiumapp.org redirect, and the OAuth2 code exchange runs natively.
 *
 * So the patch is surgical: when the user starts "Add account", we let the browser open the
 * WEB sign-in picker instead of the (non functional) account list.
 */
final class ChromeSignin {

    private static final String SIGNIN_BRIDGE = "org.chromium.chrome.browser.signin.SigninBridge";

    private ChromeSignin() {}

    static void hook(ClassLoader cl, ThoriumSyncDesktop module) {
        hookStartAddAccountFlow(cl);
        hookWebSigninTracker(cl);
    }

    /**
     * SigninBridge.startAddAccountFlow(Tab, String, GURL, String) is the entry point of the
     * account picker. It is rewritten to open the web sign-in picker instead.
     */
    private static void hookStartAddAccountFlow(ClassLoader cl) {
        try {
            Class<?> bridge = XposedHelpers.findClassIfExists(SIGNIN_BRIDGE, cl);
            if (bridge == null) {
                ThoriumSyncDesktop.log("SigninBridge not found");
                return;
            }
            Class<?> tabClass =
                    XposedHelpers.findClassIfExists("org.chromium.chrome.browser.tab.Tab", cl);
            Class<?> gurlClass = XposedHelpers.findClassIfExists("org.chromium.url.GURL", cl);
            if (tabClass == null || gurlClass == null) {
                ThoriumSyncDesktop.log("Tab/GURL classes not found");
                return;
            }

            XposedBridge.hookAllMethods(bridge, "startAddAccountFlow", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!Config.FORCE_WEB_SIGNIN) {
                        return;
                    }
                    try {
                        Object[] args = param.args;
                        Object tab = args != null && args.length > 0 ? args[0] : null;
                        Object gurl = args != null && args.length > 2 ? args[2] : null;
                        if (tab == null) {
                            return;
                        }
                        Method open = openWebSigninPicker(bridge, tabClass, gurlClass);
                        if (open == null) {
                            return;
                        }
                        ThoriumSyncDesktop.log(
                                "startAddAccountFlow intercepted -> opening web sign-in picker");
                        open.setAccessible(true);
                        // openAccountPickerBottomSheetForWebSignin(Tab, GURL, CoreAccountId);
                        // the CoreAccountId is null for a fresh sign-in.
                        Class<?>[] params = open.getParameterTypes();
                        Object[] callArgs = new Object[params.length];
                        callArgs[0] = tab;
                        if (params.length > 1) {
                            callArgs[1] = gurl;
                        }
                        open.invoke(null, callArgs);
                        // Swallow the original call: the account list is useless without GMS.
                        param.setResult(null);
                    } catch (Throwable t) {
                        ThoriumSyncDesktop.log("startAddAccountFlow hook error: " + t);
                    }
                }
            });
            ThoriumSyncDesktop.log("hooked SigninBridge.startAddAccountFlow");
        } catch (Throwable t) {
            ThoriumSyncDesktop.log("hookStartAddAccountFlow failed: " + t);
        }
    }

    /**
     * Finds openAccountPickerBottomSheetForWebSignin(Tab, GURL, CoreAccountId).
     * The third parameter is the CoreAccountId; for a fresh sign-in it may be null, so we look
     * the method up by name and parameter count instead of by an exact signature.
     */
    private static Method openWebSigninPicker(
            Class<?> bridge, Class<?> tabClass, Class<?> gurlClass) {
        Method fallback = null;
        for (Method m : bridge.getDeclaredMethods()) {
            if (!"openAccountPickerBottomSheetForWebSignin".equals(m.getName())) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 3 && p[0] == tabClass && p[1] == gurlClass) {
                return m;
            }
            fallback = m;
        }
        return fallback;
    }

    /**
     * WebSigninTrackerBridge.onSigninResult(Callback, int) reports the outcome of the web
     * sign-in. We log it so the result of the forced flow is observable in logcat.
     */
    private static void hookWebSigninTracker(ClassLoader cl) {
        try {
            Class<?> tracker = XposedHelpers.findClassIfExists(
                    "org.chromium.chrome.browser.signin.services.WebSigninTrackerBridge", cl);
            if (tracker == null) {
                return;
            }
            XposedBridge.hookAllMethods(tracker, "onSigninResult", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object[] args = param.args;
                    int code = args != null && args.length > 1 && args[1] instanceof Integer
                            ? (Integer) args[1]
                            : -1;
                    ThoriumSyncDesktop.log("web sign-in result code=" + code);
                }
            });
            ThoriumSyncDesktop.log("hooked WebSigninTrackerBridge.onSigninResult");
        } catch (Throwable t) {
            ThoriumSyncDesktop.log("hookWebSigninTracker failed: " + t);
        }
    }
}

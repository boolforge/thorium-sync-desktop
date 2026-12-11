# INFORME - Thorium Sync Desktop (LSPosed, no browser recompile)

**Repo:** https://github.com/boolforge/thorium-sync-desktop (private)
**CI:** GitHub Actions "Build" - green on every commit so far.
**APK:** `thorium-sync-desktop-v1.0.0.apk` (local build, sha256
`8dc302789416cb241de20b563b8b9db7f40785fb9d572b2a2a55dc85520d08e8`).

---

## 1. What was asked

Enable Google Sync on Thorium for Android using the desktop OAuth flow, WITHOUT recompiling
the browser - i.e. by runtime patching, in the style of the existing LSPosed modules
(`boolforge/thorium-toolbar-fix`, `boolforge/agy-systemui-opt`).

## 2. What was measured (before writing code)

Artifacts:

- `Thorium_base.apk` - 354,846,187 bytes,
  sha256 `5b43b37f669ff45885bd3e8256c2aee8fec011bdf1fb3385ec18dc7c28b6e474`,
  Chromium stable 812704104 / M158.
- `lib/arm64-v8a/libchrome.so` - 198,445,640 bytes.
- Thorium desktop binary - `thorium-browser_138.0.7204.303-1_amd64.deb`, 281,718,208 bytes.

### 2.1 The desktop OAuth credentials are ALREADY in the Android APK

Byte counts inside the Android `libchrome.so`:

| String | Count |
|---|---|
| `77185425430.apps.googleusercontent.com` (desktop Chromium client id) | 1 |
| `OTJgUOQcT7lO7GsGZq2G4IlT` (desktop Chromium client secret) | 1 |
| `440925447803-avn2sj1kc099s0r7v62je5s339mu0am1.apps.googleusercontent.com` (mobile id) | 1 |
| `Bgur6DFiOMM1h8x-AQpuTQlK` (mobile secret) | 1 |
| `ce04d119-129f-404e-b4fe-6b913fffb6cb` | 1 |
| `AcC4W-8sSjjrTqIt3-2S7f6NbHH0` (old official Chrome secret) | 0 |
| `771854014628` (old official Chrome id) | 0 |

The desktop binary carries the identical set. The only delta between the two builds is the
API key: Android `AIzaSyBOti4mM-6x9WDnZIjIeyEU21OpBXqWBgw`, desktop
`AIzaSyCbsbvGCe7C9mCtdaTycZB2eUFuzsYKG_E`.

**=> Step 2 of the original plan (extract desktop keys, compile them into the APK) is
UNNECESSARY. There is nothing to extract and nothing to compile.**

### 2.2 The real blocker: no Play Services token path

- `com.google.android.gms` references in the Android `.so`: **0**.
- Decompiled `AccountManagerFacadeProvider` resolves to `NullAccountManagerDelegate`.
- Every token request throws
  `UnsupportedOperationException: NullAccountManagerDelegate does not implement getAccessToken`.

So the GMS account path is dead by construction. No credential extraction fixes that; the
failure is a missing delegate, not a missing key.

### 2.3 The desktop web sign-in machinery is already compiled in

Present in the Android `.so`: `chromiumapp.org`, `DiceWebSigninInterceptor`,
`accounts.google.com`, `oauth2/v4/token`, `oauth2/v2/token`,
`https://www.googleapis.com/auth/chromesync`, `X-Client-Data`, `ClientToServerMessage`,
`ClientInfo`, `clients4.google.com`.

Present in the DEX (decompiled): `SigninBridge` (with `openAccountPickerBottomSheetForWebSignin`,
`startAddAccountFlow`, `startSigninDeepLinkFlow`, `waitForCookiesAndRedirect`),
`WebSigninTrackerBridge`, `SigninManager`/`SigninManagerImpl`,
`ProfileOAuth2TokenServiceDelegate`, `IdentityManager`/`IdentityMutator`,
`SyncService`/`SyncServiceImpl`.

**=> The desktop flow is present; it simply is not the one being selected.** That is a
Java-level switch, which is exactly what LSPosed can reach.

### 2.4 The limit of an LSPosed module (stated, not hidden)

`OS_TYPE_ANDROID` and the `OS_TYPE_*` family are chosen in native C++ (`components/sync`).
A Java-level Xposed hook cannot change the platform reported to the sync server.

| Target | Reachable from LSPosed? |
|---|---|
| Force the web sign-in flow | YES (Java) |
| OAuth2 code exchange + client id/secret | YES (already native, already embedded) |
| Scope selection | YES (Java) |
| `ClientInfo.os_type` in the sync protobuf | NO (native C++) |

If the server ends up rejecting the session on `os_type`, that needs a native patch
(Frida / patched `.so`), not an Xposed hook. The module reports what it can measure so the
remaining gap is explicit rather than assumed.

## 3. What was built

`boolforge/thorium-sync-desktop` - an LSPosed module, scoped to `org.chromium.thorium`:

1. **Forces the desktop-style web sign-in.** `SigninBridge.startAddAccountFlow` is
   intercepted and redirected to `openAccountPickerBottomSheetForWebSignin`, so "Add
   account" opens the web sign-in picker instead of the dead GMS account list. The OAuth2
   exchange then runs natively against the embedded desktop client.
2. **Reports the credentials** by scanning `libchrome.so` inside the *installed* APK and
   logging every client id and API key found on that device.
3. **Logs the requested scopes** and names the `AccountManagerFacade` delegate.

It does not fabricate tokens, does not bypass authentication, and does not patch native code.

## 4. Build and CI

Local (JDK 17 + build-tools r34 + platform 35):

```
ANDROID_JAR=/path/to/android.jar BUILD_TOOLS=/path/to/build-tools ./build.sh
```

CI: `.github/workflows/build.yml` runs the same `build.sh` on push and PR, uploads the APK
as an artifact, and publishes a release on `v*` tags.

Measured CI result: **green** on both commits (
`eb1ab5e`, `40f90ed`); artifact `thorium-sync-desktop-apk` produced and downloaded and
verified locally.

Signature profile (matches the existing `thorium-toolbar-fix` and `agy-systemui-opt`
modules): v1+v2+v3 at min-sdk 21, v2+v3 at min-sdk 24, v3 at the APK default min-sdk 29.

Tooling notes: `aapt package -I android.jar` FAILS (corrupt resource table), so the build
uses `aapt2 compile` + `aapt2 link` with `-I android.jar`.

## 5. Verification still pending (NO DEVICE AVAILABLE)

NOT MEASURED - no Android device is attached to this environment (`adb` not present, no
device listed). The following must be run on the phone:

```
# 1. install the module APK, enable it in LSPosed for org.chromium.thorium, force-stop Thorium
# 2. read the measured credential block and the hook confirmations:
adb logcat -c
adb shell am force-stop org.chromium.thorium
adb shell monkey -p org.chromium.thorium -c android.intent.category.LAUNCHER 1
adb logcat -s XposedBridge:D | grep ThoriumSyncDesktop
# 3. trigger "Add account" in Thorium and confirm the WEB sign-in picker opens
# 4. confirm the scope log lines appear for the sync engine
```

Expected in logcat:

- `hooked SigninBridge.startAddAccountFlow`
- `AccountManagerFacade instance=... delegate=... <-- NullAccountManagerDelegate`
- `=== MEASURED: credentials inside the installed build ===` with the client ids / API keys
- `startAddAccountFlow intercepted -> opening web sign-in picker`
- `web sign-in result code=<n>`
- `getAccessTokenFromNative scope=https://www.googleapis.com/auth/chromesync`

## 6. Driving research material

The Drive folder linked in the request (`1BUi0M7n1coGaK_CZMlCmQTCV_XIzZIvV`, "Slopbox")
contains the Slopbox extension project (`source-v0.3.0`, `releases`, `github-package`,
`v0.5.0-Full-Environment`) - a browser extension/toolbox, not Chromium source or Thorium
patches. It was listed and found not to contain Thorium/Chromium sync material, so the
analysis above is based on the APK and the desktop binary.

## 7. Files

- `src/io/boolforge/thoriumsyncdesktop/ThoriumSyncDesktop.java` - entry point.
- `src/io/boolforge/thoriumsyncdesktop/ChromeSignin.java` - web sign-in forcing.
- `src/io/boolforge/thoriumsyncdesktop/Diagnostics.java` - credential measurement.
- `src/io/boolforge/thoriumsyncdesktop/Config.java` - on-device config.
- `stubs/` - compileOnly Xposed API stubs (never shipped in `classes.dex`).
- `build.sh`, `assets/xposed_init`, `res/values/arrays.xml`, `AndroidManifest.xml`.
- `docs/FINDINGS.md` - full measurement log.
- `.github/workflows/build.yml` - CI.

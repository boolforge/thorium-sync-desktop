# thorium-sync-desktop

LSPosed module for **Thorium for Android** (`org.chromium.thorium`) that forces the
**desktop-style Google web sign-in flow** and reports the OAuth credentials the installed
build actually carries.

No browser recompile. No patched APK. Runtime patching only, in the same style as
`boolforge/thorium-toolbar-fix` and `boolforge/agy-systemui-opt`.

## What was measured before writing a single hook

Everything below was measured on the actual artifact
`Thorium_base.apk` (sha256 `5b43b37f669ff45885bd3e8256c2aee8fec011bdf1fb3385ec18dc7c28b6e474`,
354,846,187 bytes, Chromium stable 812704104 / M158), and on the Thorium desktop
binary (`thorium-browser_138.0.7204.303-1_amd64.deb`).

### 1. The Android build ALREADY contains the desktop Chromium OAuth client

This is the finding that changes the plan. Extracting the desktop credentials from the
Thorium desktop build and injecting them into the Android build is unnecessary: the
Android `libchrome.so` already ships the desktop Chromium client id and secret.

Byte counts in the Android `lib/arm64-v8a/libchrome.so` (198,445,640 bytes):

| String | Occurrences |
|---|---|
| `77185425430.apps.googleusercontent.com` (desktop Chromium client id) | 1 |
| `OTJgUOQcT7lO7GsGZq2G4IlT` (desktop Chromium client secret) | 1 |
| `440925447803-avn2sj1kc099s0r7v62je5s339mu0am1.apps.googleusercontent.com` (mobile client id) | 1 |
| `Bgur6DFiOMM1h8x-AQpuTQlK` (mobile client secret) | 1 |
| `ce04d119-129f-404e-b4fe-6b913fffb6cb` (Drive/consumer client) | 1 |
| `AcC4W-8sSjjrTqIt3-2S7f6NbHH0` (old official Chrome desktop secret) | 0 |
| `771854014628` (old official Chrome desktop client id) | 0 |

Both binaries carry an identical set; the only difference is the API key
(Android `AIzaSyBOti4mM-6x9WDnZIjIeyEU21OpBXqWBgw`, desktop
`AIzaSyCbsbvGCe7C9mCtdaTycZB2eUFuzsYKG_E`).

**Consequence:** there is nothing to extract and nothing to compile. The credentials are
already there. What is missing is the *flow* that uses them.

### 2. The Android build has NO Google Play Services token path

`components/google/apis/gaia` strings in the Android `.so`:

- `com.google.android.gms` references: **0**
- `android.accounts.AccountManager` usage: present
- `com.google.chrome` account type string: present

Decompiled Java confirms the consequence. `AccountManagerFacadeProvider` instantiates
`NullAccountManagerDelegate` and every token path throws:

```
java.lang.UnsupportedOperationException:
  NullAccountManagerDelegate does not implement getAccessToken
```

So the GMS account path is dead by construction: this Thorium build has no Play Services,
so there is no account to list and no token to mint. That is the actual blocker, and it
is a Java-layer problem, which is exactly what LSPosed can reach.

### 3. The desktop web sign-in machinery IS compiled into the Android build

- `chromiumapp.org` (the desktop Dice redirect host): present
- `DiceWebSigninInterceptor` symbol: present
- `SigninBridge.openAccountPickerBottomSheetForWebSignin(...)`: present
- `SigninBridge.waitForCookiesAndRedirect(...)`: present
- `WebSigninTrackerBridge`: present
- `StartAddAccountFlow` / `startSigninDeepLinkFlow`: present

The OAuth2 code exchange runs natively with the embedded client id and secret. So the
desktop flow is present; it is just not the one being selected.

### 4. What the sync server sees

`ClientToServerMessage`, `ClientInfo`, `X-Client-Data`, `clients4.google.com`, and
`OS_TYPE_ANDROID` / `OS_TYPE_LINUX` / `OS_TYPE_WINDOWS` are all present in the Android
`.so`. The `os_type` reported to the sync server is chosen in native code
(`components/sync`), which is NOT reachable from a Java-level LSPosed hook.

**This is the one part of the original three-step plan that an LSPosed module cannot do.**
Faking `os_type` requires patching native code (Frida, or a patched `.so`), not an Xposed
hook. The module therefore focuses on the part that *is* reachable and reports the rest.

## What this module does

1. **Forces the web sign-in flow.** `SigninBridge.startAddAccountFlow` is intercepted and
   redirected to `openAccountPickerBottomSheetForWebSignin`, so "Add account" opens the
   desktop-style web sign-in picker instead of the (non-functional) GMS account list.
   The OAuth2 exchange then runs natively against the embedded desktop client.
2. **Reports the credentials.** The module scans `libchrome.so` inside the *installed* APK
   and logs every OAuth client id, API key and the relevant markers, so the credential
   situation is measured on-device instead of assumed.
3. **Logs the token request scopes** requested by the sync engine, and names the
   `AccountManagerFacade` delegate so the null-delegate state is visible in logcat.

It does **not** fabricate tokens, does not bypass account authentication, and does not
patch native code.

## Install

1. Install the APK (LSPosed / Zygisk, module scope `org.chromium.thorium`).
2. Reboot, enable the module in LSPosed, force-stop Thorium.
3. Watch the log:

```
adb logcat -s XposedBridge:D | grep ThoriumSyncDesktop
```

Expected output includes a `=== MEASURED: credentials inside the installed build ===`
block listing the client ids and API keys found on that device.

## Configuration (optional)

The module reads a plain text file, so it can be retuned without a rebuild:

```
/data/data/org.chromium.thorium/files/thorium_sync_desktop.conf
```

```
force_web_signin=true   # force the web sign-in flow on "Add account" (default true)
verbose=true            # verbose logging (default true)
```

## Build

Local:

```
ANDROID_JAR=/path/to/android.jar BUILD_TOOLS=/path/to/build-tools ./build.sh
```

Requires JDK 17. The script compiles the Xposed API stubs separately (they are
`compileOnly` and never shipped in `classes.dex`), compiles the module, runs `d8`, links
the resources with `aapt2`, aligns and signs with `apksigner`.

CI: `.github/workflows/build.yml` runs the same `build.sh` on every push and PR, uploads
the APK as an artifact, and publishes a release on `v*` tags.

## Layout

- `src/io/boolforge/thoriumsyncdesktop/` - module source.
- `stubs/` - compileOnly Xposed API stubs.
- `assets/xposed_init` - module entry point.
- `res/values/arrays.xml` - LSPosed scope (`org.chromium.thorium`).
- `build.sh` - build, align and sign.
- `docs/FINDINGS.md` - the full measurement log behind the design decisions above.

# FINDINGS - measurement log

All numbers below come from the artifacts themselves. Nothing is inferred from upstream
documentation or from the Thorium marketing material.

## Artifacts

| Artifact | Detail |
|---|---|
| `Thorium_base.apk` | 354,846,187 bytes, sha256 `5b43b37f669ff45885bd3e8256c2aee8fec011bdf1fb3385ec18dc7c28b6e474` |
| APK source id | `chromium-Thorium_Public_arm64.apk-stable-812704104` (from DEX `source_file_idx`) |
| `classes.dex` | 10,314,028 bytes |
| `classes2.dex` | 2,534,300 bytes |
| `lib/arm64-v8a/libchrome.so` | 198,445,640 bytes |
| Total APK entries | 4,216 |
| Thorium desktop binary | `thorium-browser_138.0.7204.303-1_amd64.deb`, ELF x86-64, 281,718,208 bytes |

## 1. OAuth material inside the Android libchrome.so

Exact byte counts (`grep -aoc`), re-verified against the freshly extracted `.so`:

| String | Android .so | Desktop binary |
|---|---|---|
| `77185425430.apps.googleusercontent.com` | 1 | 1 |
| `OTJgUOQcT7lO7GsGZq2G4IlT` | 1 | 1 |
| `440925447803-avn2sj1kc099s0r7v62je5s339mu0am1.apps.googleusercontent.com` | 1 | 1 |
| `Bgur6DFiOMM1h8x-AQpuTQlK` | 1 | 1 |
| `ce04d119-129f-404e-b4fe-6b913fffb6cb` | 1 | 1 |
| `AcC4W-8sSjjrTqIt3-2S7f6NbHH0` | 0 | 0 |
| `771854014628` | 0 | 0 |

API keys:

- Android: `AIzaSyBOti4mM-6x9WDnZIjIeyEU21OpBXqWBgw`
- Desktop: `AIzaSyCbsbvGCe7C9mCtdaTycZB2eUFuzsYKG_E`

Both binaries also contain, byte-adjacent to the client ids:

```
ce04d119-129f-404e-b4fe-6b913fffb6cb
77185425430.apps.googleusercontent.com
OTJgUOQcT7lO7GsGZq2G4IlT
440925447803-avn2sj1kc099s0r7v62je5s339mu0am1.apps.googleusercontent.com
Bgur6DFiOMM1h8x-AQpuTQlK
```

**Reading:** the desktop Chromium OAuth client id and secret are already inside the Android
APK. The "extract the desktop keys from the desktop build and inject them" step of the
original plan is unnecessary. The only credential delta between the two builds is the API
key.

## 2. Play Services is absent

- `com.google.android.gms` references in the Android `.so`: **0**
- `AccountManagerFacadeProvider` (upstream `components/signin/public/android/java`)
  resolves to `NullAccountManagerDelegate` at runtime.
- Every token request therefore fails with:

```
java.lang.UnsupportedOperationException:
  NullAccountManagerDelegate does not implement getAccessToken
```

Corroborating strings in the Android `.so`: `gaia_id`, `com.google.chrome`,
`android.accounts.AccountManager`.

**Reading:** the GMS account/token path is dead by construction in this build. No amount
of credential extraction fixes that, because the failure is the absence of a delegate, not
the absence of a key.

## 3. The desktop web sign-in path is already compiled in

Measured present in the Android `.so`: `chromiumapp.org`, `DiceWebSigninInterceptor`,
`accounts.google.com`, `oauth2/v4/token`, `oauth2/v2/token`, `https://www.googleapis.com/auth/chromesync`,
`X-Client-Data`, `ClientToServerMessage`, `ClientInfo`, `clients4.google.com`.

Measured present in the DEX (decompiled):

- `org.chromium.chrome.browser.signin.SigninBridge` with
  `openAccountPickerBottomSheetForWebSignin`, `startAddAccountFlow`,
  `startSigninDeepLinkFlow`, `waitForCookiesAndRedirect`,
  `openAccountPickerBottomSheetForExtensions`
- `org.chromium.chrome.browser.signin.services.WebSigninTrackerBridge`
- `org.chromium.chrome.browser.signin.services.SigninManager` / `SigninManagerImpl`
- `org.chromium.components.signin.identitymanager.ProfileOAuth2TokenServiceDelegate`
  with `getAccessTokenFromNative(CoreAccountInfo, String, long)` and
  `invalidateAccessToken(String)`
- `org.chromium.components.signin.identitymanager.IdentityManager` / `IdentityMutator`
- `org.chromium.components.sync.SyncService` / `SyncServiceImpl`
- `org.chromium.chrome.browser.signin.services.SigninManagerImpl.create(long, PrefService,
  IdentityManager, IdentityMutator)`

**Reading:** the desktop flow is present and only has to be selected. The module hooks
`startAddAccountFlow` and redirects to the web sign-in picker.

## 4. The native callback contract (for anyone extending the module)

The native token delivery is a single static native in the `J.N` JNI shim:

```java
public static native void VJJOO(int i, long j, long j2, Object obj, Object obj2);
```

Called from the decompiled token task as
`VJJOO(2, 0L, callbackPtr, null, new GoogleServiceAuthError(0))` for the failure path.
The upstream equivalent is `onOAuth2TokenFetched(token, expirySecs, authError,
nativeCallback)`. An extension that wants to inject a token should call this native
with a success `GoogleServiceAuthError` state instead of relying on the delegate.

## 5. The limit of an LSPosed module

`OS_TYPE_ANDROID` (and the `OS_TYPE_*` family) live in native `components/sync` code and
are chosen in C++. A Java-level Xposed hook cannot change what the sync server is told
about the client platform.

Therefore:

- **Reachable from LSPosed:** forcing the web sign-in flow, the OAuth2 code exchange
  (already native), the client id/secret (already embedded), scope selection.
- **NOT reachable from LSPosed:** `ClientInfo.os_type` in the sync protobuf.

If the sync server turns out to reject the session on `os_type`, that needs either a
native patch (Frida / patched `.so`) or an upstream Chromium change. The module reports
what it can measure so the remaining gap is explicit rather than guessed.

## 6. Tooling notes

- `aapt package -I android.jar` fails (bad resource table). `aapt2 compile` + `aapt2 link`
  with `-I android.jar` works, and is what `build.sh` uses.
- `d8`, `aapt2`, `zipalign`, `apksigner` from build-tools r34; platform 35 for `android.jar`.
- `apksigner` signing schemes: with `--v1-signing-enabled true --v2-signing-enabled true
  --v3-signing-enabled true` the APK verifies under v1+v2+v3 at min-sdk 21 and under
  v2+v3 at min-sdk 24, which is the same profile as the existing `thorium-toolbar-fix` and
  `agy-systemui-opt` modules (measured with `apksigner verify --min-sdk-version`).
- Upstream sources for cross-checking:
  `components/signin/public/android/java/src/org/chromium/components/signin/identitymanager/ProfileOAuth2TokenServiceDelegate.java`
  and `.../components/signin/AccountManagerFacadeProvider.java` at tag `158.0.8127.41`.

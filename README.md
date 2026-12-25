# Waze notification patcher

Adds a standard turn-by-turn **navigation notification** to a Waze APK, so a notification listener (the
QuickSettings drawer) can read directions on the car. Stock Waze, run as a normal app (no Android Auto session),
posts no directions in a notification — only "Waze — Running. Tap to open." This patch posts, during navigation:
the distance to the next turn as the title, the road as the text, the ETA and remaining distance as the sub-text,
Waze's own manoeuvre arrow as the large icon (with the roundabout exit number on it, as in Waze's turn box) and,
when Waze shows lane guidance, the lanes as the big picture (`EXTRA_PICTURE`: one cell per lane, white on
transparent for dark surfaces: the lanes to take solid on a soft highlight, the others faint). Category `navigation`, ongoing, ≤ 1 update/second.
The turn also comes as data in the notification's extras, each left out when Waze has not sent it:
`com.carlosrpg.wazenotify.MANEUVER` (String, the instruction enum's constant name, e.g. `TURN_LEFT`,
`ROUNDABOUT_EXIT_RIGHT`), `…TURN_METERS` (int, metres to the turn), `…REMAINING_METERS` (int, metres to the
destination) and `…STREET` (String, the road the turn leads onto; never the manoeuvre prompt).
Its one action, "Exit navigation" (QuickSettings' end-trip button), ends the route the way Waze's own stop button does
(`NativeManager.stopNavigation()` on Waze's native thread), through a broadcast only the notification can send.

When there is no road name the text is the manoeuvre in **Waze's in-app language**: the notifier asks Waze's own
translator (`NativeManager.langGetIntNTV`) for its `DisplayStrings` prompt (`CUSTOM_PROMPT_TURN_LEFT`,
`CUSTOM_PROMPT_SECOND`, …), looked up by constant name, and falls back to English only if that call is missing.

It is built to survive Waze updates: nothing about Waze's obfuscated names is hardcoded. `tools/derive.py`
reads each APK and writes the few names that move; the runtime registers by **reflection + a dynamic proxy**, so
the notifier never has to be compiled against Waze's version-specific types.

## Use

Git Bash on Windows, or bash on Linux:

```bash
bash patch.sh waze.apk [out.apk]             # the car build
JCONFIG= bash patch.sh waze.apk [out.apk]    # notification + turn box only
```

- The input is a single **universal** APK (one file with `lib/`, `res/` and all dex). `tools/merge_splits.py`
  makes one from a bundle; `tools/apkmirror.py <dir>` downloads the latest stable Waze from APKMirror (the arm64
  bundle that runs on Android 11) and merges it.
- `tools/port_jconfig.py` ports JConfig's cluster patches onto the input: the phone UI on Android Automotive
  (stock Waze hangs on "Signing in..." there), the cluster ETA box, alert overlay and car position. Their classes
  are kept in `jconfig/` (from JConfig's build of Waze 5.23.0.2, with that Waze's Alerter data class for the getter
  remapping). The hooks are found by stable names (JNI methods, Compose trace strings, structure), so the newer
  Waze needs no per-version edits. `JCONFIG=<dir or JConfig .apk>` uses another JConfig build.
- `PACKAGE` sets the application id, default `com.carlosrpg.waze`, so the result installs next to a normal Waze
  (`PACKAGE=` keeps `com.waze`). Class names stay `com.waze.*`; see `tools/rename_package.py`.
- Output: `<input>-notify.apk` next to the input by default. Signed with the key named in `signing.properties`
  (gitignored: `storeFile`, `storePassword`, `keyAlias`, `keyPassword`; the same key as the other car apps), or
  `KEYSTORE`/`KS_PASS`/`KS_ALIAS`/`KEY_PASS`; without either, `waze-patch.keystore` (created on first run). Keep
  the key: later builds must use it to install over each other. Install it on the car with a file manager, then grant notification access to QuickSettings over
  adb (see the QuickSettings README).

Requirements: JDK 17+, the Android SDK (build-tools and a platform; `ANDROID_HOME`), apktool 3.x (`APKTOOL`, the
jar), Python 3.

### CI

`.github/workflows/build.yml` downloads the latest Waze from APKMirror, patches it and uploads the APK: as a
workflow artifact on pull requests, and as a GitHub release on `main`. Signing comes from the repository secrets
`RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD` (required on
`main`; a pull request without them signs with a throwaway key).

## What it changes

1. Compiles everything in `src/` plus the generated `NavMap` and `BuildInfo` to one dex, added after the last
   `classesN.dex`.
2. Inserts one instruction at the top of the app's `Application.onCreate` (found from the manifest):
   `invoke-static … NavNotifier->install(Application)`.
3. The ported JConfig classes and their hooks in Waze's code (unless `JCONFIG=`).
4. The application id (manifest package, provider authorities, Waze's own permissions, resource table package)
   and the install permission in the manifest.
5. Re-signs. Resources and native libs are copied byte-for-byte from the original APK (only the dex are taken
   from the apktool rebuild; apktool corrupts resources by case-collision on Windows).

`tools/verify.py` confirms the notifier is present, the hook is wired, and nothing else changed.

## microG (no Google Play services)

The car has no Google Play services, so the build points Waze's Play-services client at **microG** instead, the
way ReVanced/Morphe builds of YouTube do (`tools/microg.py`, `rename_package.add_microg`):

- Waze's references to `com.google.android.gms` (and the permissions, actions and provider authorities microG
  serves under its own name) move to `app.revanced.android.gms`, the package of ReVanced GmsCore and Morphe's
  MicroG-RE.
- The client's availability check and Google signature checks pass for microG.
- "Log in with Google": Waze takes the ID token through the sign-in routes microG serves, then gets the server auth
  code for its own server from microG through `AccountManager` (`MicrogAuth`), not Play services' authorization API:
  microG's authorization service fails for a renamed app (it looks `com.waze` up as installed). The first time,
  microG asks you to allow Waze; the login then carries on by itself. That screen is opened under the app's own id:
  microG may name the app there as `com.waze`, checks the name against the caller and closes at once when they differ.
- The manifest gets microG's spoof meta-data: Waze's original package (`com.waze`) and the SHA-1 of Waze's
  certificate, so microG asks Google for tokens as the real Waze. microG is added to `<queries>`; the push (c2dm)
  names move to microG's.

On the car: install MicroG-RE (https://github.com/MorpheApp/MicroG-RE/releases; ReVanced GmsCore 0.3.13.2 works
too), add the Google account in its settings, then "Log in with Google" in Waze. `MICROG_SIGNATURE= bash patch.sh …` builds for Google Play services
instead. The patches are found by stable strings and fail the build loudly if a future Waze moves them.

## CI's copy of Waze

CI downloads the latest stable Waze from APKMirror, which often refuses scripted requests (HTTP 403). The build then
uses the copy in this repository's `waze-input` release: the unmodified APK with its splits merged, a prerelease so
the app's update check never sees it.

`tools/waze_input.sh` keeps that copy current, and the pre-push hook runs it before every push. Enable the hook once
per clone:

```bash
git config core.hooksPath .githooks
```

When APKMirror refuses the script too, the hook only warns. Download the new version's arm64-v8a bundle in a browser
and run `bash tools/waze_input.sh <downloaded file>`.

## Cluster

`ClusterLayout` acts when a Waze window is on a landscape display other than the main one (the instrument
cluster): it shrinks Waze's turn box and moves it to the cluster ellipse's north-west, and with the JConfig patches
keeps the car marker between the speedometer and the ETA (re-applied every 2 s, with its own height while an alert
shows the full-width ETA bar). The positions are built in (`ClusterLayout`), matched to the car's 1920x720 cluster.
The speedometer's centre is kept at the car marker's height, with or without a route.

The turn box shows at most 450 px wide, at x 358..808 (the ETA box is 560). Waze puts the box in an `AndroidView` that fills its column, and
on the cluster that column is sometimes wider. `tools/cluster_activity.py` routes the `AndroidView`'s modifier through
`ClusterLayout.navBoxModifier`, which adds a width cap in a window on the cluster. Inside the capped box, the street
wraps to a second line, road shields and signs shrink together to stay on one line, and Waze's lane icons shrink to fit as
they already do.

Two windows at once: Waze's own window stays on the centre display, however it was started (launcher, dock,
notification), and QuickSettings opens `ClusterMainActivity`, the map, on the cluster.
- `tools/cluster_activity.py` adds it: a subclass of Waze's `MainActivity` (made non-final), declared by a copy of
  MainActivity's manifest entry with a standard launch mode (`assemble.py`). MainActivity is singleTask, so a second
  window started through it lands on Waze's own task and moves it; a class of its own, opened as a document task, is
  matched only by itself. Koin names an activity's scope after its class, so its scope-qualifier helper (found by
  shape) maps ClusterMainActivity to MainActivity; that class moves to the last dex, which has room for the call.
- The car position and map viewport are decided per map, at the two native calls that carry the map id
  (`nativeSetUserLocationOffset`, `nativeUpdateMapBounds`): the centre window keeps Waze's normal layout. A map new
  on the cluster gets its last bounds re-sent once it is known to be there.
- Waze's activity manager (found by its `WazeActivityManager` log tag) opens Waze's other screens (trip overview,
  settings) over the activity resumed last and its dialogs over the last created main activity; hooks keep both on
  the centre window.
- Each alert is announced once. Each window shows its own popup for an alert (speed trap, bump, pothole, ...), and
  each popup, as it shows, calls Waze's native `onAlertStartNTV` and `playSoundNTV` for it (`playZoneAlertExitSoundNTV`
  as a zone ends). Every call site of those JNI methods goes through `AlertOnce`, which lets the same call for the same
  alert through once in 5 s, whichever window sent it. The cluster window's insight popups (their holder found by its
  `callbacksEnabled=` log line) also stay quiet while a centre window lives.
- A new cluster window replaces an older one; QuickSettings' bring-back closes it (a package-targeted
  `com.carlosrpg.wazenotify.CLOSE_CLUSTER_WINDOW` broadcast); and 2 s after Waze's last centre window closes, the
  cluster window closes too.
- "Use Waze here and not on your phone?" (the same account driving on a phone) is answered "use here" at once
  (`SessionPrompt`), so it never blocks Waze.

Waze goes to the cluster and comes back through QuickSettings, or by opening it from the launcher; none of it
needs adb.

## Updates

Every build from `main` has its own full version, `<Waze version>-build<N>`, where N is main's commit count
(`git rev-list --count HEAD`; `BUILD_NUMBER` for `patch.sh`). It is the APK's versionName, its file name
(`waze-5.28.5.0-build17-carlosrpg.apk`), the release tag (`waze-5.28.5.0-build17`) and the build number the app
compares. Pull requests and local builds are `<Waze version>-dev`. Once
per start, on the centre display, it asks GitHub for this repository's latest release and, when that build is
newer, offers to download and install it (`Updater.java`): the APK goes to a `PackageInstaller` session and Android
shows its own confirm screen. `assemble.py` adds `REQUEST_INSTALL_PACKAGES` to the manifest for this. If the car has
no "install unknown apps" screen for Waze, allow it once over adb:

```bash
adb shell appops set com.carlosrpg.waze REQUEST_INSTALL_PACKAGES allow
```

A local build (`BUILD_NUMBER` unset) never asks.

## How it stays version-independent

- `NavNotifier` holds no Waze types. `install()` does `Class.forName("com.waze.navigate.NavigationInfoNativeManager")`
  (a stable, JNI-bound name), finds `getInstance`/`addListener` by the names in `NavMap`, takes the listener
  **interface from `addListener`'s parameter type**, and registers a `java.lang.reflect.Proxy` for it. The proxy's
  handler dispatches the callbacks it needs by the method names in `NavMap`.
- The instruction enum keeps its real constant names (`TURN_LEFT`, …) through obfuscation, so the proxy reads
  `((Enum) arg).name()` and the arrow table in `NavText` needs no per-APK data.
- `tools/derive.py` writes `NavMap` by analysing the decoded smali:
  - `GET_INSTANCE` — the static 0-arg method of the manager returning the manager.
  - `ADD_LISTENER` + the interface — the manager method taking one `com.waze.navigate` interface whose body adds
    to a `Set` (this is how add is told apart from remove/restore).
  - the listener letters (`p` nav-state, `d` current instruction, `E` distance, `k` ETA, `m` roundabout exit,
    `s` next street, `F` eta-distance trigger). On 5.28+ the turn-guidance listener also has a lane callback
    (`TG_M_LANES`): the one listener method called by the manager's static method that unpacks `NavigationLaneList`.
    Its street is the one `onStreetNameChangedJNI` reports (the road the turn leads onto); `onNextNameChangedJNI` is
    the following turn's, Waze's "and then" chip. These have been stable; the script verifies each by signature and,
    when the manager keeps descriptive handler names (e.g. `onCurrentInstructionChanged`, `onEtaDistanceChanged`),
    confirms the ambiguous pairs (distance vs ETA, current vs next instruction/street) from the call sites. It
    **fails loudly** if an assumption breaks, so a future build that moved a letter is caught at build time, not
    silently mis-shown.
  - `REMAINING_FIELD` — the total distance to the destination. Its listener callback fires correctly but is handed
    the *next-turn* distance (a Waze bug), so the notifier instead reads the `:I` field that `onEtaDistanceChanged`
    writes from the eta `DistanceUpdate`'s `getRawMeters()`; `derive.py` finds that field and it is read at publish.
- Distances and the ETA are formatted from Waze's raw numbers (metres, minutes) as `m`/`km`/`min`/`h`, not from
  Waze's unit words, so the text reads the same whatever language the app is in.

Proven on two builds with different obfuscation: 5.27.5.0 (interface `dh`, `getInstance`=`a`, `addListener`=`e`)
and 5.23.0.2 (interface `di`, `getInstance`/`addNavigationUpdateListener`). Both derive the same semantic letters,
install, run and log `WazeNavNotifier: registered`.

## Updating for a future Waze

Just re-run `patch.sh` on the new APK. If `derive.py` can't resolve something it stops with a message naming the
method it couldn't place; open the new APK's `com/waze/navigate/NavigationInfoNativeManager.smali` and the listener
interface it prints, adjust the default letter in `derive.py`, and re-run.

To check the notification on a device: `adb logcat -s WazeNavNotifier` prints each published title, text and
sub-text while navigating.

## Files

- `src/com/carlosrpg/wazenotify/NavText.java` — pure text/icon rules (unit-tested by `test/NavTextCheck.java`).
- `src/com/carlosrpg/wazenotify/NavNotifier.java` — reflection + proxy + notification (version-independent).
- `src/com/carlosrpg/wazenotify/LaneStrip.java` — reads Waze's lane protobufs and draws the lane picture.
- `src/com/carlosrpg/wazenotify/ClusterLayout.java`, `JconfigBridge.java` — cluster layout; JConfig glue.
- `src/com/carlosrpg/wazenotify/MicrogAuth.java`, `tools/microg.py` — microG instead of Google Play services.
- `src/com/carlosrpg/wazenotify/Updater.java`, `UpdateTag.java` — update check, download and install.
- `tools/derive.py` — writes `gen/NavMap.java` per APK.
- `tools/hook_oncreate.py` — inserts the onCreate call.
- `tools/ui_scale.py`, `UiScale.java` — the size on the centre display, picked in QuickSettings (its `ui_dpi` provider
  call at start, its `com.carlosrpg.UI_DPI` broadcast live); 360 dpi unless changed. JConfig's own density override
  takes it from there too.
- `jconfig/`, `tools/port_jconfig.py` — JConfig's cluster patch classes; ports them onto this Waze.
- `tools/rename_package.py` — moves the application id.
- `tools/cluster_activity.py` — adds the cluster window class (ClusterMainActivity).
- `tools/assemble.py`, `tools/verify.py` — APK assembly and checks.
- `tools/apkmirror.py`, `tools/merge_splits.py` — download the latest Waze; bundle to one APK.
- `patch.sh` — the whole process.
- `.github/workflows/build.yml` — CI build and releases.

Not in the repo (see `.gitignore`): APKs, the signing key and `signing.properties`, the `work/` build tree and the
generated `gen/`.

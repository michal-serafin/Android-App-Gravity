# Gravity Launcher

**English** · [Polski](README.pl.md)

An Android home screen where app icons are physical objects: tilt the phone and they slide, bounce and collide.

- **Gravity mode:** icons and widgets fall with the phone's tilt. You can throw them and freeze them. Positions are kept until the screen locks.
- **App drawer:** a "basket" with gravity, color categories and search (POCO / HyperOS style).
- **Optional gestures:** these are for Xiaomi/POCO/Redmi, which force 3 buttons with a third-party launcher.
  - swipe in from the left or right edge for back;
  - swipe up for home;
  - swipe up and hold for recent apps.
- **Recent apps:** its own screen, with live previews and a fast swipe home.
- **Battery:** sensors and physics run only while something moves on screen.
- **Languages:** English UI, with Polish optional.

Requires **Android 8.0 (API 26) or newer**. Some features depend on newer versions:

| Feature | Needs |
|---|---|
| App previews in recent apps | Android 11+ (older versions show icons) |
| Blur under the drawer and recents | Android 12+ |
| Double-tap to lock | Android 9+ and Gravity gestures on |

## Install

### Option A – on the phone only
1. On the repository page, open **Releases** (right-hand column) and download the newest `GravityLauncher-<version>-release.apk`, for example `GravityLauncher-1.1-release.apk`.
   Open the file on the phone. Android asks to allow installing apps from this source (your browser or file manager): allow it, go back and tap **Install**.
2. Open Gravity Launcher and tap **Set Gravity as the default home screen**. That is the only required step. No special permissions and no accessibility service are needed.

**Optional, Xiaomi/POCO/Redmi only.** These phones show only 3 buttons with any launcher other than their own. If you want gestures there, the Setup list offers them (or tap **Not now**):
1. **Accessibility → Gravity gestures.** Android warns about every accessibility service because it *could* read the screen. Gravity does not: it only places thin touch strips along the edges. On Android 13+ a sideloaded app first needs App info → ⋮ → *Allow restricted settings*.
2. **Usage access**, for the recent apps list.
3. **To hide the 3-button bar**, run once from a computer (the Setup screen copies it for you):
   ```
   adb shell pm grant pl.gravity.launcher android.permission.WRITE_SECURE_SETTINGS
   ```
4. Allow **Autostart** for Gravity in app info.

On other phones, the system's own gestures already work with Gravity.

### Option B – one command from a computer (USB debugging on)
This installs the APK and sets it as the default home. On Xiaomi/POCO/Redmi it also turns on the gestures. No warning is shown, because adb enables them directly. Add `-Gestures` / `--gestures` to force gestures on other phones.

Windows:
```powershell
powershell -ExecutionPolicy Bypass -File tools\install.ps1 -Apk path\to\GravityLauncher-1.1-release.apk
```

macOS / Linux:
```sh
sh tools/install.sh path/to/GravityLauncher-1.1-release.apk
```

Leave out the APK path to use the newest one you built (`GravityLauncher-<version>-release.apk`, otherwise `-debug.apk`).

## Build
Requires JDK 17+ (the JBR from Android Studio works) and the Android SDK (compileSdk 37).
```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/GravityLauncher-<version>-debug.apk
./gradlew assembleRelease      # app/build/outputs/apk/release/GravityLauncher-<version>-release.apk
```

## Safety
You never end up without navigation:
- When the gesture service stops (crash, update, disabled), the system buttons come back automatically.
- The **Gestures** quick-settings tile switches back to buttons at any time.

The accessibility service does not read screen content. It only places thin touch strips along the screen edges.

## Dual apps (Xiaomi "Dual apps")
Apps from the main profile open directly, without the "which app?" chooser. The cloned copy still shows the system chooser, because MIUI does not let other apps skip it for clones.

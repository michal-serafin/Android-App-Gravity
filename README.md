# Gravity Launcher

**English** · [Polski](README.pl.md)

An Android home screen where icons are real objects: tilt the phone and they slide, bounce and collide – or flow like water.

---

## 📲 Install – 3 steps

1. **Download the app**
   Open the **[latest release](https://github.com/michal-serafin/Android-App-Gravity/releases/latest)** and tap the file `GravityLauncher-…-release.apk`.

2. **Install**
   Open the downloaded file. If Android asks, allow installing from this source, go back and tap **Install**.

3. **Set as home screen**
   Open Gravity Launcher and tap **Set Gravity as the default home screen**.

✅ Done. No extra permissions are needed.

---

## 🧭 Xiaomi / POCO / Redmi only – gestures instead of 3 buttons

These phones show 3 buttons with any other launcher. Gestures are **optional** – the app walks you through them on its **Setup** screen:

1. **Accessibility → Gravity gestures** – turn on.
   *Android 13+: first* App info → ⋮ → **Allow restricted settings**.
2. **Usage access** – turn on (recent apps list).
3. **Autostart** – allow it in app info (gestures after a reboot).
4. **Hide the 3-button bar** – once, from a computer: see [install from a computer](#-install-from-a-computer-optional) or just run:
   ```
   adb shell pm grant pl.gravity.launcher android.permission.WRITE_SECURE_SETTINGS
   ```

Don't want gestures? Tap **Not now – keep the 3 buttons**.

> 🔒 Android warns about every accessibility service because it *could* read the screen. Gravity does not – it only places thin touch strips along the edges.

---

## 💻 Install from a computer (optional)

One command installs the app, sets it as the home screen and (on Xiaomi/POCO/Redmi) turns the gestures on right away – with no warnings.

1. Download **[Android Platform-Tools](https://developer.android.com/tools/releases/platform-tools)** (includes `adb`).
2. Download **[this project as a ZIP](https://github.com/michal-serafin/Android-App-Gravity/archive/refs/heads/main.zip)** and unpack it.
3. Download the APK from the **[latest release](https://github.com/michal-serafin/Android-App-Gravity/releases/latest)**.
4. On the phone turn on **Developer options → USB debugging**, connect the cable and accept the prompt.
5. In the unpacked folder run:

   **Windows** – script [`tools/install.ps1`](tools/install.ps1)
   ```powershell
   powershell -ExecutionPolicy Bypass -File tools\install.ps1 -Apk path\to\GravityLauncher-1.1-release.apk
   ```
   **macOS / Linux** – script [`tools/install.sh`](tools/install.sh)
   ```sh
   sh tools/install.sh path/to/GravityLauncher-1.1-release.apk
   ```

---

## ✨ Features

- **Gravity** – icons and widgets fall with the phone's tilt; throw them or freeze them.
- **Ultra-gel** – icons flow like water drops and merge into one mass.
- **App drawer** – a "basket" with gravity, color categories and search.
- **Recent apps** – its own screen with previews (grid, jelly or spiral staircase).
- **Gestures** – back from the edges, up = home, up and hold = recents.
- **Battery** – sensors and physics run only while something moves.
- **Languages** – English and Polish.

## 📋 Requirements

**Android 8.0 or newer.**

| Feature | Needs |
|---|---|
| Previews in recent apps | Android 11+ |
| Blur under the drawer and recents | Android 12+ |
| Double-tap to lock | Android 9+ and gestures on |

---

<details>
<summary><b>🛟 Safety</b></summary>

- When the gesture service stops (crash, update, disabled), the system buttons come back automatically.
- The **Gestures** quick-settings tile switches back to buttons at any time.
- The accessibility service does not read screen content.

</details>

<details>
<summary><b>🛠️ Build from source</b></summary>

Requires JDK 17+ (e.g. the JBR from Android Studio) and the Android SDK (compileSdk 37).

```sh
./gradlew assembleRelease   # app/build/outputs/apk/release/GravityLauncher-<version>-release.apk
./gradlew assembleDebug     # app/build/outputs/apk/debug/GravityLauncher-<version>-debug.apk
```

The scripts in [`tools/`](tools/) use the newest built file when no path is given.

</details>

<details>
<summary><b>👥 Dual apps (Xiaomi "Dual apps")</b></summary>

Apps from the main profile open directly, without the "which app?" chooser. The cloned copy still shows the system chooser – MIUI does not let other apps skip it.

</details>

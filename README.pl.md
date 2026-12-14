# Gravity Launcher

[English](README.md) · **Polski**

Ekran główny Androida, na którym ikony są prawdziwymi przedmiotami: przechylasz telefon, a one się zsuwają, odbijają i zderzają – albo płyną jak woda.

---

## 📲 Instalacja – 3 kroki

1. **Pobierz aplikację**
   Otwórz **[najnowsze wydanie](https://github.com/michal-serafin/Android-App-Gravity/releases/latest)** i stuknij plik `GravityLauncher-…-release.apk`.

2. **Zainstaluj**
   Otwórz pobrany plik. Jeśli Android zapyta – zezwól na instalowanie z tego źródła, wróć i stuknij **Zainstaluj**.

3. **Ustaw jako ekran główny**
   Otwórz Gravity Launcher i stuknij **Ustaw Gravity jako domyślny ekran główny**.

✅ Gotowe. Żadnych dodatkowych uprawnień nie potrzeba.

---

## 🧭 Tylko Xiaomi / POCO / Redmi – gesty zamiast 3 przycisków

Te telefony przy innym launcherze pokazują 3 przyciski. Gesty są **opcjonalne** – aplikacja sama przeprowadzi cię przez nie na ekranie **Konfiguracja**:

1. **Ułatwienia dostępu → Gravity gestures** – włącz.
   *Android 13+: najpierw* Informacje o aplikacji → ⋮ → **Zezwól na ustawienia z ograniczeniami**.
2. **Dostęp do danych o użyciu** – włącz (lista ostatnich aplikacji).
3. **Autostart** – zezwól w informacjach o aplikacji (gesty po restarcie).
4. **Ukrycie paska 3 przycisków** – raz z komputera, patrz [instalacja z komputera](#-instalacja-z-komputera-opcjonalnie) albo sama komenda:
   ```
   adb shell pm grant pl.gravity.launcher android.permission.WRITE_SECURE_SETTINGS
   ```

Nie chcesz gestów? Stuknij **Nie teraz – zostaw 3 przyciski**.

> 🔒 Android ostrzega przy każdej usłudze ułatwień dostępu, bo *mogłaby* czytać ekran. Gravity tego nie robi – kładzie tylko cienkie paski dotyku przy krawędziach.

---

## 💻 Instalacja z komputera (opcjonalnie)

Jedna komenda instaluje aplikację, ustawia ją jako ekran główny i (na Xiaomi/POCO/Redmi) od razu włącza gesty – bez żadnych ostrzeżeń.

1. Pobierz **[Android Platform-Tools](https://developer.android.com/tools/releases/platform-tools)** (zawiera `adb`).
2. Pobierz **[ten projekt jako ZIP](https://github.com/michal-serafin/Android-App-Gravity/archive/refs/heads/main.zip)** i rozpakuj.
3. Pobierz plik APK z **[najnowszego wydania](https://github.com/michal-serafin/Android-App-Gravity/releases/latest)**.
4. Na telefonie włącz **Opcje programisty → Debugowanie USB**, podłącz kabel i zaakceptuj pytanie na ekranie.
5. W rozpakowanym folderze uruchom:

   **Windows** – skrypt [`tools/install.ps1`](tools/install.ps1)
   ```powershell
   powershell -ExecutionPolicy Bypass -File tools\install.ps1 -Apk sciezka\do\GravityLauncher-1.1-release.apk
   ```
   **macOS / Linux** – skrypt [`tools/install.sh`](tools/install.sh)
   ```sh
   sh tools/install.sh sciezka/do/GravityLauncher-1.1-release.apk
   ```

---

## ✨ Co potrafi

- **Grawitacja** – ikony i widżety spadają zgodnie z przechyłem, można je rzucać i zamrażać.
- **Ultra-żel** – ikony płyną jak krople wody i zlewają się w jedną masę.
- **Szuflada** – „kosz” z grawitacją, kategoriami kolorów i wyszukiwaniem.
- **Ostatnie aplikacje** – własny ekran z podglądami (siatka, żelki albo kręcone schody).
- **Gesty** – wstecz od krawędzi, w górę = ekran główny, w górę i przytrzymaj = ostatnie.
- **Bateria** – czujniki i fizyka działają tylko wtedy, gdy coś się rusza.
- **Języki** – polski i angielski.

## 📋 Wymagania

**Android 8.0 lub nowszy.**

| Funkcja | Wymaga |
|---|---|
| Podglądy w ostatnich aplikacjach | Android 11+ |
| Rozmycie pod szufladą i ostatnimi | Android 12+ |
| Podwójne stuknięcie blokuje ekran | Android 9+ i włączone gesty |

---

<details>
<summary><b>🛟 Bezpieczeństwo</b></summary>

- Gdy usługa gestów się zatrzyma (awaria, aktualizacja, wyłączenie), systemowe przyciski wracają same.
- Kafelek **Gesty** w szybkich ustawieniach w każdej chwili przełącza z powrotem na przyciski.
- Usługa ułatwień dostępu nie czyta zawartości ekranu.

</details>

<details>
<summary><b>🛠️ Budowanie ze źródeł</b></summary>

Potrzebny JDK 17+ (np. JBR z Android Studio) i Android SDK (compileSdk 37).

```sh
./gradlew assembleRelease   # app/build/outputs/apk/release/GravityLauncher-<wersja>-release.apk
./gradlew assembleDebug     # app/build/outputs/apk/debug/GravityLauncher-<wersja>-debug.apk
```

Skrypty z [`tools/`](tools/) bez podanej ścieżki użyją najnowszego zbudowanego pliku.

</details>

<details>
<summary><b>👥 Aplikacje podwójne (Xiaomi „Dual apps”)</b></summary>

Aplikacje z głównego profilu otwierają się od razu, bez pytania „którą aplikację?”. Sklonowana kopia nadal pokazuje systemowy wybór – MIUI nie pozwala innym aplikacjom go pomijać.

</details>

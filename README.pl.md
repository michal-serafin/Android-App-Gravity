# Gravity Launcher

[English](README.md) · **Polski**

Ekran główny Androida, na którym ikony aplikacji są fizycznymi przedmiotami: przechylasz telefon, a one się zsuwają, odbijają i zderzają.

- **Tryb grawitacji:** ikony i widżety spadają zgodnie z przechyłem telefonu. Można je rzucać i zamrażać. Ich położenie zostaje zapamiętane do zablokowania ekranu.
- **Szuflada aplikacji:** „kosz” z grawitacją, kategoriami kolorów i wyszukiwaniem (w stylu POCO / HyperOS).
- **Gesty (opcjonalne):** dla Xiaomi/POCO/Redmi, które przy launcherze innej firmy wymuszają 3 przyciski.
  - przesunięcie od lewej lub prawej krawędzi – wstecz;
  - przesunięcie w górę – ekran główny;
  - przesunięcie w górę i przytrzymanie – ostatnie aplikacje.
- **Ostatnie aplikacje:** własny ekran z podglądami na żywo i szybkim powrotem na ekran główny.
- **Bateria:** czujniki i fizyka działają tylko wtedy, gdy coś na ekranie się rusza.
- **Języki:** angielski i polski.

Wymaga **Androida 8.0 (API 26) lub nowszego**. Niektóre funkcje potrzebują nowszej wersji:

| Funkcja | Wymaga |
|---|---|
| Podglądy aplikacji w ostatnich | Android 11+ (starsze pokazują ikony) |
| Rozmycie pod szufladą i ostatnimi | Android 12+ |
| Podwójne stuknięcie blokuje ekran | Android 9+ i włączone gesty Gravity |

## Instalacja

### Sposób A – tylko telefon

1. Na stronie repozytorium otwórz **Releases** (kolumna po prawej) i pobierz najnowszy plik `GravityLauncher-<wersja>-release.apk`, na przykład `GravityLauncher-1.1-release.apk`.
2. Otwórz pobrany plik na telefonie. Android zapyta o zgodę na instalowanie aplikacji z tego źródła (przeglądarki albo menedżera plików): zezwól, wróć i stuknij **Zainstaluj**.
3. Otwórz Gravity Launcher i stuknij **Ustaw Gravity jako domyślny ekran główny**.

To wszystko. Gravity nie potrzebuje żadnych specjalnych uprawnień ani usługi ułatwień dostępu.

#### Tylko Xiaomi / POCO / Redmi – gesty (opcjonalnie)

Te telefony z każdym launcherem innym niż własny pokazują tylko 3 przyciski. Jeśli chcesz tam gestów, lista **Konfiguracja** w aplikacji je proponuje (albo stuknij **Nie teraz – zostaw 3 przyciski**):

1. **Ułatwienia dostępu → Gravity gestures.**
   Android ostrzega przy każdej usłudze ułatwień dostępu, bo *mogłaby* czytać ekran. Gravity tego nie robi: kładzie tylko cienkie paski dotyku wzdłuż krawędzi ekranu.
   Na Androidzie 13+ aplikacja zainstalowana z pliku wymaga najpierw: Informacje o aplikacji → ⋮ → *Zezwól na ustawienia z ograniczeniami*.
2. **Dostęp do danych o użyciu** – do listy ostatnich aplikacji.
3. **Ukrycie paska z 3 przyciskami** – raz, z komputera (ekran Konfiguracja skopiuje komendę za ciebie):
   ```
   adb shell pm grant pl.gravity.launcher android.permission.WRITE_SECURE_SETTINGS
   ```
4. **Autostart** – zezwól na niego w informacjach o aplikacji Gravity, żeby gesty działały po ponownym uruchomieniu telefonu.

Na innych telefonach systemowe gesty działają z Gravity bez żadnych zmian.

### Sposób B – jedna komenda z komputera

Włącz na telefonie **debugowanie USB** (Opcje programisty), podłącz telefon kablem i zaakceptuj pytanie na ekranie telefonu. Potrzebne są też [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools) (`adb`).

Skrypt instaluje APK i ustawia Gravity jako domyślny ekran główny. Na Xiaomi/POCO/Redmi od razu włącza też gesty – bez ostrzeżenia, bo `adb` włącza je bezpośrednio. Na innych telefonach gesty wymusisz dopisując `-Gestures` / `--gestures`.

Windows:
```powershell
powershell -ExecutionPolicy Bypass -File tools\install.ps1 -Apk sciezka\do\GravityLauncher-1.1-release.apk
```

macOS / Linux:
```sh
sh tools/install.sh sciezka/do/GravityLauncher-1.1-release.apk
```

Bez ścieżki do APK skrypt użyje najnowszego pliku, który zbudowałeś (`GravityLauncher-<wersja>-release.apk`, a jeśli go nie ma – `-debug.apk`).

## Budowanie

Potrzebny jest JDK 17+ (wystarczy JBR z Android Studio) i Android SDK (compileSdk 37).

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/GravityLauncher-<wersja>-debug.apk
./gradlew assembleRelease      # app/build/outputs/apk/release/GravityLauncher-<wersja>-release.apk
```

## Bezpieczeństwo

Nigdy nie zostaniesz bez nawigacji:

- Gdy usługa gestów się zatrzyma (awaria, aktualizacja, wyłączenie), systemowe przyciski wracają same.
- Kafelek **Gesty** w szybkich ustawieniach w każdej chwili przełącza z powrotem na przyciski.

Usługa ułatwień dostępu nie czyta zawartości ekranu. Kładzie tylko cienkie paski dotyku wzdłuż krawędzi.

## Aplikacje podwójne (Xiaomi „Dual apps”)

Aplikacje z głównego profilu otwierają się od razu, bez pytania „którą aplikację?”. Sklonowana kopia nadal pokazuje systemowy wybór, bo MIUI nie pozwala innym aplikacjom go pomijać.

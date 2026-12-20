# MMTV Dev på Toshiba

Arbeta på `dev-experimental`. Kör från projektroten på mac5 med Android SDK
(`ANDROID_HOME`, Build Tools 36.0.0, adb), JDK 21, Python 3, OpenSSL och
befintlig Gradle-cache. TMDB använder `TMDB_READ_TOKEN` i den lokala,
Git-ignorerade `local.properties`.

| Kommando | Resultat |
| --- | --- |
| `./dev.sh` | Bygger offline och installerar eller uppdaterar Dev på 192.168.68.61:5555 med adb -r. Startar ingen app. |
| `./dev.sh build` | Bygger och verifierar Dev utan installation. APK:n ligger i `app/build/outputs/apk/dev/`. |
| `./dev.sh logs` | Visar lokal logcat för Dev-appens UID. Avsluta med Ctrl+C. |

För en annan enhet, använd exempelvis `MMTV_DEVICE=emulator-5554 ./dev.sh`.
Skriptet kör `bash gradlew --offline :app:assembleDev`. Det skapar en separat
signeringsnyckel vid första bygget. Behåll katalogen `~/.local/share/mmtv-dev/`
privat och säkerhetskopiera den skyddat. Samma nyckel krävs för framtida
uppdateringar som ska behålla Dev-data. Lägg aldrig nyckel eller lösenord i Git.

Dev ärver releaseinställningarna och har egen Android-sandlåda via
`com.example.mmtv.dev`. Logga in separat vid första manuella start.
OTA är avstängt. Starttider loggas lokalt med taggen `MMTVStart`.
För enbart starttider, kör `./dev.sh logs | grep --line-buffered MMTVStart`.
Fönsterfokus och första layout av innehållet mäts separat.

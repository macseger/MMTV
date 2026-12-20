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

## Återställ Cinema Edition 6.5

Marcus har godkänt förbättringarna till och med 07 på Toshiba. Taggen pekar på
källkoden. Den här dokumentationen tillkom i nästa commit.

| Återställningspunkt | Värde |
| --- | --- |
| Gren | `dev-experimental` |
| Tagg | `dev-6.5-cinema-stable` |
| Kodcommit | `783d2db574e4858ddc76630a0b011114f04a7eb8` |
| Lokal APK på mac5 | `~/MMTV-Dev-6.5-Cinema-Stable.apk` |
| SHA-256 | `a0a052a5e3c18b05eb4d0169fec3f440e6a6c83fe0b7ae6777e556a1d9b05dec` |

### Återställ källkoden

Kör från projektroten. Detta skapar en separat arbetskopia i en ny katalog
och lämnar pågående experiment orörda.

```bash
git fetch origin tag dev-6.5-cinema-stable &&
test "$(git rev-parse 'dev-6.5-cinema-stable^{commit}')" = 783d2db574e4858ddc76630a0b011114f04a7eb8 &&
git worktree add --detach ../MMTV-Cinema-Stable dev-6.5-cinema-stable
```

### Återställ exakt samma Dev-app

APK:n finns lokalt på mac5 och ingår inte i Git. Dess SHA-256 har verifierats
mot den installerade Dev-appen på Toshiba. Använd den sparade filen för att
återställa appen utan ombyggnad. Kör följande endast vid återställning.

```bash
apk="$HOME/MMTV-Dev-6.5-Cinema-Stable.apk"
tv=192.168.68.61:5555
sha=a0a052a5e3c18b05eb4d0169fec3f440e6a6c83fe0b7ae6777e556a1d9b05dec
printf '%s  %s\n' "$sha" "$apk" | sha256sum --check - &&
adb -s "$tv" install --no-incremental -r "$apk" &&
adb -s "$tv" shell 'sha256sum "$(pm path com.example.mmtv.dev | head -n 1 | cut -d: -f2)"' | grep -F "$sha"
```

Uppdateringen behåller befintliga Dev-data. APK:n innehåller ingen kopia
av appdata. Om Android nekar en nedgradering eller signaturen skiljer sig,
avbryt och behåll den installerade appen och dess data.

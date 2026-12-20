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

## Feature Complete 6.5 – fryst releasekandidat

Marcus har godkänt 01–08 på Toshiba. Feature Freeze gäller. Inga nya funktioner.
Taggen omfattar kodcommitten nedan och en efterföljande ändring enbart i DEV.md.

| Återställningspunkt | Värde |
| --- | --- |
| Gren | `dev-experimental` |
| Tagg | `dev-6.5-feature-complete` |
| Kodcommit | `7ecb18e9760788caa0253d5315b8f53ae005dd5a` |
| Lokal APK på mac5 | `~/MMTV-Dev-6.5-Feature-Complete.apk` |
| SHA-256 verifierad mot Toshiba | `8389f14104adb3fe6631bf74c79e665d00600ad1f3871e39b9bb86605187bd20` |

### Godkända förbättringar

| Nr | Funktion |
| --- | --- |
| 01 | Genväg på startsidan till den befintliga manuella Live-TV-uppdateringen när utrymmet räcker. |
| 02 | Separata TMDB-notiser vid start och lyckat slut av större synk, utanför uppspelning. |
| 03 | Behovsstyrd livesynk även vid kallstart med bibehållen förstasynk och återupptagning. |
| 04 | Moderniserade inställningar och dialoger med kategorier, TV-fokus och mobilanpassning. |
| 05 | Bild och videokvalitet visar diagnostik för källa, skärm, HDR och avkodning. |
| 06 | Bildinfo för Live-TV, film och serier med bilddata, överföringshastighet och uppspelningsstatistik. |
| 07 | Cinema Edition med kompakta ikonknappar, Play/Paus, Nästa avsnitt när tillgängligt, fokusförklaringar och valbar automatisk paus. Korrigerad laddningsring vid spolning, bredbildsklassning och stabil hastighetsvisning. |
| 08 | Svensk EPG kompletterar aktuella luckor med leverantörens program först. Separat HTTPS-klient, IPv4-prioritet, samordnad 24-timmarscache per konto och lokal diagnostik via MMTVSwedishEPG. |

Bildexperimenten ingår inte. Cinema Stable finns kvar som separat återställningspunkt.

### Återställ Feature Complete

Hämta koden i en separat arbetskopia från projektroten.

```bash
git fetch origin tag dev-6.5-feature-complete &&
git diff --exit-code 7ecb18e9760788caa0253d5315b8f53ae005dd5a dev-6.5-feature-complete -- . ':(exclude)DEV.md' &&
git worktree add --detach ../MMTV-Feature-Complete dev-6.5-feature-complete
```

Kör följande endast vid återställning av Dev på Toshiba. APK:n ligger utanför Git.
Uppdateringen behåller appdata. Avbryt vid fel utan att avinstallera eller rensa data.

```bash
apk="$HOME/MMTV-Dev-6.5-Feature-Complete.apk"
tv=192.168.68.61:5555
sha=8389f14104adb3fe6631bf74c79e665d00600ad1f3871e39b9bb86605187bd20
printf '%s  %s\n' "$sha" "$apk" | sha256sum --check - &&
adb -s "$tv" install --no-incremental -r "$apk" &&
adb -s "$tv" shell 'sha256sum "$(pm path com.example.mmtv.dev | head -n 1 | cut -d: -f2)"' | grep -F "$sha"
```

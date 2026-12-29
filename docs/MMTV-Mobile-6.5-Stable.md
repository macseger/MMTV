# MMTV 6.5 Mobile Dev – stabil återställningspunkt

Marcus och Samantha har praktiskt godkänt etapperna 01–04 inklusive PPV-finputsningen. Kontroll gjord 2026-12-29 på mac5 mot OnePlus Nord 5 (CPH2709).

| Del | Värde |
| --- | --- |
| Bas | Officiell `v6.5` (`0f262c30faa2964fe62077adb6034bcc38d83d7f`) |
| GitHub | [macseger/MMTV](https://github.com/macseger/MMTV) |
| Gren | `dev-mobile` |
| Annoterad tagg | [dev-6.5-mobile-stable](https://github.com/macseger/MMTV/tree/dev-6.5-mobile-stable) |
| Godkänd källkod | `1574a7d876dfc47d2884523a781488c6b99ec03d` |
| App | MMTV Mobile Dev · `com.example.mmtv.mobile.dev` · 6.5 (25) |
| Lokal APK | `~/MMTV-Mobile-Dev-v6.5-Stable.apk` (23 074 696 byte) |
| APK SHA-256 | `d2b70bb07f31242092bb5d745c0c69a5617071b984c996c781a364febc79dbb2` |
| Dev-certifikat SHA-256 | `25feeabae2ccb5456e94978376de3d15c4452c90906b1f007851be5b272f1d5c` |

Taggen pekar på dokumentationscommitten direkt efter den godkända källkoden. Endast denna fil tillkom i det steget. Kommandot `git rev-parse 'dev-6.5-mobile-stable^{commit}'` visar taggens fullständiga commit-ID. Använd taggen för återställning även när grenen har gått vidare.

## Godkända förbättringar

### Etapp 01 · `683faea`

- Separat Dev-identitet, appdata och automatisk Dev-signering. OTA och växlingen till TV-läge är avstängda. Mobilgränssnittet följer skärmens orientering.
- Inloggning med originallogotyp, server, användarnamn, dolt eller synligt lösenord, inklistring, anpassade tangentbord, rullning, laddningsstatus, felmeddelanden och avancerat val av User-Agent.
- Kompakt topprad med uppdatering, sök och inställningar. Startsida med senaste kanaler, programbeskrivning, EPG-progress, fortsätt titta, TMDB-trender, nytillagt och favoriter.
- Bottenmeny med Hem, Live-TV, Filmer, Serier och Favoriter samt genvägar till Catch-up och PPV.

### Etapp 02 · `e08e006`

- Sammanhängande inställningssida med kategorirubriker. Film- och serieutbud med rullgardinsmeny, lodrät rullning, 2:3-affischer och tre kolumner i stående läge, fler i liggande.
- Tryck på Live-TV öppnar snabbinfo. Svep åt höger öppnar kanalväljaren, åt vänster favoriternas EPG och uppåt eller nedåt byter kanal. Öppna paneler har egna touchytor.
- Kanalväljaren har två kolumner i liggande läge och separata vyer i stående. Kompakt programinformation, hastighetsvisning, rullbar favorittidslinje och vägledning när favoriter saknas.

### Etapp 03 · `a024ab7`

- Kompakt Live-TV-panel med märkta ikonknappar, programinformation, kommande program och kanalgenvägar. Tablån sammanför identiska sändningar från guide och arkiv efter titel, start och slut.
- Rullbara detaljsidor med tonad TMDB-bakgrund, metadata, medverkande, uppspelning, återupptagning, favoriter, säsongsval, avsnitt och visningsprogress.
- Cinema-panel med bibehållna kontroller och valbar automatisk paus. Tidslinjen visar positionen vid tryck eller dragning och spolar en gång när fingret släpps utan att byta uppspelningsläge.

### Etapp 04 inklusive PPV · `1574a7d`

- Kompakt Spela-knapp i liggande läge. Upprepade uppgifter i avsnittsnamn förenklas visuellt. Originalmetadata och identiteter bevaras.
- Högersvep öppnar Alla kanaler direkt. Cast-ikonen följer videobildens överkant i stående läge.
- PPV använder valda lokala Live-TV-kategorier och befintliga kategori-ID:n. Rullgardinsmenyn innehåller Alla PPV-kanaler och individuella kategorier. Ingen kanal kräver EPG eller pågående sändning. Vyn skiljer på laddning, tomt utbud och fel.
- PPV har lokala picons, programinfo, progress och favoriter. Kanalnamn radbryts utan avklippning. Vid tydlig struktur visas leverantör och tid mindre ovanför matchen.
- Chromecast är fortfarande ofullständigt. Knappen och standardmottagaren finns, men appen skickar inget media-load-anrop. Ingen Cast-implementation ingår i denna återställningspunkt.

## Återställ källkoden utan att skriva över pågående arbete

Kör från en befintlig klon av MMTV. Välj en ledig katalog om sökvägen redan används.

```bash
git fetch origin tag dev-6.5-mobile-stable
git rev-parse 'dev-6.5-mobile-stable^{commit}'
git diff --exit-code 1574a7d876dfc47d2884523a781488c6b99ec03d dev-6.5-mobile-stable -- app
git worktree add --detach ../MMTV-Mobile-6.5-Stable dev-6.5-mobile-stable
git -C ../MMTV-Mobile-6.5-Stable status --short --branch
```

För fortsatt utveckling kan du skapa en ny gren i den separata arbetskopian med `git -C ../MMTV-Mobile-6.5-Stable switch -c dev-mobile-recovery`. Den ordinarie TV-grenen berörs inte.

## Kontrollera och återställ den exakta APK:n

Stable-filen är en direkt kopia av `~/MMTV-Mobile-Dev-v6.5-Etapp04-PPV-finputsning.apk`. Båda filerna och telefonens installerade `base.apk` hade samma SHA-256 vid kontrollen. Git innehåller källkod och dokumentation. Spara APK:n separat tillsammans med kontrollsumman. Lokala nycklar, inloggningsuppgifter och telefonens appdata ingår inte.

Kontrollera filen på mac5 innan du använder den. Om Stable-filen saknas kan du kopiera den ursprungliga PPV-finputsningen till samma sökväg och kontrollera den på nytt.

```bash
cd "$HOME"
echo 'd2b70bb07f31242092bb5d745c0c69a5617071b984c996c781a364febc79dbb2  MMTV-Mobile-Dev-v6.5-Stable.apk' | sha256sum -c -
```

Följande gäller endast vid en framtida återställning. Ange den auktoriserade OnePlus-telefonens aktuella ADB-serienummer och kontrollera modell och installerat paket. Avbryt om filkontrollen misslyckas eller telefonen är fel.

```bash
adb devices -l
read -r -p "OnePlus ADB-serienummer: " phone
adb -s "$phone" shell getprop ro.product.model
adb -s "$phone" shell pm path com.example.mmtv.mobile.dev
```

Om telefonen visar CPH2709 och du vill återställa appen, använd en uppdatering på plats. Kontrollera sedan att den installerade filens SHA-256 stämmer med tabellen.

```bash
adb -s "$phone" install -r "$HOME/MMTV-Mobile-Dev-v6.5-Stable.apk"
adb -s "$phone" shell 'sha256sum "$(pm path com.example.mmtv.mobile.dev | sed -n "s/^package://p" | head -1)"'
```

Vid signaturkonflikt eller nekad nedgradering, avbryt. Avinstallera inte appen och rensa inte lagringen. En uppdatering på plats behåller befintliga data men återskapar inte tidigare datainnehåll.

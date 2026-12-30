# MMTV 6.6 – Event & Archive Edition

Marcus godkände båda TV-vyerna på Toshiba den 30 december 2026. Funktionsomfånget är fryst vid `dev-6.6-feature-complete`.

## PPV – Evenemang

Kalendern läser de valda LIVE-kategorierna lokalt. Kategorinamnet identifierar en leverantör och kategori-ID avgör vilka kanaler som hör dit. Välj leverantör och datum med OK. Alla datum inkluderar även okända datum. Kända tider sorteras i stigande ordning med lokala datum och svenska veckodagar.

Numrerade reservkanaler i kända format döljs när cachen saknar konkreta programuppgifter. Välj **Visa även reservkanaler** för att se dem. Okända namnformat visas i sin helhet. Datum utan år tolkas bara från igår till 31 dagar framåt. Filtreringen hämtar ingen extra EPG.

Efter uppspelning återställs filtren, rullningsläget och kortet med samma kanal-ID. Om kanalen försvunnit väljs närmaste kvarvarande position.

## Catch-up – TV-arkiv

Välj Idag, Igår, I förrgår eller ett äldre datum med tillgängliga program. Senaste sändningen visas först. **Alla kanaler** samlar redan hämtade arkiv för valda LIVE-kategorier. Vyn kan vara ofullständig. Tryck OK på en kanal för att läsa dess arkiv. Att flytta fokus, byta datum eller rulla startar inga arkivanrop.

Arkivet använder leverantörens kanalflagga och avslutade program med giltiga tider. Kanalens arkivperiod räknas i dygn. Om perioden saknas krävs uttryckligt arkivstöd för programmet. Ett nekande programsvar utesluter programmet. Svensk kompletterings-EPG ger ingen egen rätt till arkivuppspelning.

Kontots filcache gäller i fem minuter och accepterar helt historiska arkivsvar. Befintlig timeshift används. Vid återgång återställs datum, kanal, rullningsläge och fokus med kanal-ID och programmets starttid som nyckel.

## Återställning av TV Dev

Taggen avser Dev-bygget med app-ID `com.example.mmtv.dev`, separat appdata och avstängd OTA. Den godkända APK:n sparades på byggdatorn som `~/MMTV-Dev-6.6-Feature-Complete.apk`. Kontrollera filen med `sha256sum -c ~/MMTV-Dev-6.6-Feature-Complete.apk.sha256`.

SHA-256 för exakt godkänd Dev-APK på Toshiba

```
024ea225f374e4981c0afa9239d0094206c1ca775f74424be8207cf866288b29
```

Tidigare PPV-kontrollpunkter är `dev-6.6-event-stable` och `dev-6.6-event-stable-v2`. Produktionspaketet förbereds separat med ordinarie app-ID och versionskod 26.

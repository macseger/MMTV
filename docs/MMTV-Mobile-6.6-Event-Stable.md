# MMTV Mobile 6.6 Event Stable

Marcus godkände PPV Mobile Event Edition på OnePlus Nord 5 (CPH2709) den 30 december 2026. Grenen `dev-mobile-ppv-event` utgår från `dev-6.5-mobile-cast-working` (e971aa7). Den annoterade taggen `dev-6.6-mobile-event-stable` markerar den godkända versionen.

## PPV på mobilen

- Välj Alla datum, Idag eller Imorgon och begränsa listan med leverantörsmenyn. Alla datum visar även sändningar där datumet är okänt.
- Datumtolkning, kronologisk sortering och identifiering av reservkanaler följer TV 6.6. En reservkanal med ett giltigt program i den lokala guiden visas som evenemang. Övriga reservkanaler visas med alternativet Visa även reservkanaler.
- Mörka, rundade kort visar leverantör och datum i turkost, tid i grönt samt evenemangsnamn, spelikon och favoritknapp. Filtren anpassas efter skärmbredden i stående och liggande läge.
- Vid återgång från uppspelning behålls filtren och listans position. Om det valda evenemanget har flyttats utanför vyn söker listan upp det via kanalens ID.

PPV använder lokala kanaldata och programguiden utan nya nätverksanrop. Cast, spelare, nätverksmotor, synk och databas är oförändrade. OTA är fortsatt avstängd i Mobile Dev.

## Verifiering och arkiv

Dev-bygget och tre riktade JUnit-tester godkändes före installationen. Testerna täcker årsskifte, sortering, okända datum, reservkanaler med programguide, leverantörsfilter och dubbletter. Ingen fullständig testsvit kördes.

Den installerade APK:n kopierades från OnePlus och jämfördes byte för byte med det tidigare Dev-bygget. SHA-256 på telefonen och arkivkopian överensstämde. Ingen omkompilering gjordes vid arkivering.

- Lokal fil utanför Git `~/MMTV-Mobile-Dev-v6.6-Event-Stable.apk`
- Paket `com.example.mmtv.mobile.dev` med Dev-signering
- Checkpointen heter 6.6. Den godkända APK:n behåller `versionName=6.5` och `versionCode=25`.
- SHA-256 `f1342731f82183be6a0d68493f6996c83a62e2abf8f73b786a7dc53e69ba85a5`

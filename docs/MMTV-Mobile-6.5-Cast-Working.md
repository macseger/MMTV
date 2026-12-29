# MMTV Mobile 6.5 – fungerande Cast för film

Praktiskt verifierat 2026-12-29 från OnePlus Nord 5 till Toshiba med Google Default Media Receiver. Experimentgrenen `dev-mobile-cast` utgår från `dev-6.5-mobile-stable` vid `7eb30cd3421e05837926190dba8a97249203e6e8`. Den annoterade taggen `dev-6.5-mobile-cast-working` identifierar denna kontrollpunkt.

## Verifierade funktioner

Telefonen lämnade över filmen till TV:n med bild och ljud. Spela, pausa och touchspolning fungerade från telefonen. Efter avslutad Cast fortsatte filmen lokalt från rätt position. Mottagaren registrerade LOAD, kPlaying, kSeek, kPause och kPlay. Telefonens egen Cast-logg fanns inte kvar vid insamlingen. Den praktiska kontrollen bekräftar återgången till lokal uppspelning.

## Format och begränsningar

| Försök | Format enligt filändelse och avsändarkod | Spår enligt mottagaren | Resultat |
| --- | --- | --- | --- |
| Fungerande film | MKV, `video/x-matroska` | H.264 High 1916 × 802, AAC stereo 2 kanaler 48 kHz | Bild, ljud och fjärrkontroll fungerade |
| Tidigare film | MKV, `video/x-matroska` | H.264 High 1920 × 1038, AAC 5.1_BACK 6 kanaler 48 kHz | Unsupported channel layout 12, audio render error, PipelineStatus 19 |
| Tidigare Live-TV | MPEG-TS, `video/mp2t` | Inga spår identifierade | FFmpegDemuxer kunde inte öppna strömmen, PipelineStatus 12 |

Filändelsen och avsändarens MIME-val pekar på Matroska för båda filmerna. Mottagaren identifierade spåren men rapporterade ingen separat containeridentifiering. Ljudkanalerna är en tydlig skillnad mellan filmerna. Resultatet visar inte att alla 5.1-spår misslyckas. Live-TV stannade tidigare i förloppet. Leverantörens HLS-stöd är fortfarande obekräftat efter en blockerad omdirigering till annan värd. Inga tillfälliga HLS-kontroller ingår. Feltexten vid ett obekräftat sessionsavslut kan dölja ett tidigare mottagarfel.

## Återställning och verifiering

Hämta taggen och skapa en separat arbetskatalog för källkoden.

```sh
git fetch origin tag dev-6.5-mobile-cast-working
git rev-parse 'dev-6.5-mobile-cast-working^{commit}'
git worktree add --detach ../MMTV-Cast-Working dev-6.5-mobile-cast-working
```

Den installerade Dev-signerade APK:n för `com.example.mmtv.mobile.dev` sparades lokalt utanför Git. Jämför kontrollsumman före användning.

```sh
sha256sum ~/MMTV-Mobile-Dev-v6.5-Cast-Working.apk
```

SHA-256 `f3f6a0ab5bb0fa4c0a843550d3e5f1395387f93c4ea2370b0dcb54ed7aeffb02`

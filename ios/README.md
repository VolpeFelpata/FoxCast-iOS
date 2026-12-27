# FoxCast per iOS / iPadOS

WebKit (obbligatorio su iOS) + adblock con `adblock-rust`, il motore di Brave.

## Compilare
1. Carica il progetto su GitHub (inclusa la cartella `.github`).
2. **Actions → Build FoxCast iOS → Run workflow**.
3. Scarica l'artefatto `FoxCast-ios-ipa` ed estrai `FoxCast.ipa`.

## Installare
L'IPA non è firmata: installala con **Sideloadly**, **AltStore** o **SideStore** usando il tuo Apple ID.
Serve un computer per la prima configurazione. Con un Apple ID gratuito la firma scade dopo 7 giorni
e va rinnovata. Sull'iPhone attiva **Impostazioni → Privacy e sicurezza → Modalità sviluppatore**.

Al primo avvio consenti l'accesso alla **rete locale**. Il primo caricamento dell'adblock richiede
qualche secondo; il menu ⋮ mostra quante liste sono attive.

## Differenze rispetto ad Android
- Niente estensioni `.xpi` (né Dark Reader): l'adblock è integrato.
- L'adblock blocca richieste e nasconde elementi; non esegue gli scriptlet di Brave Shields,
  quindi alcune pubblicità (per esempio quelle di YouTube) possono restare.
- I filtri si aggiornano ricompilando l'app.
- Il rilevamento video osserva la pagina dall'interno: su alcuni siti (per esempio richieste fatte
  da web worker) può trovare meno video.
- Il volume della TV si regola dal telecomando nell'app, non dai tasti fisici.
- L'app resta attiva in background solo mentre è in corso una trasmissione. Se la chiudi, si ferma.
- Le credenziali delle liste sono salvate senza cifratura, come su Android.

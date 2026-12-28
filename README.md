<div align="center">

# 🦊 FoxCast per iOS

**Naviga su iPhone o iPad. Guarda sul grande schermo.**

Browser che invia i video a TV, computer e altri dispositivi della rete Wi-Fi, senza installare nulla sul ricevitore.

![iOS](https://img.shields.io/badge/iOS%20%2F%20iPadOS-16%2B-000000?logo=apple&logoColor=white)
![Swift](https://img.shields.io/badge/Swift-F05138?logo=swift&logoColor=white)
![WebKit](https://img.shields.io/badge/Engine-WebKit-006CFF)
![Adblock](https://img.shields.io/badge/Adblock-adblock--rust-FB542B?logo=brave&logoColor=white)

</div>

---

## ✨ Funzionalità

### 🌐 Browser
- Motore **WebKit** con adblock integrato, generato con `adblock-rust` (il motore di Brave)
- Schede a riquadri, cronologia e barra che si nasconde scorrendo
- Rilevamento automatico di video e sottotitoli nelle pagine

### 📺 Trasmissione
- Abbinamento con un **codice a 4 cifre**, ricordato tra un avvio e l'altro
- Player web con supporto **HLS**, **MP4** e dirette **MPEG-TS**, più YouTube
- Proxy locale per le sorgenti che non si aprono direttamente

### 📋 Liste personali
- Link **M3U / M3U8** o account **Xtream**
- Con Xtream: dirette, film e **serie TV** con stagioni ed episodi
- Categorie, ricerca, preferiti e copia salvata di dirette e film

### 💬 Sottotitoli e audio
- Scelta delle tracce audio e dei sottotitoli
- File esterni `.srt`, `.vtt`, `.zip` con regolazione della sincronia
- Stile personalizzabile

### 🎛️ Controllo
- Telecomando nell'app, con volume della TV
- Comandi nella schermata di blocco durante la trasmissione

---

## 🚀 Installazione

### 1. Compila l'IPA
La build **Build FoxCast iOS** parte a ogni caricamento sul ramo `main`; si può avviare anche da **Actions → Run workflow**.
Al termine scarica l'artefatto `FoxCast-ios-ipa` ed estrai `FoxCast.ipa`.

### 2. Installa con Sideloadly
1. Collega il dispositivo al computer e autorizzalo.
2. Trascina `FoxCast.ipa` in Sideloadly, inserisci il tuo Apple ID e premi **Start**.
3. Sul dispositivo attiva **Impostazioni → Privacy e sicurezza → Modalità sviluppatore**.
4. In **Impostazioni → Generali → VPN e gestione dispositivo** autorizza il tuo Apple ID.
5. Al primo avvio consenti l'accesso alla **rete locale**.

### 3. Rinnovo automatico
Con un Apple ID gratuito la firma dura **7 giorni**. Per rinnovarla in automatico attiva la sincronizzazione Wi-Fi
(iTunes o Finder) e l'opzione di aggiornamento automatico in Sideloadly.
Il computer deve essere acceso, con il servizio di Sideloadly attivo e sulla stessa rete (o collegato via cavo).

---

## 📖 Come si usa

1. Collega telefono e ricevitore alla **stessa rete Wi-Fi**.
2. Sul ricevitore apri <https://volpefelpata.github.io/FoxCast/>.
3. In FoxCast tocca **Connetti TV** e inserisci il codice.
4. Avvia un video, tocca **Video** e invialo. In alternativa scegli un contenuto da **Liste**.

> Per usare una tua pagina di abbinamento, attiva **Settings → Pages** (ramo `main`, cartella `/docs`)
> e cambia `pairingPage` in `ios/FoxCast/AppModel.swift`.

---

## 🗂️ Struttura

```
.github/workflows/ios.yml   # Build dell'IPA
docs/index.html             # Pagina di abbinamento
ios/
├── project.yml             # Progetto Xcode (XcodeGen)
├── adblock/                # Liste filtri e convertitore Rust
└── FoxCast/                # App Swift, player e rilevamento video
```

---

## ℹ️ Note

- Le estensioni Firefox della versione Android non sono disponibili.
- L'adblock non esegue gli scriptlet di Brave Shields: alcune pubblicità, per esempio su YouTube, possono restare.
- I filtri si aggiornano ricompilando l'app.
- Il rilevamento video su alcuni siti può trovare meno video rispetto ad Android.
- L'app resta attiva in background solo durante una trasmissione.
- Formati come MKV, video MPEG-2 o audio AC3 potrebbero non essere riprodotti dal ricevitore.
- Le credenziali delle liste sono salvate senza cifratura.
- Il codice di abbinamento e l'indirizzo locale transitano tramite [ntfy.sh](https://ntfy.sh).

## ⚖️ Uso responsabile

FoxCast non include né distribuisce alcun contenuto. Usalo solo con video e liste per cui hai il diritto di accesso.

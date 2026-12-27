<div align="center">

# 🦊 FoxCast

**Naviga sul telefono. Guarda sul grande schermo.**

Browser Android basato su Firefox che invia i video a iPad, TV, computer e altri dispositivi della tua rete Wi-Fi, senza installare nulla sul ricevitore.

![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white)
![GeckoView](https://img.shields.io/badge/Engine-GeckoView-FF7139?logo=firefoxbrowser&logoColor=white)

</div>

---

## ✨ Funzionalità

### 🌐 Browser
- Motore **GeckoView**, lo stesso di Firefox
- Schede a riquadri e barra degli indirizzi che segue lo scorrimento
- Menu a tendina nativi e supporto alle estensioni Firefox (`.xpi`)
- Rilevamento automatico di video e sottotitoli nelle pagine

### 📺 Trasmissione
- Abbinamento con un **codice a 4 cifre**, ricordato tra un avvio e l'altro
- Player web con supporto **HLS**, **MP4** e dirette **MPEG-TS**
- Proxy locale sul telefono per le sorgenti che non si aprono direttamente
- Schermo intero, anche su iPad

### 📋 Liste personali
- Importazione tramite link **M3U / M3U8** o account **Xtream**
- Categorie, ricerca e preferiti
- Aggiornamento a ogni avvio, con copia salvata se il server non risponde

### 💬 Sottotitoli e audio
- Scelta delle tracce audio e dei sottotitoli
- File esterni `.srt`, `.vtt`, `.zip` con regolazione della sincronia
- Carattere, stile, dimensione, colori, opacità, bordo e posizione
- Impostazioni disponibili sia dal player sia dal telecomando

### 🎛️ Controllo
- Telecomando integrato nell'app
- Comandi nella notifica e nella schermata di blocco
- Riproduzione mantenuta attiva con il telefono in standby

---

## 🚀 Installazione

### 1. Attiva la pagina di abbinamento
**Settings → Pages** → Branch `main`, cartella `/docs` → **Save**

### 2. Compila l'APK
**Actions → Build FoxCast APK → Run workflow**, poi scarica l'artefatto `FoxCast-debug-apk`.

### 3. Installa sul telefono
Estrai lo zip, installa l'APK (`arm64`) e consenti l'esclusione dall'ottimizzazione della batteria.

---

## 📖 Come si usa

1. Collega telefono e ricevitore alla **stessa rete Wi-Fi**.
2. Sul ricevitore apri la pagina di abbinamento (l'indirizzo compare nell'app).
3. Sul telefono tocca **Connetti TV** e inserisci il codice.
4. Avvia un video, tocca **Video** e invialo. In alternativa scegli un canale da **Liste**.

---

## 🗂️ Struttura

```
app/src/main/
├── assets/
│   ├── receiver.html        # Player web
│   └── sniffer/             # Estensione di rilevamento
├── java/com/foxcast/app/
│   ├── MainActivity.kt      # Browser e telecomando
│   ├── LocalCastServer.kt   # Server e proxy locale
│   ├── CastService.kt       # Servizio in background e notifica
│   ├── PlaylistManager.kt   # Liste M3U e Xtream
│   └── SelectPrompt.kt      # Menu a tendina
docs/
└── index.html               # Pagina di abbinamento
```

---

## ℹ️ Note

- A schermo intero su iPad e iPhone i sottotitoli usano lo stile di sistema.
- Alcuni formati (ad esempio MKV, video MPEG-2 o audio AC3) potrebbero non essere riprodotti dal browser.
- Le credenziali delle liste sono salvate sul telefono senza cifratura.
- Il codice di abbinamento e l'indirizzo locale transitano tramite [ntfy.sh](https://ntfy.sh).

## ⚖️ Uso responsabile

FoxCast non include né distribuisce alcun contenuto. Usalo solo con video e liste per cui hai il diritto di accesso.

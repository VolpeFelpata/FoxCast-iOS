import SwiftUI
import UniformTypeIdentifiers

func formatTime(_ seconds: Double) -> String {
    guard seconds.isFinite, seconds >= 0 else { return "00:00" }
    let t = Int(seconds)
    return t >= 3600 ? String(format: "%d:%02d:%02d", t / 3600, t % 3600 / 60, t % 60)
                     : String(format: "%02d:%02d", t / 60, t % 60)
}

struct SeekBar: View {
    @EnvironmentObject var model: AppModel
    @State private var dragging: Double?

    var body: some View {
        let p = model.playback
        let max = Swift.max(p.duration, 1)
        VStack(spacing: 2) {
            Slider(value: Binding(get: { dragging ?? min(p.currentTime, max) }, set: { dragging = $0 }),
                   in: 0...max) { editing in
                if !editing, let v = dragging {
                    model.server.seek(to: v)
                    dragging = nil
                }
            }
            .disabled(p.duration <= 0)
            HStack {
                Text(formatTime(dragging ?? p.currentTime))
                Spacer()
                Text(p.duration > 0 ? formatTime(p.duration) : "--:--")
            }
            .font(.caption.monospacedDigit())
        }
    }
}

struct MiniBar: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        VStack {
            SeekBar()
            HStack {
                Button("-10s") { model.server.seek(by: -10) }
                Button(model.playback.isPaused ? "▶ Play" : "⏸ Pausa") { model.server.togglePlayPause() }
                Button("+10s") { model.server.seek(by: 10) }
                Button("■ Stop", role: .destructive) { model.stopCast() }
                Button("▲ Controlli") { model.showRemote = true }
            }
            .buttonStyle(.bordered).font(.caption)
        }
        .padding(8)
        .background(Color.white.opacity(0.06))
    }
}

struct RemoteView: View {
    @EnvironmentObject var model: AppModel
    @State private var importing = false

    private let styles: [(String, String, [(String, String)])] = [
        ("Carattere", "font", [("Sans", "sans"), ("Serif", "serif"), ("Monospazio", "mono"), ("Arrotondato", "round"), ("Condensato", "narrow")]),
        ("Stile", "weight", [("Normale", "normal"), ("Grassetto", "bold"), ("Corsivo", "italic"), ("Grassetto corsivo", "bolditalic")]),
        ("Grandezza", "size", [("70%", "70"), ("85%", "85"), ("100%", "100"), ("125%", "125"), ("150%", "150"), ("200%", "200")]),
        ("Colore testo", "color", [("Bianco", "255,255,255"), ("Giallo", "255,230,0"), ("Ciano", "0,230,255"), ("Verde", "90,255,120")]),
        ("Opacità testo", "textAlpha", [("100%", "1"), ("75%", "0.75"), ("50%", "0.5")]),
        ("Colore sfondo", "bg", [("Nero", "0,0,0"), ("Grigio", "70,70,70"), ("Blu", "10,30,90"), ("Bianco", "255,255,255")]),
        ("Opacità sfondo", "bgAlpha", [("Nessuno", "0"), ("25%", "0.25"), ("50%", "0.5"), ("75%", "0.75"), ("100%", "1")]),
        ("Bordo testo", "edge", [("Nessuno", "none"), ("Contorno", "outline"), ("Ombra", "shadow")]),
        ("Posizione", "pos", [("Basso", "8%"), ("Medio", "22%"), ("Alto", "75%")])
    ]

    var body: some View {
        let p = model.playback
        VStack(spacing: 20) {
            HStack {
                Button("← Browser") { model.showRemote = false }.buttonStyle(.bordered)
                Spacer()
                Text(model.code.isEmpty ? "FoxCast TV" : "TV #\(model.code)").bold().foregroundStyle(.orange)
            }
            Spacer()
            Text(p.isStopped ? "Nessun video attivo" : p.isPaused ? "Video in pausa" : "In riproduzione sulla TV")
                .font(.title3.bold())
            SeekBar()
            HStack(spacing: 12) {
                big("↺ -10s") { model.server.seek(by: -10) }
                big(p.isPaused ? "▶ Play" : "⏸ Pausa") { model.server.togglePlayPause() }
                big("↻ +10s") { model.server.seek(by: 10) }
            }
            HStack(spacing: 20) {
                Button { model.server.changeVolume(by: -0.1) } label: { Image(systemName: "speaker.minus.fill") }
                Text("Volume TV \(Int((p.volume * 100).rounded()))%").monospacedDigit()
                Button { model.server.changeVolume(by: 0.1) } label: { Image(systemName: "speaker.plus.fill") }
            }
            .buttonStyle(.bordered)
            HStack(spacing: 12) {
                audioMenu
                subtitleMenu
                styleMenu
            }
            .buttonStyle(.bordered)
            Button(role: .destructive) { model.stopCast() } label: {
                Text("■ Stop video").bold().foregroundStyle(.white).frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .tint(.red)
            Spacer()
        }
        .padding(20)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(red: 0.04, green: 0.06, blue: 0.1).ignoresSafeArea())
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { result in
            guard case .success(let url) = result else { return }
            let access = url.startAccessingSecurityScopedResource()
            defer { if access { url.stopAccessingSecurityScopedResource() } }
            if let data = try? Data(contentsOf: url), let vtt = Subtitles.vtt(from: data) {
                model.server.sendVtt(vtt)
                model.toast("Sottotitolo inviato alla TV!")
            } else {
                model.toast("Nessun file .srt/.vtt valido trovato.")
            }
        }
    }

    private func big(_ label: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(label).bold().foregroundStyle(.black).frame(maxWidth: .infinity).padding(.vertical, 8)
        }
            .buttonStyle(.borderedProminent)
    }

    private var audioMenu: some View {
        Menu("🔊 Audio") {
            if model.playback.audioTracks.isEmpty { Text("Nessuna traccia audio multipla") }
            ForEach(model.playback.audioTracks) { t in
                Button(t.active ? "✓ \(t.name)" : t.name) { model.server.selectAudio(t.index) }
            }
        }
    }

    private var subtitleMenu: some View {
        Menu("💬 Sottotitoli") {
            Button("Carica da telefono (.srt / .vtt / .zip)") { importing = true }
            Button("Ritarda -0.5s (attuale: \(String(format: "%.1f", model.playback.subOffset))s)") {
                model.server.adjustSubOffset(-0.5)
            }
            Button("Anticipa +0.5s") { model.server.adjustSubOffset(0.5) }
            Button("Disattiva sottotitoli") { model.server.clearSubtitle() }
            ForEach(model.playback.subTracks) { t in
                Button("[HLS] \(t.active ? "✓ " : "")\(t.name)") { model.server.selectSubTrack(t.index) }
            }
            ForEach(model.active?.subs ?? []) { s in
                Button("[SUB] \(URL(string: s.url)?.lastPathComponent ?? s.url)") {
                    model.server.sendSniffedSubtitle(s)
                }
            }
        }
    }

    private var styleMenu: some View {
        Menu("Aa Stile") {
            ForEach(styles, id: \.1) { style in
                Menu(style.0) {
                    ForEach(style.2, id: \.1) { option in
                        Button(option.0) { model.server.subStyle(style.1, option.1) }
                    }
                }
            }
            Button("Ripristina predefiniti") { model.server.subStyle("reset", "") }
        }
    }
}

import SwiftUI
import WebKit

enum Panel: String, Identifiable {
    case tabs, videos, history, playlists
    var id: String { rawValue }
}

struct RootView: View {
    @EnvironmentObject var playlists: PlaylistStore
    @EnvironmentObject var model: AppModel
    @State private var panel: Panel?
    @State private var askCode = false
    @State private var codeInput = ""

    var body: some View {
        ZStack(alignment: .top) {
            if let tab = model.active {
                TabScreen(tab: tab, panel: $panel, askCode: $askCode).id(tab.id)
            }
            // Sopra il browser, con sfondo pieno (come la schermata Android)
            if model.showRemote { RemoteView() }
            if let text = model.message {
                Text(text).font(.footnote).padding(10)
                    .background(.ultraThinMaterial, in: Capsule())
                    .padding(.top, 60).allowsHitTesting(false)
            }
        }
        .sheet(item: $panel) { p in
            Group {
                switch p {
                case .tabs: TabsView()
                case .videos: if let tab = model.active { VideosView(tab: tab) }
                case .history: HistoryView()
                case .playlists: PlaylistsView()
                }
            }
            .environmentObject(model)
            .environmentObject(playlists)
        }
        .alert("Connetti TV", isPresented: $askCode) {
            TextField("Es. 4829", text: $codeInput).keyboardType(.numberPad)
            Button("Collega") { model.pair(codeInput); codeInput = "" }
            Button("Annulla", role: .cancel) {}
        } message: {
            Text("Apri sulla TV:\n\(AppModel.pairingPage)\ne inserisci il codice a 4 cifre.")
        }
    }
}

struct WebView: UIViewRepresentable {
    let webView: WKWebView
    func makeUIView(context: Context) -> WKWebView { webView }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}

struct TabScreen: View {
    @EnvironmentObject var model: AppModel
    @ObservedObject var tab: BrowserTab
    @Binding var panel: Panel?
    @Binding var askCode: Bool
    @State private var address = ""
    @FocusState private var typing: Bool

    var body: some View {
        VStack(spacing: 0) {
            if !tab.barsHidden || tab.showHome { topBar }
            if tab.showHome { home } else { WebView(webView: tab.webView) }
            if !model.playback.isStopped { MiniBar() }
            bottomBar
        }
        .background(Color(red: 0.04, green: 0.06, blue: 0.1).ignoresSafeArea())
        .animation(.easeOut(duration: 0.15), value: tab.barsHidden)
        .onAppear { address = tab.showHome ? "" : tab.url }
        .onChange(of: tab.url) { new in if !typing { address = new } }
    }

    private var topBar: some View {
        VStack(spacing: 4) {
            HStack(spacing: 8) {
                Button {
                    model.navigate(address); typing = false
                } label: { Image(systemName: "magnifyingglass") }
                TextField("Cerca o inserisci indirizzo", text: $address)
                    .keyboardType(.webSearch).textInputAutocapitalization(.never)
                    .autocorrectionDisabled().submitLabel(.go).focused($typing)
                    .onSubmit { model.navigate(address) }
                    .padding(9).background(Color.white.opacity(0.1), in: Capsule())
                Button { model.openTab() } label: { Image(systemName: "plus") }
                Button {
                    model.snapshotActive(); panel = .tabs
                } label: {
                    Text("\(model.tabs.count)").font(.caption.bold()).frame(width: 24, height: 24)
                        .overlay(RoundedRectangle(cornerRadius: 5).stroke(Color.primary, lineWidth: 1.5))
                }
                menu
            }
            Text(model.code.isEmpty ? "Apri sulla TV: \(AppModel.pairingPage)" : "TV: #\(model.code)")
                .font(.caption2).foregroundStyle(.secondary)
        }
        .padding(.horizontal, 10).padding(.vertical, 6)
    }

    private var menu: some View {
        Menu {
            Button("Nuova scheda") { model.openTab() }
            Button("Cronologia") { panel = .history }
            Button("Aggiorna pagina") { tab.reload() }.disabled(tab.showHome)
            Toggle(model.adblockStatus, isOn: $model.adblockEnabled)
            Button("Svuota video trovati") { tab.clearMedia(); model.toast("Lista svuotata.") }
            if !model.playback.isStopped { Button("Apri telecomando TV") { model.showRemote = true } }
        } label: { Image(systemName: "ellipsis").frame(width: 28, height: 36) }
    }

    private var bottomBar: some View {
        HStack {
            Button {
                if tab.canGoBack && !tab.showHome { tab.webView.goBack() } else { tab.showHome = true; address = "" }
            } label: { Image(systemName: "chevron.left").frame(width: 36, height: 32) }
            Button { panel = .playlists } label: { Label("Liste", systemImage: "list.bullet") }
            Spacer()
            Button("Connetti TV") { askCode = true }
            Spacer()
            Button {
                if let url = model.youTubeURL { model.cast(SniffedMedia(url: url, format: "youtube")) }
                else if tab.videos.isEmpty { model.toast("Nessun video trovato su questa pagina.") }
                else { panel = .videos }
            } label: { Text("Video (\(tab.videos.count))").bold().foregroundStyle(.black) }
            .buttonStyle(.borderedProminent)
        }
        .font(.footnote)
        .padding(.horizontal, 10).padding(.vertical, 6)
    }

    private var home: some View {
        List {
            Section {
                if model.history.isEmpty {
                    Text("Nessun sito visitato ancora.\nScrivi un indirizzo in alto oppure tocca \"Google\".")
                        .foregroundStyle(.secondary)
                }
                ForEach(model.history) { e in
                    Button { model.navigate(e.url) } label: { HistoryRow(entry: e) }
                }
            } header: {
                HStack {
                    Text("Ultimi siti visitati")
                    Spacer()
                    Button("Google") { model.navigate("https://www.google.com") }
                    Button("Svuota", role: .destructive) { model.clearHistory() }
                }
            }
        }
        .scrollContentBackground(.hidden)
    }
}

struct HistoryRow: View {
    let entry: HistoryEntry
    var body: some View {
        VStack(alignment: .leading) {
            Text(entry.title).bold().lineLimit(1).foregroundStyle(.primary)
            Text(entry.url).font(.caption).lineLimit(1).foregroundStyle(.blue)
        }
    }
}

struct HistoryView: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(model.history) { e in
                Button { model.navigate(e.url); dismiss() } label: { HistoryRow(entry: e) }
            }
            .navigationTitle("Cronologia")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Chiudi") { dismiss() } }
                ToolbarItem(placement: .destructiveAction) { Button("Svuota") { model.clearHistory() } }
            }
        }
    }
}

struct TabsView: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 12)], spacing: 12) {
                    ForEach(model.tabs) { tab in
                        TabCard(tab: tab, selected: tab === model.active,
                                open: { model.select(tab); dismiss() },
                                close: { model.closeTab(tab) })
                    }
                }
                .padding()
            }
            .navigationTitle("Schede aperte (\(model.tabs.count))")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Chiudi") { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    Button { model.openTab(); dismiss() } label: { Image(systemName: "plus") }
                }
            }
        }
    }
}

struct TabCard: View {
    @ObservedObject var tab: BrowserTab
    let selected: Bool
    let open: () -> Void
    let close: () -> Void

    var body: some View {
        VStack(spacing: 4) {
            HStack {
                Text(tab.showHome ? "Pagina iniziale" : tab.title).font(.caption).lineLimit(1)
                Spacer()
                Button(action: close) { Image(systemName: "xmark") }
            }
            .padding(8)
            Color.white.opacity(0.06)
                .frame(height: 180)
                .overlay(alignment: .top) {
                    if let image = tab.snapshot, !tab.showHome { Image(uiImage: image).resizable().scaledToFill() }
                }
                .clipped()
                .contentShape(Rectangle())
                .onTapGesture(perform: open)
        }
        .background(Color.white.opacity(0.1))
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(selected ? Color.orange : .clear, lineWidth: 2))
    }
}

struct VideosView: View {
    @EnvironmentObject var model: AppModel
    @ObservedObject var tab: BrowserTab
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(tab.videos) { video in
                Button {
                    dismiss()
                    // Aspetta la chiusura del pannello prima di aprire il telecomando
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { model.cast(video) }
                } label: {
                    HStack {
                        AsyncImage(url: URL(string: video.thumb)) { $0.resizable().scaledToFill() }
                            placeholder: { Color.gray.opacity(0.2) }
                            .frame(width: 88, height: 50).clipped()
                        Text(video.url).font(.caption).lineLimit(2).foregroundStyle(.primary)
                    }
                }
            }
            .navigationTitle("Invia video alla TV")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Chiudi") { dismiss() } }
                ToolbarItem(placement: .destructiveAction) {
                    Button("Svuota lista") { tab.clearMedia(); dismiss() }
                }
            }
        }
    }
}

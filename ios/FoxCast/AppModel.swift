import SwiftUI
import WebKit

@MainActor
final class AppModel: NSObject, ObservableObject {
    static let pairingPage = "https://volpefelpata.github.io/FoxCast/"

    @Published var tabs: [BrowserTab] = []
    @Published var activeIndex = 0
    @Published var history: [HistoryEntry] = []
    @Published var playback = PlaybackSnapshot()
    @Published var showRemote = false
    @Published var code = UserDefaults.standard.string(forKey: "code") ?? ""
    @Published var message: String?
    @Published var adblockStatus = "Adblock: caricamento..."
    @Published var adblockEnabled = UserDefaults.standard.object(forKey: "adblock") as? Bool ?? true {
        didSet {
            UserDefaults.standard.set(adblockEnabled, forKey: "adblock")
            adblock.apply(adblockEnabled, to: content)
            if let tab = active, !tab.showHome { tab.reload() }
        }
    }

    let server = CastServer()
    private let adblock = AdBlock()
    private let content = WKUserContentController()
    private lazy var keepAlive = KeepAlive(server: server)
    private var timer: Timer?
    private var toastTask: Task<Void, Never>?
    private var castStarted = Date.distantPast

    var active: BrowserTab? { tabs.indices.contains(activeIndex) ? tabs[activeIndex] : nil }

    override init() {
        super.init()
        if let url = Bundle.main.url(forResource: "sniffer", withExtension: "js"),
           let js = try? String(contentsOf: url, encoding: .utf8) {
            content.addUserScript(WKUserScript(source: js, injectionTime: .atDocumentStart, forMainFrameOnly: false))
        }
        content.add(self, name: "foxcast")
        if let data = UserDefaults.standard.data(forKey: "history"),
           let saved = try? JSONDecoder().decode([HistoryEntry].self, from: data) {
            history = saved
        }
        server.onError = { [weak self] text in Task { @MainActor in self?.toast(text) } }
        server.start()
        server.selectDevice(code)
        openTab()

        Task {
            let (ok, total) = await adblock.load()
            adblock.apply(adblockEnabled, to: content)
            adblockStatus = ok == 0 ? "Adblock NON attivo" : "Adblock: \(ok)/\(total) liste caricate"
            if ok == 0 || ok < total { toast(adblockStatus) }
        }
        timer = Timer.scheduledTimer(withTimeInterval: 0.75, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.tick() }
        }
    }

    private func tick() {
        let s = server.snapshot()
        if s != playback { playback = s }
        if !s.isStopped { keepAlive.update(s) }
        else if Date().timeIntervalSince(castStarted) > 5 { keepAlive.stop() }
    }

    func toast(_ text: String) {
        message = text
        toastTask?.cancel()
        toastTask = Task {
            try? await Task.sleep(nanoseconds: 2_500_000_000)
            if !Task.isCancelled { message = nil }
        }
    }

    // MARK: - Schede

    @discardableResult
    func openTab(configuration: WKWebViewConfiguration? = nil) -> BrowserTab {
        let config: WKWebViewConfiguration
        if let configuration {
            config = configuration
        } else {
            config = WKWebViewConfiguration()
            config.userContentController = content
            config.allowsInlineMediaPlayback = true
            config.applicationNameForUserAgent = "Version/18.0 Mobile/15E148 Safari/604.1"
        }
        let tab = BrowserTab(model: self, configuration: config)
        if configuration != nil { tab.showHome = false }
        tabs.append(tab)
        activeIndex = tabs.count - 1
        return tab
    }

    func select(_ tab: BrowserTab) {
        if let i = tabs.firstIndex(where: { $0 === tab }) { activeIndex = i }
    }

    func closeTab(_ tab: BrowserTab) {
        guard let i = tabs.firstIndex(where: { $0 === tab }) else { return }
        tab.webView.stopLoading()
        tab.webView.loadHTMLString("", baseURL: nil)
        let current = active
        tabs.remove(at: i)
        if tabs.isEmpty { openTab(); return }
        if current === tab { activeIndex = max(i - 1, 0) }
        else if let current { select(current) }
    }

    func snapshotActive() {
        guard let tab = active, !tab.showHome else { return }
        tab.webView.takeSnapshot(with: nil) { image, _ in
            Task { @MainActor in tab.snapshot = image }
        }
    }

    // MARK: - Navigazione e cronologia

    func navigate(_ raw: String) {
        let input = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !input.isEmpty else { return }
        active?.load(Self.resolve(input))
        objectWillChange.send()
    }

    static func resolve(_ input: String) -> String {
        func matches(_ p: String) -> Bool { input.range(of: p, options: [.regularExpression, .caseInsensitive]) != nil }
        if matches("^https?://") { return input }
        if matches(#"^(localhost|\d{1,3}(\.\d{1,3}){3})(:\d+)?(/.*)?$"#) { return "http://" + input }
        if !input.contains(" ") && matches(#"^([a-z0-9-]+\.)+[a-z]{2,}(:\d+)?(/.*)?$"#) { return "https://" + input }
        return "https://www.google.com/search?q=" + CastServer.encode(input)
    }

    func recordVisit(_ url: String, title: String? = nil) {
        guard url.lowercased().hasPrefix("http") else { return }
        let old = history.first { $0.url == url }
        history.removeAll { $0.url == url }
        history.insert(HistoryEntry(url: url, title: title ?? old?.title ?? url), at: 0)
        history = Array(history.prefix(50))
        saveHistory()
    }

    func clearHistory() {
        history = []
        saveHistory()
    }

    private func saveHistory() {
        UserDefaults.standard.set(try? JSONEncoder().encode(history), forKey: "history")
    }

    // MARK: - Trasmissione

    func cast(_ media: SniffedMedia) {
        guard !code.isEmpty else { toast("Prima tocca Connetti TV e inserisci il codice"); return }
        // Ferma i video sul telefono: interromperebbero l'audio che tiene viva l'app
        tabs.forEach { $0.webView.evaluateJavaScript("document.querySelectorAll('video').forEach(v=>v.pause())") }
        castStarted = Date()
        keepAlive.start()
        server.cast(media)
        showRemote = true
        toast("Inviato alla TV!")
    }

    func stopCast() {
        server.stop()
        castStarted = .distantPast
        showRemote = false
        toast("Video fermato sulla TV.")
    }

    var youTubeURL: String? {
        guard let tab = active, !tab.showHome else { return nil }
        let pattern = #"^https?://((www|m|music)\.)?(youtube\.com/(watch\?(.*&)?v=|shorts/|live/|embed/)|youtu\.be/)[\w-]{11}"#
        return tab.url.range(of: pattern, options: .regularExpression) != nil ? tab.url : nil
    }

    func pair(_ entered: String) {
        let c = entered.trimmingCharacters(in: .whitespaces)
        guard c.count == 4, c.allSatisfy({ $0.isASCII && $0.isNumber }) else { toast("Inserisci il codice a 4 cifre."); return }
        guard let ip = Self.localIP() else { toast("Collega il telefono al Wi-Fi."); return }
        server.start()
        var request = URLRequest(url: URL(string: "https://ntfy.sh/foxcast-pair-\(c)")!)
        request.httpMethod = "POST"
        request.httpBody = Data("http://\(ip):\(CastServer.port)/?id=\(c)".utf8)
        Task {
            do {
                let (_, response) = try await URLSession.shared.data(for: request)
                let status = (response as? HTTPURLResponse)?.statusCode ?? 0
                guard (200..<300).contains(status) else { toast("Errore invio codice (\(status))"); return }
                code = c
                UserDefaults.standard.set(c, forKey: "code")
                server.selectDevice(c)
                toast("TV collegata!")
            } catch {
                toast("Errore: \(error.localizedDescription)")
            }
        }
    }

    /// Indirizzo IPv4 del Wi-Fi (en0), mai quello della rete cellulare.
    static func localIP() -> String? {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0 else { return nil }
        defer { freeifaddrs(list) }
        var found: [String: String] = [:]
        var p = list
        while let i = p {
            defer { p = i.pointee.ifa_next }
            guard let addr = i.pointee.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST)
            found[String(cString: i.pointee.ifa_name)] = String(cString: host)
        }
        return found["en0"] ?? found.first { $0.key.hasPrefix("bridge") || $0.key.hasPrefix("en") }?.value
    }
}

extension AppModel: WKScriptMessageHandler {
    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard let body = message.body as? [String: Any],
              let tab = tabs.first(where: { $0.webView === message.webView }) else { return }
        tab.sniffed(body)
    }
}

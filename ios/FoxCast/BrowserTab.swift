import SwiftUI
import WebKit

@MainActor
final class BrowserTab: NSObject, ObservableObject, Identifiable {
    let id = UUID()
    let webView: WKWebView
    @Published var title = "Nuova scheda"
    @Published var url = ""
    @Published var canGoBack = false
    @Published var showHome = true
    @Published var videos: [SniffedMedia] = []
    @Published var subs: [SniffedMedia] = []
    @Published var barsHidden = false
    @Published var snapshot: UIImage?

    private var sentKeys = Set<String>()
    private var masterDirs = Set<String>()
    private var hasHls = false
    private var pageKey = ""
    private var observers: [NSKeyValueObservation] = []
    private var lastOffset: CGFloat = 0
    private weak var model: AppModel?

    init(model: AppModel, configuration: WKWebViewConfiguration) {
        webView = WKWebView(frame: .zero, configuration: configuration)
        self.model = model
        super.init()
        webView.navigationDelegate = self
        webView.uiDelegate = self
        webView.allowsBackForwardNavigationGestures = true

        let refresh = UIRefreshControl()
        refresh.addTarget(self, action: #selector(reload), for: .valueChanged)
        webView.scrollView.refreshControl = refresh

        observers = [
            webView.observe(\.url) { [weak self] _, _ in Task { @MainActor in self?.locationChanged() } },
            webView.observe(\.title) { [weak self] _, _ in Task { @MainActor in self?.titleChanged() } },
            webView.observe(\.canGoBack) { [weak self] view, _ in
                Task { @MainActor in self?.canGoBack = view.canGoBack }
            },
            webView.scrollView.observe(\.contentOffset) { [weak self] scroll, _ in
                Task { @MainActor in self?.scrolled(scroll) }
            }
        ]
    }

    func load(_ target: String) {
        guard let u = URL(string: target) else { return }
        url = target
        showHome = false
        webView.load(URLRequest(url: u))
    }

    @objc func reload() { webView.reload() }

    func clearMedia() {
        videos = []
        subs = []
        sentKeys = []
        masterDirs = []
        hasHls = false
    }

    private func locationChanged() {
        guard let u = webView.url?.absoluteString, u != "about:blank" else { return }
        url = u
        let key = String(u.split(separator: "#", maxSplits: 1).first ?? "")
        if key != pageKey {
            pageKey = key
            clearMedia()
        }
        model?.recordVisit(u)
    }

    private func titleChanged() {
        guard let t = webView.title, !t.isEmpty else { return }
        title = t
        if !url.isEmpty { model?.recordVisit(url, title: t) }
    }

    private func scrolled(_ scroll: UIScrollView) {
        let y = scroll.contentOffset.y
        let delta = y - lastOffset
        lastOffset = y
        guard scroll.isDragging, scroll.contentSize.height > scroll.bounds.height + 200 else { return }
        if delta > 8 && y > 60 && !barsHidden { barsHidden = true }
        else if delta < -8 && barsHidden { barsHidden = false }
    }

    // MARK: - Video rilevati

    func sniffed(_ m: [String: Any]) {
        guard let url = m["url"] as? String else { return }
        if url.lowercased().contains(".m3u8") { hasHls = true }
        guard let result = Sniffer.classify(url: url, type: m["type"] as? String ?? "",
                                            source: m["source"] as? String ?? "",
                                            hasLength: m["hasLength"] as? Bool ?? false,
                                            tabHasHls: hasHls) else { return }
        let key = Sniffer.key(url)
        guard !sentKeys.contains(key) else { return }
        if result.kind == "video" {
            let dir = Sniffer.directory(url)
            if Sniffer.isMaster(url) { masterDirs.insert(dir) }
            else if Sniffer.isSubPlaylist(url) && masterDirs.contains(dir) { return }
        }
        sentKeys.insert(key)

        var media = SniffedMedia(kind: result.kind, url: url,
                                 referer: m["referer"] as? String ?? "",
                                 userAgent: m["userAgent"] as? String ?? "",
                                 thumb: m["thumb"] as? String ?? "", format: result.format)
        webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
            let host = URL(string: url)?.host ?? ""
            media.cookie = cookies.filter { c in
                let domain = c.domain.hasPrefix(".") ? String(c.domain.dropFirst()) : c.domain
                return host == domain || (c.domain.hasPrefix(".") && host.hasSuffix("." + domain))
            }.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
            Task { @MainActor in
                guard let self else { return }
                if media.kind == "subtitle" { self.subs.insert(media, at: 0) }
                else { self.videos.insert(media, at: 0) }
            }
        }
    }
}

extension BrowserTab: WKNavigationDelegate, WKUIDelegate {
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        // Blocca i reindirizzamenti verso altre app (App Store, ecc.)
        let scheme = action.request.url?.scheme?.lowercased() ?? ""
        decisionHandler(["http", "https", "about", "blob", "data"].contains(scheme) ? .allow : .cancel)
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        webView.scrollView.refreshControl?.endRefreshing()
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        webView.scrollView.refreshControl?.endRefreshing()
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        webView.scrollView.refreshControl?.endRefreshing()
        let e = error as NSError
        if e.code != NSURLErrorCancelled && e.domain == NSURLErrorDomain { model?.toast(e.localizedDescription) }
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { webView.reload() }

    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for action: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        model?.openTab(configuration: configuration).webView
    }

    func webViewDidClose(_ webView: WKWebView) { model?.closeTab(self) }

    func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
        let alert = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in completionHandler() })
        present(alert) { completionHandler() }
    }

    func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
        let alert = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "Annulla", style: .cancel) { _ in completionHandler(false) })
        alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in completionHandler(true) })
        present(alert) { completionHandler(false) }
    }

    private func present(_ alert: UIAlertController, otherwise: () -> Void) {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        var top = scene?.windows.first(where: \.isKeyWindow)?.rootViewController
        while let next = top?.presentedViewController { top = next }
        if let top, !(top is UIAlertController) { top.present(alert, animated: true) } else { otherwise() }
    }
}

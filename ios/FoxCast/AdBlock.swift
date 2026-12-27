import WebKit

/// Compila le regole generate con il motore di Brave e le applica a tutte le schede.
@MainActor
final class AdBlock {
    private var lists: [WKContentRuleList] = []

    /// Restituisce (liste attive, liste totali).
    func load() async -> (Int, Int) {
        let files = (Bundle.main.urls(forResourcesWithExtension: "json", subdirectory: "Rules") ?? [])
            .sorted { $0.lastPathComponent < $1.lastPathComponent }
        guard let store = WKContentRuleListStore.default() else { return (0, files.count) }
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "1"
        lists = []
        for file in files {
            let id = "foxcast-\(build)-\(file.deletingPathExtension().lastPathComponent)"
            if let cached = try? await store.contentRuleList(forIdentifier: id) {
                lists.append(cached)
                continue
            }
            guard let json = try? String(contentsOf: file, encoding: .utf8) else { continue }
            do {
                if let list = try await store.compileContentRuleList(forIdentifier: id, encodedContentRuleList: json) {
                    lists.append(list)
                }
            } catch {
                NSLog("Adblock: %@ non compilata: %@", file.lastPathComponent, error.localizedDescription)
            }
        }
        return (lists.count, files.count)
    }

    func apply(_ enabled: Bool, to controller: WKUserContentController) {
        controller.removeAllContentRuleLists()
        if enabled { lists.forEach { controller.add($0) } }
    }
}

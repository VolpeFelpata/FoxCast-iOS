import Foundation

/// Filtri sugli indirizzi rilevati (stesse regole dell'estensione Android).
enum Sniffer {
    private static func matches(_ text: String, _ pattern: String) -> Bool {
        text.range(of: pattern, options: [.regularExpression, .caseInsensitive]) != nil
    }

    struct Result {
        let kind: String // "video" o "subtitle"
        let format: String
    }

    static func classify(url: String, type: String, source: String, hasLength: Bool, tabHasHls: Bool) -> Result? {
        guard let u = URL(string: url), let host = u.host else { return nil }
        // YouTube passa solo dal player ufficiale
        if matches(host, #"(youtube\.com|googlevideo\.com)$"#) { return nil }
        if host == "127.0.0.1" || u.port == 8080 { return nil }
        let path = u.path
        if matches(path, #"\.(m4s|m4a|aac|mp3|ogg|wav|key|jpg|jpeg|png|webp|gif|svg|css|js|woff2?|json)$"#) { return nil }
        if matches(path, #"(^|/)(init|blank|empty|pixel|spacer|preview|thumb|sprite|teaser)\.(mp4|m4s|webm)|/(segments?|chunks?|frags?)/"#) { return nil }
        if matches(type, "iso\\.segment") { return nil }

        if matches(path, #"\.(vtt|srt)$"#) || matches(type, "^(text/vtt|application/x-subrip)") {
            return Result(kind: "subtitle", format: "")
        }
        if matches(path, #"\.ts$"#) || matches(type, "mp2t|mpegts") {
            // Diretta .ts: flusso senza lunghezza. I segmenti HLS vanno ignorati.
            if tabHasHls || hasLength || source == "resource" { return nil }
            return Result(kind: "video", format: "ts")
        }
        if matches(path, #"\.(m3u8|mpd|mp4|webm|m4v)$"#)
            || matches(type, "^(application/vnd\\.apple\\.mpegurl|application/x-mpegurl|application/dash\\+xml|video/(mp4|webm|x-m4v))")
            || source == "element" {
            return Result(kind: "video", format: "")
        }
        return nil
    }

    private static let volatile: Set<String> = ["range", "bytestart", "byteend", "rn", "rbuf", "ts", "timestamp", "_", "cb", "t"]

    static func key(_ url: String) -> String {
        guard var c = URLComponents(string: url) else { return url.lowercased() }
        let kept = (c.queryItems ?? []).filter { !volatile.contains($0.name.lowercased()) }.sorted { $0.name < $1.name }
        c.queryItems = kept.isEmpty ? nil : kept
        c.fragment = nil
        return (c.string ?? url).lowercased()
    }

    static func directory(_ url: String) -> String {
        URL(string: url)?.deletingLastPathComponent().absoluteString.lowercased() ?? ""
    }

    static func isMaster(_ url: String) -> Bool {
        matches(URL(string: url)?.path ?? "", #"/(master|playlist|manifest)[^/]*\.m3u8$"#)
    }

    static func isSubPlaylist(_ url: String) -> Bool {
        let p = URL(string: url)?.path ?? ""
        return p.lowercased().hasSuffix(".m3u8") && !isMaster(url)
            && matches(p, #"(index|chunklist|level|video|audio|track|stream|\b(240|360|480|540|720|1080|1440|2160)p?\b)"#)
    }
}

import SwiftUI

struct Channel: Codable, Hashable {
    var name: String
    var group: String
    var url: String
    var userAgent = ""
    var referer = ""

    var media: SniffedMedia {
        let path = String(url.split(separator: "?", maxSplits: 1).first ?? "")
        let last = path.split(separator: "/").last.map(String.init) ?? ""
        // .ts oppure link stile Xtream senza estensione (.../utente/password/123)
        let isTs = path.lowercased().hasSuffix(".ts") || (!last.isEmpty && last.allSatisfy(\.isNumber))
        return SniffedMedia(url: url, referer: referer, userAgent: userAgent, format: isTs ? "ts" : "")
    }
}

struct PlaylistSource: Codable, Identifiable, Hashable {
    var id = UUID().uuidString
    var name: String
    var url: String
    var user = ""
    var pass = ""
    var xtream = false
}

struct Series: Identifiable, Hashable {
    let id: String
    let name: String
    let group: String
}

struct LoadError: LocalizedError {
    let errorDescription: String?
}

/// Liste M3U e account Xtream.
@MainActor
final class PlaylistStore: ObservableObject {
    @Published var sources: [PlaylistSource] = [] { didSet { save(sources, "sources") } }
    @Published var favorites: [Channel] = [] { didSet { save(favorites, "favorites") } }
    private var cache: [String: [Channel]] = [:]

    init() {
        sources = read("sources") ?? []
        favorites = read("favorites") ?? []
    }

    private func read<T: Decodable>(_ key: String) -> T? {
        UserDefaults.standard.data(forKey: key).flatMap { try? JSONDecoder().decode(T.self, from: $0) }
    }

    private func save<T: Encodable>(_ value: T, _ key: String) {
        UserDefaults.standard.set(try? JSONEncoder().encode(value), forKey: key)
    }

    private func file(_ key: String) -> URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("list_\(key).json")
    }

    private func store(_ list: [Channel], _ key: String) {
        cache[key] = list
        let url = file(key)
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? JSONEncoder().encode(list).write(to: url)
    }

    func key(_ s: PlaylistSource, movies: Bool) -> String {
        s.xtream ? s.id + (movies ? "-film" : "-live") : s.id
    }

    func toggleFavorite(_ c: Channel) {
        if favorites.contains(where: { $0.url == c.url }) { favorites.removeAll { $0.url == c.url } }
        else { favorites.append(c) }
    }

    func forget(_ s: PlaylistSource) {
        for k in [s.id, s.id + "-film", s.id + "-live"] { cache[k] = nil }
    }

    func delete(_ s: PlaylistSource) {
        forget(s)
        for k in [s.id, s.id + "-film", s.id + "-live"] { try? FileManager.default.removeItem(at: file(k)) }
        sources.removeAll { $0.id == s.id }
    }

    /// All'avvio riscarica tutte le liste salvate.
    func refreshAll() async {
        for s in sources {
            for movies in (s.xtream ? [false, true] : [false]) {
                if let list = try? await download(s, movies: movies), !list.isEmpty {
                    store(list, key(s, movies: movies))
                }
            }
        }
    }

    /// Restituisce i canali e se arrivano dalla copia salvata.
    func channels(_ s: PlaylistSource, movies: Bool) async throws -> ([Channel], Bool) {
        let k = key(s, movies: movies)
        if let c = cache[k] { return (c, false) }
        do {
            let list = try await download(s, movies: movies)
            if !list.isEmpty { store(list, k) }
            return (list, false)
        } catch {
            if let data = try? Data(contentsOf: file(k)), let list = try? JSONDecoder().decode([Channel].self, from: data) {
                return (list, true)
            }
            // Il messaggio dell'errore di sistema puo' contenere il link con le credenziali
            if error is LoadError { throw error }
            throw LoadError(errorDescription: "Server non raggiungibile")
        }
    }

    private func get(_ address: String) async throws -> Data {
        guard let url = URL(string: address) else { throw LoadError(errorDescription: "Link non valido") }
        let (data, response) = try await URLSession.shared.data(for: URLRequest(url: url, timeoutInterval: 30))
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else { throw LoadError(errorDescription: "HTTP \(status)") }
        return data
    }

    private func download(_ s: PlaylistSource, movies: Bool) async throws -> [Channel] {
        if !s.xtream {
            let data = try await get(s.url)
            return await Task.detached { Self.parseM3u(Subtitles.decode(data)) }.value
        }
        let user = CastServer.encode(s.user), pass = CastServer.encode(s.pass)
        let api = "\(s.url)/player_api.php?username=\(user)&password=\(pass)&action="
        func array(_ action: String) async throws -> [[String: Any]] {
            let data = try await get(api + action)
            guard let a = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]] else {
                throw LoadError(errorDescription: "Risposta del server non valida")
            }
            return a
        }
        func text(_ v: Any?) -> String { (v as? String) ?? (v as? NSNumber)?.stringValue ?? "" }

        let kind = movies ? "vod" : "live"
        var groups: [String: String] = [:]
        for c in try await array("get_\(kind)_categories") { groups[text(c["category_id"])] = text(c["category_name"]) }
        return try await array("get_\(kind)_streams").map { item in
            let id = text(item["stream_id"])
            let ext = text(item["container_extension"])
            let path = movies ? "movie/\(user)/\(pass)/\(id).\(ext.isEmpty ? "mp4" : ext)" : "live/\(user)/\(pass)/\(id).ts"
            return Channel(name: text(item["name"]), group: groups[text(item["category_id"])] ?? "Senza categoria",
                           url: "\(s.url)/\(path)")
        }
    }

    // MARK: - Serie TV (solo account Xtream)

    private func api(_ s: PlaylistSource, _ action: String) async throws -> Any {
        let user = CastServer.encode(s.user), pass = CastServer.encode(s.pass)
        do {
            let data = try await get("\(s.url)/player_api.php?username=\(user)&password=\(pass)&action=\(action)")
            return try JSONSerialization.jsonObject(with: data)
        } catch let error as LoadError {
            throw error
        } catch {
            // L'errore di sistema puo' contenere il link con le credenziali
            throw LoadError(errorDescription: "Server non raggiungibile o risposta non valida")
        }
    }

    private nonisolated static func text(_ v: Any?) -> String {
        (v as? String) ?? (v as? NSNumber)?.stringValue ?? ""
    }

    func series(_ s: PlaylistSource) async throws -> [Series] {
        var groups: [String: String] = [:]
        for c in try await api(s, "get_series_categories") as? [[String: Any]] ?? [] {
            groups[Self.text(c["category_id"])] = Self.text(c["category_name"])
        }
        let items = try await api(s, "get_series") as? [[String: Any]] ?? []
        return items.map { item in
            Series(id: Self.text(item["series_id"]), name: Self.text(item["name"]),
                   group: groups[Self.text(item["category_id"])] ?? "Senza categoria")
        }
    }

    /// Episodi di una serie, raggruppati per stagione.
    func episodes(_ s: PlaylistSource, of series: Series) async throws -> [Channel] {
        let info = try await api(s, "get_series_info&series_id=\(CastServer.encode(series.id))") as? [String: Any]
        // Secondo il server le stagioni arrivano come dizionario oppure come elenco
        var seasons: [[[String: Any]]] = []
        if let map = info?["episodes"] as? [String: [[String: Any]]] {
            seasons = map.sorted { (Int($0.key) ?? 0) < (Int($1.key) ?? 0) }.map(\.value)
        } else if let list = info?["episodes"] as? [[[String: Any]]] {
            seasons = list
        }
        let user = CastServer.encode(s.user), pass = CastServer.encode(s.pass)
        return seasons.flatMap { season in
            season.map { e in
                let number = Self.text(e["season"])
                let ext = Self.text(e["container_extension"])
                let title = Self.text(e["title"])
                return Channel(name: title.isEmpty ? "Episodio \(Self.text(e["episode_num"]))" : title,
                               group: number.isEmpty ? "Episodi" : "Stagione \(number)",
                               url: "\(s.url)/series/\(user)/\(pass)/\(Self.text(e["id"])).\(ext.isEmpty ? "mp4" : ext)")
            }
        }
    }

    nonisolated static func parseM3u(_ content: String) -> [Channel] {
        let attr = try! NSRegularExpression(pattern: #"([\w-]+)="([^"]*)""#)
        var out: [Channel] = []
        var name = "", group = "", ua = "", ref = ""
        func value(_ line: String) -> String {
            line.firstIndex(of: "=").map { String(line[line.index(after: $0)...]) } ?? ""
        }
        content.enumerateLines { raw, _ in
            let line = raw.trimmingCharacters(in: .whitespaces)
            let lower = line.lowercased()
            if lower.hasPrefix("#extinf") {
                let ns = line as NSString
                let range = NSRange(location: 0, length: ns.length)
                var attrs: [String: String] = [:]
                for m in attr.matches(in: line, range: range) {
                    attrs[ns.substring(with: m.range(at: 1)).lowercased()] = ns.substring(with: m.range(at: 2))
                }
                group = attrs["group-title"] ?? ""
                // La virgola del nome e' la prima fuori dalle virgolette
                let rest = attr.stringByReplacingMatches(in: line, range: range, withTemplate: "")
                name = rest.firstIndex(of: ",").map {
                    String(rest[rest.index(after: $0)...]).trimmingCharacters(in: .whitespaces)
                } ?? ""
                if name.isEmpty { name = attrs["tvg-name"] ?? "" }
            } else if lower.hasPrefix("#extgrp:") {
                if group.isEmpty { group = String(line.dropFirst(8)).trimmingCharacters(in: .whitespaces) }
            } else if lower.hasPrefix("#extvlcopt:http-user-agent=") {
                ua = value(line)
            } else if lower.hasPrefix("#extvlcopt:http-referrer=") {
                ref = value(line)
            } else if lower.hasPrefix("http") {
                out.append(Channel(name: name.isEmpty ? "Canale \(out.count + 1)" : name,
                                   group: group.isEmpty ? "Senza categoria" : group,
                                   url: line, userAgent: ua, referer: ref))
                name = ""; group = ""; ua = ""; ref = ""
            }
        }
        return out
    }
}

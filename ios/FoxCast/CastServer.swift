import Foundation
import Network

final class DeviceSession {
    let id: String
    var version = 0
    var payload = #"{"version":0,"action":"idle"}"#
    var headers = SniffedMedia(url: "")
    var vtt = "WEBVTT\n\n"
    var subOffset = 0.0
    var audioTracks: [MediaTrack] = []
    var subTracks: [MediaTrack] = []
    var currentTime = 0.0
    var duration = 0.0
    var isPaused = true
    var isStopped = true
    var volume = 1.0

    init(id: String) { self.id = id }

    func push(_ command: [String: Any]) {
        version += 1
        var c = command
        c["version"] = version
        if let d = try? JSONSerialization.data(withJSONObject: c) { payload = String(decoding: d, as: UTF8.self) }
    }
}

struct PlaybackSnapshot: Equatable {
    var currentTime = 0.0
    var duration = 0.0
    var isPaused = true
    var isStopped = true
    var volume = 1.0
    var subOffset = 0.0
    var audioTracks: [MediaTrack] = []
    var subTracks: [MediaTrack] = []
}

struct HTTPRequest {
    var method: String
    var path: String
    var query: [String: String]
    var headers: [String: String]
    var body: Data
}

/// Server HTTP locale (porta 8080): player, stato e proxy. Tutto lo stato vive su `queue`.
final class CastServer {
    static let port: UInt16 = 8080

    private let queue = DispatchQueue(label: "foxcast.server")
    private var listener: NWListener?
    private var sessions: [String: DeviceSession] = [:]
    private var activeId = "default"
    private var proxies: [ObjectIdentifier: ProxyStream] = [:]
    // Copia dello stato per l'interfaccia: il thread principale non deve mai aspettare la rete
    private let lock = NSLock()
    private var published = PlaybackSnapshot()
    private let receiverHtml: String
    var onError: ((String) -> Void)?

    init() {
        let url = Bundle.main.url(forResource: "receiver", withExtension: "html")
        receiverHtml = url.flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? "receiver.html mancante"
    }

    func start() {
        queue.async { self.startLocked() }
    }

    private func startLocked() {
        if let l = listener {
            if case .failed = l.state { l.cancel() } else { return }
        }
        do {
            let params = NWParameters.tcp
            params.allowLocalEndpointReuse = true
            let l = try NWListener(using: params, on: NWEndpoint.Port(rawValue: Self.port)!)
            // L'annuncio Bonjour fa comparire la richiesta di accesso alla rete locale
            l.service = NWListener.Service(type: "_http._tcp")
            l.newConnectionHandler = { [weak self] c in
                guard let self else { return }
                c.start(queue: self.queue)
                self.receive(c, buffer: Data())
            }
            l.stateUpdateHandler = { [weak self] state in
                guard let self else { return }
                if case .failed(let error) = state {
                    self.listener?.cancel()
                    self.listener = nil
                    self.onError?("Errore server: \(error.localizedDescription)")
                }
            }
            l.start(queue: queue)
            listener = l
        } catch {
            onError?("Errore server: \(error.localizedDescription)")
        }
    }

    // MARK: - Comandi dall'app

    private func session(_ id: String?) -> DeviceSession {
        let clean = (id ?? "").trimmingCharacters(in: .whitespaces)
        let key = clean.isEmpty ? "default" : clean
        if let s = sessions[key] { return s }
        let s = DeviceSession(id: key)
        sessions[key] = s
        return s
    }

    private func withActive(_ body: @escaping (DeviceSession) -> Void) {
        queue.async {
            body(self.session(self.activeId))
            self.publish()
        }
    }

    func selectDevice(_ code: String) {
        queue.async {
            guard !code.isEmpty else { return }
            _ = self.session(code)
            self.activeId = code
            self.publish()
        }
    }

    func snapshot() -> PlaybackSnapshot {
        lock.lock()
        defer { lock.unlock() }
        return published
    }

    /// Da chiamare su `queue` dopo ogni modifica allo stato.
    private func publish() {
        let s = session(activeId)
        let copy = PlaybackSnapshot(currentTime: s.currentTime, duration: s.duration, isPaused: s.isPaused,
                                    isStopped: s.isStopped, volume: s.volume, subOffset: s.subOffset,
                                    audioTracks: s.audioTracks, subTracks: s.subTracks)
        lock.lock()
        published = copy
        lock.unlock()
    }

    func cast(_ media: SniffedMedia) {
        withActive { s in
            s.headers = media
            s.subOffset = 0
            s.audioTracks = []
            s.subTracks = []
            s.currentTime = 0
            s.duration = 0
            s.isPaused = false
            s.isStopped = false
            let proxied = Self.proxyPath(s.id, media.url)
            let direct = media.url.lowercased().hasPrefix("http")
            s.push(["action": "load", "url": direct ? media.url : proxied, "proxyUrl": proxied,
                    "preferDirect": direct, "format": media.format])
        }
    }

    func togglePlayPause() {
        withActive { s in s.isPaused.toggle(); s.push(["action": "toggle"]) }
    }

    func seek(by delta: Int) {
        withActive { s in
            let max = s.duration > 0 ? s.duration : .greatestFiniteMagnitude
            s.currentTime = min(Swift.max(s.currentTime + Double(delta), 0), max)
            s.push(["action": "seek", "delta": delta])
        }
    }

    func seek(to position: Double) {
        withActive { s in
            s.currentTime = max(position, 0)
            s.push(["action": "seek_to", "position": s.currentTime])
        }
    }

    func changeVolume(by delta: Double) {
        withActive { s in
            s.volume = min(max(((s.volume + delta) * 100).rounded() / 100, 0), 1)
            s.push(["action": "volume", "value": s.volume])
        }
    }

    func subStyle(_ key: String, _ value: String) {
        withActive { $0.push(["action": "sub_style", "key": key, "value": value]) }
    }

    func stop() {
        withActive { s in
            s.currentTime = 0
            s.duration = 0
            s.isPaused = true
            s.isStopped = true
            s.audioTracks = []
            s.subTracks = []
            s.push(["action": "stop"])
        }
    }

    func selectAudio(_ index: Int) { withActive { $0.push(["action": "audio", "index": index]) } }
    func selectSubTrack(_ index: Int) { withActive { $0.push(["action": "hls_sub", "index": index]) } }

    func sendVtt(_ vtt: String) {
        withActive { s in
            s.vtt = vtt
            s.subOffset = 0
            let stamp = Int(Date().timeIntervalSince1970 * 1000)
            s.push(["action": "ext_sub", "url": "/subtitle.vtt?id=\(Self.encode(s.id))&v=\(stamp)"])
        }
    }

    func sendSniffedSubtitle(_ sub: SniffedMedia) {
        guard let url = URL(string: sub.url) else { return }
        var request = URLRequest(url: url)
        Self.apply(sub, to: &request)
        URLSession.shared.dataTask(with: request) { [weak self] data, _, _ in
            guard let data else { return }
            self?.sendVtt(Subtitles.toWebVtt(Subtitles.decode(data)))
        }.resume()
    }

    func adjustSubOffset(_ delta: Double) {
        withActive { s in
            s.subOffset = ((s.subOffset + delta) * 10).rounded() / 10
            s.push(["action": "sub_offset", "offset": s.subOffset])
        }
    }

    func clearSubtitle() {
        withActive { s in s.subOffset = 0; s.push(["action": "clear_sub"]) }
    }

    // MARK: - HTTP

    static func encode(_ text: String) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        return text.addingPercentEncoding(withAllowedCharacters: allowed) ?? text
    }

    static func proxyPath(_ id: String, _ url: String) -> String {
        "/proxy?id=\(encode(id))&url=\(encode(url))"
    }

    static func apply(_ media: SniffedMedia, to request: inout URLRequest) {
        request.httpShouldHandleCookies = false
        if !media.referer.isEmpty {
            request.setValue(media.referer, forHTTPHeaderField: "Referer")
            if let r = URLComponents(string: media.referer), let scheme = r.scheme, let host = r.host {
                let port = r.port.map { ":\($0)" } ?? ""
                request.setValue("\(scheme)://\(host)\(port)", forHTTPHeaderField: "Origin")
            }
        }
        if !media.userAgent.isEmpty { request.setValue(media.userAgent, forHTTPHeaderField: "User-Agent") }
        if !media.cookie.isEmpty { request.setValue(media.cookie, forHTTPHeaderField: "Cookie") }
    }

    private func receive(_ c: NWConnection, buffer: Data) {
        c.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, done, error in
            guard let self else { return }
            var buffer = buffer
            if let data { buffer.append(data) }
            if let request = Self.parse(buffer) {
                self.route(request, c)
            } else if error != nil || done || buffer.count > 1_000_000 {
                c.cancel()
            } else {
                self.receive(c, buffer: buffer)
            }
        }
    }

    /// Restituisce nil finche' la richiesta non e' completa.
    private static func parse(_ data: Data) -> HTTPRequest? {
        guard let split = data.range(of: Data("\r\n\r\n".utf8)) else { return nil }
        let lines = String(decoding: data[data.startIndex..<split.lowerBound], as: UTF8.self)
            .components(separatedBy: "\r\n")
        let first = lines[0].split(separator: " ")
        guard first.count >= 2 else { return nil }
        var headers: [String: String] = [:]
        for line in lines.dropFirst() {
            guard let colon = line.firstIndex(of: ":") else { continue }
            headers[line[..<colon].lowercased()] = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
        }
        let body = Data(data[split.upperBound...])
        if body.count < Int(headers["content-length"] ?? "0") ?? 0 { return nil }
        let target = String(first[1]).split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false)
        var query: [String: String] = [:]
        if target.count > 1 {
            for pair in target[1].split(separator: "&") {
                let kv = pair.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
                let value = kv.count > 1 ? String(kv[1]) : ""
                let spaced = value.replacingOccurrences(of: "+", with: " ")
                query[String(kv[0])] = spaced.removingPercentEncoding ?? spaced
            }
        }
        return HTTPRequest(method: String(first[0]), path: String(target[0]), query: query, headers: headers, body: body)
    }

    static func head(_ status: Int, _ headers: [(String, String)]) -> Data {
        var text = "HTTP/1.1 \(status) \(status == 206 ? "Partial Content" : status == 200 ? "OK" : "Error")\r\n"
        for (k, v) in headers { text += "\(k): \(v)\r\n" }
        text += "Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n"
        return Data(text.utf8)
    }

    static func reply(_ c: NWConnection, _ status: Int = 200, type: String, body: Data) {
        var out = head(status, [("Content-Type", type), ("Content-Length", "\(body.count)"), ("Cache-Control", "no-store")])
        out.append(body)
        c.send(content: out, contentContext: .finalMessage, isComplete: true,
               completion: .contentProcessed { _ in c.cancel() })
    }

    private func route(_ r: HTTPRequest, _ c: NWConnection) {
        let s = session(r.query["id"])
        let json = "application/json"
        switch r.path {
        case "/":
            Self.reply(c, type: "text/html; charset=utf-8", body: Data(receiverHtml.utf8))
        case "/state":
            Self.reply(c, type: json, body: Data(s.payload.utf8))
        case "/subtitle.vtt":
            Self.reply(c, type: "text/vtt; charset=utf-8", body: Data(s.vtt.utf8))
        case "/status", "/tracks":
            guard let o = (try? JSONSerialization.jsonObject(with: r.body)) as? [String: Any] else {
                Self.reply(c, type: json, body: Data(#"{"ok":false}"#.utf8))
                return
            }
            if r.path == "/status" { updateStatus(s, o) } else {
                s.audioTracks = Self.tracks(o["audio"])
                s.subTracks = Self.tracks(o["subs"])
            }
            publish()
            Self.reply(c, type: json, body: Data(#"{"ok":true}"#.utf8))
        case "/proxy":
            guard let target = r.query["url"], let url = Self.remoteURL(target) else {
                Self.reply(c, 400, type: "text/plain", body: Data("Missing url".utf8))
                return
            }
            var request = URLRequest(url: url, timeoutInterval: 20)
            Self.apply(s.headers, to: &request)
            request.setValue("*/*", forHTTPHeaderField: "Accept")
            request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
            if let range = r.headers["range"] { request.setValue(range, forHTTPHeaderField: "Range") }
            // Ogni flusso ha la propria coda: un video pesante non rallenta i comandi
            let proxy = ProxyStream(connection: c, deviceId: s.id, target: target,
                                    queue: DispatchQueue(label: "foxcast.proxy"))
            let key = ObjectIdentifier(proxy)
            proxies[key] = proxy
            proxy.onFinish = { [weak self] in self?.queue.async { self?.proxies[key] = nil } }
            proxy.start(request)
        default:
            Self.reply(c, 404, type: "text/plain", body: Data("404".utf8))
        }
    }

    /// Solo http/https: il proxy non deve poter leggere file del telefono.
    private static func remoteURL(_ text: String) -> URL? {
        let url = URL(string: text)
            ?? text.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed).flatMap { URL(string: $0) }
        guard let url, ["http", "https"].contains(url.scheme?.lowercased() ?? "") else { return nil }
        return url
    }

    private func updateStatus(_ s: DeviceSession, _ o: [String: Any]) {
        if o["stopped"] as? Bool == true {
            s.currentTime = 0
            s.duration = 0
            s.isPaused = true
            s.isStopped = true
            return
        }
        s.currentTime = max((o["currentTime"] as? NSNumber)?.doubleValue ?? 0, 0)
        let d = (o["duration"] as? NSNumber)?.doubleValue ?? 0
        s.duration = d.isFinite && d > 0 ? d : 0
        s.isPaused = o["paused"] as? Bool ?? true
        s.isStopped = false
    }

    private static func tracks(_ value: Any?) -> [MediaTrack] {
        (value as? [[String: Any]] ?? []).enumerated().map { i, o in
            MediaTrack(index: o["index"] as? Int ?? i, name: o["name"] as? String ?? "Traccia \(i + 1)",
                       active: o["active"] as? Bool ?? false)
        }
    }
}

/// Inoltra una risposta remota al ricevitore; riscrive le playlist HLS.
final class ProxyStream: NSObject, URLSessionDataDelegate {
    private let connection: NWConnection
    private let deviceId: String
    private let target: String
    private let queue: DispatchQueue
    private var session: URLSession?
    private var task: URLSessionDataTask?
    private var response: HTTPURLResponse?
    private var playlist: Data?
    private var headSent = false
    private var pending = 0
    private var suspended = false
    private var closed = false
    private let maxPlaylist = 2 * 1024 * 1024
    private let highWater = 4 * 1024 * 1024
    var onFinish: (() -> Void)?

    init(connection: NWConnection, deviceId: String, target: String, queue: DispatchQueue) {
        self.connection = connection
        self.deviceId = deviceId
        self.target = target
        self.queue = queue
    }

    func start(_ request: URLRequest) {
        let delegateQueue = OperationQueue()
        delegateQueue.underlyingQueue = queue
        delegateQueue.maxConcurrentOperationCount = 1
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 20
        session = URLSession(configuration: config, delegate: self, delegateQueue: delegateQueue)
        task = session?.dataTask(with: request)
        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed, .cancelled: self?.queue.async { self?.close() }
            default: break
            }
        }
        task?.resume()
    }

    private func close() {
        guard !closed else { return }
        closed = true
        session?.invalidateAndCancel()
        connection.cancel()
        onFinish?()
    }

    private func fail(_ status: Int, _ message: String) {
        CastServer.reply(connection, status, type: "text/plain", body: Data(message.utf8))
        headSent = true
        closed = true
        session?.invalidateAndCancel()
        onFinish?()
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
            let code = (response as? HTTPURLResponse)?.statusCode ?? 502
            completionHandler(.cancel)
            fail(code, "HTTP \(code)")
            return
        }
        self.response = http
        let type = (http.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased()
        let t = target.lowercased()
        let likely = t.contains(".m3u8") || t.contains("/playlist/") || type.contains("mpegurl")
        if likely && http.expectedContentLength <= Int64(maxPlaylist) {
            playlist = Data()
        } else {
            sendHead()
        }
        completionHandler(.allow)
    }

    private func sendHead() {
        guard !headSent, let http = response else { return }
        headSent = true
        var headers = [("Content-Type", http.value(forHTTPHeaderField: "Content-Type") ?? "application/octet-stream")]
        if http.expectedContentLength > 0 { headers.append(("Content-Length", "\(http.expectedContentLength)")) }
        for name in ["Content-Range", "Accept-Ranges"] {
            if let v = http.value(forHTTPHeaderField: name) { headers.append((name, v)) }
        }
        send(CastServer.head(http.statusCode == 206 ? 206 : 200, headers))
    }

    private func send(_ data: Data) {
        pending += data.count
        if pending > highWater && !suspended {
            suspended = true
            task?.suspend()
        }
        connection.send(content: data, completion: .contentProcessed { [weak self] error in
            self?.queue.async { self?.sent(data.count, failed: error != nil) }
        })
    }

    private func sent(_ count: Int, failed: Bool) {
        if failed { close(); return }
        pending -= count
        if suspended && pending < highWater / 2 {
            suspended = false
            task?.resume()
        }
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard !closed else { return }
        guard var buffer = playlist else { send(data); return }
        buffer.append(data)
        // Se non e' davvero una playlist (o e' enorme) si passa allo streaming
        let start = String(decoding: buffer.prefix(16), as: UTF8.self)
            .trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(["\u{FEFF}"]))
        if buffer.count > maxPlaylist || (start.count >= 7 && !start.hasPrefix("#EXTM3U")) {
            playlist = nil
            sendHead()
            send(buffer)
        } else {
            playlist = buffer
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard !closed else { return }
        if let error, !headSent {
            fail(502, error.localizedDescription)
            return
        }
        if let buffer = playlist {
            var text = String(decoding: buffer, as: UTF8.self)
            let isPlaylist = text.trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(["\u{FEFF}"]))
                .hasPrefix("#EXTM3U")
            var type = response?.value(forHTTPHeaderField: "Content-Type") ?? "text/plain"
            var body = buffer
            if isPlaylist, let base = response?.url {
                text = rewrite(text, base: base)
                body = Data(text.utf8)
                type = "application/vnd.apple.mpegurl"
            }
            CastServer.reply(connection, type: type, body: body)
            closed = true
            self.session?.finishTasksAndInvalidate()
            onFinish?()
            return
        }
        // Fine dello streaming: chiude dopo aver svuotato la coda di invio
        connection.send(content: nil, contentContext: .finalMessage, isComplete: true,
                        completion: .contentProcessed { [weak self] _ in self?.queue.async { self?.close() } })
    }

    private func rewrite(_ content: String, base: URL) -> String {
        func proxied(_ ref: String) -> String {
            let absolute = URL(string: ref, relativeTo: base)?.absoluteString ?? ref
            return CastServer.proxyPath(deviceId, absolute)
        }
        let lines = content.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n")
        return lines.map { line -> String in
            let t = line.trimmingCharacters(in: .whitespaces)
            if t.isEmpty { return line }
            if !t.hasPrefix("#") { return proxied(t) }
            var out = line
            var from = out.startIndex
            while let open = out.range(of: "URI=\"", range: from..<out.endIndex),
                  let close = out.range(of: "\"", range: open.upperBound..<out.endIndex) {
                let replacement = proxied(String(out[open.upperBound..<close.lowerBound]))
                let offset = out.distance(from: out.startIndex, to: open.upperBound) + replacement.count + 1
                out.replaceSubrange(open.upperBound..<close.lowerBound, with: replacement)
                from = out.index(out.startIndex, offsetBy: offset)
            }
            return out
        }.joined(separator: "\n")
    }
}

import Compression
import Foundation

enum Subtitles {
    /// Accetta .srt, .vtt oppure uno .zip che li contiene.
    static func vtt(from data: Data) -> String? {
        if data.starts(with: [0x50, 0x4B, 0x03, 0x04]) {
            guard let inner = unzipFirstSubtitle([UInt8](data)) else { return nil }
            return toWebVtt(decode(inner))
        }
        return toWebVtt(decode(data))
    }

    static func decode(_ data: Data) -> String {
        let text = String(data: data, encoding: .utf8)
            ?? String(data: data, encoding: .windowsCP1252)
            ?? String(data: data, encoding: .isoLatin1) ?? ""
        return text.hasPrefix("\u{FEFF}") ? String(text.dropFirst()) : text
    }

    static func toWebVtt(_ input: String) -> String {
        let text = input.replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if text.hasPrefix("WEBVTT") { return text }
        let body = text.replacingOccurrences(of: #"(\d{2}:\d{2}:\d{2}),(\d{3})"#, with: "$1.$2", options: .regularExpression)
        return "WEBVTT\n\n" + body
    }

    /// Lettore ZIP minimo: scorre l'indice centrale e gestisce "stored" e "deflate".
    private static func unzipFirstSubtitle(_ b: [UInt8]) -> Data? {
        func u16(_ o: Int) -> Int { Int(b[o]) | Int(b[o + 1]) << 8 }
        func u32(_ o: Int) -> Int { u16(o) | u16(o + 2) << 16 }
        guard b.count > 22 else { return nil }
        var end = b.count - 22
        while end >= 0 && u32(end) != 0x06054b50 { end -= 1 }
        guard end >= 0 else { return nil }
        var p = u32(end + 16)
        for _ in 0..<u16(end + 10) {
            guard p + 46 <= b.count, u32(p) == 0x02014b50 else { return nil }
            let method = u16(p + 10), packed = u32(p + 20), size = u32(p + 24)
            let nameLen = u16(p + 28), extraLen = u16(p + 30), commentLen = u16(p + 32)
            let local = u32(p + 42)
            guard p + 46 + nameLen <= b.count else { return nil }
            let name = String(decoding: b[(p + 46)..<(p + 46 + nameLen)], as: UTF8.self).lowercased()
            p += 46 + nameLen + extraLen + commentLen
            guard name.hasSuffix(".srt") || name.hasSuffix(".vtt"), local + 30 <= b.count else { continue }
            let start = local + 30 + u16(local + 26) + u16(local + 28)
            guard start + packed <= b.count, size > 0, size < 20_000_000 else { continue }
            let input = Array(b[start..<(start + packed)])
            if method == 0 { return Data(input) }
            guard method == 8 else { continue }
            var out = [UInt8](repeating: 0, count: size)
            let n = compression_decode_buffer(&out, size, input, input.count, nil, COMPRESSION_ZLIB)
            if n > 0 { return Data(out[0..<n]) }
        }
        return nil
    }
}

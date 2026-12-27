import Foundation

struct SniffedMedia: Identifiable, Hashable {
    var kind = "video"
    var url: String
    var referer = ""
    var userAgent = ""
    var cookie = ""
    var thumb = ""
    var format = "" // "ts" per le dirette MPEG-TS, "youtube" per YouTube
    var id: String { url }
}

struct MediaTrack: Identifiable, Hashable {
    let index: Int
    let name: String
    let active: Bool
    var id: Int { index }
}

struct HistoryEntry: Codable, Identifiable, Hashable {
    var url: String
    var title: String
    var id: String { url }
}

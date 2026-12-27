package com.foxcast.app

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

data class SniffedMedia(
    val kind: String, // "video" o "subtitle"
    val url: String,
    val referer: String = "",
    val userAgent: String = "",
    val cookie: String = "",
    val thumb: String = "",
    val format: String = "" // "ts" per le dirette MPEG-TS
)

data class MediaTrack(
    val index: Int,
    val name: String,
    val active: Boolean
)

class DeviceSession(val id: String) {
    @Volatile var version: Int = 0
    @Volatile var currentPayload: String = JSONObject()
        .put("version", 0)
        .put("action", "idle")
        .toString()

    @Volatile var activeHeaders: SniffedMedia = SniffedMedia("video", "")
    @Volatile var activeVttContent: String = "WEBVTT\n\n"
    @Volatile var subOffsetSeconds: Double = 0.0

    @Volatile var audioTracks: List<MediaTrack> = emptyList()
    @Volatile var hlsSubTracks: List<MediaTrack> = emptyList()

    @Volatile var currentTime: Double = 0.0
    @Volatile var duration: Double = 0.0
    @Volatile var isPaused: Boolean = true
    @Volatile var isStopped: Boolean = true
    @Volatile var currentVolume: Double = 1.0

    fun pushCommand(payload: JSONObject) {
        version++
        payload.put("version", version)
        currentPayload = payload.toString()
    }
}

class LocalCastServer(
    port: Int = 8080,
    private val receiverHtml: String
) : NanoHTTPD(port) {

    private val sessions = ConcurrentHashMap<String, DeviceSession>()
    private val maxPlaylistBytes = 2 * 1024 * 1024 // 2 MB

    @Volatile var activeDeviceId: String = "default"
        private set

    private fun getOrCreateSession(id: String?): DeviceSession {
        val cleanId = if (id.isNullOrBlank()) "default" else id.trim()
        return sessions.computeIfAbsent(cleanId) { DeviceSession(it) }
    }

    private fun activeSession(): DeviceSession = getOrCreateSession(activeDeviceId)

    fun selectActiveDevice(code: String) {
        val clean = code.trim()
        if (clean.isNotEmpty()) {
            getOrCreateSession(clean)
            activeDeviceId = clean
        }
    }

    fun getPairedDeviceIds(): List<String> = sessions.keys().toList().sorted()

    val subOffsetSeconds: Double
        get() = activeSession().subOffsetSeconds

    val audioTracks: List<MediaTrack>
        get() = activeSession().audioTracks

    val hlsSubTracks: List<MediaTrack>
        get() = activeSession().hlsSubTracks

    val currentTime: Double
        get() = activeSession().currentTime

    val duration: Double
        get() = activeSession().duration

    val isPaused: Boolean
        get() = activeSession().isPaused

    val isStopped: Boolean
        get() = activeSession().isStopped

    val currentVolume: Double
        get() = activeSession().currentVolume

    fun castVideo(media: SniffedMedia, deviceId: String = activeDeviceId) {
        val s = getOrCreateSession(deviceId)
        s.activeHeaders = media
        s.subOffsetSeconds = 0.0
        s.audioTracks = emptyList()
        s.hlsSubTracks = emptyList()
        s.currentTime = 0.0
        s.duration = 0.0
        s.isPaused = false
        s.isStopped = false
        val encodedId = URLEncoder.encode(s.id, "UTF-8")
        val encodedUrl = URLEncoder.encode(media.url, "UTF-8")
        val proxiedUrl = "/proxy?id=$encodedId&url=$encodedUrl"
        val canTryDirect = media.url.startsWith("http://", ignoreCase = true) ||
            media.url.startsWith("https://", ignoreCase = true)

        val payload = JSONObject()
            .put("action", "load")
            .put("url", if (canTryDirect) media.url else proxiedUrl)
            .put("proxyUrl", proxiedUrl)
            .put("preferDirect", canTryDirect)
            .put("format", media.format)

        s.pushCommand(payload)
    }

    fun sendTogglePlayPause(deviceId: String = activeDeviceId) {
        val s = getOrCreateSession(deviceId)
        s.isPaused = !s.isPaused
        s.pushCommand(JSONObject().put("action", "toggle"))
    }

    fun sendSeek(deltaSeconds: Int, deviceId: String = activeDeviceId) {
        val s = getOrCreateSession(deviceId)
        val maxDur = if (s.duration > 0) s.duration else Double.MAX_VALUE
        s.currentTime = (s.currentTime + deltaSeconds).coerceIn(0.0, maxDur)
        s.pushCommand(JSONObject().put("action", "seek").put("delta", deltaSeconds))
    }

    fun sendSeekTo(positionSeconds: Double, deviceId: String = activeDeviceId) {
        val s = getOrCreateSession(deviceId)
        s.currentTime = positionSeconds.coerceAtLeast(0.0)
        s.pushCommand(JSONObject().put("action", "seek_to").put("position", s.currentTime))
    }

    fun sendVolumeDelta(delta: Double, deviceId: String = activeDeviceId) {
        val s = getOrCreateSession(deviceId)
        val rounded = Math.round((s.currentVolume + delta) * 100.0) / 100.0
        s.currentVolume = rounded.coerceIn(0.0, 1.0)
        s.pushCommand(JSONObject().put("action", "volume").put("value", s.currentVolume))
    }

    fun sendSubStyle(key: String, value: String, deviceId: String = activeDeviceId) {
        getOrCreateSession(deviceId).pushCommand(
            JSONObject().put("action", "sub_style").put("key", key).put("value", value)
        )
    }

    fun sendStop(deviceId: String = activeDeviceId) {
        val s = getOrCreateSession(deviceId)
        s.currentTime = 0.0
        s.duration = 0.0
        s.isPaused = true
        s.isStopped = true
        s.audioTracks = emptyList()
        s.hlsSubTracks = emptyList()
        s.pushCommand(JSONObject().put("action", "stop"))
    }

    fun selectAudioTrack(index: Int, deviceId: String = activeDeviceId) {
        getOrCreateSession(deviceId).pushCommand(
            JSONObject().put("action", "audio").put("index", index)
        )
    }

    fun selectHlsSubtitle(index: Int, deviceId: String = activeDeviceId) {
        getOrCreateSession(deviceId).pushCommand(
            JSONObject().put("action", "hls_sub").put("index", index)
        )
    }

    fun sendLocalVttSubtitle(vttContent: String, deviceId: String = activeDeviceId) {
        val s = getOrCreateSession(deviceId)
        s.activeVttContent = vttContent
        s.subOffsetSeconds = 0.0
        val encodedId = URLEncoder.encode(s.id, "UTF-8")
        s.pushCommand(
            JSONObject()
                .put("action", "ext_sub")
                .put("url", "/subtitle.vtt?id=$encodedId&v=${System.currentTimeMillis()}")
        )
    }

    fun sendSniffedSubtitle(sub: SniffedMedia, deviceId: String = activeDeviceId) {
        Thread {
            try {
                val conn = URL(sub.url).openConnection() as HttpURLConnection
                applyRequestHeaders(conn, sub)
                val bytes = conn.inputStream.use { it.readBytes() }
                val vtt = SubtitleHelper.toWebVtt(SubtitleHelper.decodeSmart(bytes))
                sendLocalVttSubtitle(vtt, deviceId)
            } catch (_: Exception) {}
        }.start()
    }

    fun adjustSubOffset(delta: Double, deviceId: String = activeDeviceId) {
        val s = getOrCreateSession(deviceId)
        s.subOffsetSeconds = Math.round((s.subOffsetSeconds + delta) * 10.0) / 10.0
        s.pushCommand(JSONObject().put("action", "sub_offset").put("offset", s.subOffsetSeconds))
    }

    fun clearSubtitle(deviceId: String = activeDeviceId) {
        val s = getOrCreateSession(deviceId)
        s.subOffsetSeconds = 0.0
        s.pushCommand(JSONObject().put("action", "clear_sub"))
    }

    private fun applyRequestHeaders(conn: HttpURLConnection, media: SniffedMedia) {
        if (media.referer.isNotBlank()) {
            conn.setRequestProperty("Referer", media.referer)
            try {
                val refUri = URI(media.referer)
                if (!refUri.scheme.isNullOrBlank() && !refUri.host.isNullOrBlank()) {
                    val portPart = if (refUri.port != -1) ":${refUri.port}" else ""
                    conn.setRequestProperty("Origin", "${refUri.scheme}://${refUri.host}$portPart")
                }
            } catch (_: Exception) {}
        }
        if (media.userAgent.isNotBlank()) conn.setRequestProperty("User-Agent", media.userAgent)
        if (media.cookie.isNotBlank()) conn.setRequestProperty("Cookie", media.cookie)
    }

    private fun readLimitedText(input: InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n == -1) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    override fun serve(session: IHTTPSession): Response {
        val idParam = session.parameters["id"]?.firstOrNull()
        val deviceSession = getOrCreateSession(idParam)

        return when (session.uri) {
            "/" -> newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", receiverHtml)
            "/state" -> corsJson(deviceSession.currentPayload)
            "/subtitle.vtt" -> {
                val res = newFixedLengthResponse(
                    Response.Status.OK,
                    "text/vtt; charset=utf-8",
                    deviceSession.activeVttContent
                )
                res.addHeader("Access-Control-Allow-Origin", "*")
                res
            }
            "/tracks" -> handleTracksPost(session, deviceSession)
            "/status" -> handleStatusPost(session, deviceSession)
            "/proxy" -> proxyRequest(session, deviceSession)
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "404")
        }
    }

    private fun handleStatusPost(session: IHTTPSession, deviceSession: DeviceSession): Response {
        return try {
            val files = HashMap<String, String>()
            session.parseBody(files)
            val raw = files["postData"] ?: "{}"
            val json = JSONObject(raw)
            val stopped = json.optBoolean("stopped", false)
            if (stopped) {
                deviceSession.currentTime = 0.0
                deviceSession.duration = 0.0
                deviceSession.isPaused = true
                deviceSession.isStopped = true
            } else {
                deviceSession.currentTime = json.optDouble("currentTime", 0.0).coerceAtLeast(0.0)
                val dur = json.optDouble("duration", 0.0)
                deviceSession.duration = if (dur.isFinite() && dur > 0.0) dur else 0.0
                deviceSession.isPaused = json.optBoolean("paused", true)
                deviceSession.isStopped = false
            }
            corsJson("""{"ok":true}""")
        } catch (_: Exception) {
            corsJson("""{"ok":false}""")
        }
    }

    private fun handleTracksPost(session: IHTTPSession, deviceSession: DeviceSession): Response {
        return try {
            val files = HashMap<String, String>()
            session.parseBody(files)
            val raw = files["postData"] ?: "{}"
            val json = JSONObject(raw)
            deviceSession.audioTracks = parseTrackArray(json.optJSONArray("audio"))
            deviceSession.hlsSubTracks = parseTrackArray(json.optJSONArray("subs"))
            corsJson("""{"ok":true}""")
        } catch (_: Exception) {
            corsJson("""{"ok":false}""")
        }
    }

    private fun parseTrackArray(arr: JSONArray?): List<MediaTrack> {
        if (arr == null) return emptyList()
        val list = mutableListOf<MediaTrack>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            list.add(
                MediaTrack(
                    index = obj.optInt("index", i),
                    name = obj.optString("name", "Traccia ${i + 1}"),
                    active = obj.optBoolean("active", false)
                )
            )
        }
        return list
    }

    private fun corsJson(body: String): Response {
        val res = newFixedLengthResponse(Response.Status.OK, "application/json", body)
        res.addHeader("Access-Control-Allow-Origin", "*")
        return res
    }

    private fun proxyRequest(session: IHTTPSession, deviceSession: DeviceSession): Response {
        val targetUrl = session.parameters["url"]?.firstOrNull()
            ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, "text/plain", "Missing url")

        return try {
            val conn = URL(targetUrl).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 10000
            conn.readTimeout = 20000

            applyRequestHeaders(conn, deviceSession.activeHeaders)
            conn.setRequestProperty("Accept", "*/*")
            session.headers["range"]?.let { conn.setRequestProperty("Range", it) }

            val code = conn.responseCode
            val contentType = conn.contentType ?: "application/octet-stream"
            val contentLength = conn.contentLengthLong
            val rawStream = if (code in 200..299) conn.inputStream else conn.errorStream
                ?: return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "HTTP $code")

            if (code !in 200..299) {
                val res = newFixedLengthResponse(
                    Response.Status.lookup(code) ?: Response.Status.BAD_REQUEST,
                    "text/plain",
                    "HTTP $code"
                )
                res.addHeader("Access-Control-Allow-Origin", "*")
                return res
            }

            val buffered = BufferedInputStream(rawStream, 32 * 1024)
            buffered.mark(16)
            val headerBytes = ByteArray(7)
            val read = buffered.read(headerBytes)
            buffered.reset()
            val startsWithM3u8 = read == 7 && String(headerBytes, Charsets.UTF_8) == "#EXTM3U"

            val isLikelyPlaylist = targetUrl.contains(".m3u8", ignoreCase = true) ||
                targetUrl.contains("/playlist/", ignoreCase = true) ||
                contentType.contains("mpegurl", ignoreCase = true) ||
                startsWithM3u8

            val smallEnoughForText = contentLength <= 0L || contentLength <= maxPlaylistBytes

            if (isLikelyPlaylist && smallEnoughForText) {
                val body = readLimitedText(buffered, maxPlaylistBytes)
                if (body != null && body.trimStart().startsWith("#EXTM3U")) {
                    val rewritten = rewriteM3u8(deviceSession.id, conn.url.toString(), body)
                    val res = newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl", rewritten)
                    res.addHeader("Access-Control-Allow-Origin", "*")
                    return res
                }
                if (body != null) {
                    val res = newFixedLengthResponse(Response.Status.OK, contentType, body)
                    res.addHeader("Access-Control-Allow-Origin", "*")
                    return res
                }
                return newFixedLengthResponse(
                    Response.Status.INTERNAL_ERROR,
                    "text/plain",
                    "Playlist troppo grande (> 2MB)"
                )
            }

            val status = if (code == 206) Response.Status.PARTIAL_CONTENT else Response.Status.OK
            val res = if (contentLength > 0L) {
                newFixedLengthResponse(status, contentType, buffered, contentLength)
            } else {
                newChunkedResponse(status, contentType, buffered)
            }
            res.addHeader("Access-Control-Allow-Origin", "*")
            conn.getHeaderField("Content-Range")?.let { res.addHeader("Content-Range", it) }
            conn.getHeaderField("Accept-Ranges")?.let { res.addHeader("Accept-Ranges", it) }
            res
        } catch (e: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", e.message ?: "Proxy error")
        }
    }

    private fun rewriteM3u8(deviceId: String, baseUrl: String, content: String): String {
        val baseUri = URI(baseUrl)
        val encodedId = URLEncoder.encode(deviceId, "UTF-8")
        return content.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                Regex("""URI="([^"]+)"""").replace(line) { m ->
                    val resolved = try { baseUri.resolve(m.groupValues[1]).toString() } catch (_: Exception) { m.groupValues[1] }
                    """URI="/proxy?id=$encodedId&url=${URLEncoder.encode(resolved, "UTF-8")}""""
                }
            } else {
                val resolved = try { baseUri.resolve(trimmed).toString() } catch (_: Exception) { trimmed }
                "/proxy?id=$encodedId&url=${URLEncoder.encode(resolved, "UTF-8")}"
            }
        }
    }
}

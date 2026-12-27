import AVFoundation
import MediaPlayer

/// iOS sospende le app in background. Durante la trasmissione si riproduce silenzio:
/// il server resta attivo e compaiono i comandi nella schermata di blocco.
final class KeepAlive {
    private var player: AVAudioPlayer?
    private let server: CastServer

    init(server: CastServer) {
        self.server = server
        setupCommands()
        NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification,
                                               object: nil, queue: .main) { [weak self] note in
            let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            if raw == AVAudioSession.InterruptionType.ended.rawValue { self?.resume() }
        }
    }

    func start() {
        if player == nil {
            player = try? AVAudioPlayer(data: Self.silence())
            player?.numberOfLoops = -1
        }
        resume()
    }

    private func resume() {
        guard let player else { return }
        try? AVAudioSession.sharedInstance().setCategory(.playback)
        try? AVAudioSession.sharedInstance().setActive(true)
        player.play()
    }

    func stop() {
        guard player != nil else { return }
        player?.stop()
        player = nil
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    func update(_ s: PlaybackSnapshot) {
        guard player != nil else { return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: "FoxCast",
            MPMediaItemPropertyArtist: "In riproduzione sull'altro dispositivo",
            MPNowPlayingInfoPropertyElapsedPlaybackTime: s.currentTime,
            MPNowPlayingInfoPropertyPlaybackRate: s.isPaused ? 0.0 : 1.0
        ]
        if s.duration > 0 { info[MPMediaItemPropertyPlaybackDuration] = s.duration }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    private func setupCommands() {
        let center = MPRemoteCommandCenter.shared()
        for command in [center.playCommand, center.pauseCommand, center.togglePlayPauseCommand] {
            command.addTarget { [weak self] _ in self?.server.togglePlayPause(); return .success }
        }
        center.skipBackwardCommand.preferredIntervals = [10]
        center.skipForwardCommand.preferredIntervals = [10]
        center.skipBackwardCommand.addTarget { [weak self] _ in self?.server.seek(by: -10); return .success }
        center.skipForwardCommand.addTarget { [weak self] _ in self?.server.seek(by: 10); return .success }
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let e = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            self?.server.seek(to: e.positionTime)
            return .success
        }
    }

    /// Un secondo di WAV muto (8 kHz, 16 bit, mono).
    private static func silence() -> Data {
        var d = Data()
        func text(_ s: String) { d.append(contentsOf: Array(s.utf8)) }
        func u32(_ v: UInt32) { withUnsafeBytes(of: v.littleEndian) { d.append(contentsOf: $0) } }
        func u16(_ v: UInt16) { withUnsafeBytes(of: v.littleEndian) { d.append(contentsOf: $0) } }
        let size: UInt32 = 16000
        text("RIFF"); u32(36 + size); text("WAVEfmt "); u32(16)
        u16(1); u16(1); u32(8000); u32(16000); u16(2); u16(16)
        text("data"); u32(size)
        d.append(Data(count: Int(size)))
        return d
    }
}

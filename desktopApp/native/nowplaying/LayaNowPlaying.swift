// The system's Now Playing for macOS: Control Center's media card, the menu-bar and notch
// players that read it (they show whatever the system says is playing), and the media keys.
// The macOS counterpart of MPRIS on Linux and the SMTC on Windows. Built into
// liblaya_nowplaying.dylib and called from the JVM through JNA (DesktopMacNowPlaying.kt), so the
// API is plain C. Booleans cross as Int32: JNA passes a Kotlin Boolean as a 4-byte int.

import AppKit
import Foundation
import MediaPlayer

/// button: 0 play, 1 pause, 2 next, 3 previous, 4 stop, 5 play/pause, 6 seek to positionMs.
public typealias LayaNowPlayingCallback = @convention(c) (Int32, Int64) -> Void

private final class NowPlaying {
    static let shared = NowPlaying()

    var callback: LayaNowPlayingCallback?
    private var targets: [(MPRemoteCommand, Any)] = []
    private var artSource: String?
    private var artwork: MPMediaItemArtwork?
    private var info: [String: Any] = [:]

    func start() {
        guard targets.isEmpty else { return }
        let center = MPRemoteCommandCenter.shared()
        func on(_ command: MPRemoteCommand, _ button: Int32) {
            command.isEnabled = true
            let target = command.addTarget { [weak self] _ in
                self?.callback?(button, 0)
                return .success
            }
            targets.append((command, target))
        }
        on(center.playCommand, 0)
        on(center.pauseCommand, 1)
        on(center.nextTrackCommand, 2)
        on(center.previousTrackCommand, 3)
        on(center.stopCommand, 4)
        on(center.togglePlayPauseCommand, 5)
        let seek = center.changePlaybackPositionCommand
        seek.isEnabled = true
        let seekTarget = seek.addTarget { [weak self] event in
            guard let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            self?.callback?(6, Int64(event.positionTime * 1000))
            return .success
        }
        targets.append((seek, seekTarget))
    }

    func stop() {
        for (command, target) in targets {
            command.removeTarget(target)
            command.isEnabled = false
        }
        targets.removeAll()
        info = [:]
        artSource = nil
        artwork = nil
        let center = MPNowPlayingInfoCenter.default()
        center.nowPlayingInfo = nil
        center.playbackState = .stopped
    }

    func update(
        title: String, artist: String, album: String, art: String?,
        playing: Bool, positionMs: Int64, durationMs: Int64, rate: Double
    ) {
        var next: [String: Any] = [
            MPMediaItemPropertyTitle: title,
            MPMediaItemPropertyArtist: artist,
            MPMediaItemPropertyAlbumTitle: album,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
            // The system carries the clock on from here at this rate; 0 holds it while paused.
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(max(positionMs, 0)) / 1000,
            MPNowPlayingInfoPropertyPlaybackRate: playing ? rate : 0.0,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: rate,
        ]
        if durationMs > 0 { next[MPMediaItemPropertyPlaybackDuration] = Double(durationMs) / 1000 }
        if art != artSource {
            artSource = art
            artwork = nil
            if let art { load(art) }
        }
        if let artwork { next[MPMediaItemPropertyArtwork] = artwork }
        info = next
        let center = MPNowPlayingInfoCenter.default()
        center.nowPlayingInfo = next
        center.playbackState = playing ? .playing : .paused
    }

    /// A `file://` square the app made, or the remote cover, fetched once off the main thread.
    private func load(_ source: String) {
        guard let url = URL(string: source) else { return }
        if url.isFileURL {
            if let image = NSImage(contentsOf: url) { artwork = Self.artwork(image) }
            return
        }
        URLSession.shared.dataTask(with: url) { data, _, _ in
            guard let data, let image = NSImage(data: data) else { return }
            DispatchQueue.main.async {
                // Another track's cover by now: leave it to that one.
                guard self.artSource == source else { return }
                let artwork = Self.artwork(image)
                self.artwork = artwork
                self.info[MPMediaItemPropertyArtwork] = artwork
                MPNowPlayingInfoCenter.default().nowPlayingInfo = self.info
            }
        }.resume()
    }

    private static func artwork(_ image: NSImage) -> MPMediaItemArtwork {
        MPMediaItemArtwork(boundsSize: image.size) { _ in image }
    }
}

/// Registers the media commands; they arrive on [callback] from the main thread.
@_cdecl("laya_nowplaying_start")
public func laya_nowplaying_start(_ callback: LayaNowPlayingCallback) -> Int32 {
    DispatchQueue.main.async {
        NowPlaying.shared.callback = callback
        NowPlaying.shared.start()
    }
    return 1
}

@_cdecl("laya_nowplaying_update")
public func laya_nowplaying_update(
    _ title: UnsafePointer<CChar>,
    _ artist: UnsafePointer<CChar>,
    _ album: UnsafePointer<CChar>,
    _ art: UnsafePointer<CChar>?,
    _ playing: Int32,
    _ positionMs: Int64,
    _ durationMs: Int64,
    _ rate: Double
) {
    // Copied here: the JVM frees its strings when this call returns.
    let title = String(cString: title)
    let artist = String(cString: artist)
    let album = String(cString: album)
    let art = art.map { String(cString: $0) }.flatMap { $0.isEmpty ? nil : $0 }
    DispatchQueue.main.async {
        NowPlaying.shared.update(
            title: title, artist: artist, album: album, art: art,
            playing: playing != 0, positionMs: positionMs, durationMs: durationMs, rate: rate
        )
    }
}

@_cdecl("laya_nowplaying_stop")
public func laya_nowplaying_stop() {
    DispatchQueue.main.async { NowPlaying.shared.stop() }
}

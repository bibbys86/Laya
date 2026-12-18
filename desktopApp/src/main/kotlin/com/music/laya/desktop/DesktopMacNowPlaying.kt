package com.music.laya.desktop

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * macOS's Now Playing: Control Center's media card, the media keys, and the menu-bar and notch
 * players that show whatever the system says is playing.
 *
 * The macOS counterpart of [DesktopWindowsMedia] (and MPRIS on Linux), with the same contract and
 * the same [DesktopWindowsMedia.Controller]: the player hands it state, it hands back button
 * presses. Without it the system never learnt Laya was playing — Java Sound's output is just a
 * stream to it — so those players stayed empty while a browser tab playing YouTube showed up.
 * The work is in `liblaya_nowplaying.dylib` (native/nowplaying/LayaNowPlaying.swift).
 *
 * Absent (another OS, or a build without swiftc), everything here is a no-op.
 */
internal object DesktopMacNowPlaying {

    private val started = AtomicBoolean(false)

    @Volatile
    private var controller: DesktopWindowsMedia.Controller? = null

    /** What was last published, for the system's play/pause toggle. */
    @Volatile
    private var playing = false

    /**
     * Button presses arrive on AppKit's main thread, which AWT and the window frame also need:
     * the player is told from a thread of its own, so nothing it does can wait on that thread.
     */
    private val presses = Executors.newSingleThreadExecutor { task ->
        Thread(task, "laya-nowplaying").apply { isDaemon = true }
    }

    private interface NowPlayingLibrary : Library {
        fun laya_nowplaying_start(callback: ButtonCallback): Int
        fun laya_nowplaying_update(
            title: String,
            artist: String,
            album: String,
            art: String?,
            playing: Int,
            positionMs: Long,
            durationMs: Long,
            rate: Double,
        )
        fun laya_nowplaying_stop()
    }

    fun interface ButtonCallback : Callback {
        fun invoke(button: Int, positionMs: Long)
    }

    /** Held for good: native code calls it whenever a media key or the card is used. */
    private val callback = ButtonCallback { button, positionMs -> presses.execute { onButton(button, positionMs) } }

    private val native: NowPlayingLibrary? by lazy {
        if (!DesktopPlatform.isMac) return@lazy null
        runCatching {
            Native.load(
                DesktopAnalysisRuntime.nativePath(LIBRARY),
                NowPlayingLibrary::class.java,
                mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"),
            )
        }
            .onFailure { DesktopTrackLog.log("macOS Now Playing unavailable: ${it.message}") }
            .getOrNull()
    }

    fun start(controller: DesktopWindowsMedia.Controller) {
        this.controller = controller
        val library = native ?: return
        if (!started.compareAndSet(false, true)) return
        if (runCatching { library.laya_nowplaying_start(callback) }.getOrDefault(0) == 0) {
            started.set(false)
            DesktopTrackLog.log("macOS Now Playing could not be started")
        }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        controller = null
        runCatching { native?.laya_nowplaying_stop() }
    }

    /** Publishes the current track; called whenever the song, play state, length or playhead jumps. */
    fun publish(state: DesktopPlaybackState, speed: Float) {
        if (!started.get()) return
        val song = state.song ?: return
        playing = state.isPlaying
        runCatching {
            native?.laya_nowplaying_update(
                song.title,
                song.artist,
                song.albumName.orEmpty(),
                // The square cover's file once made, the remote picture otherwise, as MPRIS shows.
                DesktopSystemArt.forUrl(song.thumbnailUrl)?.let { it.file ?: it.remote },
                if (state.isPlaying) 1 else 0,
                livePositionMs(state, speed),
                state.durationMs,
                speed.toDouble().coerceIn(0.25, 4.0),
            )
        }.onFailure { DesktopTrackLog.log("macOS Now Playing update failed: ${it.message}") }
    }

    /** The playhead now, carried on from its last reading: the system runs the clock from here. */
    internal fun livePositionMs(state: DesktopPlaybackState, speed: Float, nowNanos: Long = System.nanoTime()): Long {
        if (!state.isPlaying || state.positionSampledAtNanos == 0L) return state.positionMs
        val since = ((nowNanos - state.positionSampledAtNanos) / 1_000_000).coerceAtLeast(0)
        val position = state.positionMs + (since * speed).toLong()
        return if (state.durationMs > 0) position.coerceAtMost(state.durationMs) else position
    }

    internal fun onButton(button: Int, positionMs: Long) {
        val target = controller ?: return
        when (button) {
            BUTTON_PLAY -> target.onPlay()
            BUTTON_PAUSE -> target.onPause()
            BUTTON_NEXT -> target.onNext()
            BUTTON_PREVIOUS -> target.onPrevious()
            BUTTON_STOP -> target.onStop()
            BUTTON_TOGGLE -> if (playing) target.onPause() else target.onPlay()
            BUTTON_SEEK -> target.onSeek(positionMs.coerceAtLeast(0))
        }
    }

    /** For a test that drives [onButton] as the system would. */
    internal fun bindForTest(controller: DesktopWindowsMedia.Controller?, playing: Boolean) {
        this.controller = controller
        this.playing = playing
    }

    private const val LIBRARY = "laya_nowplaying"

    private const val BUTTON_PLAY = 0
    private const val BUTTON_PAUSE = 1
    private const val BUTTON_NEXT = 2
    private const val BUTTON_PREVIOUS = 3
    private const val BUTTON_STOP = 4
    private const val BUTTON_TOGGLE = 5
    private const val BUTTON_SEEK = 6
}

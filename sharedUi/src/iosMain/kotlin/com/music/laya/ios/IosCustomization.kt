package com.music.laya.ios

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.music.laya.data.settings.IosCustomization as Prefs
import platform.WebKit.WKWebsiteDataStore

enum class IosCatalogProxyChange { Unchanged, RestartRequired, NeedsSetup }
enum class IosAppProxyMode { Off, ListsOnly, AllTraffic }

/** Native capabilities supplied before the first Kotlin view or request is created. */
interface IosCustomizationNative {
    fun outputSymbol(): String
    /** Transparent SF Symbol PNG encoded as base64; drawn by Compose, never as a separate UIKit layer. */
    fun outputSymbolPng(): String?
    fun proxyConfiguredReady(): Boolean
    fun proxyReady(): Boolean
    fun savedProxyMode(): IosAppProxyMode
    /** Off, lists only or all traffic, as one choice: it used to be two switches, and turning one off turned off both. */
    fun setYouTubeProxyMode(mode: IosAppProxyMode): IosCatalogProxyChange
    fun proxyRoutingDiagnostics(): String
    fun regularYouTubeLibraryDirect(): Boolean
    fun showProxy(mode: IosAppProxyMode? = null, openDiagnostics: Boolean = false)
    /** The saved proxy settings differ from the ones this launch runs with: only reopening the app applies them. */
    fun proxyRestartPending(): Boolean
    /** Once, after the app closed itself at launch three times in a row with the proxy on and it was switched off. */
    fun takeProxyCrashNotice(): Boolean
    /** Closes the app, for a change that only takes effect on the next launch. */
    fun quitApp()
    /** The saved connection kind: wireguard, http, https or socks5. */
    fun proxyKind(): String
    /** The imported WireGuard profile's endpoint and addresses, or null without one. */
    fun wireGuardSummary(): String?
    /** Null when the clipboard's profile was imported (and WireGuard selected), else why not. */
    fun importWireGuardFromClipboard(): String?
    /** Shows a file picker for a .conf; [done] gets null when it was imported, else why not. */
    fun pickWireGuardFile(done: (String?) -> Unit)
    fun pickDeviceAudioFiles(done: (String?) -> Unit)
    fun deviceAudioFilesJson(): String
    fun deviceAudioFileUrl(id: String): String?
    fun removeDeviceAudioFile(id: String): Boolean
    fun configureBrowser(store: WKWebsiteDataStore): Boolean
    fun applyLanguage(language: String)
    fun setCarScreenOn(enabled: Boolean)
    /** The Now Playing to app association's state, appended to Copy log (#27). */
    fun nowPlayingDiagnostics(): String
}

object IosNative {
    var host: IosCustomizationNative? = null
}

@Composable
internal fun iosText(ko: String, en: String): String {
    val language by Prefs.language.collectAsState()
    return if (language == "ko") ko else en
}

@Composable
internal fun IosLanguagePicker(onDismiss: () -> Unit) {
    // Most labels follow at once; the rest (and the system's own strings) only after the app is opened again.
    var changed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    if (changed) {
        AlertDialog(onDismissRequest = onDismiss,
            title = { Text(iosText("앱 재시작 필요", "Restart required")) },
            text = { Text(iosText("일부 화면은 앱을 다시 열어야 바뀐 언어로 보여요.", "Some screens switch language only after the app is reopened.")) },
            confirmButton = { TextButton(onClick = { IosNative.host?.quitApp() }) { Text(iosText("앱 종료", "Quit app")) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text(iosText("나중에", "Later")) } },
        )
        return
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(iosText("앱 언어", "App language")) },
        text = { Column {
            listOf("ko" to "한국어", "en" to "English").forEach { (tag, name) ->
                TextButton(onClick = {
                    val before = Prefs.language.value
                    Prefs.setLanguage(tag)
                    IosNative.host?.applyLanguage(tag)
                    if (tag != before) changed = true else onDismiss()
                }) { Text(name) }
            }
        } }, confirmButton = {})
}

private val nativeLabels = mapOf(
    "Audio Pipeline" to "오디오 처리 경로", "Track info" to "곡 정보", "Source" to "음원 출처",
    "Format" to "형식", "Bit depth" to "비트 깊이", "Sample rate" to "샘플레이트",
    "Bitrate" to "비트레이트", "Channels" to "채널", "Resampler" to "리샘플러",
    "I/O rate" to "입력/출력 샘플레이트", "Output device" to "출력 기기", "Device name" to "기기 이름",
    "Route" to "출력 경로", "I/O buffer" to "입력/출력 버퍼", "iPhone Speaker" to "iPhone 스피커",
    "Title" to "제목", "Artist" to "아티스트", "Album" to "앨범", "Release date" to "발매일",
    "Views" to "조회수", "Likes" to "좋아요", "Comments" to "댓글", "Turn off" to "끄기",
    "Mono" to "모노", "Stereo" to "스테레오",
)

@Composable
internal fun iosLabel(english: String): String {
    val language by Prefs.language.collectAsState()
    return if (language == "ko") nativeLabels[english] ?: english else english
}

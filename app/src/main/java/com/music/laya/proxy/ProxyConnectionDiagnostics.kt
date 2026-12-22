package com.music.laya.proxy

import android.os.SystemClock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.music.laya.data.AppProxyKind
import com.music.laya.data.AppProxyScope
import com.music.laya.data.Http
import com.music.laya.ui.androidText
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

@Composable
internal fun ProxyConnectionDiagnostics(selectedScope: AppProxyScope, onDismiss: () -> Unit) {
    val active = Http.proxyScope != AppProxyScope.OFF &&
        Http.configuredRoute.kind != AppProxyKind.DIRECT &&
        !AppWireGuard.isBlocked
    val ready = active && selectedScope == Http.proxyScope
    val unavailable = when {
        AppWireGuard.endpointDnsFailed -> androidText(
            "WireGuard 서버 도메인을 찾지 못했어요. DNS와 주소를 확인한 뒤 앱을 다시 열어 주세요.",
            "Couldn’t resolve the WireGuard server. Check DNS and the address, then reopen Laya.",
        )
        AppWireGuard.isBlocked -> androidText("WireGuard 연결을 시작하지 못했어요.", "The WireGuard connection could not start.")
        !ready -> androidText(
            "프록시를 설정하고 앱을 다시 연 뒤 진단해 주세요.",
            "Set up the proxy and reopen the app before running diagnostics.",
        )
        else -> ""
    }
    val checking = androidText("현재 프록시 연결을 확인하는 중…", "Checking the active proxy connection…")
    val failed = androidText("연결 실패", "Connection failed")
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(attempt, ready, failed) {
        if (!ready) return@LaunchedEffect
        result = withContext(Dispatchers.IO) {
            val client = Http.catalogClient.newBuilder()
                .callTimeout(8, TimeUnit.SECONDS)
                .followRedirects(false)
                .build()
            val targets = listOf(
                "www.google.com" to "https://www.google.com/generate_204",
                "music.youtube.com" to "https://music.youtube.com/",
            )
            targets.joinToString("\n") { (host, url) ->
                val start = SystemClock.elapsedRealtime()
                val status = try {
                    client.newCall(Request.Builder().url(url).build()).execute().use { "HTTP ${it.code}" }
                } catch (_: IOException) {
                    failed
                }
                "$host · $status · ${SystemClock.elapsedRealtime() - start} ms"
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(androidText("연결 진단", "Connection diagnostics")) },
        text = { Text(if (ready) result ?: checking else unavailable) },
        dismissButton = if (ready) {
            {
                TextButton(enabled = result != null, onClick = { result = null; attempt++ }) {
                    Text(androidText("다시 시도", "Retry"))
                }
            }
        } else null,
        confirmButton = { TextButton(onClick = onDismiss) { Text(androidText("닫기", "Close")) } },
    )
}

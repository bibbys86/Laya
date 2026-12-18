package com.music.laya.proxy

import android.content.Intent
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import com.music.laya.data.AppProxyKind
import com.music.laya.data.AppProxyRoute
import com.music.laya.data.AppProxyScope
import com.music.laya.data.Http
import com.music.laya.data.settings.IosCustomization
import com.music.laya.data.settings.IosPlaybackMode
import com.music.laya.ui.androidText
import com.music.laya.ui.onboarding.OnboardingPillButton
import com.music.laya.ui.onboarding.OnboardingTitle
import org.jetbrains.compose.resources.painterResource
import com.music.laya.sharedui.resources.Res
import com.music.laya.sharedui.resources.ic_logo

/** The iOS beta's in-place connection step, shared with Settings. */
@Composable
fun ColumnScope.ProxyWelcome(autoContinue: Boolean = true, onContinue: () -> Unit) {
    val context = LocalContext.current
    val importer = rememberWireGuardImportUiState(activateOnImport = false)
    var savedRoute by remember { mutableStateOf(AppProxyStore.read(context)) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        savedRoute = AppProxyStore.read(context)
        onPauseOrDispose {}
    }
    val externalRoute = savedRoute.kind in setOf(AppProxyKind.HTTP, AppProxyKind.HTTPS, AppProxyKind.SOCKS5)
    val savedScope = remember { AppProxyStore.scope(context) }
    var scope by remember { mutableStateOf(if (autoContinue && savedScope == AppProxyScope.OFF) AppProxyScope.ALL else savedScope) }
    var hasProfile by remember { mutableStateOf(WireGuardProfileStore.hasProfile(context)) }
    var error by remember { mutableStateOf<String?>(null) }
    var showDiagnostics by remember { mutableStateOf(false) }
    val latestContinue by rememberUpdatedState(onContinue)
    LaunchedEffect(autoContinue) {
        if (autoContinue && AppProxyStore.configured(context) &&
            (Http.proxyScope == AppProxyScope.OFF || !AppWireGuard.isBlocked &&
                (Http.configuredRoute.kind != AppProxyKind.WIREGUARD_LOCAL || AppWireGuard.isReady))) latestContinue()
    }
    LaunchedEffect(importer.restartRequired) { if (importer.restartRequired) hasProfile = true }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Spacer(Modifier.height(56.dp))
        Image(painterResource(Res.drawable.ic_logo), null, Modifier.size(23.dp, 30.dp))
        Spacer(Modifier.height(24.dp))
        OnboardingTitle(androidText("먼저 연결을 설정하세요", "Set up your connection first"))
        Spacer(Modifier.height(12.dp))
        Text(androidText(
            "한국에서는 YouTube Music 목록이 막혀 있어요. 다른 나라를 거치는 WireGuard나 프록시를 쓰면 홈과 보관함이 열려요.",
            "YouTube Music's lists are blocked in some regions. A WireGuard profile or a proxy in another country opens Home and your library."),
            style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = .78f))
        Spacer(Modifier.height(24.dp))
        Text(androidText("프록시 사용 범위", "Use the proxy for"), style = MaterialTheme.typography.titleSmall, color = Color.White)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(AppProxyScope.ALL to androidText("전체", "Everything"), AppProxyScope.LISTS_ONLY to androidText("목록만", "Lists only"), AppProxyScope.OFF to androidText("사용 안 함", "None")).forEach { (choice, label) ->
                Button(onClick = { scope = choice; error = null }, modifier = Modifier.weight(1f).height(48.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
                    shape = RoundedCornerShape(percent = 50), colors = ButtonDefaults.buttonColors(
                        containerColor = if (scope == choice) Color.White else Color.White.copy(alpha = .16f),
                        contentColor = if (scope == choice) Color.Black else Color.White)) {
                    Text(label, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(when(scope) {
            AppProxyScope.LISTS_ONLY -> androidText("홈·검색·보관함 목록만 프록시로 받고, 음악은 직접 받아요. 재생이 빨라요.", "Home, search and library go through it; music comes direct, so playback stays fast.")
            AppProxyScope.OFF -> androidText("프록시 없이 바로 연결해요.", "Connects without a proxy.")
            AppProxyScope.ALL -> androidText("음악을 포함한 모든 요청이 프록시를 거쳐요.", "Everything, music included, goes through it.")
        }, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = .6f))
        androidx.compose.animation.AnimatedVisibility(visible = scope != AppProxyScope.OFF && !externalRoute,
            enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut()) {
            Column(Modifier.padding(top = 16.dp).fillMaxWidth().background(Color.White.copy(alpha = .10f), RoundedCornerShape(14.dp)).padding(16.dp)) {
                Text(androidText("WireGuard 프로필", "WireGuard profile"), style = MaterialTheme.typography.titleSmall, color = Color.White)
                Spacer(Modifier.height(8.dp))
                Text(if (hasProfile) androidText("저장된 WireGuard 프로필", "Saved WireGuard profile") else androidText("아직 가져온 프로필이 없어요. 표준 .conf 파일을 가져오세요.", "No profile yet. Import a standard .conf file."),
                    style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = .7f))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = importer.openConf, enabled = !importer.importing, modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(percent = 50), colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = .16f), contentColor = Color.White)) {
                        Text(androidText("파일에서 가져오기", "From a file"), color = Color.White)
                    }
                    Button(onClick = { error = null; importer.importClipboard() },
                        enabled = !importer.importing && !importer.restartRequired,
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(percent = 50),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = .16f), contentColor = Color.White)) { Text(androidText("클립보드에서", "From clipboard"), color = Color.White) }
                }
            }
        }
        if (scope != AppProxyScope.OFF && externalRoute) {
            Text(
                androidText("저장된 프록시 서버를 사용합니다.", "Uses the saved proxy server."),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = .7f),
                modifier = Modifier.padding(top = 16.dp),
            )
        }
        androidx.compose.animation.AnimatedVisibility(visible = scope == AppProxyScope.OFF,
            enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut()) {
            Column(Modifier.padding(top = 16.dp).fillMaxWidth().background(Color.White.copy(alpha = .10f), RoundedCornerShape(14.dp)).padding(16.dp)) {
                Text(androidText("외부 VPN으로 로그인하세요", "Sign in through a VPN app"), style = MaterialTheme.typography.titleSmall, color = Color.White)
                Text(androidText("한국에서는 YouTube Music 목록이 막혀 있어서, 로그인할 때는 휴대폰의 VPN 앱을 다른 나라로 켜 두세요. 나중에 설정 › 음원과 연결에서 프록시를 켤 수 있어요.",
                    "Where YouTube Music's lists are blocked, turn on a VPN app set to another country while you sign in. You can turn the proxy on later in Settings › Sources & connection."),
                    style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = .7f))
            }
        }
        (error ?: importer.error)?.let { Text(it, color = Color(0xFFFF6B6B), modifier = Modifier.padding(top = 12.dp)) }
        Spacer(Modifier.height(16.dp))
    }
    val missingProfile = androidText(
        "WireGuard 프로필을 가져오거나 자세한 설정에서 프록시 서버를 설정해 주세요.",
        "Import a WireGuard profile or set up a proxy server in More options.",
    )
    OnboardingPillButton(if (scope == AppProxyScope.OFF) androidText("계속", "Continue") else androidText("적용하고 앱 다시 열기", "Apply and reopen"), apply@{
        val route = when {
            scope == AppProxyScope.OFF -> AppProxyRoute.DIRECT
            externalRoute -> savedRoute
            !hasProfile -> {
                error = missingProfile
                return@apply
            }
            else -> AppProxyRoute(AppProxyKind.WIREGUARD_LOCAL, "127.0.0.1", 9)
        }
        AppProxyStore.saveScope(context, scope)
        if (scope == AppProxyScope.LISTS_ONLY) IosCustomization.setPlaybackMode(IosPlaybackMode.REGULAR_YOUTUBE_WITH_ADDONS)
        if (route.kind == AppProxyKind.WIREGUARD_LOCAL || !AppProxyStore.configured(context)) {
            AppProxyStore.save(context, route)
        }
        val routeChanged = if (route.kind == AppProxyKind.WIREGUARD_LOCAL) {
            !AppWireGuard.isReady || importer.restartRequired
        } else {
            route != Http.configuredRoute
        }
        if (scope != Http.proxyScope || routeChanged) importer.confirmRestart() else onContinue()
    }, primary = true, enabled = !importer.importing)
    Spacer(Modifier.height(4.dp))
    Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { showDiagnostics = true }) {
            Text(androidText("연결 진단", "Connection diagnostics"), color = Color.White)
        }
        TextButton(onClick = {
            context.startActivity(Intent(context, AppProxySettingsActivity::class.java).apply {
                if (scope != AppProxyScope.OFF) putExtra(AppProxySettingsActivity.EXTRA_PROXY_SCOPE, scope.name)
            })
        }) { Text(androidText("자세한 설정", "More options"), color = Color.White.copy(alpha = .7f)) }
    }
    Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        for ((tag, name) in listOf("ko" to "한국어", "en" to "English")) TextButton(onClick = {
            IosCustomization.setLanguage(tag)
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
        }) { Text(name, color = Color.White) }
    }
    if (showDiagnostics) ProxyConnectionDiagnostics(scope, onDismiss = { showDiagnostics = false })
    Spacer(Modifier.height(16.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SignInWireGuardSheet(onDismiss: () -> Unit) {
    val importer = rememberWireGuardImportUiState()
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color(0xFF1C1C1E)) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(androidText("WireGuard로 연결", "Connect with WireGuard"), style = MaterialTheme.typography.titleLarge, color = Color.White)
            Text(if (importer.restartRequired) androidText("가져왔어요", "Imported") else
                androidText("WireGuard .conf 파일을 가져오면 목록을 그 연결로 불러와요.", "Import a WireGuard .conf file to load lists through it."),
                style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = .7f))
            importer.error?.let { Text(it, color = Color(0xFFFF6B6B)) }
            Spacer(Modifier.height(4.dp))
            Button(onClick = if (importer.restartRequired) importer.confirmRestart else importer.openConf,
                enabled = !importer.importing, modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(percent = 50),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) {
                Text(if (importer.restartRequired) androidText("적용하고 앱 다시 열기", "Apply and reopen") else
                    androidText("WireGuard 파일 가져오기", "Import WireGuard file"), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

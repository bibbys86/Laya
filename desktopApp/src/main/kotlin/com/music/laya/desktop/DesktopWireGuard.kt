package com.music.laya.desktop

import com.music.laya.data.AppProxyKind
import com.music.laya.data.AppProxyRoute
import com.music.laya.data.AppProxyScope
import com.music.laya.data.Http
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.io.IOException
import java.net.Authenticator
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * App-local WireGuard for the desktop app: the same Go engine (wireguard-go + gVisor netstack)
 * the iOS and Android builds use, loaded from `native/libytmuwg.dylib` with JNA.
 *
 * The engine runs inside this process and listens on 127.0.0.1 as an authenticated HTTP CONNECT /
 * SOCKS5 proxy. No system VPN, no root, nothing outside Laya is routed through it.
 *
 * Like Android, the route is latched at process start: OkHttp ([Http]), every java.net.http client
 * built through [httpClientBuilder] and the JVM-wide ProxySelector (URLConnection, JavaFX WebView)
 * all go through the tunnel, and a tunnel that fails to start fails closed instead of going direct.
 */
internal object DesktopWireGuard {

    private const val USER = "laya"
    private const val LOCAL = "127.0.0.1"
    private const val ENABLED_KEY = "proxy.wireguard.enabled"
    private const val LISTS_ONLY_KEY = "proxy.wireguard.listsOnly"
    private const val MAX_PROFILE_BYTES = 64 * 1024
    private const val TRACE_URL = "https://www.cloudflare.com/cdn-cgi/trace"

    @Suppress("FunctionName")
    private interface Engine : Library {
        fun YTMUWGInspect(text: String): Pointer?
        fun YTMUWGStart(text: String, user: String, pass: String, listenerFd: Int, port: Int): Int
        fun YTMUWGStatus(): Pointer?
        fun YTMUWGStop()
        fun YTMUWGFree(p: Pointer)
    }

    /** What the tunnel is doing in this process. */
    sealed interface State {
        data object Off : State
        data class Running(val port: Int) : State
        /** Enabled, but it could not start: everything is blocked until it is fixed or turned off. */
        data class Blocked(val reason: String) : State
    }

    private data class Session(val port: Int, val password: String)

    /** Endpoint of the profile the running engine was started from; a later import doesn't move it. */
    @Volatile var engineEndpoint: String? = null
        private set

    @Volatile var state: State = State.Off
        private set

    /** Whether the route this process was started with goes through WireGuard. */
    @Volatile var activeAtLaunch: Boolean = false
        private set

    /** Whether this process started with WireGuard for lists only (see [listsOnly]). */
    @Volatile var listsOnlyAtLaunch: Boolean = false
        private set

    /** Everything this process sends goes through the tunnel (WireGuard on, scope "전체"). */
    private val routesAll: Boolean get() = activeAtLaunch && !listsOnlyAtLaunch

    @Volatile private var session: Session? = null
    @Volatile private var failureListener: ServerSocket? = null

    private val engine: Engine? by lazy {
        if (!DesktopPlatform.isMac) return@lazy null
        runCatching {
            val home = Path.of(System.getProperty("java.io.tmpdir"), "laya-native-${ProcessHandle.current().pid()}")
            Files.createDirectories(home)
            val target = home.resolve("libytmuwg.dylib")
            val stream = javaClass.getResourceAsStream("/native/libytmuwg.dylib") ?: return@runCatching null
            stream.use { Files.copy(it, target, StandardCopyOption.REPLACE_EXISTING) }
            target.toFile().deleteOnExit()
            home.toFile().deleteOnExit()
            Native.load(target.toString(), Engine::class.java)
        }.onFailure { DesktopTrackLog.log("wireguard: engine unavailable (${it.javaClass.simpleName})") }
            .getOrNull()
    }

    /** Whether this build carries the engine at all. */
    val available: Boolean get() = engine != null

    /** The same node [DesktopPersistence] keeps its own state in. */
    private val preferences = java.util.prefs.Preferences.userRoot().node("com.music.laya.desktop")

    var enabled: Boolean
        get() = preferences.getBoolean(ENABLED_KEY, false)
        set(value) {
            preferences.putBoolean(ENABLED_KEY, value)
            runCatching { preferences.flush() }
        }

    /**
     * Android/iOS "목록만": only the catalog (home, search, library lists: [Http.catalogClient], which
     * Innertube uses) goes through the tunnel; stream resolution, media bytes, sign-in and everything
     * else go direct. Off ("전체", the default) keeps the whole-app tunnel. Latched at launch.
     */
    var listsOnly: Boolean
        get() = preferences.getBoolean(LISTS_ONLY_KEY, false)
        set(value) {
            preferences.putBoolean(LISTS_ONLY_KEY, value)
            runCatching { preferences.flush() }
        }

    // ---- Profile storage -------------------------------------------------------------------

    private val directory: Path by lazy {
        val base = if (DesktopPlatform.isMac) {
            Path.of(System.getProperty("user.home"), "Library", "Application Support", "Laya")
        } else {
            val config = System.getenv("XDG_CONFIG_HOME")?.takeIf(String::isNotBlank)
                ?: "${System.getProperty("user.home")}/.config"
            Path.of(config, "laya")
        }
        Files.createDirectories(base)
        base
    }

    private val profileFile: Path get() = directory.resolve("wireguard-profile.conf")

    fun hasProfile(): Boolean = Files.isRegularFile(profileFile)

    /** Endpoint of the saved profile, for the settings row. Never keys. */
    fun profileEndpoint(): String? = runCatching {
        val text = loadProfile()
        inspect(text).getOrNull()
    }.getOrNull()

    /**
     * The exit country of the saved profile, for the settings row: the last test's answer for this
     * endpoint, else what the provider wrote in the file (Proton's last comment reads `# JP-FREE#27`
     * or `# US-NY#12`). Null when neither says.
     */
    fun profileCountry(endpoint: String?): String? {
        endpoint?.let { e -> preferences.get(countryKey(e), null)?.let { return it } }
        return runCatching {
            loadProfile().lineSequence()
                .mapNotNull { PROVIDER_SERVER.matchEntire(it.trim())?.groupValues?.get(1) }
                .lastOrNull()
        }.getOrNull()
    }

    /** Remembers a tested exit country against the endpoint it was measured through. */
    fun rememberCountry(endpoint: String?, country: String?) {
        if (endpoint == null || country.isNullOrBlank()) return
        runCatching { preferences.put(countryKey(endpoint), country.uppercase()) }
    }

    private fun countryKey(endpoint: String) = "proxy.wireguard.country." + endpoint.hashCode().toUInt().toString(16)

    /** `# JP-FREE#27`, `# US-NY#12`, `# CH-US#1`: the first code is where the server is. */
    private val PROVIDER_SERVER = Regex("""#\s*([A-Z]{2})(?:-[A-Z0-9]+)*#\d+""")

    private fun loadProfile(): String {
        val bytes = Files.readAllBytes(profileFile)
        require(bytes.size <= MAX_PROFILE_BYTES) { "Stored profile is oversized" }
        return try {
            decode(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    /** Validates a `.conf` with the engine's own parser, then stores it readable by this user only. */
    fun importProfile(file: Path): Result<String> = runCatching {
        val size = Files.size(file)
        require(size in 1..MAX_PROFILE_BYTES) { "The file is not a WireGuard profile (size)" }
        val bytes = Files.readAllBytes(file)
        val text = try {
            decode(bytes)
        } finally {
            bytes.fill(0)
        }
        val endpoint = inspect(text).getOrThrow()
        val partial = directory.resolve("wireguard-profile.conf.partial")
        Files.deleteIfExists(partial)
        runCatching {
            Files.createFile(partial, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        }.onFailure { Files.createFile(partial) }
        Files.writeString(partial, text)
        Files.move(partial, profileFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        // A test engine started from the previous profile is no use for this one. The engine the
        // app itself was started on keeps running until the restart.
        if (!activeAtLaunch && session != null) {
            engine?.YTMUWGStop()
            session = null
        }
        endpoint
    }

    fun removeProfile() {
        Files.deleteIfExists(profileFile)
        enabled = false
        if (!activeAtLaunch && session != null) {
            engine?.YTMUWGStop()
            session = null
        }
    }

    private fun inspect(text: String): Result<String> = runCatching {
        val lib = checkNotNull(engine) { "WireGuard engine is not part of this build" }
        val json = take(lib, lib.YTMUWGInspect(text))
        if (!json.contains("\"ok\":true")) {
            error(field(json, "error") ?: "Invalid WireGuard profile")
        }
        field(json, "endpoint") ?: "?"
    }

    private fun decode(bytes: ByteArray): String =
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")

    // ---- Engine ----------------------------------------------------------------------------

    @Synchronized
    private fun ensureEngine(): Session {
        session?.let { return it }
        val lib = checkNotNull(engine) { "WireGuard engine is not part of this build" }
        check(hasProfile()) { "Import a WireGuard .conf first" }
        val random = ByteArray(32).also(SecureRandom()::nextBytes)
        val password = try {
            Base64.getUrlEncoder().withoutPadding().encodeToString(random)
        } finally {
            random.fill(0)
        }
        val profile = loadProfile()
        val port = lib.YTMUWGStart(profile, USER, password, -1, 0)
        if (port !in 1..65535) {
            val status = take(lib, lib.YTMUWGStatus())
            error(field(status, "error")?.takeIf(String::isNotBlank) ?: "WireGuard did not start")
        }
        engineEndpoint = runCatching { inspect(profile).getOrNull() }.getOrNull()
        return Session(port, password).also { session = it }
    }

    /** handshake age in seconds, -1 for none yet, null when the engine is not running. */
    fun handshakeAgeSeconds(): Long? {
        val lib = engine ?: return null
        if (session == null) return null
        val json = runCatching { take(lib, lib.YTMUWGStatus()) }.getOrNull() ?: return null
        return Regex("\"handshakeAgeSec\":(-?\\d+)").find(json)?.groupValues?.get(1)?.toLongOrNull()
    }

    /**
     * First thing in main(), before any HTTP client, WebView or JNA-free code path has touched the
     * network. Latches the route for the whole process.
     */
    fun startAtLaunch() {
        // The JDK refuses Basic proxy auth for HTTPS tunnels by default. Our proxy is loopback,
        // and only ever answers for its own host and port (see [authenticator]).
        System.setProperty("jdk.http.auth.tunneling.disabledSchemes", "")
        System.setProperty("jdk.http.auth.proxying.disabledSchemes", "")
        if (!enabled) return
        val lists = listsOnly
        val scope = if (lists) AppProxyScope.LISTS_ONLY else AppProxyScope.ALL
        listsOnlyAtLaunch = lists
        try {
            val s = ensureEngine()
            val token = Base64.getEncoder().encodeToString("$USER:${s.password}".toByteArray(StandardCharsets.US_ASCII))
            Http.configureAtStartup(AppProxyRoute(AppProxyKind.WIREGUARD_LOCAL, LOCAL, s.port), "Basic $token", scope)
            // Lists only: the JVM-wide route stays direct, so WebView, java.net.http and URLConnection
            // clients (playback bytes, sign-in, artwork) do not touch the tunnel.
            if (!lists) {
                installJvmWide(s.port, s.password)
                useUrlConnectionInWebView()
            }
            activeAtLaunch = true
            state = State.Running(s.port)
            DesktopTrackLog.log("wireguard: local proxy up (${if (lists) "lists only" else "all traffic"})")
        } catch (t: Throwable) {
            // No direct fallback for what the tunnel was meant to carry. Never log the native message:
            // it may name the endpoint.
            val reason = t.message?.takeIf { it.length < 200 } ?: t.javaClass.simpleName
            DesktopTrackLog.log("wireguard: blocked (${t.javaClass.simpleName})")
            state = State.Blocked(reason)
            activeAtLaunch = true
            if (!lists) useUrlConnectionInWebView()
            block(scope)
        }
    }

    /** Every java.net.http client the desktop builds goes through this, so it shares the route. */
    fun httpClientBuilder(): HttpClient.Builder {
        val builder = HttpClient.newBuilder()
        if (!routesAll) return builder
        builder.proxy(ProxySelector.getDefault())
        jvmAuthenticator?.let(builder::authenticator)
        return builder
    }

    /**
     * Ktor's CIO engine ignores the JVM ProxySelector, so under WireGuard every Ktor client of the
     * desktop (YouTube session, playback reporting, addons, scrobbling) would go out directly. On
     * WireGuard they run on OkHttp over the app's shared [Http.client] instead.
     */
    fun ktorClient(block: io.ktor.client.HttpClientConfig<*>.() -> Unit = {}): io.ktor.client.HttpClient =
        if (!routesAll) {
            io.ktor.client.HttpClient(io.ktor.client.engine.cio.CIO) { block() }
        } else {
            io.ktor.client.HttpClient(io.ktor.client.engine.okhttp.OkHttp) {
                engine { preconfigured = Http.client }
                block()
            }
        }

    @Volatile private var jvmAuthenticator: Authenticator? = null

    private fun installJvmWide(port: Int, password: String) {
        val http = Proxy(Proxy.Type.HTTP, InetSocketAddress(LOCAL, port))
        val socks = Proxy(Proxy.Type.SOCKS, InetSocketAddress(LOCAL, port))
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> {
                val host = uri?.host.orEmpty()
                if (host.isEmpty() || isLoopback(host)) return listOf(Proxy.NO_PROXY)
                // The engine speaks CONNECT, not absolute-form GET: plain http and raw sockets
                // go over its SOCKS5 side instead.
                return when (uri?.scheme?.lowercase()) {
                    "https", "wss" -> listOf(http)
                    else -> listOf(socks)
                }
            }

            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        })
        val auth = object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication? {
                val ours = requestingHost == LOCAL || requestingSite?.isLoopbackAddress == true
                if (!ours || requestingPort != port) return null
                val proxyAsk = requestorType == RequestorType.PROXY ||
                    requestingProtocol?.startsWith("SOCKS", ignoreCase = true) == true
                if (!proxyAsk) return null
                return PasswordAuthentication(USER, password.toCharArray())
            }
        }
        jvmAuthenticator = auth
        Authenticator.setDefault(auth)
    }

    /**
     * JavaFX's WebKit (Google sign-in, BotGuard) loads pages through its HTTP2Loader, a
     * java.net.http client built without an Authenticator: it reaches the proxy but cannot answer
     * its 407. Its older URLConnection loader honours the ProxySelector and Authenticator installed
     * here. Read once when the first WebView is created, so this runs before any exists.
     */
    private fun useUrlConnectionInWebView() {
        System.setProperty("com.sun.webkit.useHTTP2Loader", "false")
        // HttpURLConnection silently drops "restricted" headers, Origin among them. Google's
        // sign-in XHRs are rejected without Origin and the page falls back to the e-mail step.
        // Must be set before HttpURLConnection is first loaded (it reads this once).
        System.setProperty("sun.net.http.allowRestrictedHeaders", "true")
    }

    private fun isLoopback(host: String): Boolean =
        host.equals("localhost", ignoreCase = true) || host == "127.0.0.1" || host == "::1" || host == "[::1]"

    /**
     * Enabled but not running: answer every request the tunnel would have carried with 503, so none of
     * it goes out directly. Lists only: the catalog is blocked, the rest stays direct as configured.
     */
    private fun block(scope: AppProxyScope) {
        val listener = try {
            ServerSocket().apply {
                reuseAddress = false
                bind(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0), 16)
            }
        } catch (_: IOException) {
            null
        }
        val route = if (listener == null) {
            AppProxyRoute.FAIL_CLOSED
        } else {
            failureListener = listener
            thread(name = "laya-wireguard-blocked", isDaemon = true) {
                val reply = "HTTP/1.1 503 Service Unavailable\r\nConnection: close\r\nContent-Length: 0\r\n\r\n"
                    .toByteArray(StandardCharsets.US_ASCII)
                while (!listener.isClosed) {
                    val socket = try { listener.accept() } catch (_: IOException) { break }
                    runCatching { socket.use { it.soTimeout = 5000; it.getOutputStream().write(reply) } }
                }
            }
            AppProxyRoute(AppProxyKind.HTTP, LOCAL, listener.localPort)
        }
        runCatching { Http.configureAtStartup(route, scope = scope) }
        if (scope == AppProxyScope.LISTS_ONLY) return
        val dead = Proxy(Proxy.Type.HTTP, InetSocketAddress(LOCAL, route.port))
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> =
                if (uri?.host?.let(::isLoopback) == true) listOf(Proxy.NO_PROXY) else listOf(dead)
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        })
    }

    // ---- Connection test -------------------------------------------------------------------

    data class TestResult(val ip: String?, val country: String?, val millis: Long, val handshakeAge: Long?)

    /**
     * Starts the engine if this process has none (it only listens on loopback; nothing uses it
     * unless WireGuard was on at launch) and fetches Cloudflare's trace through it, which names the
     * exit address and country. Blocking: call off the UI thread.
     */
    fun test(): Result<TestResult> = runCatching {
        val s = ensureEngine()
        val token = okhttp3.Credentials.basic(USER, s.password)
        val client = okhttp3.OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(LOCAL, s.port)))
            .proxyAuthenticator { _, response ->
                if (response.request.header("Proxy-Authorization") == token) null
                else response.request.newBuilder().header("Proxy-Authorization", token).build()
            }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
        val started = System.nanoTime()
        val body = try {
            client.newCall(okhttp3.Request.Builder().url(TRACE_URL).get().build()).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                response.body.string()
            }
        } catch (t: Throwable) {
            // 502 from the engine means the tunnel itself carries nothing; say whether the peer
            // ever answered, which separates a dead key/server from everything else.
            val hint = when (handshakeAgeSeconds()) {
                null -> ""
                -1L -> " · no WireGuard handshake: the key is rejected or in use elsewhere, or the server is unreachable"
                else -> " · handshake OK, but the server would not carry traffic"
            }
            throw IOException((t.message ?: t.javaClass.simpleName).take(120) + hint, t)
        }
        val millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        val values = body.lineSequence().mapNotNull { line ->
            line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
        }.toMap()
        TestResult(values["ip"], values["loc"], millis, handshakeAgeSeconds())
    }

    // ---- Relaunch --------------------------------------------------------------------------

    /** The .app this process runs from, if it is a bundle. */
    private fun appBundle(): Path? {
        val command = ProcessHandle.current().info().command().orElse(null) ?: return null
        var path: Path? = Path.of(command)
        while (path != null) {
            if (path.fileName?.toString()?.endsWith(".app") == true) return path
            path = path.parent
        }
        return null
    }

    val canRelaunch: Boolean get() = DesktopPlatform.isMac && appBundle() != null

    /** Opens a fresh copy once this one is gone, then runs [quit]. */
    fun relaunch(quit: () -> Unit) {
        val bundle = appBundle() ?: return quit()
        val pid = ProcessHandle.current().pid()
        runCatching {
            ProcessBuilder(
                "/bin/sh", "-c",
                "while kill -0 $pid 2>/dev/null; do sleep 0.3; done; /usr/bin/open -n \"\$0\"",
                bundle.toString(),
            ).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        }
        quit()
    }

    // ---- JSON helpers (flat fields only) ----------------------------------------------------

    private fun take(lib: Engine, pointer: Pointer?): String {
        pointer ?: return ""
        return try {
            pointer.getString(0, "UTF-8")
        } finally {
            lib.YTMUWGFree(pointer)
        }
    }

    private fun field(json: String, name: String): String? =
        Regex("\"" + Regex.escape(name) + "\":\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)?.groupValues?.get(1)
            ?.replace("\\\"", "\"")?.replace("\\\\", "\\")
}

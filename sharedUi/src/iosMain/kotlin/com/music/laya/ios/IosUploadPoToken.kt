package com.music.laya.ios

import com.music.laya.data.MonotonicClock
import com.music.laya.data.innertube.potoken.PO_TOKEN_HTML
import com.music.laya.data.innertube.potoken.PoTokenException
import com.music.laya.data.innertube.potoken.PoTokenGenerator
import com.music.laya.data.innertube.potoken.PoTokenMinter
import com.music.laya.data.innertube.potoken.parseChallengeData
import com.music.laya.data.innertube.potoken.parseIntegrityTokenData
import com.music.laya.data.innertube.potoken.stringToU8
import com.music.laya.data.innertube.potoken.u8ToBase64
import com.music.laya.platform.ktorClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.WebKit.WKContentWorld
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.NSObject
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val ORIGIN = "https://www.youtube.com"
private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
private const val PUBLIC_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.3"

private val http by lazy { ktorClient { followRedirects = false } }
private val mainScope = MainScope()

internal val iosUploadTokenProvider = PoTokenGenerator(createMinter = { IosUploadMinter.create() }).asTokenProvider()

/** Runs the existing BotGuard page in an isolated WebKit view, without the library's cookies. */
@OptIn(ExperimentalForeignApi::class)
private class IosUploadMinter private constructor() : PoTokenMinter {
    @Volatile private var expiresAt = 0L
    @Volatile override var isDead = false
        private set
    override val isExpired get() = MonotonicClock.nowMs() >= expiresAt

    private val view = WKWebView(CGRectMake(0.0, 0.0, 1.0, 1.0), WKWebViewConfiguration().apply {
        websiteDataStore = WKWebsiteDataStore.nonPersistentDataStore()
    }).apply {
        customUserAgent = USER_AGENT
        alpha = 0.01
        userInteractionEnabled = false
    }

    private val ready = CompletableDeferred<Unit>()
    private val navigation = object : NSObject(), WKNavigationDelegateProtocol {
        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
            ready.complete(Unit)
        }

        @ObjCSignatureOverride
        override fun webView(webView: WKWebView, didFailProvisionalNavigation: WKNavigation?, withError: NSError) {
            ready.completeExceptionally(PoTokenException("Upload token page failed to load"))
        }

        override fun webViewWebContentProcessDidTerminate(webView: WKWebView) {
            isDead = true
            ready.completeExceptionally(PoTokenException("Upload token page closed"))
        }
    }

    private suspend fun setup() {
        view.navigationDelegate = navigation
        UIApplication.sharedApplication.keyWindow?.addSubview(view)
        view.loadHTMLString(PO_TOKEN_HTML, baseURL = NSURL.URLWithString(ORIGIN))
        val challenge = parseChallengeData(request("Create"))
        ready.await()
        val response = script(
            """const result = await runBotGuard($challenge);
                window.layaUploadSignals = result.webPoSignalOutput;
                return result.botguardResponse;
            """.trimIndent(),
        )
        val (integrityToken, lifetimeSeconds) = parseIntegrityTokenData(request("GenerateIT", response))
        script("await createPoTokenMinter(window.layaUploadSignals, $integrityToken); return 'ready';")
        expiresAt = MonotonicClock.nowMs() + (lifetimeSeconds - 600).coerceAtLeast(0) * 1_000
    }

    override suspend fun generatePoToken(identifier: String): String = withContext(Dispatchers.Main) {
        if (isDead) throw PoTokenException("Upload token page closed")
        u8ToBase64(script("return (await obtainPoToken(${stringToU8(identifier)})).join(',');"))
    }

    private suspend fun script(body: String): String = suspendCancellableCoroutine { continuation ->
        view.callAsyncJavaScript(body, arguments = emptyMap<Any?, Any>(), inFrame = null, inContentWorld = WKContentWorld.pageWorld) { result, error ->
            if (error != null || result !is String) {
                continuation.resumeWithException(PoTokenException("Upload token script failed (WebKit ${error?.code ?: 0})"))
            } else {
                continuation.resume(result)
            }
        }
    }

    override fun close() {
        isDead = true
        mainScope.launch { dispose() }
    }

    private fun dispose() {
        view.navigationDelegate = null
        view.stopLoading()
        view.removeFromSuperview()
    }

    companion object {
        suspend fun create(): IosUploadMinter = withContext(Dispatchers.Main) {
            val minter = IosUploadMinter()
            try {
                minter.setup()
                minter
            } catch (failure: Throwable) {
                minter.dispose()
                throw failure
            }
        }

        private suspend fun request(operation: String, vararg values: String): String {
            val body = JsonArray((listOf(REQUEST_KEY) + values).map(::JsonPrimitive)).toString()
            val response = http.post("$ORIGIN/api/jnn/v1/$operation") {
                header("User-Agent", USER_AGENT)
                header("Accept", "application/json")
                header("Content-Type", "application/json+protobuf")
                header("x-goog-api-key", PUBLIC_API_KEY)
                header("x-user-agent", "grpc-web-javascript/0.1")
                setBody(body)
            }
            if (response.status != HttpStatusCode.OK) {
                throw PoTokenException("Upload token $operation failed (HTTP ${response.status.value})")
            }
            return response.bodyAsText()
        }
    }
}

package com.datapeek.worker

import android.content.Context
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.net.toUri
import com.datapeek.data.provider.freet.FreetHtmlUsageParser
import com.datapeek.data.provider.freet.FreetUsageParser
import com.datapeek.ui.FreetUsageApiProbeResult
import com.datapeek.ui.FreetUsageRefreshFailureReason
import com.datapeek.ui.FreetUsageRefreshTarget
import com.datapeek.ui.PocStatus
import com.datapeek.ui.UsageApiResponseStatus
import com.datapeek.ui.applyFreetUsageSettings
import com.datapeek.ui.bodyScript
import com.datapeek.ui.freetUsageHttpErrorProbe
import com.datapeek.ui.inspectFreetUsageCallback
import com.datapeek.ui.shouldFallbackToHtml
import com.datapeek.ui.url
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val PAGE_TIMEOUT_MILLIS = 30_000L

/**
 * Reads the usage page without an Activity. The WebView shares the app's cookie store with the
 * login WebView, so the session never has to be copied into another HTTP client.
 */
internal class FreetHeadlessUsageClient(private val context: Context) {
    private val jsonParser = FreetUsageParser()
    private val htmlParser = FreetHtmlUsageParser()

    suspend fun fetch(): FreetUsageApiProbeResult {
        val apiResult = load(FreetUsageRefreshTarget.JSON_API)
        return if (apiResult.shouldFallbackToHtml()) load(FreetUsageRefreshTarget.HTML) else apiResult
    }

    private suspend fun load(target: FreetUsageRefreshTarget): FreetUsageApiProbeResult =
        withContext(Dispatchers.Main) {
            val webView = runCatching {
                CookieManager.getInstance().setAcceptCookie(true)
                WebView(context)
            }.getOrElse {
                return@withContext failure(
                    UsageApiResponseStatus.API_REQUEST_FAILED,
                    FreetUsageRefreshFailureReason.API_WEBVIEW_CREATE_FAILED,
                )
            }
            val result = CompletableDeferred<FreetUsageApiProbeResult>()
            try {
                webView.applyFreetUsageSettings()
                webView.webViewClient = usageClient(target, result)
                webView.loadUrl(target.url)
                withTimeoutOrNull(PAGE_TIMEOUT_MILLIS) { result.await() } ?: failure(
                    UsageApiResponseStatus.API_TIMEOUT,
                    FreetUsageRefreshFailureReason.API_NAVIGATION_TIMEOUT,
                )
            } finally {
                webView.stopLoading()
                webView.destroy()
            }
        }

    private fun usageClient(
        target: FreetUsageRefreshTarget,
        result: CompletableDeferred<FreetUsageApiProbeResult>,
    ) = object : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String) {
            if (result.isCompleted) return
            val uri = url.toUri()
            if (uri.host.equals("www.freet.co.kr", ignoreCase = true) && uri.path == "/login") {
                result.complete(
                    FreetUsageApiProbeResult(
                        response = UsageApiResponseStatus.AUTH_ERROR,
                        parserStatus = PocStatus.FAIL,
                    ),
                )
                return
            }
            view.evaluateJavascript(target.bodyScript) { encodedBody ->
                if (!result.isCompleted) {
                    result.complete(inspectFreetUsageCallback(encodedBody, target, jsonParser, htmlParser))
                }
            }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) {
                result.complete(
                    failure(
                        UsageApiResponseStatus.API_REQUEST_FAILED,
                        FreetUsageRefreshFailureReason.API_NAVIGATION_FAILED,
                    ),
                )
            }
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse,
        ) {
            if (request.isForMainFrame) result.complete(freetUsageHttpErrorProbe(errorResponse.statusCode))
        }

        // Returning false would let the system kill the whole app process.
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            result.complete(
                failure(
                    UsageApiResponseStatus.API_REQUEST_FAILED,
                    FreetUsageRefreshFailureReason.API_REQUEST_FAILED,
                ),
            )
            return true
        }
    }

    private fun failure(response: UsageApiResponseStatus, reason: FreetUsageRefreshFailureReason) =
        FreetUsageApiProbeResult(
            response = response,
            parserStatus = PocStatus.NOT_TESTED,
            failureReason = reason,
        )
}

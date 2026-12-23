package com.datapeek.ui

import android.annotation.SuppressLint
import android.webkit.WebSettings
import android.webkit.WebView
import com.datapeek.data.provider.freet.FreetHtmlUsageParser
import com.datapeek.data.provider.freet.FreetSktProvider
import com.datapeek.data.provider.freet.FreetUsageParser

internal val FreetUsageRefreshTarget.url: String
    get() = when (this) {
        FreetUsageRefreshTarget.JSON_API -> FreetSktProvider.USAGE_API_URL
        FreetUsageRefreshTarget.HTML -> FreetSktProvider.USAGE_URL
    }

internal val FreetUsageRefreshTarget.bodyScript: String
    get() = when (this) {
        FreetUsageRefreshTarget.JSON_API -> "document.body && document.body.innerText || ''"
        FreetUsageRefreshTarget.HTML -> "document.documentElement && document.documentElement.outerHTML || ''"
    }

@SuppressLint("SetJavaScriptEnabled")
internal fun WebView.applyFreetUsageSettings() {
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    settings.useWideViewPort = true
    settings.loadWithOverviewMode = false
    settings.builtInZoomControls = false
    settings.displayZoomControls = false
}

/** Interprets the [bodyScript] callback of a usage page that finished loading. */
internal fun inspectFreetUsageCallback(
    encodedBody: String?,
    target: FreetUsageRefreshTarget,
    jsonParser: FreetUsageParser,
    htmlParser: FreetHtmlUsageParser,
): FreetUsageApiProbeResult {
    val decoded = decodeEvaluateJavascriptString(encodedBody)
    val body = decoded.body ?: return FreetUsageApiProbeResult(
        response = UsageApiResponseStatus.API_BODY_READ_FAILED,
        parserStatus = PocStatus.FAIL,
        bodyDiagnostics = decoded.diagnostics,
    )
    val result = when (target) {
        FreetUsageRefreshTarget.JSON_API -> inspectFreetUsageApiBody(body, jsonParser)
        FreetUsageRefreshTarget.HTML -> inspectFreetUsageHtmlBody(body, htmlParser)
    }
    return result.copy(bodyDiagnostics = decoded.diagnostics)
}

internal fun freetUsageHttpErrorProbe(status: Int) = FreetUsageApiProbeResult(
    response = when (status) {
        401 -> UsageApiResponseStatus.HTTP_401
        403 -> UsageApiResponseStatus.HTTP_403
        else -> UsageApiResponseStatus.OTHER_ERROR
    },
    parserStatus = if (status == 401 || status == 403) PocStatus.FAIL else PocStatus.NOT_TESTED,
    httpStatus = status,
    failureReason = when (status) {
        401 -> FreetUsageRefreshFailureReason.API_HTTP_401
        403 -> FreetUsageRefreshFailureReason.API_HTTP_403
        else -> FreetUsageRefreshFailureReason.API_HTTP_ERROR
    },
)

/** Only an unusable API response is worth a second request; login and host failures would fail again. */
internal fun FreetUsageApiProbeResult.shouldFallbackToHtml(): Boolean =
    !isSuccessfulUsage() &&
        toUsageErrorOrNull()?.requiresLogin() != true &&
        failureReason !in setOf(
            FreetUsageRefreshFailureReason.REFRESH_HOST_UNAVAILABLE,
            FreetUsageRefreshFailureReason.API_WEBVIEW_CREATE_FAILED,
            FreetUsageRefreshFailureReason.API_WEBVIEW_ATTACH_FAILED,
            FreetUsageRefreshFailureReason.API_NAVIGATION_TIMEOUT,
            FreetUsageRefreshFailureReason.REFRESH_SUPERSEDED,
        )

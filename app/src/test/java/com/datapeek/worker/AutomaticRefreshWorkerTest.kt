package com.datapeek.worker

import com.datapeek.data.model.Carrier
import com.datapeek.data.model.UsageError
import com.datapeek.data.model.UsageSnapshot
import com.datapeek.data.model.UsageSource
import com.datapeek.domain.UsageLedger
import com.datapeek.ui.FreetUsageApiProbeResult
import com.datapeek.ui.FreetUsageRefreshFailureReason
import com.datapeek.ui.HomeUiState
import com.datapeek.ui.PocStatus
import com.datapeek.ui.SessionStatus
import com.datapeek.ui.UsageApiResponseStatus
import com.datapeek.ui.freetUsageHttpErrorProbe
import com.datapeek.ui.shouldFallbackToHtml
import com.datapeek.ui.withTrackedUsage
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticRefreshWorkerTest {
    private val snapshot = UsageSnapshot(
        carrier = Carrier.FREET_SKT,
        remainingBytes = 10L,
        fetchedAt = Instant.parse("2026-09-04T10:00:00Z"),
        source = UsageSource.CARRIER_SERVER,
    )

    @Test
    fun successfulBackgroundFetchDeliversTheSnapshot() {
        val outcome = FreetUsageApiProbeResult(
            response = UsageApiResponseStatus.HTTP_200,
            parserStatus = PocStatus.SUCCESS,
            snapshot = snapshot,
        ).toBackgroundRefreshOutcome()

        assertEquals(snapshot, outcome.snapshot)
        assertNull(outcome.error)
        assertEquals("SUCCESS", outcome.result)
    }

    @Test
    fun expiredSessionIsReportedWithoutTryingHtml() {
        val probe = freetUsageHttpErrorProbe(401)
        val outcome = probe.toBackgroundRefreshOutcome()

        assertFalse(probe.shouldFallbackToHtml())
        assertNull(outcome.snapshot)
        assertEquals(UsageError.SessionExpired, outcome.error)
        assertEquals("FAILED_API_HTTP_401", outcome.result)
    }

    @Test
    fun serverErrorFallsBackToHtmlButTimeoutDoesNot() {
        assertTrue(freetUsageHttpErrorProbe(500).shouldFallbackToHtml())
        assertFalse(
            FreetUsageApiProbeResult(
                response = UsageApiResponseStatus.API_TIMEOUT,
                parserStatus = PocStatus.NOT_TESTED,
                failureReason = FreetUsageRefreshFailureReason.API_NAVIGATION_TIMEOUT,
            ).shouldFallbackToHtml(),
        )
    }

    @Test
    fun newerBackgroundSnapshotClearsAnExpiredSession() {
        val expired = HomeUiState(
            snapshot = snapshot,
            sessionStatus = SessionStatus.SESSION_EXPIRED,
            errorMessage = "로그인이 만료되었습니다.",
        )

        val unchanged = expired.withTrackedUsage(snapshot, UsageLedger())
        val refreshed = expired.withTrackedUsage(
            snapshot.copy(fetchedAt = snapshot.fetchedAt.plusSeconds(60)),
            UsageLedger(),
        )

        assertEquals(SessionStatus.SESSION_EXPIRED, unchanged.sessionStatus)
        assertEquals(SessionStatus.AUTHENTICATED, refreshed.sessionStatus)
        assertNull(refreshed.errorMessage)
    }

    @Test
    fun periodicWorkUsesThePlatformMinimumInterval() {
        assertFalse(isPeriodicRefreshIntervalSupported(14L))
        assertTrue(isPeriodicRefreshIntervalSupported(15L))
        assertTrue(isPeriodicRefreshIntervalSupported(60L))
    }
}

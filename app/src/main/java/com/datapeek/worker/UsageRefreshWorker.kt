package com.datapeek.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Constraints
import androidx.work.WorkerParameters
import com.datapeek.DataPeekApplication
import com.datapeek.data.model.UsageError
import com.datapeek.data.model.UsageSnapshot
import com.datapeek.ui.FreetUsageApiProbeResult
import com.datapeek.ui.isSuccessfulUsage
import com.datapeek.ui.toRefreshFailureReason
import com.datapeek.ui.toUsageErrorOrNull
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

private const val MIN_PERIODIC_MINUTES = 15L

class UsageRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repository = (applicationContext as DataPeekApplication).repository
        if (!repository.canRefreshInBackground()) return Result.success()

        val attemptedAt = Instant.now()
        val outcome = FreetHeadlessUsageClient(applicationContext).fetch().toBackgroundRefreshOutcome()
        // The user may have logged out or switched to test data while the page was loading.
        if (!repository.canRefreshInBackground()) return Result.success()

        if (outcome.snapshot != null) {
            repository.markAuthenticated()
            repository.saveSnapshot(outcome.snapshot)
        } else {
            // The open app may have refreshed successfully in the meantime; this failure is then outdated.
            if (repository.snapshot.first()?.fetchedAt?.isAfter(attemptedAt) == true) return Result.success()
            repository.recordError(outcome.error ?: UsageError.ApiRequestFailed)
        }
        repository.recordBackgroundAttempt(attemptedAt, outcome.result, refreshDue = outcome.snapshot == null)
        repository.requestWidgetUpdate()
        return Result.success()
    }
}

internal data class BackgroundRefreshOutcome(
    val snapshot: UsageSnapshot?,
    val error: UsageError?,
    val result: String,
)

internal fun FreetUsageApiProbeResult.toBackgroundRefreshOutcome() = BackgroundRefreshOutcome(
    snapshot = snapshot.takeIf { isSuccessfulUsage() },
    error = toUsageErrorOrNull(),
    result = if (isSuccessfulUsage()) "SUCCESS" else "FAILED_${toRefreshFailureReason().name}",
)

object UsageRefreshScheduler {
    private const val PERIODIC_WORK_NAME = "usage_periodic_refresh"

    /**
     * WorkManager itself starts the process to run a refresh, so process startup must leave the
     * existing schedule untouched; replacing it there would cancel the refresh that is starting.
     */
    suspend fun ensureScheduled(context: Context) = configure(context, ExistingPeriodicWorkPolicy.KEEP)

    suspend fun applySettings(context: Context) = configure(context, ExistingPeriodicWorkPolicy.UPDATE)

    private suspend fun configure(context: Context, policy: ExistingPeriodicWorkPolicy) {
        val repository = (context.applicationContext as DataPeekApplication).repository
        val minutes = repository.autoRefreshMinutes()
        val manager = WorkManager.getInstance(context)
        if (!repository.autoRefreshEnabled() || !isPeriodicRefreshIntervalSupported(minutes)) {
            manager.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<UsageRefreshWorker>(minutes, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        manager.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, policy, request)
    }
}

internal fun isPeriodicRefreshIntervalSupported(minutes: Long): Boolean = minutes >= MIN_PERIODIC_MINUTES

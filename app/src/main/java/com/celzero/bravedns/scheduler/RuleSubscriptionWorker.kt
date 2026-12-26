/*
 * Copyright 2026 RethinkDNS and its authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.celzero.bravedns.scheduler

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.celzero.bravedns.service.RuleSubscriptionManager
import com.celzero.bravedns.util.Logger
import com.celzero.bravedns.util.Logger.LOG_TAG_SCHEDULER
import java.util.concurrent.TimeUnit

/**
 * Periodically refreshes user-configured remote rule lists ("subscriptions"), validating
 * each download before it replaces the rules previously imported from that URL.
 */
class RuleSubscriptionWorker(context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    companion object {
        private const val TAG = "RuleSubscriptionWorker"

        const val WORK_NAME = "RuleSubscriptionWorker"
        private const val WORK_NAME_ONCE = "RuleSubscriptionWorkerOnce"

        /** Default refresh cadence. */
        const val INTERVAL_HOURS = 12L

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request =
                PeriodicWorkRequestBuilder<RuleSubscriptionWorker>(
                        INTERVAL_HOURS,
                        TimeUnit.HOURS
                    )
                    .setConstraints(constraints)
                    .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        15,
                        TimeUnit.MINUTES
                    )
                    .addTag(WORK_NAME)
                    .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
            Logger.i(
                LOG_TAG_SCHEDULER,
                "$TAG; scheduled every ${INTERVAL_HOURS}h (KEEP)"
            )
        }

        /** One-off refresh, e.g. right after the user adds a URL or taps "refresh now". */
        fun refreshNow(context: Context) {
            val request =
                OneTimeWorkRequestBuilder<RuleSubscriptionWorker>()
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build()
                    )
                    .addTag(WORK_NAME_ONCE)
                    .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME_ONCE,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }

    override suspend fun doWork(): Result {
        return try {
            val results = RuleSubscriptionManager.refreshAll(applicationContext)
            val ok = results.count { it.ok }
            Logger.i(
                LOG_TAG_SCHEDULER,
                "$TAG; refresh done, ok=$ok/${results.size}"
            )
            Result.success()
        } catch (e: Exception) {
            Logger.e(LOG_TAG_SCHEDULER, "$TAG; refresh error: ${e.message}", e)
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}

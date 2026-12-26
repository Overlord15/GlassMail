package com.glassmail

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** The single path for every refresh, so foreground and background never download the same mail twice. */
data class Progress(val label: String, val done: Int, val total: Int, val big: Boolean)

object Sync {
    private val lock = Mutex()
    /** Visible to the screen no matter whether the app or the background job is syncing. */
    val progress = MutableStateFlow<Progress?>(null)

    suspend fun run(context: Context, a: MailAccount) = lock.withLock {
        withContext(Dispatchers.IO) {
            val vault = Vault(context)
            val saved = vault.accounts().firstOrNull { it.email == a.email } ?: return@withContext
            try {
                progress.value = Progress("Signing in", 0, 0, false)
                var big = false // counts are only worth showing for a large backlog
                Net.sync(saved, OAuth.secret(vault, saved), MailDb.get(context), { isActive }) { label, done, total ->
                    if (total - done > 100) big = true
                    progress.value = Progress(label, done, total, big)
                }
                ensureActive()
            } finally {
                progress.value = null
            }
        }
    }

    fun schedule(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES) // Android's minimum
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("mail-sync", ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        var failed = false
        for (account in Vault(applicationContext).accounts()) {
            try {
                Sync.run(applicationContext, account)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
        return if (failed) Result.retry() else Result.success()
    }
}
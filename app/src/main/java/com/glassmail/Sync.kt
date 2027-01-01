package com.glassmail

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Poll is the silent 30 second check, Foreground is launch or resume, Full reconciles the whole mailbox. */
enum class Trigger { Poll, Foreground, Manual, Full }
data class Progress(val account: String, val label: String, val done: Int, val total: Int, val big: Boolean)

/** The single path for every refresh, so the same mail is never downloaded twice. */
object Sync {
    private const val BACKLOG = 50
    private const val FULL_EVERY = 15 * 60_000L
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val reconciled = ConcurrentHashMap<String, Long>()
    val progress = MutableStateFlow<Progress?>(null)

    private fun lock(email: String) = locks.computeIfAbsent(email) { Mutex() }

    suspend fun run(context: Context, a: MailAccount, trigger: Trigger = Trigger.Full, view: Folder = Folder.Inbox) {
        val lock = lock(a.email)
        // a poll never queues behind another sync; everything else waits for it and then checks again
        if (trigger == Trigger.Poll) { if (!lock.tryLock()) return } else lock.lock()
        try {
            withContext(Dispatchers.IO) {
                val vault = Vault(context)
                val saved = vault.accounts().firstOrNull { it.email == a.email } ?: return@withContext
                val db = MailDb.get(context)
                var big = false
                val report: (String, Int, Int) -> Unit = { label, done, total ->
                    if (total - done > BACKLOG) big = true
                    if (trigger != Trigger.Poll || big) progress.value = Progress(a.email, label, done, total, big)
                }
                val secret = { OAuth.secret(vault, saved) }
                val quick = trigger != Trigger.Full && Net.quick(saved, secret, db, view, trigger, { isActive }, report)
                val due = System.currentTimeMillis() - (reconciled[a.email] ?: 0L) > FULL_EVERY
                if (trigger == Trigger.Full || (!quick && trigger != Trigger.Poll) || (trigger == Trigger.Foreground && due)) {
                    Net.sync(saved, secret(), db, { isActive }, report)
                    ensureActive()
                    reconciled[a.email] = System.currentTimeMillis()
                }
            }
        } finally {
            progress.update { if (it?.account == a.email) null else it }
            lock.unlock()
        }
    }

    /** Drops the connection kept open for polling. */
    suspend fun pause(email: String) = lock(email).withLock { withContext(Dispatchers.IO) { Net.disconnect(email) } }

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
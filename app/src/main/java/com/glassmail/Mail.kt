package com.glassmail

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.text.Html
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Folder(val label: String, val icon: String, val color: Long) {
    Inbox("Inbox", "tray", 0xFF0A7AFF), Starred("Starred", "star", 0xFFFFB300), Snoozed("Snoozed", "clock", 0xFFFF9500),
    Important("Important", "important", 0xFFE6A700), Sent("Sent", "sent", 0xFF30B0C7), Scheduled("Scheduled", "calendar", 0xFF5856D6),
    Drafts("Drafts", "doc", 0xFF8E8E93), Archive("All Mail", "archive", 0xFF34C759), Spam("Spam", "spam", 0xFFFF6B22),
    Trash("Trash", "trash", 0xFFFF3B30),
}
enum class Category(val icon: String, val color: Long) {
    All("tray", 0xFF5E5CE6), Primary("user", 0xFF0A7AFF), Transactions("receipt", 0xFF248A3D), Updates("updates", 0xFFC76A00),
    Promotions("promo", 0xFF00838F), Social("social", 0xFF8944AB), Forums("forums", 0xFFD63864), Spam("spam", 0xFFFF6B22),
}

data class Mail(
    val id: Int, val from: String, val subject: String, val body: String, val time: String,
    val avatar: Long = 0xFF7C83B8, val to: String = "me", val unread: Boolean = false,
    val starred: Boolean = false, val folder: Folder = Folder.Inbox, val category: Category = Category.Primary,
    val important: Boolean = false, val address: String = "", val date: Long = 0,
) {
    /** Body without markup, for previews, search and forwarding. Computed once per message. */
    val text: String by lazy { plainText(body) }

    fun isIn(f: Folder) = when (f) {
        Folder.Starred -> starred && folder != Folder.Trash && folder != Folder.Spam
        Folder.Important -> important && folder != Folder.Trash && folder != Folder.Spam
        else -> folder == f
    }
}

private val htmlTag = Regex("<(!doctype|html|head|body|div|p|br|table|span|a|img|h[1-6]|ul|ol|b|i|strong|em|center|font)\\b[^>]*>", RegexOption.IGNORE_CASE)
private val hidden = Regex("<(style|script|head)\\b.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

fun isHtml(body: String) = htmlTag.containsMatchIn(body)

fun plainText(body: String): String =
    if (!isHtml(body)) body
    else Html.fromHtml(body.replace(hidden, ""), Html.FROM_HTML_MODE_COMPACT).toString().replace("\uFFFC", "").trim()

interface MailRepository {
    val mail: StateFlow<List<Mail>>
    fun update(id: Int, change: (Mail) -> Mail) = updateAll(setOf(id), change)
    fun updateAll(ids: Set<Int>, change: (Mail) -> Mail)
    fun saveDraft(id: Int?, to: String, subject: String, body: String)
}

/** The list in memory mirrors the encrypted database; every change is written back to it. */
class LocalRepository(private val db: MailDb) : MailRepository {
    private val state = MutableStateFlow(emptyList<Mail>())
    override val mail = state.asStateFlow()
    private val writer = Executors.newSingleThreadExecutor()
    @Volatile var email: String? = null
        private set

    fun open(account: String?) {
        email = account
        // the last view shows at once; the full list replaces it a moment later
        state.value = account?.let { runCatching { db.snapshot(it) }.getOrNull() }.orEmpty()
    }

    fun load() {
        val account = email ?: return
        val saved = db.list(account)
        if (email != account) return
        state.value = saved
        db.saveSnapshot(account, saved)
    }

    fun add(account: String, batch: List<Mail>) {
        if (email != account) return
        state.update { list -> (list + batch).associateBy { it.id }.values.sortedByDescending { it.date } }
    }

    override fun updateAll(ids: Set<Int>, change: (Mail) -> Mail) {
        val account = email ?: return
        val changed = mutableListOf<Mail>()
        state.update { list ->
            changed.clear()
            list.map { if (it.id in ids) change(it).also(changed::add) else it }
        }
        writer.execute {
            changed.forEach { db.update(account, it) }
            db.saveSnapshot(account, state.value.takeIf { email == account } ?: return@execute)
        }
    }

    override fun saveDraft(id: Int?, to: String, subject: String, body: String) {
        val account = email ?: return
        val now = System.currentTimeMillis()
        val old = state.value.firstOrNull { it.id == id }
        // drafts use negative keys so server sync never touches them
        val draft = Mail(old?.id?.takeIf { it < 0 } ?: -(now % Int.MAX_VALUE).toInt(), "Draft", subject, body, timeLabel(now), to = to, folder = Folder.Drafts, date = now)
        state.update { list -> listOf(draft.copy(body = plainText(body).take(300))) + list.filter { it.id != draft.id } }
        writer.execute { db.save(account, -kotlin.math.abs(draft.id).toLong(), draft) }
    }
}

class MailViewModel(app: Application) : AndroidViewModel(app) {
    private val db = MailDb.get(app)
    private val repo = LocalRepository(db)
    private val vault = Vault(app)
    val mail = repo.mail
    val accounts = MutableStateFlow(vault.accounts())
    val current = MutableStateFlow(accounts.value.firstOrNull { it.email == vault.get("active") } ?: accounts.value.firstOrNull())
    val status = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val added = MutableStateFlow(0)
    private var loading: Job? = null
    private var seen = -1
    private var lastSync = 0L
    private val network = app.getSystemService(ConnectivityManager::class.java)
    private val online = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) { viewModelScope.launch { refresh() } }
    }

    init {
        repo.open(current.value?.email)
        network.registerDefaultNetworkCallback(online)
        refresh()
        viewModelScope.launch { // show newly saved mail while a sync is running
            while (true) {
                delay(1500)
                reload()
            }
        }
    }

    private suspend fun reload() {
        val version = db.version.get()
        if (version == seen) return
        seen = version
        runCatching { withContext(Dispatchers.IO) { repo.load() } }
    }

    override fun onCleared() = network.unregisterNetworkCallback(online)

    /** Call when the app opens or returns to foreground so background schedule is active and mail refreshes immediately. */
    fun syncOnForeground() {
        Sync.schedule(getApplication())
        refresh()
    }

    /** True while a pull or menu refresh is running. */
    val pulling = MutableStateFlow(false)

    fun refresh(trigger: Trigger = Trigger.Foreground, view: Folder = Folder.Inbox) {
        val a = current.value ?: return
        val manual = trigger == Trigger.Manual
        val running = loading?.takeIf { it.isActive }
        if (running != null && (!manual || pulling.value)) return
        if (manual) pulling.value = true
        loading = viewModelScope.launch {
            try {
                running?.join() // never two syncs at once
                reload() // saved mail appears first, with or without a connection
                Sync.run(getApplication(), a, trigger, view)
                reload()
                lastSync = System.currentTimeMillis()
                status.value = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (trigger != Trigger.Poll) status.value = "Offline. Showing saved mail" + if (lastSync > 0) ", last synced ${timeLabel(lastSync)}." else "."
            } catch (e: Exception) {
                if (trigger != Trigger.Poll) status.value = "Couldn't sync: ${e.message}"
            } finally {
                if (manual) pulling.value = false
            }
        }
    }

    fun pause(email: String?) {
        if (email == null) return
        viewModelScope.launch { Sync.pause(email) }
    }

    suspend fun body(id: Int): String = withContext(Dispatchers.IO) {
        val email = repo.email
        val preview = mail.value.firstOrNull { it.id == id }?.body.orEmpty()
        if (email == null) return@withContext preview
        try {
            db.body(email, id) ?: run {
                // not downloaded yet: fetch just this one now
                val a = current.value ?: return@run preview
                val uid = db.uidOf(email, id) ?: return@run preview
                Net.one(a, OAuth.secret(vault, a), uid)?.also { db.saveBody(email, uid, it) } ?: preview
            }
        } catch (e: Exception) {
            preview.ifEmpty { "Couldn't load this message: ${e.message}" }
        }
    }

    suspend fun searchBodies(query: String): Set<Int> = withContext(Dispatchers.IO) { repo.email?.let { db.search(it, query) }.orEmpty() }

    private fun work(block: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        status.value = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status.value = e.message ?: "Something went wrong."
            } finally {
                busy.value = false
            }
        }
    }

    fun discover(email: String, found: (Servers) -> Unit) = work {
        val discovered = withContext(Dispatchers.IO) { Net.discover(email) }
        found(discovered)
    }

    private fun account(email: String, secret: String, s: Servers) =
        MailAccount(email, s.username, "password", secret, s.protocol, s.inHost, s.inPort, s.inSsl, s.outHost, s.outPort, s.outSsl)

    fun passwordSignIn(email: String, password: String, s: Servers) = work {
        val a = account(email, password, s)
        withContext(Dispatchers.IO) { Net.verify(a, password) }
        add(a)
    }

    fun browserSignIn(context: Context, provider: String, email: String, s: Servers) {
        val imap = if (s.protocol == "imap") s else s.copy(protocol = "imap", inHost = s.inHost.replaceFirst(Regex("^pop3?\\."), "imap."), inPort = 993, inSsl = true)
        OAuth.start(context, vault, provider, account(email, "", imap))
    }

    fun handleRedirect(uri: Uri) = work {
        val (a, token) = withContext(Dispatchers.IO) { OAuth.finish(vault, uri) } ?: return@work
        withContext(Dispatchers.IO) { Net.verify(a, token) }
        add(a)
    }

    private fun add(a: MailAccount) {
        accounts.value = accounts.value.filter { it.email != a.email } + a
        vault.save(accounts.value)
        added.value++
        switchTo(a)
    }

    fun switchTo(a: MailAccount?) {
        loading?.cancel()
        loading = null
        status.value = null
        current.value = a?.let { wanted -> accounts.value.firstOrNull { it.email == wanted.email } }
        repo.open(current.value?.email)
        seen = -1
        lastSync = 0
        vault.put("active", a?.email)
        refresh()
    }

    fun signOut() {
        val gone = current.value ?: return
        loading?.cancel()
        accounts.value = vault.accounts().filter { it.email != gone.email }
        vault.save(accounts.value)
        viewModelScope.launch(Dispatchers.IO) {
            db.clear(gone.email)
            runCatching { OAuth.revoke(gone) }
        }
        switchTo(accounts.value.firstOrNull())
    }

    fun send(to: String, subject: String, body: String, sent: () -> Unit) {
        val a = current.value ?: return
        work {
            withContext(Dispatchers.IO) { Net.send(a, OAuth.secret(vault, a), to, subject, body) }
            sent()
        }
    }

    fun read(id: Int) = repo.update(id) { it.copy(unread = false) }
    fun readAll(ids: Set<Int>) = repo.updateAll(ids) { it.copy(unread = false) }
    fun moveAll(ids: Set<Int>, to: Folder) = repo.updateAll(ids) { it.copy(folder = to) }
    fun starAll(ids: Set<Int>, on: Boolean) = repo.updateAll(ids) { it.copy(starred = on) }
    fun importantAll(ids: Set<Int>, on: Boolean) = repo.updateAll(ids) { it.copy(important = on) }
    fun star(id: Int) = repo.update(id) { it.copy(starred = !it.starred) }
    fun move(id: Int, to: Folder) = repo.update(id) { it.copy(folder = to) }
    fun unread(id: Int) = repo.update(id) { it.copy(unread = true) }
    fun important(id: Int) = repo.update(id) { it.copy(important = !it.important) }
    fun saveDraft(id: Int?, to: String, subject: String, body: String) = repo.saveDraft(id, to, subject, body)
}
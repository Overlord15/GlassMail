package com.glassmail

import com.sun.mail.iap.Argument
import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.protocol.IMAPResponse
import com.sun.mail.pop3.POP3Folder
import org.w3c.dom.Element
import java.net.URL
import java.util.Date
import java.util.Properties
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.mail.*
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeUtility
import javax.net.ssl.HttpsURLConnection
import javax.xml.parsers.DocumentBuilderFactory

data class Servers(
    val protocol: String, val inHost: String, val inPort: Int, val inSsl: Boolean,
    val outHost: String, val outPort: Int, val outSsl: Boolean, val username: String, val guessed: Boolean = false,
)

object Net {
    /** Mozilla's provider database, then the domain's own file, then a guess the person can correct. */
    fun discover(email: String): Servers {
        val domain = email.substringAfter('@').lowercase()
        val sources = listOf("https://autoconfig.thunderbird.net/v1.1/$domain", "https://autoconfig.$domain/mail/config-v1.1.xml")
        for (source in sources) runCatching { return parse(source, email) }
        return Servers("imap", "imap.$domain", 993, true, "smtp.$domain", 465, true, email, guessed = true)
    }

    private fun parse(source: String, email: String): Servers {
        val connection = URL(source).openConnection() as HttpsURLConnection
        connection.connectTimeout = 8000; connection.readTimeout = 8000
        val doc = connection.inputStream.use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }
        fun servers(tag: String) = doc.getElementsByTagName(tag).let { n -> List(n.length) { n.item(it) as Element } }
        fun Element.value(tag: String) = getElementsByTagName(tag).item(0).textContent.trim()
        fun Element.secure() = value("socketType") in listOf("SSL", "STARTTLS") // never plain text
        val incoming = servers("incomingServer").filter { it.secure() }
        val i = incoming.firstOrNull { it.getAttribute("type") == "imap" } ?: incoming.first { it.getAttribute("type") == "pop3" }
        val o = servers("outgoingServer").first { it.secure() }
        val user = if (i.value("username") == "%EMAILLOCALPART%") email.substringBefore('@') else email
        return Servers(i.getAttribute("type"), i.value("hostname"), i.value("port").toInt(), i.value("socketType") == "SSL",
            o.value("hostname"), o.value("port").toInt(), o.value("socketType") == "SSL", user)
    }

    private fun session(protocol: String, host: String, port: Int, ssl: Boolean, oauth: Boolean): Session {
        val p = Properties()
        fun set(key: String, value: Any) { p["mail.$protocol.$key"] = value.toString() }
        set("host", host); set("port", port); set("auth", true)
        set("connectiontimeout", 15000); set("timeout", 20000); set("writetimeout", 20000)
        set("ssl.checkserveridentity", true)
        set("fetchsize", 1048576); set("peek", true) // large reads mean far fewer round trips
        if (!ssl) { set("starttls.enable", true); set("starttls.required", true) }
        if (oauth) set("auth.mechanisms", "XOAUTH2")
        return Session.getInstance(p)
    }

    private fun store(a: MailAccount, secret: String): Store {
        val base = a.protocol.lowercase().removeSuffix("s")
        val protocol = if (a.inSsl) "${base}s" else base
        return session(protocol, a.inHost, a.inPort, a.inSsl, a.auth != "password").getStore(protocol)
            .apply { connect(a.inHost, a.inPort, a.username, secret) }
    }

    private fun transport(a: MailAccount, secret: String): Pair<Session, Transport> {
        val protocol = if (a.outSsl) "smtps" else "smtp"
        val session = session(protocol, a.outHost, a.outPort, a.outSsl, a.auth != "password")
        return session to session.getTransport(protocol).apply { connect(a.outHost, a.outPort, a.username, secret) }
    }

    /** Throws if either the incoming or the outgoing server rejects the sign-in. */
    fun verify(a: MailAccount, secret: String) {
        store(a, secret).close()
        transport(a, secret).second.close()
    }

    private fun uidOf(folder: javax.mail.Folder, m: Message): Long = when (folder) {
        is UIDFolder -> (folder.uidValidity shl 32) or folder.getUID(m)
        is POP3Folder -> folder.getUID(m).hashCode().toLong() and 0xFFFFFFFFL
        else -> error("This server gives no message IDs.")
    }

    private fun inbox(store: Store) = store.getFolder("INBOX").apply { open(javax.mail.Folder.READ_ONLY) }

    private val kept = java.util.concurrent.ConcurrentHashMap<String, Store>()
    fun disconnect(email: String) { kept.remove(email)?.let { runCatching { it.close() } } }

    /**
     * Fetches only what arrived after the saved checkpoint ("uidValidity:uidNext").
     * Returns false when there is no usable checkpoint, so a full sync is needed.
     */
    fun quick(
        a: MailAccount, secret: () -> String, db: MailDb, view: Folder, trigger: Trigger,
        active: () -> Boolean, progress: (String, Int, Int) -> Unit,
    ): Boolean {
        if (!a.protocol.startsWith("imap")) return false
        val mark = db.checkpoint(a.email, 0)?.split(':')?.map { it.toLong() } ?: return false
        val (validity, next) = mark
        try {
            val store = kept[a.email]?.takeIf { it.isConnected } ?: store(a, secret()).also { kept[a.email] = it }
            var arrived = false
            val inbox = inbox(store) as IMAPFolder
            try {
                val now = inbox.uidNext
                if (inbox.uidValidity != validity || now < 0) return false
                if (now > next) {
                    val known = db.uids(a.email)
                    val found = inbox.getMessagesByUID(next, UIDFolder.LASTUID).filterNotNull()
                        .filter { inbox.getUID(it) >= next && uidOf(inbox, it) !in known }.reversed()
                    arrived = found.isNotEmpty()
                    val labels = if (arrived) Labels.read(inbox, next) else null
                    val important = if (arrived) gmail(inbox, "is:important", next).orEmpty() else emptySet()
                    var done = 0
                    for (chunk in found.chunked(50)) {
                        if (!active()) return true
                        progress("Fetching new mail", done, found.size)
                        inbox.fetch(chunk.toTypedArray(), FetchProfile().apply {
                            add(UIDFolder.FetchProfileItem.UID); add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS)
                        })
                        db.saveHeaders(a.email, chunk.mapNotNull { message ->
                            runCatching {
                                val uid = uidOf(inbox, message)
                                val m = header(message as MimeMessage, uid).copy(
                                    starred = message.isSet(Flags.Flag.FLAGGED), important = inbox.getUID(message) in important,
                                )
                                uid to m.copy(category = labels?.of(inbox.getUID(message), m) ?: Sorter.classify(m))
                            }.getOrNull()
                        })
                        done += chunk.size
                    }
                    // the headers are committed; contents still missing stay pending and are retried
                    db.checkpoint(a.email, 0, "$validity:$now")
                }
            } finally {
                if (inbox.isOpen) inbox.close(false)
            }
            if ((arrived || trigger != Trigger.Poll) && db.pending(a.email).isNotEmpty()) download(a, secret(), db, active, progress)

            // Spam is watched alongside the inbox; a pull inside another folder refreshes that folder
            val remote = others.firstOrNull { it.target == view } ?: others.first { it.target == Folder.Spam }
            val (folder, gmailArchive) = locate(store, remote)
            if (folder != null) {
                val state = (folder as IMAPFolder).let { "${it.uidValidity}:${it.uidNext}" }
                if (trigger == Trigger.Manual || state != db.checkpoint(a.email, remote.slot)) {
                    syncFolder(a, folder, remote, gmailArchive, db, active, progress)
                    if (active()) db.checkpoint(a.email, remote.slot, state)
                }
            }
            return true
        } catch (e: Exception) {
            disconnect(a.email)
            throw e
        }
    }

    private fun locate(store: Store, remote: Remote): Pair<javax.mail.Folder?, Boolean> {
        val folders = store.defaultFolder.list("*")
        fun find(flag: String, names: Set<String>) =
            folders.firstOrNull { f -> (f as? IMAPFolder)?.attributes?.any { it.equals("\\$flag", true) } == true }
                ?: folders.firstOrNull { it.name.lowercase() in names }
        val allMail = find("All", emptySet())
        // Gmail has no Archive folder: it is All Mail minus everything that lives elsewhere
        val gmailArchive = remote.target == Folder.Archive && allMail != null
        val folder = if (gmailArchive || remote.gmailQuery != null) allMail else find(remote.flag, remote.names)
        return folder to gmailArchive
    }

    /** Gmail's own categories, optionally only for messages from a UID onwards. */
    private class Labels(val promotions: Set<Long>, val social: Set<Long>, val updates: Set<Long>, val forums: Set<Long>, val purchases: Set<Long>) {
        fun of(uid: Long, m: Mail) = when {
            uid in purchases -> Category.Transactions
            uid in social -> Category.Social
            uid in promotions -> Category.Promotions
            uid in forums -> Category.Forums
            Sorter.isTransaction(m.subject) -> Category.Transactions
            uid in updates -> Category.Updates
            else -> Category.Primary
        }

        companion object {
            fun read(folder: IMAPFolder, from: Long? = null): Labels? {
                val promotions = gmail(folder, "category:promotions", from) ?: return null
                fun ids(name: String) = gmail(folder, "category:$name", from).orEmpty()
                return Labels(promotions, ids("social"), ids("updates"), ids("forums"), ids("purchases"))
            }
        }
    }

    /**
     * Phase 1 lists every message from its headers, so the inbox fills within seconds.
     * Phase 2 downloads the contents over several connections. Both resume where they stopped.
     * Nothing is changed on the server.
     */
    fun sync(a: MailAccount, secret: String, db: MailDb, active: () -> Boolean, progress: (String, Int, Int) -> Unit) {
        progress("Connecting", 0, 0)
        store(a, secret).use { store ->
            val inbox = inbox(store)
            val mark = (inbox as? IMAPFolder)?.takeIf { it.uidNext > 0 }?.let { "${it.uidValidity}:${it.uidNext}" }
            progress("Reading message list", 0, 0)
            val all = inbox.messages
            inbox.fetch(all, FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID); add(FetchProfile.Item.FLAGS) })
            val remote = LinkedHashMap<Long, Message>(all.size)
            for (m in all.reversed()) remote[uidOf(inbox, m)] = m
            val known = db.uids(a.email)
            // only after a complete server listing do we drop mail that was deleted there
            val stale = known.filter { it >= 0 && it !in remote }
            stale.forEach { db.delete(a.email, it) }
            if (stale.isNotEmpty()) db.version.incrementAndGet()
            val fresh = remote.keys.filter { it !in known }
            var done = remote.size - fresh.size
            progress("Listing messages", done, remote.size)
            for (chunk in fresh.chunked(if (a.protocol.startsWith("imap")) 200 else 20)) {
                if (!active()) return
                inbox.fetch(chunk.map { remote.getValue(it) }.toTypedArray(), FetchProfile().apply { add(FetchProfile.Item.ENVELOPE) })
                db.saveHeaders(a.email, chunk.mapNotNull { uid -> runCatching { uid to header(remote.getValue(uid) as MimeMessage, uid) }.getOrNull() })
                done += chunk.size
                progress("Listing messages", done, remote.size)
            }
            mark?.let { db.checkpoint(a.email, 0, it) }
            sort(a, inbox, db, remote.size)
            marks(a, inbox, db, remote)
        }
        download(a, secret, db, active, progress)
        if (a.protocol.startsWith("imap") && active()) runCatching { syncOthers(a, secret, db, active, progress) }
    }

    /** Each server folder gets its own key range, far from inbox (positive) and local drafts (small negative) keys. */
    private fun base(slot: Int) = Long.MIN_VALUE + (slot.toLong() shl 48)

    private class Remote(val target: Folder, val slot: Int, val flag: String, val names: Set<String>, val gmailQuery: String? = null)

    private val others = listOf(
        Remote(Folder.Spam, 1, "Junk", setOf("spam", "junk", "junk email", "junk e-mail", "bulk mail")),
        Remote(Folder.Sent, 2, "Sent", setOf("sent", "sent items", "sent mail", "sent messages")),
        Remote(Folder.Drafts, 3, "Drafts", setOf("drafts")),
        Remote(Folder.Trash, 4, "Trash", setOf("trash", "bin", "deleted items", "deleted messages")),
        Remote(Folder.Archive, 5, "Archive", setOf("archive", "archives")),
        // Gmail only: these are searches inside All Mail rather than folders
        Remote(Folder.Snoozed, 6, "All", emptySet(), "in:snoozed"),
        Remote(Folder.Scheduled, 7, "All", emptySet(), "in:scheduled"),
    )

    /** Mirrors the newest 100 messages of every other folder the server offers. */
    private fun syncOthers(a: MailAccount, secret: String, db: MailDb, active: () -> Boolean, progress: (String, Int, Int) -> Unit) = store(a, secret).use { store ->
        // rows from the previous version's spam numbering
        db.uids(a.email).filter { it < Long.MIN_VALUE / 2 && ((it - Long.MIN_VALUE) shr 48) !in 1L..7L }.forEach { db.delete(a.email, it) }
        for (remote in others) {
            if (!active()) break
            runCatching {
                val (folder, gmailArchive) = locate(store, remote)
                if (folder != null) syncFolder(a, folder, remote, gmailArchive, db, active, progress)
            }
        }
    }

    private fun syncFolder(
        a: MailAccount, folder: javax.mail.Folder, remote: Remote, gmailArchive: Boolean,
        db: MailDb, active: () -> Boolean, progress: (String, Int, Int) -> Unit,
    ) {
        folder.open(javax.mail.Folder.READ_ONLY)
        try {
            val imap = folder as IMAPFolder
            val newest: List<Message> = if (gmailArchive || remote.gmailQuery != null) {
                val elsewhere = "-in:inbox -in:sent -in:drafts -in:snoozed"
                val queries = remote.gmailQuery?.let { listOf(it) } ?: listOf(elsewhere, "$elsewhere is:starred", "$elsewhere is:important")
                val uids = queries.flatMap { gmail(imap, it).orEmpty().sorted().takeLast(100) }.distinct().sorted()
                imap.getMessagesByUID(uids.toLongArray()).filterNotNull()
            } else {
                val count = folder.messageCount
                if (count == 0) emptyList() else folder.getMessages(maxOf(1, count - 99), count).toList()
            }
            folder.fetch(newest.toTypedArray(), FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID); add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS) })
            val important = gmail(imap, "is:important").orEmpty()
            val listed = newest.reversed().associateBy { base(remote.slot) + uidOf(folder, it).and(0xFFFFFFFFFFFFL) }
            val range = base(remote.slot) until base(remote.slot + 1)
            val known = db.uids(a.email).filter { it in range }.toSet()
            (known - listed.keys).forEach { db.delete(a.email, it) }
            val fresh = listed.filterKeys { it !in known }.toList()
            fresh.forEachIndexed { i, (key, message) ->
                if (!active()) return
                progress("Syncing ${remote.target.label}", i + 1, fresh.size)
                runCatching {
                    val m = message as MimeMessage
                    var mail = header(m, key).copy(
                        id = key.toString().hashCode() and Int.MAX_VALUE, folder = remote.target, body = bodyOf(m),
                        starred = m.isSet(Flags.Flag.FLAGGED), important = imap.getUID(m) in important,
                    )
                    if (remote.target in setOf(Folder.Sent, Folder.Drafts, Folder.Scheduled)) {
                        val to = m.getRecipients(Message.RecipientType.TO)?.filterIsInstance<InternetAddress>().orEmpty()
                        val names = to.joinToString { it.personal ?: it.address }
                        mail = mail.copy(
                            from = "To: $names", to = to.joinToString { it.address }, address = to.firstOrNull()?.address ?: "", unread = false,
                        )
                    }
                    db.save(a.email, key, mail)
                }
            }
            db.version.incrementAndGet()
        } finally {
            if (folder.isOpen) folder.close(false)
        }
    }

    /** Stars are a standard mail flag; "important" is Gmail's own marker. */
    private fun marks(a: MailAccount, inbox: javax.mail.Folder, db: MailDb, remote: Map<Long, Message>) {
        val starred = remote.filterValues { it.isSet(Flags.Flag.FLAGGED) }.keys
        val important = (inbox as? IMAPFolder)?.let { folder ->
            gmail(folder, "is:important")?.mapTo(HashSet()) { (folder.uidValidity shl 32) or it }
        }
        db.applyMarks(a.email, starred, important)
    }

    private val sorted = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Runs right after listing, so categories appear before the contents have downloaded. */
    private fun sort(a: MailAccount, inbox: javax.mail.Folder, db: MailDb, count: Int) {
        val labels = (inbox as? IMAPFolder)?.let { Labels.read(it) }
        if (labels == null) {
            // not Gmail: apply our own rules, again only when the mailbox has changed
            if (sorted[a.email] != count) db.categorize(a.email) { _, m -> Sorter.classify(m) }
            sorted[a.email] = count
            return
        }
        val state = listOf(labels.promotions, labels.social, labels.updates, labels.forums, labels.purchases, count).hashCode()
        if (sorted[a.email] == state) return
        db.categorize(a.email) { key, m -> labels.of(key and 0xFFFFFFFFL, m) }
        sorted[a.email] = state
    }

    /** Asks Gmail which messages it put in a category. Null when the server isn't Gmail. */
    @Suppress("UNCHECKED_CAST")
    private fun gmail(folder: IMAPFolder, query: String, from: Long? = null): Set<Long>? = folder.doCommand { p ->
        if (!p.hasCapability("X-GM-EXT-1")) null else {
            val args = Argument()
            args.writeAtom("SEARCH")
            if (from != null) { args.writeAtom("UID"); args.writeAtom("$from:*") }
            args.writeAtom("X-GM-RAW")
            args.writeString(query)
            val responses = p.command("UID", args)
            val found = HashSet<Long>()
            for (r in responses) if (r is IMAPResponse && r.keyEquals("SEARCH")) {
                while (true) {
                    val n = r.readLong()
                    if (n == -1L) break
                    found.add(n)
                }
            }
            p.notifyResponseHandlers(responses)
            p.handleResult(responses.last())
            found
        }
    } as Set<Long>?

    private fun download(a: MailAccount, secret: String, db: MailDb, active: () -> Boolean, progress: (String, Int, Int) -> Unit) {
        val pending = db.pending(a.email)
        if (pending.isEmpty()) return
        val total = pending.size // progress counts only the backlog
        val done = AtomicInteger()
        val queue = ConcurrentLinkedQueue(pending)
        progress("Downloading messages", done.get(), total)
        // Mail servers cap connections per account; 4 is fast without being refused
        val workers = if (a.protocol.startsWith("imap")) minOf(4, (total + 19) / 20) else 1
        val pool = Executors.newFixedThreadPool(workers)
        try {
            val jobs = List(workers) {
                pool.submit(Runnable {
                    store(a, secret).use { store ->
                        val folder = inbox(store)
                        val popByUid = if (folder is UIDFolder) null else folder.messages.associateBy { uidOf(folder, it) }
                        while (active()) {
                            val batch = generateSequence { queue.poll() }.take(20).toList()
                            if (batch.isEmpty()) break
                            val found: List<Pair<Long, Message?>> = if (folder is UIDFolder) {
                                val messages = folder.getMessagesByUID(LongArray(batch.size) { batch[it] and 0xFFFFFFFFL })
                                folder.fetch(messages.filterNotNull().toTypedArray(), FetchProfile().apply { add(FetchProfile.Item.CONTENT_INFO) })
                                batch.mapIndexed { i, uid -> uid to messages[i] }
                            } else batch.map { it to popByUid?.get(it) }
                            for ((uid, message) in found) {
                                if (!active()) break
                                try {
                                    if (message != null) db.saveBody(a.email, uid, bodyOf(message))
                                } catch (e: FolderClosedException) {
                                    throw e
                                } catch (_: Exception) {
                                    // one broken message must not stop the sync
                                }
                                val n = done.incrementAndGet()
                                if (n % 20 == 0 || n == total) db.version.incrementAndGet()
                                progress("Downloading messages", n, total)
                            }
                        }
                    }
                })
            }
            // if the server refuses some connections the others finish the queue
            val failures = jobs.mapNotNull { runCatching { it.get() }.exceptionOrNull() }
            db.version.incrementAndGet()
            if (failures.size == workers) throw (failures.first().cause ?: failures.first())
        } finally {
            pool.shutdownNow()
        }
    }

    /** Fetches one message that hasn't been downloaded yet, for when it is opened during a sync. */
    fun one(a: MailAccount, secret: String, uid: Long): String? = store(a, secret).use { store ->
        val folder = inbox(store)
        val message = if (folder is UIDFolder) folder.getMessageByUID(uid and 0xFFFFFFFFL)
        else folder.messages.firstOrNull { uidOf(folder, it) == uid }
        message?.let { bodyOf(it) }
    }

    private fun bodyOf(m: Part): String {
        val (html, plain) = extractBodies(m)
        return html ?: plain ?: ""
    }

    private fun header(m: MimeMessage, uid: Long): Mail {
        val from = m.from?.firstOrNull() as InternetAddress?
        val date = (m.sentDate ?: m.receivedDate ?: Date()).time
        val name = from?.personal ?: from?.address ?: "Unknown"
        return Mail(
            uid.hashCode() and Int.MAX_VALUE, name, m.subject?.let { MimeUtility.decodeText(it) } ?: "(no subject)",
            "", timeLabel(date), 0xFF000000 or (name.hashCode().toLong() and 0x7F7F7F) + 0x404040,
            unread = !m.isSet(Flags.Flag.SEEN), address = from?.address ?: "", date = date,
        )
    }

    private fun extractBodies(part: Part, state: Array<String?> = arrayOfNulls(2)): Pair<String?, String?> {
        if (Part.ATTACHMENT.equals(part.disposition, true)) return state[0] to state[1]
        if (state[0] == null && part.isMimeType("text/html")) {
            state[0] = part.content as? String
        } else if (state[1] == null && part.isMimeType("text/plain")) {
            state[1] = part.content as? String
        }
        if (state[0] != null && state[1] != null) return state[0] to state[1]
        if (part.isMimeType("multipart/*")) {
            val multipart = part.content as? Multipart ?: return state[0] to state[1]
            for (i in 0 until multipart.count) {
                extractBodies(multipart.getBodyPart(i), state)
                if (state[0] != null && state[1] != null) break
            }
        }
        return state[0] to state[1]
    }

    fun send(a: MailAccount, secret: String, to: String, subject: String, body: String) {
        val (session, transport) = transport(a, secret)
        transport.use {
            val message = MimeMessage(session)
            message.setFrom(InternetAddress(a.email))
            message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(to))
            message.setSubject(subject, "utf-8")
            message.setText(body, "utf-8")
            message.sentDate = Date()
            message.saveChanges()
            it.sendMessage(message, message.allRecipients)
        }
    }
}
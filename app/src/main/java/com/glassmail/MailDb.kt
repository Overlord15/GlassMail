package com.glassmail

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

fun timeLabel(at: Long): String {
    val day = SimpleDateFormat("d MMM", Locale.getDefault())
    val date = Date(at)
    return if (day.format(date) == day.format(Date())) SimpleDateFormat("h:mm a", Locale.getDefault()).format(date) else day.format(date)
}

/**
 * Offline mail store. Message contents are AES-256-GCM encrypted with a random data key, and that key is
 * itself encrypted by the Android Keystore. Account addresses are stored only as SHA-256 hashes.
 */
class MailDb private constructor(private val context: Context) : SQLiteOpenHelper(context, "mail.db", null, 1) {
    private val vault = Vault(context)
    val version = AtomicInteger()

    private val key by lazy {
        val saved = vault.get("dbkey")
        // never replace an existing key just because it can't be read right now (e.g. phone locked)
        check(saved != null || !vault.has("dbkey")) { "Unlock your phone to read saved mail." }
        val raw = saved?.let { Base64.decode(it, Base64.NO_WRAP) }
            ?: ByteArray(32).also { SecureRandom().nextBytes(it); vault.put("dbkey", Base64.encodeToString(it, Base64.NO_WRAP)) }
        SecretKeySpec(raw, "AES")
    }

    override fun onCreate(db: SQLiteDatabase) = db.execSQL(
        "CREATE TABLE mail(account TEXT NOT NULL, uid INTEGER NOT NULL, id INTEGER NOT NULL, date INTEGER NOT NULL, " +
                "head BLOB NOT NULL, body BLOB NOT NULL, PRIMARY KEY(account, uid))"
    )

    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) = Unit // first schema

    private fun hash(email: String) = MessageDigest.getInstance("SHA-256").digest(email.lowercase().toByteArray()).joinToString("") { "%02x".format(it) }

    private fun seal(text: String): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        return c.iv + c.doFinal(text.toByteArray())
    }

    private fun open(data: ByteArray): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12)) }
        return String(c.doFinal(data, 12, data.size - 12))
    }

    private fun head(m: Mail) = seal(
        JSONObject().put("id", m.id).put("from", m.from).put("subject", m.subject).put("preview", m.body).put("avatar", m.avatar)
            .put("to", m.to).put("unread", m.unread).put("starred", m.starred).put("folder", m.folder.name)
            .put("category", m.category.name).put("important", m.important).put("address", m.address).toString()
    )

    private fun mail(data: ByteArray, date: Long): Mail {
        val j = JSONObject(open(data))
        return Mail(
            j.getInt("id"), j.getString("from"), j.getString("subject"), j.getString("preview"), timeLabel(date), j.getLong("avatar"),
            j.getString("to"), j.getBoolean("unread"), j.getBoolean("starred"), Folder.valueOf(j.getString("folder")),
            Category.valueOf(j.getString("category")), j.getBoolean("important"), j.getString("address"), date,
        )
    }

    /** Saves the full body and returns the light version (preview only) that the list keeps in memory. */
    fun save(email: String, uid: Long, m: Mail): Mail {
        val light = m.copy(body = plainText(m.body).take(300))
        writableDatabase.insertWithOnConflict("mail", null, ContentValues().apply {
            put("account", hash(email)); put("uid", uid); put("id", m.id); put("date", m.date)
            put("head", head(light)); put("body", seal(m.body.take(MAX_BODY)))
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return light
    }

    /** Lists messages before their contents arrive. An empty body marks "not downloaded yet". */
    fun saveHeaders(email: String, items: List<Pair<Long, Mail>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((uid, m) in items) db.insertWithOnConflict("mail", null, ContentValues().apply {
                put("account", hash(email)); put("uid", uid); put("id", m.id); put("date", m.date)
                put("head", head(m)); put("body", ByteArray(0))
            }, SQLiteDatabase.CONFLICT_IGNORE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        version.incrementAndGet()
    }

    /** Adds the downloaded content and preview, keeping flags changed on this phone. */
    @Synchronized
    fun saveBody(email: String, uid: Long, body: String) {
        val where = arrayOf(hash(email), "$uid")
        val m = readableDatabase.rawQuery("SELECT head, date FROM mail WHERE account=? AND uid=?", where).use { c ->
            if (c.moveToFirst()) mail(c.getBlob(0), c.getLong(1)) else return
        }
        val kept = body.take(MAX_BODY)
        writableDatabase.update("mail", ContentValues().apply {
            put("head", head(m.copy(body = plainText(kept).take(300)))); put("body", seal(kept))
        }, "account=? AND uid=?", where)
    }

    @Synchronized
    fun update(email: String, m: Mail) {
        writableDatabase.update("mail", ContentValues().apply {
            // the list may hold an older, empty preview; never overwrite a newer one with it
            val stored = readableDatabase.rawQuery("SELECT head, date FROM mail WHERE account=? AND id=?", arrayOf(hash(email), "${m.id}")).use { c ->
                if (c.moveToFirst()) mail(c.getBlob(0), c.getLong(1)).body else ""
            }
            put("head", head(if (m.body.isEmpty()) m.copy(body = stored) else m))
        }, "account=? AND id=?", arrayOf(hash(email), "${m.id}"))
    }

    @Synchronized
    fun categorize(email: String, decide: (Long, Mail) -> Category) {
        val changed = ArrayList<Pair<Long, Mail>>()
        readableDatabase.rawQuery("SELECT uid, head, date FROM mail WHERE account=? AND uid>=0", arrayOf(hash(email))).use { c ->
            while (c.moveToNext()) {
                val m = runCatching { mail(c.getBlob(1), c.getLong(2)) }.getOrNull() ?: continue
                val category = decide(c.getLong(0), m)
                if (category != m.category) changed.add(c.getLong(0) to m.copy(category = category))
            }
        }
        if (changed.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((uid, m) in changed) {
                db.update("mail", ContentValues().apply { put("head", head(m)) }, "account=? AND uid=?", arrayOf(hash(email), "$uid"))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        version.incrementAndGet()
    }

    private fun snapshotFile(email: String) = java.io.File(context.filesDir, "last-" + hash(email))

    /** Keeps the newest mail of the opening view (encrypted) so the next launch can show it instantly. */
    @Synchronized
    fun saveSnapshot(email: String, list: List<Mail>) {
        val top = (list.filter { it.folder == Folder.Inbox && it.category == Category.Primary }.take(40) + list.take(40)).distinctBy { it.id }
        val json = org.json.JSONArray(top.map {
            JSONObject().put("id", it.id).put("from", it.from).put("subject", it.subject).put("preview", it.body).put("avatar", it.avatar)
                .put("to", it.to).put("unread", it.unread).put("starred", it.starred).put("folder", it.folder.name)
                .put("category", it.category.name).put("important", it.important).put("address", it.address).put("date", it.date)
        })
        runCatching { snapshotFile(email).writeBytes(seal(json.toString())) }
    }

    fun snapshot(email: String): List<Mail> {
        val file = snapshotFile(email)
        if (!file.exists()) return emptyList()
        val json = org.json.JSONArray(open(file.readBytes()))
        return List(json.length()) { i ->
            val j = json.getJSONObject(i)
            val date = j.getLong("date")
            Mail(
                j.getInt("id"), j.getString("from"), j.getString("subject"), j.getString("preview"), timeLabel(date), j.getLong("avatar"),
                j.getString("to"), j.getBoolean("unread"), j.getBoolean("starred"), Folder.valueOf(j.getString("folder")),
                Category.valueOf(j.getString("category")), j.getBoolean("important"), j.getString("address"), date,
            )
        }.sortedByDescending { it.date }
    }

    private fun marksFile(email: String) = java.io.File(context.filesDir, "marks-" + hash(email))

    /**
     * Copies star and importance from the server. Only messages whose server value changed since the last
     * sync are touched, so what you marked on this phone isn't undone by the next refresh.
     */
    @Synchronized
    fun applyMarks(email: String, starred: Set<Long>, important: Set<Long>?) {
        val previous = runCatching { JSONObject(open(marksFile(email).readBytes())) }.getOrDefault(JSONObject())
        fun old(name: String): Set<Long> = previous.optJSONArray(name)?.let { a -> List(a.length()) { a.getLong(it) }.toSet() }.orEmpty()
        val oldStarred = old("s")
        val oldImportant = old("i")
        val newImportant = important ?: oldImportant
        val starChanged = (starred - oldStarred) + (oldStarred - starred)
        val importantChanged = (newImportant - oldImportant) + (oldImportant - newImportant)
        val changed = starChanged + importantChanged
        if (changed.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (uid in changed) {
                val where = arrayOf(hash(email), "$uid")
                val m = db.rawQuery("SELECT head, date FROM mail WHERE account=? AND uid=?", where).use { c ->
                    if (c.moveToFirst()) mail(c.getBlob(0), c.getLong(1)) else null
                } ?: continue
                val updated = m.copy(
                    starred = if (uid in starChanged) uid in starred else m.starred,
                    important = if (uid in importantChanged) uid in newImportant else m.important,
                )
                db.update("mail", ContentValues().apply { put("head", head(updated)) }, "account=? AND uid=?", where)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        marksFile(email).writeBytes(seal(JSONObject().put("s", org.json.JSONArray(starred)).put("i", org.json.JSONArray(newImportant)).toString()))
        version.incrementAndGet()
    }

    fun pending(email: String): List<Long> = readableDatabase.rawQuery(
        "SELECT uid FROM mail WHERE account=? AND uid>=0 AND length(body)=0 ORDER BY date DESC", arrayOf(hash(email))
    ).use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }

    fun uidOf(email: String, id: Int): Long? = readableDatabase.rawQuery("SELECT uid FROM mail WHERE account=? AND id=?", arrayOf(hash(email), "$id")).use { c ->
        if (c.moveToFirst()) c.getLong(0) else null
    }

    fun uids(email: String): Set<Long> = readableDatabase.rawQuery("SELECT uid FROM mail WHERE account=?", arrayOf(hash(email))).use { c ->
        buildSet { while (c.moveToNext()) add(c.getLong(0)) }
    }

    fun list(email: String): List<Mail> = readableDatabase.rawQuery("SELECT head, date FROM mail WHERE account=? ORDER BY date DESC", arrayOf(hash(email))).use { c ->
        buildList { while (c.moveToNext()) runCatching { add(mail(c.getBlob(0), c.getLong(1))) } }
    }

    // read one row at a time so large messages never overflow Android's cursor window
    fun body(email: String, id: Int): String? = readableDatabase.rawQuery("SELECT body FROM mail WHERE account=? AND id=?", arrayOf(hash(email), "$id")).use { c ->
        if (c.moveToFirst()) c.getBlob(0).takeIf { it.isNotEmpty() }?.let { open(it) } else null
    }

    fun search(email: String, query: String): Set<Int> {
        val ids = readableDatabase.rawQuery("SELECT id FROM mail WHERE account=?", arrayOf(hash(email))).use { c -> buildList { while (c.moveToNext()) add(c.getInt(0)) } }
        return ids.filterTo(HashSet()) { id -> runCatching { plainText(body(email, id).orEmpty()).contains(query, true) }.getOrDefault(false) }
    }

    private val marks = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
    fun checkpoint(email: String, slot: Int): String? = marks.getString("${hash(email)}/$slot", null)
    fun checkpoint(email: String, slot: Int, value: String) = marks.edit().putString("${hash(email)}/$slot", value).apply()

    fun delete(email: String, uid: Long) { writableDatabase.delete("mail", "account=? AND uid=?", arrayOf(hash(email), "$uid")) }
    fun clear(email: String) {
        writableDatabase.delete("mail", "account=?", arrayOf(hash(email)))
        snapshotFile(email).delete()
        marksFile(email).delete()
        marks.edit().apply { for (slot in 0..7) remove("${hash(email)}/$slot") }.apply()
    }

    companion object {
        private const val MAX_BODY = 500_000 // a larger row cannot be read back by Android
        @Volatile private var instance: MailDb? = null
        fun get(context: Context) = instance ?: synchronized(this) { instance ?: MailDb(context.applicationContext).also { instance = it } }
    }
}
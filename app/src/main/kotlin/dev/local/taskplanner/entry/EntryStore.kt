package dev.local.taskplanner.entry

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.local.taskplanner.sync.Vault
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.UUID

internal class EntryStore(context: Context) : SQLiteOpenHelper(context, "planner.db", null, 3) {
    // A weak reference never holds the user's data past the UI's lifetime. Only a
    // transaction with the same on-disk revision can reuse the decrypted snapshot.
    private class Snapshot(val revision: String, entries: List<PlannerEntry>) {
        val rows = WeakReference(entries)
    }
    private companion object {
        const val REVISION = "entryRevision"
        @Volatile var snapshot: Snapshot? = null
        val fieldsByName = EntryField.entries.associateBy { it.name }
    }

    private fun advanceRevision() = setSyncValue(REVISION, UUID.randomUUID().toString())

    fun applyChanges(changes: List<PlannerEntry>, now: Long): EntryChanges = transaction {
        val revision = syncValue(REVISION)
        val cached = snapshot?.takeIf { it.revision == revision }?.rows?.get()
        val before = cached ?: entries()
        val result = resolveEntryChanges(before,changes,now)
        if (result.writes.isNotEmpty()) saveAll(result.writes, previous = before.associateBy { it.id })
        val current = if (result.writes.isEmpty()) revision else syncValue(REVISION)
        if (current != null && result.writes.none { row -> row.properties.values.any { it.isEmpty() } }) {
            snapshot = Snapshot(current,result.entries)
        }
        result
    }

    private val vault by lazy { Vault.local(context) }
    private fun seal(field: String, value: String) = vault.lock("db/$field", value)
    private fun read(field: String, value: String) = vault.unlock("db/$field", value)
    override fun onConfigure(db: SQLiteDatabase) {
        db.rawQuery("PRAGMA secure_delete=ON", null).use { it.moveToFirst() }
    }
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_state (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    fun syncValue(name: String): String? = readableDatabase.rawQuery(
        "SELECT value FROM sync_state WHERE name=?", arrayOf(name)
    ).use { if (it.moveToFirst()) read("state/$name",it.getString(0)) else null }

    fun setSyncValue(name: String, value: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO sync_state(name,value) VALUES(?,?)", arrayOf(name, seal("state/$name",value)))
    }

    fun markChanged(keys: Collection<String>, time: Long = System.currentTimeMillis()) {
        if (keys.isEmpty()) return
        val dates = JSONObject(syncValue("pendingEdits") ?: "{}")
        keys.forEach { dates.put(it, time) }
        setSyncValue("pendingEdits", dates.toString())
    }

    fun <T> transaction(action: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val result = action()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    fun applySnapshot(records: List<PlannerEntry>, options: List<ManagedOption>,
                      previous: List<PlannerEntry>, previousOptions: List<ManagedOption>) {
        val db = writableDatabase
        check(db.inTransaction())
        val retained = records.mapTo(hashSetOf()) { it.id }
        val removed = previous.filter { it.id !in retained }
        for (entry in removed) {
            db.delete("entries", "id=?", arrayOf(entry.id.toString()))
        }
        val byId = previous.associateBy { it.id }
        val changed = records.asReversed().filter { byId[it.id] != it }
        if (removed.isNotEmpty() && changed.isEmpty()) advanceRevision()
        saveAll(changed, track = false, previous = byId)
        if (options == previousOptions) return
        db.delete("entry_options", null, null)
        options.forEach { insertOption(db, it) }
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE entries (
                id TEXT NOT NULL PRIMARY KEY,
                type TEXT NOT NULL,
                title TEXT NOT NULL,
                description TEXT NOT NULL,
                properties TEXT NOT NULL,
                in_inbox INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        createOptions(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..2 && newVersion == 3)
        if (oldVersion == 1) upgradeLegacy(db)
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_state (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
        // SQLiteOpenHelper wraps the entire upgrade in one transaction. Verify every value before committing.
        fun migrate(table: String, key: String, columns: List<String>, prefix: String) {
            val ids = db.rawQuery("SELECT $key FROM $table", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            for (id in ids) {
                val values = ContentValues()
                db.rawQuery("SELECT ${columns.joinToString()} FROM $table WHERE $key=?", arrayOf(id)).use { row ->
                    check(row.moveToFirst())
                    columns.forEachIndexed { i, name ->
                        val original = row.getString(i)
                        val field = if (prefix == "entry") "entry/$id/$name" else "$prefix/$id"
                        val protected = seal(field, original)
                        check(read(field, protected) == original)
                        values.put(name, protected)
                    }
                }
                check(db.update(table, values, "$key=?",arrayOf(id)) == 1)
            }
        }
        migrate("entries","id",listOf("title","description","properties"),"entry")
        if (oldVersion == 2) migrate("entry_options","id",listOf("label"),"option")
        migrate("sync_state","name",listOf("value"),"state")
    }

    private fun upgradeLegacy(db: SQLiteDatabase) {
        val areas = createOptions(db).filter { it.kind == OptionKind.AREA }
            .associateBy { it.label.lowercase() }.toMutableMap()
        val areaKey = EntryField.AREA.name
        val legacy = db.rawQuery("SELECT id, properties FROM entries", null).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val properties = JSONObject(rows.getString(1))
                    if (properties.optString(areaKey).isNotBlank()) add(rows.getString(0) to properties)
                }
            }
        }
        for ((id, properties) in legacy) {
            val name = properties.getString(areaKey).trim()
            val option = areas.getOrPut(name.lowercase()) {
                ManagedOption.create(OptionKind.AREA, name).also { insertOption(db, it) }
            }
            properties.put(areaKey, option.id)
            val values = ContentValues().apply { put("properties", properties.toString()) }
            db.update("entries", values, "id = ?", arrayOf(id))
        }
    }

    private fun createOptions(db: SQLiteDatabase): List<ManagedOption> {
        db.execSQL(
            """
            CREATE TABLE entry_options (
                id TEXT NOT NULL PRIMARY KEY,
                kind TEXT NOT NULL,
                label TEXT NOT NULL,
                active INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE UNIQUE INDEX unique_active_option ON entry_options(kind, label COLLATE NOCASE) WHERE active = 1")
        return defaultManagedOptions().also { options -> options.forEach { insertOption(db, it) } }
    }

    private fun insertOption(db: SQLiteDatabase, option: ManagedOption) {
        val values = ContentValues().apply {
            put("id", option.id)
            put("kind", option.kind.name)
            put("label", seal("option/${option.id}",option.label))
            put("active", if (option.active) 1 else 0)
        }
        db.insertOrThrow("entry_options", null, values)
    }

    fun options(): List<ManagedOption> = readableDatabase.rawQuery(
        "SELECT id, kind, label, active FROM entry_options ORDER BY rowid",
        null,
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                add(ManagedOption(rows.getString(0), OptionKind.valueOf(rows.getString(1)), read("option/${rows.getString(0)}",rows.getString(2)), rows.getInt(3) == 1))
            }
        }
    }

    fun addOption(option: ManagedOption) = transaction {
        insertOption(writableDatabase, option)
        markChanged(listOf("option/${option.id}"))
    }

    fun renameOption(id: String, label: String) = transaction {
        val values = ContentValues().apply { put("label", seal("option/$id",label)) }
        writableDatabase.update("entry_options", values, "id = ? AND active = 1", arrayOf(id))
        markChanged(listOf("option/$id"))
    }

    fun removeOption(id: String) = transaction {
        val values = ContentValues().apply { put("active", 0) }
        writableDatabase.update("entry_options", values, "id = ? AND active = 1", arrayOf(id))
        markChanged(listOf("option/$id"))
    }

    fun entryIds(): Set<UUID> = readableDatabase.rawQuery("SELECT id FROM entries",null).use { rows ->
        buildSet { while (rows.moveToNext()) add(UUID.fromString(rows.getString(0))) }
    }

    fun entries(): List<PlannerEntry> = readableDatabase.rawQuery(
        "SELECT id, type, title, description, properties, in_inbox FROM entries ORDER BY rowid DESC",
        null,
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val prefix = "entry/${rows.getString(0)}/"
                val fields = JSONObject(read(prefix+"properties",rows.getString(4)))
                add(
                    PlannerEntry(
                        id = UUID.fromString(rows.getString(0)),
                        type = EntryType.valueOf(rows.getString(1)),
                        title = read(prefix+"title",rows.getString(2)),
                        description = read(prefix+"description",rows.getString(3)),
                        properties = buildMap {
                            for (name in fields.keys()) {
                                val field = fieldsByName[name] ?: continue
                                fields.optString(name).takeIf { it.isNotEmpty() }?.let { put(field,it) }
                            }
                        },
                        inInbox = rows.getInt(5) == 1,
                    ),
                )
            }
        }
    }

    private fun entryValues(entry: PlannerEntry, previous: PlannerEntry? = null): ContentValues {
        return ContentValues().apply {
            if (previous == null) put("id", entry.id.toString())
            if (entry.type != previous?.type) put("type", entry.type.name)
            if (entry.title != previous?.title) put("title", seal("entry/${entry.id}/title",entry.title))
            if (entry.description != previous?.description)
                put("description", seal("entry/${entry.id}/description",entry.description))
            if (entry.properties != previous?.properties) {
                val fields = JSONObject()
                entry.properties.forEach { (field, value) -> fields.put(field.name, value) }
                put("properties", seal("entry/${entry.id}/properties",fields.toString()))
            }
            if (entry.inInbox != previous?.inInbox) put("in_inbox", if (entry.inInbox) 1 else 0)
        }
    }

    fun save(entry: PlannerEntry) = saveAll(listOf(entry))

    fun saveAll(entries: List<PlannerEntry>, track: Boolean = true, previous: Map<UUID,PlannerEntry> = emptyMap()) {
        if (entries.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (track) markChanged(entries.map { "entry/${it.id}" })
            advanceRevision()
            for (entry in entries) {
                val old = previous[entry.id]
                val values = entryValues(entry,old)
                if (values.size() == 0) continue
                if (db.update("entries", values, "id = ?", arrayOf(entry.id.toString())) == 0) {
                    check(old == null)
                    db.insertOrThrow("entries", null, values)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteEntries(targets: List<PlannerEntry>) = transaction {
        if (targets.isEmpty()) return@transaction
        val db = writableDatabase
        val rows = entries()
        val byId = rows.associateBy { it.id }
        val deleted = targets.associateBy { it.id.toString() }
        for (entry in targets) {
            check(entry.isArchived || entry.inInbox || entry.type != EntryType.IDEA)
            check(byId[entry.id] == entry)
        }
        for (id in deleted.keys) {
            check(db.delete("entries","id=?",arrayOf(id)) == 1)
        }
        // Evaluate all links against the original rows, even if the batch includes
        // both a parent and its child. Never detach a historical archive record.
        val changed = deleted.keys.mapTo(mutableListOf()) { "entry/$it" }
        for (row in rows) {
            if (row.isArchived || row.id.toString() in deleted) continue
            val fields = row.properties.filterNot { (key, value) ->
                when (key) {
                    EntryField.GOAL, EntryField.SUPER_GOAL -> deleted[value]?.type == EntryType.GOAL
                    EntryField.SUPER_PROJECT -> deleted[value]?.type == EntryType.PROJECT
                    EntryField.PROJECT -> deleted[value]?.type.let { it == EntryType.PROJECT || it == EntryType.TASK }
                    else -> false
                }
            }
            if (fields.size == row.properties.size) continue
            val values = entryValues(row.copy(properties=fields),row)
            check(db.update("entries",values,"id=?",arrayOf(row.id.toString())) == 1)
            changed.add("entry/${row.id}")
        }
        advanceRevision()
        markChanged(changed)
    }
}

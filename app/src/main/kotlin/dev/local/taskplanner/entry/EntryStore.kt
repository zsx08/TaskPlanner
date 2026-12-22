package dev.local.taskplanner.entry

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.local.taskplanner.sync.Vault
import org.json.JSONObject
import java.util.UUID

internal class EntryStore(context: Context) : SQLiteOpenHelper(context, "planner.db", null, 3) {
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

    fun applySnapshot(records: List<PlannerEntry>, options: List<ManagedOption>) {
        val db = writableDatabase
        check(db.inTransaction())
        val retained = records.mapTo(hashSetOf()) { it.id }
        for (entry in entries()) if (entry.id !in retained) {
            db.delete("entries", "id=?", arrayOf(entry.id.toString()))
        }
        saveAll(records.asReversed(), track = false)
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
                        properties = EntryField.entries.mapNotNull { field ->
                            fields.optString(field.name).takeIf { it.isNotEmpty() }
                                ?.let { field to it }
                        }.toMap(),
                        inInbox = rows.getInt(5) == 1,
                    ),
                )
            }
        }
    }

    private fun entryValues(entry: PlannerEntry): ContentValues {
        val fields = JSONObject()
        entry.properties.forEach { (field, value) -> fields.put(field.name, value) }
        return ContentValues().apply {
            put("id", entry.id.toString())
            put("type", entry.type.name)
            put("title", seal("entry/${entry.id}/title",entry.title))
            put("description", seal("entry/${entry.id}/description",entry.description))
            put("properties", seal("entry/${entry.id}/properties",fields.toString()))
            put("in_inbox", if (entry.inInbox) 1 else 0)
        }
    }

    fun save(entry: PlannerEntry) = saveAll(listOf(entry))

    fun saveAll(entries: List<PlannerEntry>, track: Boolean = true) {
        if (entries.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (track) markChanged(entries.map { "entry/${it.id}" })
            for (entry in entries) {
                val values = entryValues(entry)
                if (db.update("entries", values, "id = ?", arrayOf(entry.id.toString())) == 0) {
                    db.insertOrThrow("entries", null, values)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteEntry(entry: PlannerEntry): List<PlannerEntry> {
        val db = writableDatabase
        val id = entry.id.toString()
        db.beginTransaction()
        try {
            check(entry.isArchived || entry.inInbox || entry.type != EntryType.IDEA)
            check(entries().any { it == entry })
            val deleted = db.delete("entries", "id = ? AND type = ?", arrayOf(id, entry.type.name))
            check(deleted == 1)
            // Detach direct links only. Deleting a goal keeps each project's own tasks intact.
            val links = when(entry.type) {
                EntryType.GOAL -> listOf(EntryField.GOAL, EntryField.SUPER_GOAL)
                EntryType.PROJECT -> listOf(EntryField.PROJECT, EntryField.SUPER_PROJECT)
                EntryType.TASK -> listOf(EntryField.PROJECT)
                else -> emptyList()
            }
            val changed = mutableListOf("entry/$id")
            val remaining = entries().map { item ->
                val link = links.find { item.properties[it] == id }
                if (link == null || item.isArchived) return@map item
                changed.add("entry/${item.id}")
                val detached = item.copy(properties = item.properties - link)
                check(db.update("entries", entryValues(detached), "id = ?", arrayOf(item.id.toString())) == 1)
                detached
            }
            markChanged(changed)
            db.setTransactionSuccessful()
            return remaining
        } finally {
            db.endTransaction()
        }
    }
}

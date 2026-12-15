package dev.local.taskplanner.sync

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

// The local key is independent of the portable pairing key. Rotation of a pairing
// code must never make this device's database or its on-device snapshots unreadable.
internal object Vault {
    @Volatile private var cached: DataKey? = null

    @Synchronized fun local(context: Context): DataKey {
        cached?.let { return it }
        val prefs = context.getSharedPreferences("planner-sync", 0)
        val wrapped = prefs.getString("vault-v1", null)
        val key = if (wrapped != null) DataKey.fromCode(DataKey.unwrapLogin(wrapped).removePrefix("local:"))
        else {
            val created = DataKey.generate()
            val secret = DataKey.wrapLogin("local:" + created.code())
            check(prefs.edit().putString("vault-v1", secret).commit())
            check(DataKey.unwrapLogin(secret) == "local:" + created.code())
            created
        }
        cached = key
        return key
    }
}

internal fun retention(names: List<String>): Set<String> =
    (names.filter { it.startsWith("day-") }.sortedDescending().take(7) +
        names.filter { it.startsWith("week-") }.sortedDescending().take(4)).toSet()

internal class History(private val context: Context) {
    private val folder = File(context.noBackupFilesDir, "planner-history")
    private val pattern = Regex("(day|week)-[0-9]{4}-[0-9]{2}-[0-9]{2}")
    fun names() = folder.list().orEmpty().filter { pattern.matches(it) }.sortedDescending()
    private fun file(name: String): AtomicFile {
        require(pattern.matches(name))
        return AtomicFile(File(folder, name))
    }
    fun read(name: String): Records {
        val encoded = file(name).readFully().toString(Charsets.UTF_8)
        return Vault.local(context).unlock("history/$name", encoded).decodeRecords().also { it.toData() }
    }
    fun capture(force: Boolean = false) = synchronized(History::class.java) {
        val today = LocalDate.now()
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val pending = listOf("day-$today", "week-$monday").filter {
            !file(it).baseFile.exists() || force && it.startsWith("day-")
        }
        if (pending.isEmpty()) return@synchronized
        val data = LocalReplica(context).current()
        data.toData()
        check(folder.isDirectory || folder.mkdirs())
        for (name in pending) {
            val bytes = Vault.local(context).lock("history/$name",data.encode()).toByteArray()
            val dest = file(name)
            val stream = dest.startWrite()
            try {
                stream.write(bytes)
                dest.finishWrite(stream)
            } catch (e: Exception) {
                dest.failWrite(stream)
                throw e
            }
            check(read(name) == data)
        }
        val all = names()
        for (old in all - retention(all)) file(old).delete()
    }
}

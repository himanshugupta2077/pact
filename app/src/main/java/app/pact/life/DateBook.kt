package app.pact.life

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID

/**
 * The important dates, kept as one file in Pact's private storage. Every change is written at
 * once: there is nothing to save by hand.
 */
class DateBook(private val file: File, private val onChange: (ids: Set<String>) -> Unit = {}) {
    private val _dates = MutableStateFlow(read())
    val dates: StateFlow<List<ImportantDate>> = _dates

    fun get(id: String): ImportantDate? = _dates.value.firstOrNull { it.id == id }

    /** Adds it, or replaces the one with the same id. */
    @Synchronized
    fun save(date: ImportantDate) {
        val clean = date.copy(
            title = date.title.trim(),
            remindDays = Dates.normalRemind(date.remindDays),
            remindAt = Dates.normalLeads(date.remindAt),
        )
        val now = _dates.value
        if (now.any { it == clean }) return
        store(if (now.any { it.id == clean.id }) now.map { if (it.id == clean.id) clean else it } else now + clean, setOf(clean.id))
    }

    @Synchronized
    fun delete(id: String) {
        if (get(id) != null) store(_dates.value.filter { it.id != id }, setOf(id))
    }

    /** After a reinstall: takes back the dates the server kept that this phone doesn't have. */
    @Synchronized
    fun adopt(kept: List<ImportantDate>): Int {
        val have = _dates.value.map { it.id }.toSet()
        val missing = kept.filter { it.id !in have }
        if (missing.isNotEmpty()) store(_dates.value + missing, missing.map { it.id }.toSet())
        return missing.size
    }

    /**
     * Dates from somewhere else (an import from the Mac). One that came from the same [ImportantDate.source]
     * before is updated in place and keeps its id, its comment and its reminders; the rest are added.
     * A reminder at a set time that the import brings is added to the ones already there.
     */
    @Synchronized
    fun merge(incoming: List<ImportantDate>): Int {
        var list = _dates.value
        val touched = HashSet<String>()
        for (d in incoming) {
            val old = list.firstOrNull { d.source.isNotEmpty() && it.source == d.source } ?: list.firstOrNull { it.id == d.id }
            val merged = old?.let {
                d.copy(
                    id = it.id,
                    note = it.note.ifEmpty { d.note },
                    remindDays = it.remindDays,
                    remindAt = Dates.normalLeads(it.remindAt + d.remindAt),
                )
            } ?: d
            if (merged == old) continue
            list = if (old == null) list + merged else list.map { if (it === old) merged else it }
            touched += merged.id
        }
        if (touched.isNotEmpty()) store(list, touched)
        return touched.size
    }

    private fun store(list: List<ImportantDate>, ids: Set<String>) {
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".new")
        temp.writeText(Dates.write(list))
        if (!temp.renameTo(file)) {
            file.writeText(Dates.write(list))
            temp.delete()
        }
        _dates.value = list
        onChange(ids)
    }

    private fun read(): List<ImportantDate> {
        if (!file.isFile) return emptyList()
        val parsed = Dates.parse(runCatching { file.readText() }.getOrDefault(""))
        if (parsed != null) return parsed
        // Unreadable: set it aside so the next change doesn't write over it.
        file.renameTo(File(file.path + ".unreadable-" + System.currentTimeMillis()))
        return emptyList()
    }

    companion object {
        fun newId(): String = UUID.randomUUID().toString()
    }
}

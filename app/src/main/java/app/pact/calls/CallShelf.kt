package app.pact.calls

import android.content.Context
import app.pact.util.ModuleLog
import java.io.File

/** The recordings on this phone, for listening to, sorting, commenting on and deleting. */
object CallShelf {
    data class Item(val call: CallBook.Call, val file: File) {
        val stamp get() = call.stamp
        val startMs get() = CallBook.startMs(call.stamp)

        /** Near enough for a list: the audio is written at a steady 64 kbit/s. */
        val seconds get() = file.length() / 8_000
        val title get() = call.who.ifEmpty { "Unknown caller" }
    }

    fun all(context: Context): List<Item> =
        CallWatch.folder(context).listFiles { f -> f.name.endsWith(".m4a") }.orEmpty().sortedByDescending { it.name }.mapNotNull { file ->
            val stamp = CallBook.stampOf(file.name) ?: return@mapNotNull null
            val call = CallBook.get(context, stamp)
            Item(call.copy(app = call.app.ifEmpty { file.nameWithoutExtension.drop(20) }), file)
        }

    fun comment(context: Context, stamp: String, text: String) {
        val clean = text.trim()
        if (CallBook.get(context, stamp).comment == clean) return
        CallBook.update(context, stamp) { it.copy(comment = clean, told = false) }
        CallSender.kick(context)
    }

    /** This call only. A person's other calls keep their folder. */
    fun sort(context: Context, stamp: String, category: CallCategory) {
        CallBook.update(context, stamp) { it.copy(category = category.label, told = false) }
        CallSender.kick(context)
    }

    /** Gone from the phone now, and from the Mac (to its Trash) as soon as it can be reached. */
    fun delete(context: Context, item: Item) {
        CallSender.forget(context, item.file.nameWithoutExtension)
        drop(context, item.stamp, item.file)
        ModuleLog.log(context, CallWatch.MODULE, "${item.stamp} deleted by hand")
        CallSender.kick(context)
    }

    /** Takes one recording off the phone, and what is known about the call when it was its only one. */
    internal fun drop(context: Context, stamp: String, file: File) {
        file.delete()
        File(context.cacheDir, "to-send-${file.name}").delete()
        File(context.cacheDir, "playing-${file.name}").delete()
        val left = CallWatch.folder(context).listFiles { f -> f.name.startsWith(stamp) }.orEmpty()
        if (left.isEmpty()) {
            CallBook.remove(context, stamp)
            CallWatch.dismissQuestion(context, stamp)
        }
    }
}

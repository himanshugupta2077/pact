package app.pact.util

import android.content.Context
import java.io.File
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

/** A short per-module log in files/<module>.log, newest last, for the module pages and the Mac. */
object ModuleLog {
    private const val MAX_BYTES = 64 * 1024

    @Synchronized
    fun log(context: Context, module: String, text: String) {
        val file = File(context.filesDir, "$module.log")
        runCatching {
            if (file.length() > MAX_BYTES) {
                val keep = file.readLines().takeLast(200)
                file.writeText(keep.joinToString("\n", postfix = "\n"))
            }
            file.appendText("${OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS)} $text\n")
        }
    }

    @Synchronized
    fun tail(context: Context, module: String, lines: Int = 30): List<String> {
        val file = File(context.filesDir, "$module.log")
        return runCatching { file.readLines().takeLast(lines).reversed() }.getOrDefault(emptyList())
    }
}

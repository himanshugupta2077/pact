package app.pact.life

import app.pact.PactApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * The last finance snapshot the phone fetched, kept in one file so the cube has numbers with no
 * network. The Mac writes the snapshot to the server; the phone only ever reads it.
 */
class FinanceStore(private val file: File) {
    private val state = MutableStateFlow(runCatching { Finances.parse(file.readText()) }.getOrNull())
    val finance: StateFlow<Finance?> = state

    /** Keeps [text] when it reads as a snapshot. True when the numbers changed. */
    @Synchronized
    fun take(text: String): Boolean {
        val read = Finances.parse(text) ?: return false
        if (read == state.value) return false
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".new")
        temp.writeText(text)
        if (!temp.renameTo(file)) {
            file.writeText(text)
            temp.delete()
        }
        state.value = read
        return true
    }
}

object FinanceSync {
    private const val NAME = "finance"

    /** A network call: run off the main thread. True when the server answered with a snapshot. */
    @Synchronized
    fun run(app: PactApp): Boolean {
        val url = LifeServer.url(NAME).takeIf { it.isNotBlank() } ?: return false
        val token = LifeServer.token(app) ?: return false
        val (code, body) = LifeServer.call("GET", url, token) ?: return false
        if (code != 200) return false
        app.finance.take(body)
        return true
    }
}

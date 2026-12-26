package app.pact.helper

/** Stretches of a call when the mic gave nothing, put together from one look a second. */
class MicBlocks {
    private class Stretch(val from: Long, var to: Long, val why: String)

    private val stretches = mutableListOf<Stretch>()
    private var open: Stretch? = null
    private var lastSecond = 0L

    /** [why] is null while the mic works. */
    @Synchronized
    fun add(second: Long, why: String?) {
        val now = open
        if (now != null && why == now.why) {
            now.to = second
        } else {
            open = why?.let { Stretch(lastSecond, second, it).also(stretches::add) }
        }
        lastSecond = second
    }

    /** Stretches of [SHORTEST] seconds or more, such as "18-189 blocked, 265-322 silent". */
    @Synchronized
    fun summary(): String = stretches.filter { it.to - it.from >= SHORTEST }
        .joinToString(", ") { "${it.from}-${it.to} ${it.why}" }

    private companion object {
        /** A mic that takes a moment to open, or a short pause under a noise filter, is not news. */
        const val SHORTEST = 5L
    }
}

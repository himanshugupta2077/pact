package app.pact.helper

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * What the recorder saw during one call, a line at a time, for finding faults days later. Only
 * audio facts: never a name, a number or a device's name. Pact collects the lines as they come,
 * so a recorder that dies leaves everything up to then.
 */
class CallTrace(private val seconds: () -> Double) {
    private val lines = ArrayList<String>()
    private val seen = HashMap<String, String>()

    @Synchronized
    fun add(text: String) {
        if (lines.size < MAX) lines += "%.1fs %s".format(java.util.Locale.ROOT, seconds(), text.replace('\n', ' ').replace('\t', ' '))
    }

    /** Only when it is different from last time. */
    @Synchronized
    fun change(what: String, value: String) {
        if (seen.put(what, value) != value) add("$what: $value")
    }

    /** Every line from number [from] on. */
    @Synchronized
    fun since(from: Int): List<String> = if (from < 0 || from >= lines.size) emptyList() else lines.subList(from, lines.size).toList()

    private companion object {
        const val MAX = 5_000
    }
}

/** How loud one side was over a stretch, and how much of it was exact silence. */
class Level {
    private var sum = 0.0
    private var peak = 0
    private var zeros = 0L
    private var count = 0L

    fun add(samples: ShortArray, channel: Int) {
        for (i in channel until samples.size step 2) {
            val v = samples[i].toInt()
            sum += v.toDouble() * v
            peak = maxOf(peak, kotlin.math.abs(v))
            if (v == 0) zeros++
            count++
        }
    }

    /** "-23 dB, peak -4 dB, 0% zero", then starts again. */
    fun take(): String {
        val text = if (count == 0L) "nothing" else
            "${db(sqrt(sum / count))} dB, peak ${db(peak.toDouble())} dB, ${zeros * 100 / count}% zero"
        sum = 0.0
        peak = 0
        zeros = 0
        count = 0
        return text
    }

    private fun db(value: Double) = if (value < 1) -96 else (20 * log10(value / 32_768)).toInt()
}

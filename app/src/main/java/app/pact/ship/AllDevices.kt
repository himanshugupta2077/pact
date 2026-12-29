package app.pact.ship

import android.content.Context
import android.util.Log
import app.pact.BuildConfig
import app.pact.PactApp
import app.pact.util.startOfDayMs
import app.pact.widget.ScreenWidget
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

/** One day across every device that uploads, split the way the Mac menu bar sorts it. */
data class AllDevicesDay(
    val day: String,
    val totalSeconds: Double,
    val classes: List<Part>,
    val devices: List<Device>,
    val top: List<Part>,
    val timePassSeconds: Double?,
    val timePassLimitSeconds: Double,
    val week: List<Pair<String, Double>>,
    val fetchedAtMs: Long,
    val categoryClasses: Map<String, String> = emptyMap(),
    val buckets: List<Bucket> = emptyList(),
    val categoryBuckets: Map<String, String> = emptyMap(),
) {
    data class Part(val id: String, val name: String, val seconds: Double)
    /** A sub-bucket (Business, People, Games...) or a class's general line, under [classId]. */
    data class Bucket(val id: String, val name: String, val classId: String, val seconds: Double)

    /** The biggest sub-buckets under one class, for a short line like "Business 1h · People 20m". */
    fun topBuckets(classId: String, limit: Int = 3): List<Bucket> =
        buckets.filter { it.classId == classId && it.seconds >= 60 }.sortedByDescending { it.seconds }.take(limit)
    data class Device(
        val label: String,
        val seconds: Double,
        val updatedAt: String?,
        val id: String = "",
        val classes: Map<String, Double> = emptyMap(),
        val buckets: Map<String, Double> = emptyMap(),
    )

    val isToday: Boolean get() = day == LocalDate.now(ZoneId.systemDefault()).toString()
}

/**
 * Reads GET /summary from the receiver the phone already uploads to (same host, same token).
 * The answer is cached, so the dashboard and the widget show the last good day offline.
 */
object AllDevices {
    private const val TAG = "PactAll"
    private const val PREFS = "pact_all_devices"
    private const val KEY_JSON = "summary"
    private const val KEY_AT = "fetched_at"

    private val summaryUrl: String
        get() = BuildConfig.SHIP_UPLOAD_URL.trim().let { url ->
            if (url.isBlank()) "" else url.substringBeforeLast("/activity").trimEnd('/') + "/summary"
        }

    /** Network call: run off the main thread. Returns true when a fresh day was cached. */
    fun refresh(context: Context): Boolean {
        val base = summaryUrl
        if (base.isBlank()) return false
        val token = File(context.filesDir, "ship/token").takeIf { it.isFile }?.readText()?.trim()
        if (token == null || token.length < 16) return false
        val day = LocalDate.now(ZoneId.systemDefault()).toString()
        val conn = (URL("$base?day=$day").openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        val text = try {
            if (conn.responseCode !in 200..299) {
                Log.i(TAG, "summary http ${conn.responseCode}")
                return false
            }
            conn.inputStream.bufferedReader().readText()
        } catch (e: Exception) {
            Log.i(TAG, "summary failed: ${e.message}")
            return false
        } finally {
            conn.disconnect()
        }
        if (runCatching { parse(text, 0L) }.isFailure) return false
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_JSON, text)
            .putLong(KEY_AT, System.currentTimeMillis())
            .apply()
        ScreenWidget.updateAll(context)
        return true
    }

    fun cached(context: Context): AllDevicesDay? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val text = prefs.getString(KEY_JSON, null) ?: return null
        return runCatching { parse(text, prefs.getLong(KEY_AT, 0L)) }.getOrNull()
    }

    fun parse(text: String, fetchedAtMs: Long): AllDevicesDay {
        val root = JSONObject(text)
        fun parts(key: String, idKey: String): List<AllDevicesDay.Part> {
            val array = root.optJSONArray(key) ?: return emptyList()
            return (0 until array.length()).map { i ->
                val row = array.getJSONObject(i)
                AllDevicesDay.Part(row.optString(idKey), row.optString("name"), row.optDouble("seconds", 0.0))
            }
        }
        val classes = parts("classes", "id")
        val timePassId = root.optString("time_pass_class").takeIf { it.isNotBlank() && it != "null" }
        val devices = root.optJSONArray("devices")?.let { array ->
            (0 until array.length()).map { i ->
                val row = array.getJSONObject(i)
                val classes = row.optJSONObject("classes")
                AllDevicesDay.Device(
                    label = row.optString("label", "Device"),
                    seconds = row.optDouble("seconds", 0.0),
                    updatedAt = row.optString("updated_at").takeIf { it.isNotBlank() && it != "null" },
                    id = row.optString("id"),
                    classes = classes?.keys()?.asSequence()?.associateWith { classes.optDouble(it, 0.0) }.orEmpty(),
                    buckets = row.optJSONObject("buckets")?.let { b ->
                        b.keys().asSequence().associateWith { b.optDouble(it, 0.0) }
                    }.orEmpty(),
                )
            }
        }.orEmpty()
        val week = root.optJSONArray("week")?.let { array ->
            (0 until array.length()).map { i ->
                val row = array.getJSONObject(i)
                row.optString("day") to row.optDouble("seconds", 0.0)
            }
        }.orEmpty()
        return AllDevicesDay(
            day = root.getString("day"),
            totalSeconds = root.optDouble("screen_seconds", 0.0),
            classes = classes,
            devices = devices,
            top = parts("top", "class"),
            timePassSeconds = timePassId?.let { id -> classes.firstOrNull { it.id == id }?.seconds },
            timePassLimitSeconds = root.optDouble("time_pass_limit_seconds", 3600.0),
            week = week,
            fetchedAtMs = fetchedAtMs,
            categoryClasses = root.optJSONObject("category_classes")?.let { map ->
                map.keys().asSequence().associateWith { map.optString(it) }
            }.orEmpty(),
            buckets = root.optJSONArray("buckets")?.let { array ->
                (0 until array.length()).map { i ->
                    val row = array.getJSONObject(i)
                    AllDevicesDay.Bucket(row.optString("id"), row.optString("name"), row.optString("class"), row.optDouble("seconds", 0.0))
                }
            }.orEmpty(),
            categoryBuckets = root.optJSONObject("category_buckets")?.let { map ->
                map.keys().asSequence().associateWith { map.optString(it) }
            }.orEmpty(),
        )
    }

    /**
     * The cached day with this phone's line replaced by its live usage, so the phone part
     * never waits for an upload. Other devices stay as of the last fetch. A cache from an
     * earlier day keeps only the phone.
     */
    fun live(context: Context): AllDevicesDay? {
        val phone = phoneNow(context) ?: return cached(context)
        return withLocalPhone(cached(context), PhoneShip(context).deviceId(), phone.perCategory)
    }

    /** This phone's seconds so far today by category, and the category in front at [atMs] (null when it is locked or off). */
    class PhoneNow(val perCategory: Map<String, Double>, val front: String?, val atMs: Long)

    fun phoneNow(context: Context): PhoneNow? {
        val pact = context.applicationContext as PactApp
        val now = System.currentTimeMillis()
        val spans = runCatching { pact.usage.foregroundSpans(startOfDayMs(now), now) }.getOrNull() ?: return null
        val perCategory = HashMap<String, Double>()
        for (span in mergeSpans(spans)) {
            val category = categoryFor(span.packageName, labelOf(context, span.packageName))
            perCategory[category] = (perCategory[category] ?: 0.0) + (span.endMs - span.startMs) / 1000.0
        }
        // A stretch still open is cut at now; any other ended earlier.
        val front = frontPackage(spans, now)?.let { categoryFor(it, labelOf(context, it)) }
        return PhoneNow(perCategory, front, now)
    }

    private val labels = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun labelOf(context: Context, packageName: String): String = labels.getOrPut(packageName) {
        val pm = context.packageManager
        runCatching { pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString() }
            .getOrDefault(packageName.substringAfterLast('.'))
    }
}

/** Pure part of [AllDevices.live]: swap the phone's row and class totals for local numbers. */
fun withLocalPhone(
    cached: AllDevicesDay?,
    phoneId: String,
    perCategory: Map<String, Double>,
    today: String = LocalDate.now(ZoneId.systemDefault()).toString(),
): AllDevicesDay {
    val base = cached?.takeIf { it.day == today }
    val classIds = base?.classes?.map { it.id } ?: listOf("work", "personal", "time-pass")
    val names = base?.classes?.associate { it.id to it.name }
        ?: mapOf("work" to "Work", "personal" to "Personal", "time-pass" to "Time-pass")
    val fallback = if ("personal" in classIds) "personal" else classIds.first()
    val sorting = cached?.categoryClasses.orEmpty()
    val bucketOf = cached?.categoryBuckets.orEmpty()
    val phoneClasses = HashMap<String, Double>()
    val phoneBuckets = HashMap<String, Double>()
    for ((category, seconds) in perCategory) {
        val klass = sorting[category]?.takeIf { it in classIds } ?: fallback
        phoneClasses[klass] = (phoneClasses[klass] ?: 0.0) + seconds
        val bucket = bucketOf[category] ?: klass
        phoneBuckets[bucket] = (phoneBuckets[bucket] ?: 0.0) + seconds
    }
    val phoneSeconds = perCategory.values.sum()
    val others = base?.devices.orEmpty().filter { it.id != phoneId }
    val stamp = java.time.OffsetDateTime.now().withNano(0).toString()
    val phone = AllDevicesDay.Device("Phone", phoneSeconds, stamp, phoneId, phoneClasses, phoneBuckets)
    val devices = (others + phone).sortedByDescending { it.seconds }
    val classes = classIds.map { id ->
        AllDevicesDay.Part(id, names[id] ?: id, others.sumOf { it.classes[id] ?: 0.0 } + (phoneClasses[id] ?: 0.0))
    }
    val meta = cached?.buckets.orEmpty()
    val buckets = meta.map { b ->
        b.copy(seconds = others.sumOf { it.buckets[b.id] ?: 0.0 } + (phoneBuckets[b.id] ?: 0.0))
    }
    val timePassId = if (cached?.timePassSeconds != null || base == null) "time-pass" else null
    return AllDevicesDay(
        day = today,
        totalSeconds = devices.sumOf { it.seconds },
        classes = classes,
        devices = devices,
        top = base?.top.orEmpty(),
        timePassSeconds = timePassId?.let { id -> classes.firstOrNull { it.id == id }?.seconds },
        timePassLimitSeconds = cached?.timePassLimitSeconds ?: 3600.0,
        week = base?.week.orEmpty(),
        fetchedAtMs = cached?.fetchedAtMs ?: 0L,
        categoryClasses = sorting,
        buckets = buckets,
        categoryBuckets = bucketOf,
    )
}

/** "6h 12m", "45m", "0m". */
fun shortDuration(seconds: Double): String {
    val minutes = (seconds.coerceAtLeast(0.0) / 60).toLong()
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h > 0 && m > 0 -> "${h}h ${m}m"
        h > 0 -> "${h}h"
        else -> "${m}m"
    }
}

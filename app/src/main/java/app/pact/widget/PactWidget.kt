package app.pact.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Log
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import app.pact.R
import app.pact.ship.MacNap
import app.pact.ship.MacRemote
import app.pact.ship.MacSleep
import app.pact.ship.MacStatus
import app.pact.ship.RemoteState
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * The Pact widget: the Mac's header, the gauges of its menu bar's System tile (CPU load, memory,
 * CPU and GPU temperature), and a remote for what it plays and its volume. One widget that grows:
 * at 4x2 it is the remote, taller it adds the Mac. Android picks the layout for the size (Android 12+), and every
 * button is a real view, so taps land where they are drawn.
 *
 * Volume and media come straight from the Mac ([MacRemote]); a tap draws its result at once. The
 * picture only changes when Pact redraws it: every few seconds while the home screen shows
 * ([homeShowing]), else on a tap, at unlock and every 5 minutes. Anything old is greyed with its time.
 */
class PactWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        inBackground(context) {
            val app = context.applicationContext
            for (id in ids) render(app, manager, id)
            refreshIfStale(app)
        }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        inBackground(context) { render(context.applicationContext, manager, id) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != null && action.startsWith(ACTION_PREFIX)) {
            val what = action.removePrefix(ACTION_PREFIX)
            inBackground(context) {
                val app = context.applicationContext
                hook()
                if (what == "refresh") {
                    MacRemote.refreshNow(app)
                    MacStatus.refresh(app)
                } else {
                    MacRemote.tap(app, what)
                }
            }
            return
        }
        super.onReceive(context, intent)
    }

    private fun inBackground(context: Context, work: () -> Unit) {
        val pending = goAsync()
        Thread {
            try {
                runCatching(work)
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        private const val ACTION_PREFIX = "app.pact.PACT."
        private const val STALE_MS = 2 * 60_000L
        private val ACTIONS = listOf("refresh", "prev", "playpause", "next", "mute", "down", "up")

        private const val CREAM = 0xFFF4EFE6.toInt()
        private const val SECONDARY = 0x99F4EFE6.toInt()
        private const val DIM = 0x80F4EFE6.toInt()
        private const val FAINT = 0x59F4EFE6
        private const val GREY = 0xFF57544F.toInt()
        private const val INK = 0xFF0E0D0B.toInt()
        private const val GREEN = 0xFF30D158.toInt()
        private const val AMBER = 0xFFFFD60A.toInt()
        private const val BLUE = 0xFF4C8DF6.toInt()
        private const val ORANGE = 0xFFFF9F0A.toInt()
        private const val RED = 0xFFFF453A.toInt()

        /** How often the numbers move while the home screen shows; the Mac samples every 3 s. */
        private const val LIVE_MS = 5_000L
        /** After a miss (Mac asleep, no Tailscale) or with no widget placed, wait this long. */
        private const val LIVE_REST_MS = 60_000L
        @Volatile private var liveDue = 0L
        private val liveBusy = AtomicBoolean()

        /** The home screen is in front and the screen is on: called about twice a second, cheap until due. */
        fun homeShowing(context: Context) {
            if (SystemClock.elapsedRealtime() < liveDue || !liveBusy.compareAndSet(false, true)) return
            val app = context.applicationContext
            Thread {
                var rest = LIVE_REST_MS
                try {
                    if (MacRemote.configured && isPlaced(app)) {
                        val before = pictured(app)
                        if (MacRemote.live(app)) {
                            rest = LIVE_MS
                            if (pictured(app) != before) {
                                updateAll(app)
                                MacWidget.updateAll(app)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.i("PactWidget", "live: ${e.message}")
                } finally {
                    liveDue = SystemClock.elapsedRealtime() + rest
                    liveBusy.set(false)
                }
            }.start()
        }

        /** What the Mac's part of the widget says now, to redraw only when it changes. */
        private fun pictured(context: Context): Any {
            val now = System.currentTimeMillis()
            val report = MacStatus.cached(context)
            return listOf(macHeader(report, now, nap = MacSleep.showing(context, now)), macGauges(report, now), report?.disk?.let { diskText(it.free) })
        }

        /** Redraws whenever the remote changes, from whichever thread it answered on. */
        private fun hook() {
            if (MacRemote.onChange == null) MacRemote.onChange = { c ->
                updateAll(c)
                MacWidget.updateAll(c)
            }
        }

        private fun ids(context: Context): IntArray {
            val manager = AppWidgetManager.getInstance(context) ?: return IntArray(0)
            return manager.getAppWidgetIds(ComponentName(context, PactWidget::class.java))
        }

        fun isPlaced(context: Context): Boolean = ids(context).isNotEmpty()

        /** Asks the Mac when its last answer is over 2 minutes old and a widget is placed. Waits; off the main thread. */
        fun refreshIfStale(context: Context) {
            if (!isPlaced(context)) return
            hook()
            val cached = MacRemote.cached(context)
            if (cached == null || System.currentTimeMillis() - cached.fetchedAtMs > STALE_MS) {
                if (!MacRemote.refreshNow(context)) updateAll(context)
            }
        }

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            for (id in ids(context)) render(context, manager, id)
        }

        private fun render(context: Context, manager: AppWidgetManager, id: Int) {
            val data = Data.read(context)
            val views = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Android picks the largest layout that fits the widget, as the user resizes it.
                val sized = PACT_STEPS.associate { (height, parts) -> SizeF(200f, height.coerceAtLeast(1f)) to build(context, data, parts) }
                RemoteViews(sized + (SizeF(200f, ROOMY_DP) to build(context, data, PACT_STEPS.last().second, roomy = true)))
            } else {
                val height = manager.getAppWidgetOptions(id)?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) ?: 0
                build(context, data, pactParts(if (height > 0) height.toFloat() else 180f))
            }
            manager.updateAppWidget(id, views)
        }

        /** Everything one redraw needs, read once for all the layouts. */
        private class Data(
            val now: Long,
            val report: app.pact.ship.MacReport?,
            val remote: RemoteState?,
            val unreachable: Boolean,
            val nap: MacNap?,
            val gauges: List<Pair<Gauge, Bitmap>>,
            val cover: Bitmap,
            val accent: Int,
            val density: Float,
        ) {
            companion object {
                fun read(context: Context): Data {
                    val now = System.currentTimeMillis()
                    val remote = MacRemote.shown(context)
                    val density = context.resources.displayMetrics.density
                    val art = if (remote?.now != null) MacRemote.cover(context) else null
                    val (cover, accent) = coverPicture(art, remote, (62 * density).toInt(), density)
                    val report = MacStatus.cached(context)
                    return Data(
                        now = now,
                        report = report,
                        gauges = macGauges(report, now).map { it to gaugePicture(it, density) },
                        remote = remote,
                        unreachable = MacRemote.unreachable(context, now),
                        nap = MacSleep.showing(context, now),
                        cover = cover,
                        accent = accent,
                        density = density,
                    )
                }
            }
        }

        /** From this height the cover and title grow into the room. */
        private const val ROOMY_DP = 290f

        private fun build(context: Context, d: Data, parts: Set<PactPart>, roomy: Boolean = false): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.widget_pact)
            fun show(view: Int, on: Boolean) = v.setViewVisibility(view, if (on) View.VISIBLE else View.GONE)
            show(R.id.pact_header, PactPart.HEADER in parts)
            show(R.id.pact_sleep, PactPart.HEADER in parts && MacRemote.configured)
            show(R.id.pact_stats, PactPart.STATS in parts)
            show(R.id.pact_gauges, PactPart.GAUGES in parts)
            show(R.id.pact_gap_top, PactPart.HEADER in parts)
            show(R.id.pact_gap_bottom, PactPart.GAUGES in parts)

            // The Mac.
            v.setContentDescription(R.id.pact_header, macShortName(d.report?.name) + ", tap to refresh")
            val header = macHeader(d.report, d.now, nap = d.nap)
            show(R.id.pact_wifi, header.wifi)
            v.setInt(R.id.pact_wifi, "setImageAlpha", 160)
            // The stats line has the free disk; with the gauges it moves up beside the network.
            val disk = d.report?.disk?.takeIf { PactPart.GAUGES in parts && header.percent != null }
            val free = disk?.let { listOf(Piece(" · ${diskText(it.free)}", diskLevel(it.free).takeIf { l -> l > 0 } ?: Piece.DIM)) }.orEmpty()
            v.setTextViewText(R.id.pact_net, spans(header.net + free))
            v.setTextViewText(R.id.pact_battery, spans(header.battery))
            show(R.id.pact_battery, header.percent != null)
            show(R.id.pact_battery_icon, header.percent != null)
            header.percent?.let { v.setImageViewBitmap(R.id.pact_battery_icon, batteryIcon(it, colour(header.batteryTone), header.charging, d.density)) }
            val stats = macStatColumns(d.report, d.now)
            listOf(R.id.pact_cpu, R.id.pact_memory, R.id.pact_disk).forEachIndexed { i, view -> v.setTextViewText(view, spans(stats[i])) }

            if (PactPart.GAUGES in parts) d.gauges.forEachIndexed { i, (gauge, picture) ->
                v.setImageViewBitmap(GAUGE_PICTURES[i], picture)
                v.setTextViewText(GAUGE_LABELS[i], spans(listOf(Piece(gauge.title + "\n", if (gauge.grey) Piece.DIM else Piece.CREAM), Piece(gauge.detail, Piece.DIM))))
                v.setContentDescription(GAUGE_PICTURES[i], "${gauge.title} ${gauge.detail} ${gauge.value}")
            }

            v.setInt(R.id.pact_sleep_icon, "setColorFilter", if (d.nap != null) BLUE else CREAM)
            v.setInt(R.id.pact_sleep_icon, "setImageAlpha", if (d.nap != null) 255 else 160)

            // What it plays.
            val media = mediaText(d.remote, MacRemote.configured, d.unreachable, d.now, nap = d.nap)
            val off = media.grey
            v.setTextViewText(R.id.pact_title, media.title)
            v.setTextColor(R.id.pact_title, if (off) DIM else CREAM)
            v.setTextViewText(R.id.pact_artist, spans(media.under))
            v.setImageViewBitmap(R.id.pact_cover, d.cover)
            v.setInt(R.id.pact_cover, "setImageAlpha", if (off) 110 else 255)
            val playing = d.remote?.now?.playing == true
            v.setImageViewResource(R.id.pact_play_icon, if (playing) R.drawable.widget_ic_pause else R.drawable.widget_ic_play)
            // A colour filter ignores alpha, so greying is done with the image's own alpha.
            v.setInt(R.id.pact_play_circle, "setColorFilter", if (off) CREAM else d.accent)
            v.setInt(R.id.pact_play_circle, "setImageAlpha", if (off) 60 else 255)
            v.setInt(R.id.pact_play_icon, "setColorFilter", if (off) CREAM else INK)
            v.setInt(R.id.pact_play_icon, "setImageAlpha", if (off) 110 else 255)
            v.setContentDescription(R.id.pact_play, if (playing) "Pause" else "Play")
            for (view in listOf(R.id.pact_prev_icon, R.id.pact_next_icon, R.id.pact_down_icon, R.id.pact_up_icon, R.id.pact_speaker)) {
                v.setInt(view, "setImageAlpha", if (off) 90 else 255)
            }
            if (roomy && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val dip = android.util.TypedValue.COMPLEX_UNIT_DIP
                v.setViewLayoutHeight(R.id.pact_media, 66f, dip)
                v.setViewLayoutWidth(R.id.pact_cover, 62f, dip)
                v.setViewLayoutHeight(R.id.pact_cover, 62f, dip)
                v.setTextViewTextSize(R.id.pact_title, android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
                v.setTextViewTextSize(R.id.pact_artist, android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                v.setViewLayoutHeight(R.id.pact_volume, 42f, dip)
            }

            // Its volume.
            val remote = d.remote
            val muted = remote?.muted == true
            v.setImageViewResource(R.id.pact_speaker, if (muted) R.drawable.widget_ic_volume_off else R.drawable.widget_ic_volume)
            v.setTextViewText(R.id.pact_level, volumeLabel(remote))
            v.setTextColor(R.id.pact_level, if (off) DIM else if (muted) AMBER else CREAM)
            val level = if (muted) 0 else ((remote?.volume ?: 0f) * 1000).toInt()
            v.setProgressBar(R.id.pact_bar, 1000, level, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                v.setColorStateList(R.id.pact_bar, "setProgressTintList", ColorStateList.valueOf(if (off) GREY else d.accent))
            }
            v.setContentDescription(R.id.pact_mute, if (muted) "Unmute, volume ${volumeLabel(remote)}" else "Mute, volume ${volumeLabel(remote)}")

            // Taps.
            for (action in ACTIONS) {
                val target = when (action) {
                    "prev" -> R.id.pact_prev
                    "playpause" -> R.id.pact_play
                    "next" -> R.id.pact_next
                    "mute" -> R.id.pact_mute
                    "down" -> R.id.pact_down
                    "up" -> R.id.pact_up
                    else -> R.id.pact_track
                }
                v.setOnClickPendingIntent(target, broadcast(context, action))
            }
            v.setOnClickPendingIntent(R.id.pact_header, broadcast(context, "refresh"))
            v.setOnClickPendingIntent(R.id.pact_gauges, broadcast(context, "refresh"))
            v.setOnClickPendingIntent(
                R.id.pact_sleep,
                PendingIntent.getActivity(
                    context, 41, Intent(context, MacSleepActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            return v
        }

        private fun broadcast(context: Context, action: String): PendingIntent {
            val intent = Intent(context, PactWidget::class.java).setAction(ACTION_PREFIX + action)
            return PendingIntent.getBroadcast(
                context, 30 + ACTIONS.indexOf(action), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        private fun spans(pieces: List<Piece>): CharSequence {
            val out = SpannableStringBuilder()
            for (p in pieces) {
                val start = out.length
                out.append(p.text)
                out.setSpan(ForegroundColorSpan(colour(p.tone)), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            return out
        }

        private fun colour(tone: Int): Int = when (tone) {
            Piece.CREAM -> CREAM
            Piece.SECONDARY -> SECONDARY
            Piece.DIM -> DIM
            Piece.FAINT -> FAINT
            Piece.GREEN -> GREEN
            -1 -> BLUE
            1 -> AMBER
            2 -> ORANGE
            3 -> RED
            else -> SECONDARY
        }

        /**
         * The cover with rounded corners, and the colour the play button and volume bar take from
         * it. Without a cover: a tile in a colour of its own for the app, with its first letter.
         */
        fun coverPicture(art: Bitmap?, remote: RemoteState?, sizePx: Int, density: Float): Pair<Bitmap, Int> {
            val size = sizePx.coerceAtLeast(8)
            val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
            val radius = 10f * density
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (art != null) {
                val shader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                val scale = size / minOf(art.width, art.height).toFloat()
                shader.setLocalMatrix(Matrix().apply {
                    setScale(scale, scale)
                    postTranslate((size - art.width * scale) / 2, (size - art.height * scale) / 2)
                })
                paint.shader = shader
                canvas.drawRoundRect(rect, radius, radius, paint)
                return out to accentOf(art)
            }
            val now = remote?.now
            val seed = now?.app ?: now?.title
            if (seed == null) {
                paint.color = 0x14F4EFE6
                canvas.drawRoundRect(rect, radius, radius, paint)
                drawGlyph(canvas, "♪", size, DIM)
                return out to CREAM
            }
            val hue = (abs(seed.hashCode()) % 360).toFloat()
            val top = Color.HSVToColor(floatArrayOf(hue, 0.45f, 0.62f))
            val bottom = Color.HSVToColor(floatArrayOf((hue + 40) % 360, 0.55f, 0.36f))
            paint.shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), top, bottom, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(rect, radius, radius, paint)
            drawGlyph(canvas, seed.trim().take(1).uppercase(), size, 0xE6FFFFFF.toInt())
            return out to Color.HSVToColor(floatArrayOf(hue, 0.35f, 0.92f))
        }

        private val GAUGE_PICTURES = listOf(R.id.pact_gauge_0, R.id.pact_gauge_1, R.id.pact_gauge_2, R.id.pact_gauge_3)
        private val GAUGE_LABELS = listOf(R.id.pact_gauge_label_0, R.id.pact_gauge_label_1, R.id.pact_gauge_label_2, R.id.pact_gauge_label_3)

        /** One gauge, 64 x 46 dp: the ring with its value inside, or the thermometer with its value beside it. */
        private fun gaugePicture(g: Gauge, density: Float): Bitmap {
            val w = 64 * density
            val h = 46 * density
            val out = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val fill = if (g.grey) GREY else if (g.level == 0) CREAM else colour(g.level)
            val track = 0x1FF4EFE6
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (g.grey) DIM else CREAM
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                fontFeatureSettings = "tnum"
                textSize = (if (g.thermometer) 16f else 13f) * density
            }
            fun baseline(y: Float) = y - (text.ascent() + text.descent()) / 2
            if (!g.thermometer) {
                val stroke = 4.5f * density
                val r = h / 2 - stroke / 2 - density / 2
                val ring = RectF(w / 2 - r, h / 2 - r, w / 2 + r, h / 2 + r)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = stroke
                paint.color = track
                c.drawOval(ring, paint)
                paint.strokeCap = Paint.Cap.ROUND
                paint.color = fill
                if (g.fraction > 0f) c.drawArc(ring, -90f, 360f * g.fraction, false, paint)
                text.textAlign = Paint.Align.CENTER
                c.drawText(g.value, w / 2, baseline(h / 2), text)
                return out
            }
            val bulb = 7.5f * density
            val tube = 4f * density
            val gap = 6 * density
            // The bulb and the value sit centred together.
            val cx = (w - (2 * bulb + gap + text.measureText(g.value))) / 2 + bulb
            val top = density
            val cy = h - bulb - density
            paint.color = track
            // One shape, so the see-through tube and bulb don't add up where they meet.
            val glass = android.graphics.Path().apply { addRoundRect(RectF(cx - tube, top, cx + tube, cy), tube, tube, android.graphics.Path.Direction.CW) }
            glass.op(android.graphics.Path().apply { addCircle(cx, cy, bulb, android.graphics.Path.Direction.CW) }, android.graphics.Path.Op.UNION)
            c.drawPath(glass, paint)
            paint.color = fill
            c.drawCircle(cx, cy, bulb - 2.4f * density, paint)
            val inner = tube - 1.9f * density
            val highest = top + 2 * density
            val level = (cy - bulb) - (cy - bulb - highest) * g.fraction
            c.drawRoundRect(RectF(cx - inner, level, cx + inner, cy), inner, inner, paint)
            c.drawText(g.value, cx + bulb + gap, baseline(h / 2), text)
            return out
        }

        /** A small battery: outline, a fill as full as the battery in its colour, and a bolt while charging. */
        private fun batteryIcon(percent: Int, colour: Int, charging: Boolean, density: Float): Bitmap {
            val w = 24 * density
            val h = 12 * density
            val out = Bitmap.createBitmap(w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val stroke = 1.2f * density
            val body = RectF(stroke / 2, stroke / 2, w - 2.6f * density, h - stroke / 2)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = stroke
            paint.color = 0x99F4EFE6.toInt()
            c.drawRoundRect(body, 3f * density, 3f * density, paint)
            paint.style = Paint.Style.FILL
            c.drawRoundRect(RectF(w - 2f * density, h * 0.32f, w, h * 0.68f), density, density, paint)
            val inset = 2.2f * density
            val inner = RectF(body.left + inset, body.top + inset, body.right - inset, body.bottom - inset)
            inner.right = inner.left + inner.width() * (percent.coerceIn(0, 100) / 100f).coerceAtLeast(0.08f)
            paint.color = if (charging) BLUE else colour
            c.drawRoundRect(inner, 1.4f * density, 1.4f * density, paint)
            if (charging) {
                val cx = body.centerX()
                val cy = body.centerY()
                val s = h * 0.36f
                val bolt = android.graphics.Path().apply {
                    moveTo(cx + s * 0.15f, cy - s)
                    lineTo(cx - s * 0.55f, cy + s * 0.12f)
                    lineTo(cx - s * 0.02f, cy + s * 0.12f)
                    lineTo(cx - s * 0.15f, cy + s)
                    lineTo(cx + s * 0.55f, cy - s * 0.12f)
                    lineTo(cx + s * 0.02f, cy - s * 0.12f)
                    close()
                }
                paint.color = CREAM
                c.drawPath(bolt, paint)
            }
            return out
        }

        private fun drawGlyph(canvas: Canvas, text: String, size: Int, color: Int) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                textSize = size * 0.46f
                typeface = Typeface.create("serif", Typeface.NORMAL)
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(text, size / 2f, size / 2f - (paint.ascent() + paint.descent()) / 2, paint)
        }

        /** The cover's average colour, made light enough to sit behind a dark icon. */
        private fun accentOf(art: Bitmap): Int {
            val one = Bitmap.createScaledBitmap(art, 1, 1, true).getPixel(0, 0)
            val hsv = FloatArray(3)
            Color.colorToHSV(one, hsv)
            // Grey covers stay cream; coloured ones keep their hue, softened.
            if (hsv[1] < 0.12f) return CREAM
            hsv[1] = hsv[1].coerceIn(0.25f, 0.55f)
            hsv[2] = 0.92f
            return Color.HSVToColor(hsv)
        }
    }
}

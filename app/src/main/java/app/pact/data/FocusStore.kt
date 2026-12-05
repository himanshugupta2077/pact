package app.pact.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Black-and-white screen, blocked websites, payment apps and the app-limits switch. */
class FocusStore(context: Context, private val lock: EditLock) {
    private val prefs = context.getSharedPreferences("pact_focus", Context.MODE_PRIVATE)

    private val _grayscale = MutableStateFlow(prefs.getBoolean(KEY_GRAYSCALE, false))
    val grayscale: StateFlow<Boolean> = _grayscale

    private val _colorApps = MutableStateFlow(run {
        // Apply once to existing installs while preserving later user choices.
        val saved = readSet(KEY_COLOR_APPS, emptySet())
        if (prefs.getBoolean("brawl_stars_color_added", false)) saved else {
            val next = saved + "com.supercell.brawlstars"
            prefs.edit().putStringSet(KEY_COLOR_APPS, next)
                .putBoolean("brawl_stars_color_added", true).apply()
            next
        }
    })
    val colorApps: StateFlow<Set<String>> = _colorApps

    private val _blockedSites = MutableStateFlow(readSet(KEY_SITES, DEFAULT_SITES))
    val blockedSites: StateFlow<Set<String>> = _blockedSites

    private val _appLimits = MutableStateFlow(prefs.getBoolean(KEY_APP_LIMITS, true))
    val appLimits: StateFlow<Boolean> = _appLimits

    private val _paymentApps = MutableStateFlow(readSet(KEY_PAYMENT_APPS, DEFAULT_PAYMENT_APPS))
    val paymentApps: StateFlow<Set<String>> = _paymentApps

    fun setGrayscale(on: Boolean) {
        if (!lock.isUnlocked()) return
        prefs.edit().putBoolean(KEY_GRAYSCALE, on).apply()
        _grayscale.value = on
    }

    /** Only from the Mac over USB (UsbControl), so it ignores the settings lock. */
    fun setAppLimits(on: Boolean) {
        prefs.edit().putBoolean(KEY_APP_LIMITS, on).apply()
        _appLimits.value = on
    }

    @Synchronized
    fun setKeepInColor(packageName: String, on: Boolean) {
        if (!lock.isUnlocked()) return
        val next = if (on) _colorApps.value + packageName else _colorApps.value - packageName
        prefs.edit().putStringSet(KEY_COLOR_APPS, next).apply()
        _colorApps.value = next
    }

    @Synchronized
    fun setPaymentApp(packageName: String, on: Boolean) {
        if (!lock.isUnlocked()) return
        val next = if (on) _paymentApps.value + packageName else _paymentApps.value - packageName
        prefs.edit().putStringSet(KEY_PAYMENT_APPS, next).apply()
        _paymentApps.value = next
    }

    /** Returns the stored host, or null when [raw] is not a usable domain. */
    @Synchronized
    fun addSite(raw: String): String? {
        if (!lock.isUnlocked()) return null
        val host = hostOf(raw) ?: return null
        if (!host.contains('.')) return null
        val next = _blockedSites.value + host
        prefs.edit().putStringSet(KEY_SITES, next).apply()
        _blockedSites.value = next
        return host
    }

    @Synchronized
    fun removeSite(host: String, bypassLock: Boolean = false) {
        if (!bypassLock && !lock.isUnlocked()) return
        val next = _blockedSites.value - host
        prefs.edit().putStringSet(KEY_SITES, next).apply()
        _blockedSites.value = next
    }

    /** The blocked entry that covers [host] (the domain itself or any subdomain). */
    fun blockedSiteFor(host: String): String? {
        val sites = _blockedSites.value
        var h = host
        while (true) {
            if (h in sites) return h
            val dot = h.indexOf('.')
            if (dot < 0 || dot == h.length - 1) return null
            h = h.substring(dot + 1)
        }
    }

    private fun readSet(key: String, fallback: Set<String>): Set<String> {
        if (!prefs.contains(key)) return fallback
        return prefs.getStringSet(key, fallback)?.toSet() ?: fallback
    }

    companion object {
        private const val KEY_GRAYSCALE = "grayscale"
        private const val KEY_COLOR_APPS = "color_apps"
        private const val KEY_SITES = "blocked_sites"
        private const val KEY_PAYMENT_APPS = "payment_apps"
        private const val KEY_APP_LIMITS = "app_limits"

        val DEFAULT_SITES = setOf(
            "youtube.com",
            "youtu.be",
            "instagram.com",
            "x.com",
            "twitter.com",
            "reddit.com",
        )

        /** Banking and UPI apps that refuse to run beside an accessibility service. */
        val DEFAULT_PAYMENT_APPS = setOf(
            "com.phonepe.app",
            "in.org.npci.upiapp",
            "net.one97.paytm",
            "com.google.android.apps.nbu.paisa.user",
            "com.dreamplug.androidapp",
            "com.csam.icici.bank.imobile",
            "com.hdfcbank.android.now",
            "com.sbi.lotusintouch",
        )

        /** Screens that stay in color inside apps that are otherwise black and white. */
        val COLOR_SCREENS = setOf(
            "com.whatsapp.mediaview.MediaViewActivity",
            "com.whatsapp.mediaview.single.SingleMediaViewActivity",
            "com.whatsapp.conversation.conversationrow.album.MediaAlbumActivity",
            "com.whatsapp.gallery.ui.MediaGalleryActivity",
            "com.whatsapp.camera.ui.CameraActivity",
            "com.whatsapp.camera.ui.LauncherCameraActivity",
            "com.whatsapp.mediacomposer.ui.app.MediaComposerActivity",
            "com.whatsapp.gallerypicker.ui.MediaPickerActivity",
        )

        /** "https://www.YouTube.com/watch?v=1" -> "youtube.com". */
        fun hostOf(raw: String?): String? {
            var s = raw?.trim()?.lowercase().orEmpty()
            if (s.isEmpty() || s.contains(' ')) return null
            s = s.substringAfter("://")
            s = s.substringBefore('/').substringBefore('?').substringBefore('#')
            s = s.substringAfter('@').substringBefore(':')
            s = s.removePrefix("www.").trimEnd('.')
            if (s.isEmpty() || s.any { !(it.isLetterOrDigit() || it == '.' || it == '-') }) return null
            return s
        }
    }
}

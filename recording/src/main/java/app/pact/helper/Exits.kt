package app.pact.helper

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Why this app's process ended the last times, as Android remembers it. */
object Exits {
    fun last(context: Context, count: Int = 3): String {
        if (Build.VERSION.SDK_INT < 30) return "exits not known"
        val exits = runCatching {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, count)
        }.getOrNull().orEmpty()
        if (exits.isEmpty()) return "no earlier exits"
        return "earlier exits: " + exits.joinToString("; ") {
            val at = Instant.ofEpochMilli(it.timestamp).atZone(ZoneId.systemDefault()).toLocalDateTime().truncatedTo(ChronoUnit.SECONDS)
            "$at ${reason(it.reason)}${it.description?.let { d -> " ($d)" }.orEmpty().take(120)}"
        }
    }

    fun installed(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "installed " + Instant.ofEpochMilli(info.lastUpdateTime).atZone(ZoneId.systemDefault()).toLocalDateTime().truncatedTo(ChronoUnit.SECONDS)
    }.getOrDefault("version not known")

    private fun reason(id: Int) = when (id) {
        ApplicationExitInfo.REASON_ANR -> "not responding"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_SIGNALED -> "killed by a signal"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by hand or an update"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "used too much"
        ApplicationExitInfo.REASON_EXIT_SELF -> "ended itself"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "updated"
        else -> "reason $id"
    }
}

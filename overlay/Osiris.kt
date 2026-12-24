package dev.originbridge

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import android.os.Process
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat

/**
 * Osiris: следит за здоровьем моста, чинит известные неполадки и считает сбои.
 * Это набор проверок по правилам: новые ошибки он только записывает в журнал.
 */
object Osiris {
    @Volatile var listenerConnected = false

    private var top: String? = null
    private var seen: String? = null
    private var lastQuery = 0L
    private var lastRebind = 0L

    private fun sp(c: Context) = c.getSharedPreferences("osiris", Context.MODE_PRIVATE)

    fun count(c: Context, key: String) {
        sp(c).edit().putInt(key, sp(c).getInt(key, 0) + 1).commit()
    }

    fun error(c: Context, where: String, e: Throwable) {
        count(c, "errors")
        val text = "Osiris: ошибка в $where: ${e.javaClass.simpleName} ${e.message.orEmpty().take(120)}"
        if (sp(c).getString("last_error", "") != text) EventLog.add(c, text)
        sp(c).edit().putString("last_error", text).apply()
    }

    fun hasUsageAccess(c: Context): Boolean {
        val ops = c.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Открыт ли сейчас плеер на экране. Без доступа к статистике всегда false. */
    fun isOnScreen(c: Context, player: String): Boolean {
        if (!c.getSystemService(PowerManager::class.java).isInteractive || !hasUsageAccess(c)) return false
        val now = System.currentTimeMillis()
        val events = c.getSystemService(UsageStatsManager::class.java)
            .queryEvents(if (lastQuery == 0L) now - 3_600_000 else lastQuery - 2000, now)
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) top = event.packageName
        }
        lastQuery = now
        if (top != seen) {
            seen = top
            EventLog.add(c, "Osiris: на экране " + (top ?: "неизвестно"))
        }
        return top == player
    }

    /** Если система отключила слушателя уведомлений, просим переподключить. */
    fun heal(c: Context) {
        val granted = NotificationManagerCompat.getEnabledListenerPackages(c).contains(c.packageName)
        val now = System.currentTimeMillis()
        if (granted && !listenerConnected && now - lastRebind > 30_000) {
            lastRebind = now
            NotificationListenerService.requestRebind(ComponentName(c, SessionListenerService::class.java))
            count(c, "repairs")
            EventLog.add(c, "Osiris: переподключаю доступ к уведомлениям")
        }
    }

    fun report(c: Context): String {
        val problems = mutableListOf<String>()
        if (!NotificationManagerCompat.getEnabledListenerPackages(c).contains(c.packageName))
            problems.add("нет доступа к уведомлениям")
        if (!c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName))
            problems.add("батарея ограничивает работу в фоне")
        if (!hasUsageAccess(c)) problems.add("нет доступа к истории использования: островок не будет прятаться")
        val s = sp(c)
        val status = if (problems.isEmpty()) "Настройки в порядке" else "Проблемы:\n• " + problems.joinToString("\n• ")
        return status + "\n\nСбоев: ${s.getInt("crashes", 0)}, ошибок: ${s.getInt("errors", 0)}, " +
            "исправлено: ${s.getInt("repairs", 0)}" +
            (s.getString("last_error", null)?.let { "\n$it" } ?: "")
    }
}

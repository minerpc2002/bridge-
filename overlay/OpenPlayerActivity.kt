package dev.originbridge

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Сюда ведёт нажатие на островок: сразу открываем плеер, который играет. */
class OpenPlayerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EventLog.add(this, "переход в плеер, вызвал: " + (referrer?.host ?: "неизвестно"))
        val player = Prefs(this).lastSource?.let { packageManager.getLaunchIntentForPackage(it) }
        startActivity((player ?: Intent(this, MainActivity::class.java)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}

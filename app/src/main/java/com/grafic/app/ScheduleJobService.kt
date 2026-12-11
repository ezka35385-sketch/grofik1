package com.grafic.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Intent
import android.os.Build

/** Фоновая проверка раз в ~15 минут: отдельно следит за графиком на сегодня и на завтра. */
class ScheduleJobService : JobService() {

    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            try { check() } catch (_: Exception) { }
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    private fun check() {
        val sp = getSharedPreferences("grafik", MODE_PRIVATE)
        val c = sp.getString("city", null) ?: return
        val s = sp.getString("street", null) ?: return
        val h = sp.getString("house", null) ?: return
        val sigs = DtekApi.scheduleSignatures(c, s, h)
        val newToday = sigs.getOrNull(0)
        val newTomorrow = sigs.getOrNull(1)
        val oldToday = sp.getString("sigToday", null)
        val oldTomorrow = sp.getString("sigTomorrow", null)
        sp.edit().putString("sigToday", newToday).putString("sigTomorrow", newTomorrow).apply()

        if (oldToday != null && newToday != null && oldToday != newToday) {
            notify(1, "График обновился", "На сегодня изменился график — открой Grafik")
        }
        if (oldTomorrow == null && newTomorrow != null) {
            notify(2, "Появился график на завтра", "ДТЕК опубликовал график на завтра")
        } else if (oldTomorrow != null && newTomorrow != null && oldTomorrow != newTomorrow) {
            notify(2, "График на завтра обновился", "Открой Grafik, чтобы посмотреть")
        }
    }

    private fun notify(id: Int, title: String, text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel("schedule", "График света", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "schedule")
        else Notification.Builder(this)
        b.setSmallIcon(android.R.drawable.stat_notify_more)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true)
        nm.notify(id, b.build())
    }
}

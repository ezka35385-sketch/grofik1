package com.grafic.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Intent
import android.os.Build

/** Фоновая проверка раз в ~15 минут: если график изменился, показывает уведомление. */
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
        val sig = DtekApi.scheduleSignature(c, s, h) ?: return
        val old = sp.getString("sig", null)
        sp.edit().putString("sig", sig).apply()
        if (old != null && old != sig) notifyChanged()
    }

    private fun notifyChanged() {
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
            .setContentTitle("График обновился")
            .setContentText("Открой Grafik, чтобы посмотреть новый график")
            .setContentIntent(pi)
            .setAutoCancel(true)
        nm.notify(1, b.build())
    }
}

package com.juanmamix.tomasvocales.jobs

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.MainActivity
import com.juanmamix.tomasvocales.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Servicio en primer plano que existe solo mientras hay trabajos corriendo. */
class JobService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Trabajos en curso", NotificationManager.IMPORTANCE_LOW))
        val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        runCatching { ServiceCompat.startForeground(this, 1, build(null), type) }
        scope.launch {
            var last = 0L
            App.jobs.jobs.collect { list ->
                val run = list.filter { it.status == JobStatus.Running }
                if (run.isEmpty()) { ServiceCompat.stopForeground(this@JobService, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf() }
                else {
                    val now = System.currentTimeMillis()
                    if (now - last > 500) { last = now; nm.notify(1, build(run.first())) }
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15 corta los servicios de este tipo tras 6 h; hay que parar prolijamente. */
    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }

    private fun build(j: JobInfo?): Notification = NotificationCompat.Builder(this, CH)
        .setSmallIcon(R.drawable.ic_launcher_foreground)
        .setContentTitle(j?.title ?: "Trabajando…")
        .setContentText(j?.label)
        .setProgress(1000, ((j?.fraction ?: 0f) * 1000).toInt(), j == null)
        .setOngoing(true).setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .build()

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        private const val CH = "trabajos"
        fun start(c: Context) = ContextCompat.startForegroundService(c, Intent(c, JobService::class.java))
    }
}

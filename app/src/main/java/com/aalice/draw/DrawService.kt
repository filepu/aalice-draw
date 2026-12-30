package com.aalice.draw

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Foreground service: keeps polling while the screen is off, shows progress in notification shade. */
class DrawService : Service() {
    companion object {
        const val CHANNEL_ID = "aalice_draw"
        private const val EXTRA_SERVER = "server"
        private const val EXTRA_PID = "pid"

        fun start(ctx: Context, server: String, pid: String) {
            val i = Intent(ctx, DrawService::class.java)
                .putExtra(EXTRA_SERVER, server)
                .putExtra(EXTRA_PID, pid)
            ctx.startForegroundService(i)
        }
    }

    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var manager: NotificationManager

    override fun onCreate() {
        super.onCreate()
        manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "画图进度", NotificationManager.IMPORTANCE_LOW)
        manager.createNotificationChannel(ch)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val server = intent?.getStringExtra(EXTRA_SERVER).orEmpty()
        val pid = intent?.getStringExtra(EXTRA_PID).orEmpty()
        if (server.isBlank() || pid.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(1, progressNotification("已提交，等待出图…"))
        scope.launch {
            var ticks = 0
            while (isActive) {
                try {
                    if (ticks % 3 == 0) Api.pickerConfirm(server)
                    val st = Api.status(server, pid)
                    when (st.state) {
                        "done" -> {
                            notifyDone(server, st.images.firstOrNull()?.first)
                            stopSelf()
                            return@launch
                        }
                        "error" -> {
                            manager.notify(2, resultNotification("画图失败", st.detail.take(180)))
                            stopSelf()
                            return@launch
                        }
                    }
                    ticks++
                    val mins = ticks * 3 / 60
                    val secs = ticks * 3 % 60
                    manager.notify(1, progressNotification("正在画图… ${mins}分${secs}秒"))
                } catch (e: Exception) {
                    manager.notify(1, progressNotification("轮询中（${e.message?.take(60)}）"))
                }
                delay(3000)
            }
        }
        return START_NOT_STICKY
    }

    private fun progressNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Aaalice 画图")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun resultNotification(title: String, text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
    }

    private fun notifyDone(server: String, imagePath: String?) {
        val pi = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (imagePath != null) {
            try {
                val bytes = Api.fetchImage(server, imagePath)
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                val builder = NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle("画图完成")
                    .setContentText("点开查看并保存")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                builder.setStyle(NotificationCompat.BigPictureStyle(builder).bigPicture(bmp))
                manager.notify(2, builder.build())
                return
            } catch (_: Exception) {
            }
        }
        manager.notify(2, resultNotification("画图完成", "点开查看并保存"))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

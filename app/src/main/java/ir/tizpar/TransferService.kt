package ir.tizpar

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.*

/** Keeps the process, CPU and Wi-Fi awake while a transfer runs, and shows progress in a notification. */
class TransferService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var asked = false

    private val tick = object : Runnable {
        override fun run() {
            if (!S.busy && !S.waiting && Web.server == null) { stopSelf(); return }
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(ID, build())
            val offer = S.offer
            if (offer != null && !asked) nm.notify(ASK, note(ASK_CHANNEL, t("درخواست دریافت فایل", "Incoming files"),
                t("${offer.name} می‌خواهد فایل بفرستد. برای قبول یا رد باز کنید.", "${offer.name} wants to send files. Open to accept or reject.")).build())
            if (offer == null && asked) nm.cancel(ASK)
            asked = offer != null
            handler.postDelayed(this, 1000)
        }
    }

    @Suppress("DEPRECATION")
    private fun note(channel: String, title: String, body: String): Notification.Builder {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(title).setContentText(body).setContentIntent(open).setAutoCancel(channel == ASK_CHANNEL)
    }

    private fun build(): Notification {
        val total = S.total
        val running = S.busy && total > 0
        val percent = if (running) (S.done * 100 / total).toInt().coerceIn(0, 100) else 0
        val b = note(CHANNEL, "ShareX", when {
            running -> "${gb(S.done)} / ${gb(total)}  •  $percent%"
            S.busy -> t("در حال اتصال…", "Connecting…")
            Web.server != null -> t("انتقال با کامپیوتر روشن است", "Computer transfer is on")
            else -> t("منتظر فرستنده…", "Waiting for the sender…")
        }).setOngoing(true).setOnlyAlertOnce(true)
        if (running) b.setProgress(100, percent, false)
        val cancel = PendingIntent.getService(this, 1, Intent(this, TransferService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        b.addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, t("توقف", "Stop"), cancel).build())
        return b.build()
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java).run {
            createNotificationChannel(NotificationChannel(CHANNEL, "Transfer", NotificationManager.IMPORTANCE_LOW))
            createNotificationChannel(NotificationChannel(ASK_CHANNEL, "Requests", NotificationManager.IMPORTANCE_HIGH))
        }
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, build(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, build())
        if (i?.action == CANCEL) { cancelTransfer(); Web.stop() }
        if (wake == null) {
            wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sharex:transfer").apply { acquire(6 * 3600_000L) }
            @Suppress("DEPRECATION")
            wifi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "sharex").apply { acquire() }
        }
        handler.removeCallbacks(tick); handler.postDelayed(tick, 500)
        return START_NOT_STICKY
    }

    /** Android 15 limits data sync services; stop cleanly when told to. */
    override fun onTimeout(startId: Int, fgsType: Int) { cancelTransfer(); Web.stop(); stopSelf() }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        runCatching { wake?.release() }; runCatching { wifi?.release() }
        getSystemService(NotificationManager::class.java).cancel(ASK)
    }

    companion object {
        private const val CHANNEL = "transfer"
        private const val ASK_CHANNEL = "ask"
        private const val CANCEL = "ir.tizpar.CANCEL"
        private const val ID = 7
        private const val ASK = 8
        fun start(c: Context) {
            runCatching {
                val i = Intent(c, TransferService::class.java)
                if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
            }.onFailure { S.msg = t("انتقال در پس‌زمینه فعال نشد؛ برنامه را باز نگه دارید", "Background mode failed; keep the app open") }
        }
    }
}

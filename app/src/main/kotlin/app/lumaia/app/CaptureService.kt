package app.lumaia.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import app.lumaia.app.system.LumaiaSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground service that owns the whole camera system, so recording, streaming and remote
 * control keep running when the screen is dimmed, locked or another app is opened.
 */
class CaptureService : Service() {
    private var system: LumaiaSystem? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        runCatching { startForeground(NOTIF_ID, buildNotification(null, false), types) }
            .recoverCatching { startForeground(NOTIF_ID, buildNotification(null, false), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
            .onFailure { stopSelf(); return START_NOT_STICKY }
        if (system == null) {
            val sys = (application as LumaiaApp).systemOrCreate()
            system = sys
            sys.start()
            acquireLocks()
            scope.launch {
                combine(sys.state.map { it.network.ip to it.network.port }.distinctUntilChanged(),
                    sys.state.map { it.recording.recording }.distinctUntilChanged()) { a, b -> a to b }
                    .collect { (net, rec) -> notifyUpdate(net.first?.let { "http://$it:${net.second}" }, rec) }
            }
        }
        return START_STICKY
    }

    private fun acquireLocks() {
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wm.createWifiLock(mode, "lumaia:stream").apply { setReferenceCounted(false); acquire() }
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lumaia:capture").apply { setReferenceCounted(false); acquire() }
    }

    override fun onDestroy() {
        scope.cancel()
        system?.shutdown()
        (application as LumaiaApp).clearSystem()
        system = null
        runCatching { wifiLock?.release() }
        runCatching { wakeLock?.release() }
        super.onDestroy()
    }

    private fun notifyUpdate(url: String?, recording: Boolean) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(url, recording))
    }

    private fun buildNotification(url: String?, recording: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (recording) getString(R.string.notif_recording) else getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text, url ?: "–"))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.notif_stop), stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "capture"
        private const val NOTIF_ID = 7
        const val ACTION_STOP = "app.lumaia.STOP"

        fun start(ctx: Context) { ctx.startForegroundService(Intent(ctx, CaptureService::class.java)) }
        fun stop(ctx: Context) { ctx.startService(Intent(ctx, CaptureService::class.java).setAction(ACTION_STOP)) }
    }
}

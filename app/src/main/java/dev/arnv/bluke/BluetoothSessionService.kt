package dev.arnv.bluke

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import dev.arnv.bluke.bluetooth.BluetoothState
import dev.arnv.bluke.ui.SavedMacro
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Keeps Android's UID-importance policy from unregistering an active HID session. */
class BluetoothSessionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.bluetooth_session_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val notification = buildNotification(playingMacro = null)
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
        } catch (e: RuntimeException) {
            Log.w("BluetoothSession", "Unable to keep the HID session in foreground", e)
            stopSelf()
            return
        }

        val manager = (application as BlukeApplication).bluetoothKeyboardManager
        // While a macro plays, the notification names it and offers Stop, so it can be
        // stopped from anywhere when Bluke is in the background.
        scope.launch {
            (application as BlukeApplication).macroPlayer.playing.collect { macro ->
                notifications.notify(NOTIFICATION_ID, buildNotification(macro))
            }
        }
        scope.launch {
            combine(manager.connectedDevice, manager.serviceState, manager.appVisible, manager.hasPendingConnection) { device, state, visible, pending ->
                !shouldKeepBluetoothSession(visible, device != null, state, pending)
            }.collect { stop -> if (stop) stopSelf() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_MACRO) (application as BlukeApplication).macroPlayer.stop()
        return START_NOT_STICKY
    }

    private fun buildNotification(playingMacro: SavedMacro?): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(getString(R.string.app_name))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
        if (playingMacro == null) {
            builder.setContentText(getString(R.string.bluetooth_session_notification))
        } else {
            val stopMacro = PendingIntent.getService(
                this, 1, Intent(this, BluetoothSessionService::class.java).setAction(ACTION_STOP_MACRO),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setContentText(getString(R.string.ui_playing_macro_s, playingMacro.name))
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                        getString(R.string.ui_stop_macro),
                        stopMacro,
                    ).build()
                )
        }
        return builder.build()
    }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        scope.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "bluetooth_session"
        const val ACTION_STOP_MACRO = "dev.arnv.bluke.action.STOP_MACRO"
        const val NOTIFICATION_ID = 1
    }
}

internal fun shouldKeepBluetoothSession(
    appVisible: Boolean,
    hasConnectedHost: Boolean,
    state: BluetoothState,
    hasPendingConnection: Boolean = false,
): Boolean = when (state) {
    BluetoothState.BluetoothOff, BluetoothState.PermissionRequired,
    BluetoothState.Unsupported, BluetoothState.ProfileNotSupported -> false
    else -> appVisible || hasConnectedHost || hasPendingConnection
}

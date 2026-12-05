package io.github.hcmus.autolognet.service

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import io.github.hcmus.autolognet.portal.PortalOrigin
import io.github.hcmus.autolognet.state.TriggerSource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class WifiWatchService : Service() {

    private sealed interface NetworkKind {
        data object OrdinaryWifi : NetworkKind
        data class ConfirmedOpnsense(val origin: PortalOrigin) : NetworkKind
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val classifiedNetworks = ConcurrentHashMap<Long, NetworkKind>()
    private var unsubscribeState: (() -> Unit)? = null
    private var connectivityManager: ConnectivityManager? = null
    private var powerManager: PowerManager? = null
    private var burstIndex = 0
    private var lastAlertShown: String? = null

    private val scheduledEvalRunnable = Runnable {
        triggerEvaluation(TriggerSource.BACKGROUND, allowKeepalive = true)
    }

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scheduleBurstCheck()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val handle = network.networkHandle
            val isCaptive = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
            val isValidated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (classifiedNetworks[handle] == NetworkKind.OrdinaryWifi && (!isValidated || isCaptive)) {
                classifiedNetworks.remove(handle)
                scheduleBurstCheck()
            } else if (!classifiedNetworks.containsKey(handle)) {
                scheduleBurstCheck()
            }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (!classifiedNetworks.containsKey(network.networkHandle)) {
                scheduleBurstCheck()
            }
        }

        override fun onLost(network: Network) {
            classifiedNetworks.remove(network.networkHandle)
            cancelScheduledChecks()
            triggerEvaluation(TriggerSource.BACKGROUND, allowKeepalive = false)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> cancelScheduledChecks()
                Intent.ACTION_SCREEN_ON -> {
                    val activeConfirmed = hasActiveConfirmedOrUnvalidatedWifi()
                    if (activeConfirmed) {
                        triggerEvaluation(TriggerSource.BACKGROUND, allowKeepalive = true)
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        powerManager = getSystemService(PowerManager::class.java)
        ServiceNotifications.ensureChannels(this)

        val controller = AppContainer.controller(this)
        startForegroundCompat(ServiceNotifications.buildStatusNotification(this, controller.state.value))

        unsubscribeState = controller.state.subscribe { snapshot ->
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(
                ServiceNotifications.FOREGROUND_NOTIFICATION_ID,
                ServiceNotifications.buildStatusNotification(this, snapshot),
            )
            if (snapshot.alertMessage != null && snapshot.alertMessage != lastAlertShown) {
                lastAlertShown = snapshot.alertMessage
                ServiceNotifications.postAlertIfAllowed(this, snapshot)
            } else if (snapshot.alertMessage == null) {
                lastAlertShown = null
            }
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        connectivityManager?.registerNetworkCallback(request, wifiCallback)

        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            screenFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val cfg = AppContainer.store(this).loadConfig()
        if (!cfg.autoLogin || !cfg.termsAccepted) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_CHECK_NOW -> {
                AppContainer.controller(this).notifyConfigOrCredentialsUpdated()
                triggerEvaluation(TriggerSource.IN_APP_MANUAL, allowKeepalive = true)
            }
            ACTION_CONFIG_UPDATED -> {
                AppContainer.controller(this).notifyConfigOrCredentialsUpdated()
                triggerEvaluation(TriggerSource.BACKGROUND, allowKeepalive = true)
            }
            else -> scheduleBurstCheck()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        cancelScheduledChecks()
        runCatching { connectivityManager?.unregisterNetworkCallback(wifiCallback) }
        runCatching { unregisterReceiver(screenReceiver) }
        unsubscribeState?.invoke()
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat(notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                ServiceNotifications.FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(ServiceNotifications.FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    private fun scheduleBurstCheck() {
        mainHandler.removeCallbacks(scheduledEvalRunnable)
        burstIndex = 0
        mainHandler.postDelayed(scheduledEvalRunnable, POST_EVENT_DELAYS_MS[0])
    }

    private fun cancelScheduledChecks() {
        mainHandler.removeCallbacks(scheduledEvalRunnable)
    }

    private fun hasActiveConfirmedOrUnvalidatedWifi(): Boolean {
        val cm = connectivityManager ?: return false
        @Suppress("DEPRECATION")
        return cm.allNetworks.any { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@any false
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@any false
            val kind = classifiedNetworks[net.networkHandle]
            kind is NetworkKind.ConfirmedOpnsense ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        }
    }

    private fun triggerEvaluation(trigger: TriggerSource, allowKeepalive: Boolean) {
        worker.execute {
            val cm = connectivityManager ?: return@execute
            val confirmedMap = classifiedNetworks.mapNotNull { (handle, kind) ->
                (kind as? NetworkKind.ConfirmedOpnsense)?.let { handle to it.origin }
            }.toMap()
            val wifi = AppContainer.resolveCurrentWifiContext(cm, confirmedMap)
            val outcome = AppContainer.controller(this).evaluate(wifi, trigger)

            mainHandler.post {
                val handle = wifi?.networkHandle
                when (outcome) {
                    is CycleOutcome.ConfirmedOpnsense -> {
                        if (handle != null) {
                            classifiedNetworks[handle] = NetworkKind.ConfirmedOpnsense(outcome.origin)
                        }
                        burstIndex = 0
                        if (allowKeepalive && powerManager?.isInteractive == true) {
                            mainHandler.removeCallbacks(scheduledEvalRunnable)
                            mainHandler.postDelayed(scheduledEvalRunnable, KEEPALIVE_INTERVAL_MS)
                        }
                    }

                    CycleOutcome.OrdinaryWifi -> {
                        if (handle != null) {
                            classifiedNetworks[handle] = NetworkKind.OrdinaryWifi
                        }
                        cancelScheduledChecks()
                    }

                    CycleOutcome.RetryBurst -> {
                        if (powerManager?.isInteractive == true && burstIndex + 1 < POST_EVENT_DELAYS_MS.size) {
                            burstIndex++
                            mainHandler.removeCallbacks(scheduledEvalRunnable)
                            mainHandler.postDelayed(scheduledEvalRunnable, POST_EVENT_DELAYS_MS[burstIndex])
                        }
                    }

                    CycleOutcome.Disconnected, is CycleOutcome.Halted -> {
                        cancelScheduledChecks()
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_START = "io.github.hcmus.autolognet.action.START"
        const val ACTION_CHECK_NOW = "io.github.hcmus.autolognet.action.CHECK_NOW"
        const val ACTION_CONFIG_UPDATED = "io.github.hcmus.autolognet.action.CONFIG_UPDATED"

        private val POST_EVENT_DELAYS_MS = longArrayOf(400L, 1500L, 4000L)
        private const val KEEPALIVE_INTERVAL_MS = 30_000L

        fun startOrStop(context: Context, action: String = ACTION_START) {
            val cfg = AppContainer.store(context).loadConfig()
            val intent = Intent(context, WifiWatchService::class.java).apply { this.action = action }
            if (cfg.autoLogin && cfg.termsAccepted) {
                runCatching {
                    context.startForegroundService(intent)
                }
            } else {
                runCatching {
                    context.stopService(intent)
                }
            }
        }
    }
}

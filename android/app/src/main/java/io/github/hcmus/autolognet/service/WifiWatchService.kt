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
    @Volatile
    private var lastAlertShown: String? = null
    @Volatile
    private var destroyed = false

    private val scheduledEvalRunnable = Runnable {
        if (!destroyed) {
            triggerEvaluation(TriggerSource.BACKGROUND, allowKeepalive = true)
        }
    }

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (!isPhysicalWifi(network)) return
            scheduleBurstCheck()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (!AppContainer.isPhysicalWifiTransport(
                    networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                    networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                )
            ) {
                return
            }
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
            if (!isPhysicalWifi(network)) return
            if (!classifiedNetworks.containsKey(network.networkHandle)) {
                scheduleBurstCheck()
            }
        }

        override fun onLost(network: Network) {
            classifiedNetworks.remove(network.networkHandle)
            val anotherWifiActive = hasAnyPhysicalWifiNetwork()
            if (!anotherWifiActive) {
                cancelScheduledChecks()
                triggerEvaluation(TriggerSource.BACKGROUND, allowKeepalive = false)
            } else {
                scheduleBurstCheck()
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (destroyed) return
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> cancelScheduledChecks()
                Intent.ACTION_SCREEN_ON -> {
                    if (hasActiveConfirmedOrUnvalidatedWifi()) {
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
        val fgStarted = runCatching {
            startForegroundCompat(ServiceNotifications.buildStatusNotification(this, controller.state.value))
        }.isSuccess
        if (!fgStarted) {
            stopSelf()
            return
        }

        unsubscribeState = controller.state.subscribe { snapshot ->
            if (destroyed) return@subscribe
            mainHandler.post {
                if (destroyed) return@post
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
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        connectivityManager?.registerNetworkCallback(request, wifiCallback, mainHandler)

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
        if (destroyed) return START_NOT_STICKY
        val cfg = AppContainer.store(this).loadConfig()
        if (!cfg.autoLogin || !cfg.termsAccepted) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_CHECK_NOW -> {
                // Notification shade action uses TriggerSource.TILE so OriginGuard and password halts remain enforced.
                triggerEvaluation(triggerSourceForAction(intent.action), allowKeepalive = true)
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
        destroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { connectivityManager?.unregisterNetworkCallback(wifiCallback) }
        runCatching { unregisterReceiver(screenReceiver) }
        unsubscribeState?.invoke()
        unsubscribeState = null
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
        if (destroyed) return
        mainHandler.removeCallbacks(scheduledEvalRunnable)
        burstIndex = 0
        mainHandler.postDelayed(scheduledEvalRunnable, POST_EVENT_DELAYS_MS[0])
    }

    private fun cancelScheduledChecks() {
        mainHandler.removeCallbacks(scheduledEvalRunnable)
    }

    private fun isPhysicalWifi(network: Network): Boolean {
        val caps = connectivityManager?.getNetworkCapabilities(network) ?: return false
        return AppContainer.isPhysicalWifiTransport(
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
        )
    }

    private fun hasAnyPhysicalWifiNetwork(): Boolean {
        val cm = connectivityManager ?: return false
        @Suppress("DEPRECATION")
        return cm.allNetworks.any { net -> isPhysicalWifi(net) }
    }

    private fun hasActiveConfirmedOrUnvalidatedWifi(): Boolean {
        val cm = connectivityManager ?: return false
        @Suppress("DEPRECATION")
        return cm.allNetworks.any { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@any false
            if (!AppContainer.isPhysicalWifiTransport(
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                )
            ) {
                return@any false
            }
            val kind = classifiedNetworks[net.networkHandle]
            kind is NetworkKind.ConfirmedOpnsense ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        }
    }

    private fun triggerEvaluation(trigger: TriggerSource, allowKeepalive: Boolean) {
        if (destroyed) return
        runCatching {
            worker.execute {
                if (destroyed) return@execute
                val cm = connectivityManager ?: return@execute
                val confirmedMap = classifiedNetworks.mapNotNull { (handle, kind) ->
                    (kind as? NetworkKind.ConfirmedOpnsense)?.let { handle to it.origin }
                }.toMap()
                val wifi = AppContainer.resolveCurrentWifiContext(cm, confirmedMap)
                val outcome = AppContainer.controller(this).evaluate(wifi, trigger)

                mainHandler.post {
                    if (destroyed) return@post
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
    }

    companion object {
        const val ACTION_START = "io.github.hcmus.autolognet.action.START"
        const val ACTION_CHECK_NOW = "io.github.hcmus.autolognet.action.CHECK_NOW"
        const val ACTION_CONFIG_UPDATED = "io.github.hcmus.autolognet.action.CONFIG_UPDATED"

        private val POST_EVENT_DELAYS_MS = longArrayOf(400L, 1500L, 4000L)
        private const val KEEPALIVE_INTERVAL_MS = 30_000L

        internal fun triggerSourceForAction(action: String?): TriggerSource {
            return if (action == ACTION_CHECK_NOW) TriggerSource.TILE else TriggerSource.BACKGROUND
        }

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

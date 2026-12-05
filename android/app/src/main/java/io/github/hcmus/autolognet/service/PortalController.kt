package io.github.hcmus.autolognet.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import io.github.hcmus.autolognet.portal.AuthType
import io.github.hcmus.autolognet.portal.BoundPortalHttpClient
import io.github.hcmus.autolognet.portal.PortalException
import io.github.hcmus.autolognet.portal.PortalOrigin
import io.github.hcmus.autolognet.portal.PortalStatus
import io.github.hcmus.autolognet.portal.PortalTransport
import io.github.hcmus.autolognet.portal.ProbeResult
import io.github.hcmus.autolognet.portal.isCampus10Subnet
import io.github.hcmus.autolognet.state.AppConfig
import io.github.hcmus.autolognet.state.BadgeColor
import io.github.hcmus.autolognet.state.Credentials
import io.github.hcmus.autolognet.state.LoginDecision
import io.github.hcmus.autolognet.state.SessionTracker
import io.github.hcmus.autolognet.state.StateHolder
import io.github.hcmus.autolognet.state.TriggerSource
import io.github.hcmus.autolognet.state.UiSnapshot
import io.github.hcmus.autolognet.state.credentialsFingerprint
import io.github.hcmus.autolognet.storage.ConfigStore
import io.github.hcmus.autolognet.storage.SharedPrefsConfigStore
import java.net.Inet4Address

data class WifiContext(
    val networkHandle: Long?,
    val gatewayIp: String?,
    val isValidated: Boolean,
    val isCaptive: Boolean,
    val alreadyConfirmedOrigin: PortalOrigin? = null,
    val transport: PortalTransport?,
)

sealed interface CycleOutcome {
    data object Disconnected : CycleOutcome
    data object OrdinaryWifi : CycleOutcome
    data class ConfirmedOpnsense(val origin: PortalOrigin) : CycleOutcome
    data object RetryBurst : CycleOutcome
    data class Halted(val openAppRequired: Boolean) : CycleOutcome
}

class PortalController(
    private val store: ConfigStore,
    private val tracker: SessionTracker = SessionTracker(),
    private val onNetworkAuthorized: (Long) -> Unit = {},
) {
    private data class EvalFingerprint(
        val handle: Long?,
        val isValidated: Boolean,
        val isCaptive: Boolean,
        val gatewayIp: String?,
    )

    val state = StateHolder(UiSnapshot())

    private val evalLock = Any()
    private var lastEvalFingerprint: EvalFingerprint? = null
    private var lastEvalAtMs: Long = 0L
    private var lastEvalOutcome: CycleOutcome? = null

    fun notifyConfigOrCredentialsUpdated() {
        tracker.clearHalts()
        synchronized(evalLock) {
            lastEvalOutcome = null
        }
    }

    fun evaluate(wifi: WifiContext?, trigger: TriggerSource): CycleOutcome {
        synchronized(evalLock) {
            if (wifi == null || wifi.transport == null) {
                state.update(
                    UiSnapshot(
                        badge = BadgeColor.GRAY,
                        headline = "Chưa kết nối Wi-Fi",
                        detail = "Đang chờ kết nối mạng Wi-Fi",
                        portalUrl = null,
                    )
                )
                return recordOutcome(null, CycleOutcome.Disconnected)
            }

            val fingerprint = EvalFingerprint(
                handle = wifi.networkHandle,
                isValidated = wifi.isValidated,
                isCaptive = wifi.isCaptive,
                gatewayIp = wifi.gatewayIp,
            )
            val now = System.currentTimeMillis()
            val cached = lastEvalOutcome
            val staleOrdinaryOnCaptive = cached is CycleOutcome.OrdinaryWifi && (!wifi.isValidated || wifi.isCaptive)
            if (trigger == TriggerSource.BACKGROUND &&
                cached != null &&
                !staleOrdinaryOnCaptive &&
                lastEvalFingerprint == fingerprint &&
                (now - lastEvalAtMs) < COALESCE_WINDOW_MS &&
                (cached is CycleOutcome.ConfirmedOpnsense ||
                    cached is CycleOutcome.Halted ||
                    cached is CycleOutcome.OrdinaryWifi)
            ) {
                return cached
            }

            val config = store.loadConfig()
            val creds = store.loadCredentials()

            // Fast path when keepalive already knows this Network is an OPNsense portal
            if (wifi.alreadyConfirmedOrigin != null) {
                val quickStatus = try {
                    wifi.transport.checkPortalStatus(wifi.alreadyConfirmedOrigin, 2500)
                } catch (_: PortalException) {
                    null
                }
                if (quickStatus != null) {
                    return recordOutcome(
                        fingerprint,
                        handlePortalStatus(wifi.alreadyConfirmedOrigin, quickStatus, wifi, config, creds, trigger)
                    )
                }
            }

            var fallbackAlreadyRan = false
            // Validated Wi-Fi fast classification to avoid timers/probes on ordinary home/cafe Wi-Fi
            if (wifi.isValidated && !wifi.isCaptive) {
                val gw = wifi.gatewayIp
                val looksLikeCampus = gw != null && (
                    isCampus10Subnet(gw) ||
                        config.portalCache.any { PortalOrigin.fromUrl(it)?.host == gw }
                    )
                if (looksLikeCampus) {
                    val cachedOrigins = config.portalCache.mapNotNull(PortalOrigin::fromUrl)
                    fallbackAlreadyRan = true
                    val discovered = wifi.transport.discoverPortalFallback(cachedOrigins, gw)
                    if (discovered != null) {
                        return recordOutcome(
                            fingerprint,
                            handlePortalStatus(discovered.first, discovered.second, wifi, config, creds, trigger)
                        )
                    }
                } else if (trigger == TriggerSource.BACKGROUND) {
                    state.update(
                        UiSnapshot(
                            badge = BadgeColor.GRAY,
                            headline = "Ngoài mạng trường (Internet thông)",
                            detail = gw?.let { "Gateway: $it • Đã có Internet" } ?: "Wi-Fi hiện tại đã có Internet",
                            portalUrl = null,
                        )
                    )
                    return recordOutcome(fingerprint, CycleOutcome.OrdinaryWifi)
                }
            }

            // Unvalidated / captive / manual check path
            return when (val probe = wifi.transport.probeConnectivity()) {
                is ProbeResult.Online -> {
                    wifi.networkHandle?.let(onNetworkAuthorized)
                    val gw = wifi.gatewayIp
                    if (!fallbackAlreadyRan && gw != null && isCampus10Subnet(gw)) {
                        val cachedOrigins = config.portalCache.mapNotNull(PortalOrigin::fromUrl)
                        val found = wifi.transport.discoverPortalFallback(cachedOrigins, gw)
                        if (found != null) {
                            return recordOutcome(
                                fingerprint,
                                handlePortalStatus(found.first, found.second, wifi, config, creds, trigger)
                            )
                        }
                    }
                    state.update(
                        UiSnapshot(
                            badge = BadgeColor.GRAY,
                            headline = "Ngoài mạng trường (Internet thông)",
                            detail = gw?.let { "Gateway: $it • Đã có Internet" } ?: "Wi-Fi hiện tại đã có Internet",
                            portalUrl = null,
                        )
                    )
                    recordOutcome(fingerprint, CycleOutcome.OrdinaryWifi)
                }

                is ProbeResult.CaptivePortal -> {
                    val status = try {
                        wifi.transport.checkPortalStatus(probe.origin, 2500)
                    } catch (_: PortalException) {
                        state.update(
                            UiSnapshot(
                                badge = BadgeColor.AMBER,
                                headline = "Portal tạm không phản hồi",
                                detail = probe.origin.baseUrl(),
                                portalUrl = probe.origin.baseUrl(),
                            )
                        )
                        return recordOutcome(fingerprint, CycleOutcome.RetryBurst)
                    }
                    recordOutcome(
                        fingerprint,
                        handlePortalStatus(probe.origin, status, wifi, config, creds, trigger)
                    )
                }

                is ProbeResult.Unreachable -> {
                    val cachedOrigins = config.portalCache.mapNotNull(PortalOrigin::fromUrl)
                    val fallback = wifi.transport.discoverPortalFallback(cachedOrigins, wifi.gatewayIp)
                    if (fallback != null) {
                        return recordOutcome(
                            fingerprint,
                            handlePortalStatus(fallback.first, fallback.second, wifi, config, creds, trigger)
                        )
                    }
                    state.update(
                        UiSnapshot(
                            badge = BadgeColor.AMBER,
                            headline = "Chờ kết nối portal...",
                            detail = wifi.gatewayIp?.let { "Đang dò cổng mạng ($it)" } ?: "Đang dò cổng mạng Wi-Fi",
                            portalUrl = config.portalCache.firstOrNull(),
                        )
                    )
                    recordOutcome(fingerprint, CycleOutcome.RetryBurst)
                }
            }
        }
    }

    private fun handlePortalStatus(
        origin: PortalOrigin,
        status: PortalStatus,
        wifi: WifiContext,
        config: AppConfig,
        creds: Credentials,
        trigger: TriggerSource,
    ): CycleOutcome {
        val originUrl = origin.baseUrl()
        when (status) {
            is PortalStatus.Authorized -> {
                tracker.recordAuthorized(originUrl)
                persistPortalMetadata(originUrl, pinTrustedOrigin = false)
                wifi.networkHandle?.let(onNetworkAuthorized)
                val detail = status.userName
                    ?.takeIf { it.isNotBlank() }
                    ?.let { "Tài khoản: $it • $originUrl" }
                    ?: "Cổng: $originUrl"
                state.update(
                    UiSnapshot(
                        badge = BadgeColor.GREEN,
                        headline = "Đã kết nối mạng trường",
                        detail = detail,
                        portalUrl = originUrl,
                    )
                )
                return CycleOutcome.ConfirmedOpnsense(origin)
            }

            is PortalStatus.Unauthorized -> {
                return when (val decision = tracker.decideAction(origin, config, creds, status.authType, trigger)) {
                    LoginDecision.NeedTermsConsent -> {
                        val notify = trigger == TriggerSource.TILE
                        state.update(
                            UiSnapshot(
                                badge = BadgeColor.AMBER,
                                headline = "⚠ Chưa đồng ý điều khoản",
                                detail = "Mở ứng dụng để đồng ý Điều khoản Wi-Fi ĐH KHTN",
                                portalUrl = originUrl,
                                openAppRequired = true,
                                alertMessage = if (notify) "Mở AutoLogNet để đồng ý Điều khoản Wi-Fi ĐH KHTN." else null,
                                alertIsWarning = notify,
                            )
                        )
                        CycleOutcome.Halted(openAppRequired = true)
                    }

                    LoginDecision.HaltedMissingCreds -> {
                        val notify = tracker.recordMissingCredsNotified(originUrl) || trigger != TriggerSource.BACKGROUND
                        state.update(
                            UiSnapshot(
                                badge = BadgeColor.AMBER,
                                headline = "⚠ Cần nhập tài khoản",
                                detail = "Mạng $originUrl yêu cầu tên đăng nhập và mật khẩu",
                                portalUrl = originUrl,
                                openAppRequired = true,
                                alertMessage = if (notify) "Mạng Wi-Fi yêu cầu tài khoản. Mở AutoLogNet để nhập ID & mật khẩu." else null,
                                alertIsWarning = notify,
                            )
                        )
                        CycleOutcome.Halted(openAppRequired = true)
                    }

                    LoginDecision.HaltedUntrustedOrigin -> {
                        val notify = tracker.recordUntrustedOriginNotified(originUrl) || trigger == TriggerSource.TILE
                        state.update(
                            UiSnapshot(
                                badge = BadgeColor.AMBER,
                                headline = "⚠ Cổng lạ yêu cầu mật khẩu — bấm Đăng nhập ngay nếu đúng mạng trường",
                                detail = originUrl,
                                portalUrl = originUrl,
                                openAppRequired = true,
                                alertMessage = if (notify) "Cổng $originUrl không thuộc dải 10.x trường. Kiểm tra trong AutoLogNet trước khi gửi mật khẩu." else null,
                                alertIsWarning = notify,
                            )
                        )
                        CycleOutcome.Halted(openAppRequired = true)
                    }

                    LoginDecision.HaltedAuthFailed -> {
                        val notify = trigger == TriggerSource.TILE
                        state.update(
                            UiSnapshot(
                                badge = BadgeColor.AMBER,
                                headline = "⚠ Sai mật khẩu — đã tạm dừng",
                                detail = "Kiểm tra lại tài khoản rồi bấm Đăng nhập ngay ($originUrl)",
                                portalUrl = originUrl,
                                openAppRequired = true,
                                alertMessage = if (notify) "Sai mật khẩu. Mở AutoLogNet để kiểm tra lại tài khoản." else null,
                                alertIsWarning = notify,
                            )
                        )
                        CycleOutcome.Halted(openAppRequired = true)
                    }

                    LoginDecision.ProceedAnonymous -> performLogon(
                        origin = origin,
                        authType = AuthType.ANONYMOUS,
                        user = "",
                        pass = "",
                        wifi = wifi,
                        config = config,
                        creds = creds,
                        trigger = trigger,
                    )

                    is LoginDecision.ProceedPassword -> performLogon(
                        origin = origin,
                        authType = AuthType.PASSWORD,
                        user = decision.user,
                        pass = decision.pass,
                        wifi = wifi,
                        config = config,
                        creds = creds,
                        trigger = trigger,
                    )
                }
            }
        }
    }

    private fun performLogon(
        origin: PortalOrigin,
        authType: AuthType,
        user: String,
        pass: String,
        wifi: WifiContext,
        config: AppConfig,
        creds: Credentials,
        trigger: TriggerSource,
    ): CycleOutcome {
        val originUrl = origin.baseUrl()
        val result = try {
            wifi.transport!!.submitPortalLogon(origin, user, pass)
        } catch (_: PortalException) {
            state.update(
                UiSnapshot(
                    badge = BadgeColor.AMBER,
                    headline = "Lỗi kết nối máy chủ xác thực",
                    detail = originUrl,
                    portalUrl = originUrl,
                )
            )
            return CycleOutcome.RetryBurst
        }

        return when (result) {
            is PortalStatus.Authorized -> {
                tracker.recordAuthorized(originUrl)
                val pinTrusted = authType == AuthType.PASSWORD && trigger == TriggerSource.IN_APP_MANUAL
                persistPortalMetadata(originUrl, pinTrustedOrigin = pinTrusted)
                wifi.networkHandle?.let(onNetworkAuthorized)

                val account = result.userName?.takeIf { it.isNotBlank() } ?: user.takeIf { it.isNotBlank() }
                val detail = account?.let { "Tài khoản: $it • $originUrl" } ?: "Cổng: $originUrl"
                val alert = if (config.showLoginAlerts && trigger == TriggerSource.BACKGROUND) {
                    "Đã tự động đăng nhập Wi-Fi trường."
                } else {
                    null
                }
                state.update(
                    UiSnapshot(
                        badge = BadgeColor.GREEN,
                        headline = "Đã kết nối mạng trường",
                        detail = detail,
                        portalUrl = originUrl,
                        alertMessage = alert,
                        alertIsWarning = false,
                    )
                )
                CycleOutcome.ConfirmedOpnsense(origin)
            }

            is PortalStatus.Unauthorized -> {
                if (authType == AuthType.PASSWORD) {
                    val fp = credentialsFingerprint(creds)
                    val firstHalt = tracker.recordPasswordFailure(originUrl, fp)
                    val notify = firstHalt || trigger == TriggerSource.IN_APP_MANUAL
                    state.update(
                        UiSnapshot(
                            badge = BadgeColor.AMBER,
                            headline = "⚠ Sai mật khẩu — đã tạm dừng",
                            detail = originUrl,
                            portalUrl = originUrl,
                            openAppRequired = true,
                            alertMessage = if (notify) {
                                "Đăng nhập thất bại. Đã tạm dừng tự thử lại để tránh khóa tài khoản."
                            } else {
                                null
                            },
                            alertIsWarning = notify,
                        )
                    )
                    CycleOutcome.Halted(openAppRequired = true)
                } else {
                    state.update(
                        UiSnapshot(
                            badge = BadgeColor.AMBER,
                            headline = "⚠ Xác thực thất bại",
                            detail = originUrl,
                            portalUrl = originUrl,
                        )
                    )
                    CycleOutcome.RetryBurst
                }
            }
        }
    }

    private fun persistPortalMetadata(originUrl: String, pinTrustedOrigin: Boolean) {
        val latest = store.loadConfig()
        var updated = latest.withCachedPortal(originUrl)
        if (pinTrustedOrigin) {
            updated = updated.withTrustedPasswordOrigin(originUrl)
        }
        if (updated != latest) {
            store.saveConfig(updated)
        }
    }

    private fun recordOutcome(fingerprint: EvalFingerprint?, outcome: CycleOutcome): CycleOutcome {
        lastEvalFingerprint = fingerprint
        lastEvalAtMs = System.currentTimeMillis()
        lastEvalOutcome = outcome
        return outcome
    }

    companion object {
        private const val COALESCE_WINDOW_MS = 500L
    }
}

object AppContainer {
    @Volatile
    private var storeInstance: ConfigStore? = null

    @Volatile
    private var controllerInstance: PortalController? = null

    fun store(context: Context): ConfigStore {
        return storeInstance ?: synchronized(this) {
            storeInstance ?: SharedPrefsConfigStore(context.applicationContext).also { storeInstance = it }
        }
    }

    fun controller(context: Context): PortalController {
        val appContext = context.applicationContext
        return controllerInstance ?: synchronized(this) {
            controllerInstance ?: run {
                val cm = appContext.getSystemService(ConnectivityManager::class.java)
                PortalController(
                    store = store(appContext),
                    onNetworkAuthorized = { handle ->
                        findWifiNetworkByHandle(cm, handle)?.let { net ->
                            runCatching { cm?.reportNetworkConnectivity(net, true) }
                        }
                    },
                ).also { controllerInstance = it }
            }
        }
    }

    fun resolveCurrentWifiContext(
        cm: ConnectivityManager?,
        confirmedOrigins: Map<Long, PortalOrigin> = emptyMap(),
    ): WifiContext? {
        if (cm == null) return null
        val net = findActiveWifiNetwork(cm) ?: return null
        return buildWifiContext(cm, net, confirmedOrigins[net.networkHandle])
    }

    fun buildWifiContext(
        cm: ConnectivityManager,
        network: Network,
        confirmedOrigin: PortalOrigin? = null,
    ): WifiContext? {
        val caps = cm.getNetworkCapabilities(network) ?: return null
        if (!isPhysicalWifiTransport(
                hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                hasNotVpn = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
            )
        ) {
            return null
        }

        val linkProps = cm.getLinkProperties(network)
        val gatewayIp = linkProps?.routes
            ?.firstOrNull { route ->
                route.isDefaultRoute &&
                    route.gateway is Inet4Address &&
                    route.gateway?.isAnyLocalAddress == false
            }
            ?.gateway
            ?.hostAddress

        return WifiContext(
            networkHandle = network.networkHandle,
            gatewayIp = gatewayIp,
            isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            isCaptive = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            alreadyConfirmedOrigin = confirmedOrigin,
            transport = BoundPortalHttpClient.forNetwork(network),
        )
    }

    internal fun isPhysicalWifiTransport(hasWifi: Boolean, hasNotVpn: Boolean): Boolean =
        hasWifi && hasNotVpn

    private fun findActiveWifiNetwork(cm: ConnectivityManager): Network? {
        val active = cm.activeNetwork
        if (active != null) {
            val activeCaps = cm.getNetworkCapabilities(active)
            if (activeCaps != null && isPhysicalWifiTransport(
                    activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                    activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                )
            ) {
                return active
            }
        }
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
            isPhysicalWifiTransport(
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
            )
        }
    }

    private fun findWifiNetworkByHandle(cm: ConnectivityManager?, handle: Long): Network? {
        if (cm == null) return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { it.networkHandle == handle }
    }
}

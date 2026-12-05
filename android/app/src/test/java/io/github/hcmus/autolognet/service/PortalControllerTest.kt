package io.github.hcmus.autolognet.service

import io.github.hcmus.autolognet.portal.AuthType
import io.github.hcmus.autolognet.portal.PortalOrigin
import io.github.hcmus.autolognet.portal.PortalStatus
import io.github.hcmus.autolognet.portal.PortalTransport
import io.github.hcmus.autolognet.portal.ProbeResult
import io.github.hcmus.autolognet.state.AppConfig
import io.github.hcmus.autolognet.state.BadgeColor
import io.github.hcmus.autolognet.state.Credentials
import io.github.hcmus.autolognet.state.TriggerSource
import io.github.hcmus.autolognet.storage.ConfigStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class PortalControllerTest {

    private class MemoryStore(
        var config: AppConfig = AppConfig(termsAccepted = true),
        var creds: Credentials = Credentials(),
    ) : ConfigStore {
        override fun loadConfig(): AppConfig = config
        override fun saveConfig(config: AppConfig) {
            this.config = config
        }
        override fun loadCredentials(): Credentials = creds
        override fun saveCredentials(creds: Credentials) {
            this.creds = creds
        }
    }

    @Test
    fun validatedHomeWifi192ReturnsOrdinaryWifiWithoutTimers() {
        val store = MemoryStore()
        val fallbackCalls = AtomicInteger(0)
        val probeCalls = AtomicInteger(0)
        val transport = object : PortalTransport {
            override fun probeConnectivity(): ProbeResult {
                probeCalls.incrementAndGet()
                return ProbeResult.Online
            }
            override fun checkPortalStatus(origin: PortalOrigin, timeoutMs: Int): PortalStatus =
                error("should not check status on validated 192.168 home network")
            override fun submitPortalLogon(origin: PortalOrigin, user: String, password: String): PortalStatus =
                error("should not logon")
            override fun discoverPortalFallback(cachedOrigins: List<PortalOrigin>, gatewayIp: String?): Pair<PortalOrigin, PortalStatus>? {
                fallbackCalls.incrementAndGet()
                return null
            }
        }

        val controller = PortalController(store)
        val outcome = controller.evaluate(
            WifiContext(
                networkHandle = 101L,
                gatewayIp = "192.168.1.1",
                isValidated = true,
                isCaptive = false,
                transport = transport,
            ),
            TriggerSource.BACKGROUND,
        )

        assertEquals(CycleOutcome.OrdinaryWifi, outcome)
        assertEquals(BadgeColor.GRAY, controller.state.value.badge)
        assertEquals(0, fallbackCalls.get())
        assertEquals(0, probeCalls.get())
    }

    @Test
    fun captiveStudentWifiLogsInCachesOriginAndNotifiesOsValidation() {
        val store = MemoryStore()
        val validatedNetworks = mutableListOf<Long>()
        val origin = PortalOrigin(false, "10.234.0.1", 8002)
        val transport = object : PortalTransport {
            override fun probeConnectivity(): ProbeResult = ProbeResult.CaptivePortal(origin)
            override fun checkPortalStatus(origin: PortalOrigin, timeoutMs: Int): PortalStatus =
                PortalStatus.Unauthorized(AuthType.ANONYMOUS)
            override fun submitPortalLogon(origin: PortalOrigin, user: String, password: String): PortalStatus {
                assertEquals("", user)
                assertEquals("", password)
                return PortalStatus.Authorized()
            }
            override fun discoverPortalFallback(cachedOrigins: List<PortalOrigin>, gatewayIp: String?): Pair<PortalOrigin, PortalStatus>? = null
        }

        val controller = PortalController(store, onNetworkAuthorized = { validatedNetworks.add(it) })
        val outcome = controller.evaluate(
            WifiContext(
                networkHandle = 42L,
                gatewayIp = "10.234.0.1",
                isValidated = false,
                isCaptive = true,
                transport = transport,
            ),
            TriggerSource.BACKGROUND,
        )

        assertEquals(CycleOutcome.ConfirmedOpnsense(origin), outcome)
        assertEquals(listOf(42L), validatedNetworks)
        assertTrue(store.loadConfig().portalCache.contains("http://10.234.0.1:8002"))
        assertEquals(BadgeColor.GREEN, controller.state.value.badge)
    }

    @Test
    fun inAppManualPasswordSuccessPinsTrustedOriginForFutureBackgroundLogins() {
        val store = MemoryStore(
            config = AppConfig(termsAccepted = true),
            creds = Credentials("gv_demo", "secret"),
        )
        val cafeOrigin = PortalOrigin(false, "192.168.50.1", 8002)
        val logonCalls = AtomicInteger(0)
        val transport = object : PortalTransport {
            override fun probeConnectivity(): ProbeResult = ProbeResult.CaptivePortal(cafeOrigin)
            override fun checkPortalStatus(origin: PortalOrigin, timeoutMs: Int): PortalStatus =
                PortalStatus.Unauthorized(AuthType.PASSWORD)
            override fun submitPortalLogon(origin: PortalOrigin, user: String, password: String): PortalStatus {
                logonCalls.incrementAndGet()
                return PortalStatus.Authorized(user)
            }
            override fun discoverPortalFallback(cachedOrigins: List<PortalOrigin>, gatewayIp: String?): Pair<PortalOrigin, PortalStatus>? = null
        }

        val controller = PortalController(store)
        val wifi = WifiContext(77L, "192.168.50.1", isValidated = false, isCaptive = true, transport = transport)

        val bgBlocked = controller.evaluate(wifi, TriggerSource.BACKGROUND)
        assertEquals(CycleOutcome.Halted(openAppRequired = true), bgBlocked)
        assertEquals(0, logonCalls.get())
        assertEquals(BadgeColor.AMBER, controller.state.value.badge)
        assertTrue(controller.state.value.openAppRequired)

        val manualOk = controller.evaluate(wifi, TriggerSource.IN_APP_MANUAL)
        assertEquals(CycleOutcome.ConfirmedOpnsense(cafeOrigin), manualOk)
        assertEquals(1, logonCalls.get())
        assertTrue(store.loadConfig().isTrustedPasswordOrigin("http://192.168.50.1:8002"))
    }

    @Test
    fun concurrentBackgroundCallbacksCoalesceToSingleLogonSubmission() {
        val store = MemoryStore()
        val origin = PortalOrigin(false, "10.234.0.1", 8002)
        val logonCalls = AtomicInteger(0)
        val authorized = AtomicBoolean(false)

        val transport = object : PortalTransport {
            override fun probeConnectivity(): ProbeResult =
                if (authorized.get()) ProbeResult.Online else ProbeResult.CaptivePortal(origin)
            override fun checkPortalStatus(origin: PortalOrigin, timeoutMs: Int): PortalStatus =
                if (authorized.get()) PortalStatus.Authorized() else PortalStatus.Unauthorized(AuthType.ANONYMOUS)
            override fun submitPortalLogon(origin: PortalOrigin, user: String, password: String): PortalStatus {
                logonCalls.incrementAndGet()
                Thread.sleep(60)
                authorized.set(true)
                return PortalStatus.Authorized()
            }
            override fun discoverPortalFallback(cachedOrigins: List<PortalOrigin>, gatewayIp: String?): Pair<PortalOrigin, PortalStatus>? = null
        }

        val controller = PortalController(store)
        val wifi = WifiContext(99L, "10.234.0.1", isValidated = false, isCaptive = true, transport = transport)
        val pool = Executors.newFixedThreadPool(5)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(5)

        repeat(5) {
            pool.submit {
                startGate.await()
                try {
                    controller.evaluate(wifi, TriggerSource.BACKGROUND)
                } finally {
                    doneGate.countDown()
                }
            }
        }
        startGate.countDown()
        doneGate.await()
        pool.shutdown()

        assertEquals(1, logonCalls.get())
        assertEquals(BadgeColor.GREEN, controller.state.value.badge)
    }

    @Test
    fun persistPortalMetadataDoesNotClobberConcurrentConfigToggles() {
        val store = MemoryStore(config = AppConfig(termsAccepted = true, autoLogin = true, startOnBoot = true))
        val origin = PortalOrigin(false, "10.234.0.1", 8002)
        val transport = object : PortalTransport {
            override fun probeConnectivity(): ProbeResult = ProbeResult.CaptivePortal(origin)
            override fun checkPortalStatus(origin: PortalOrigin, timeoutMs: Int): PortalStatus =
                PortalStatus.Unauthorized(AuthType.ANONYMOUS)
            override fun submitPortalLogon(origin: PortalOrigin, user: String, password: String): PortalStatus {
                // Simulate user toggling switches in MainActivity while logon is in-flight
                store.saveConfig(store.loadConfig().copy(autoLogin = false, startOnBoot = false))
                return PortalStatus.Authorized()
            }
            override fun discoverPortalFallback(cachedOrigins: List<PortalOrigin>, gatewayIp: String?): Pair<PortalOrigin, PortalStatus>? = null
        }

        val controller = PortalController(store)
        controller.evaluate(
            WifiContext(11L, "10.234.0.1", isValidated = false, isCaptive = true, transport = transport),
            TriggerSource.BACKGROUND,
        )

        val finalConfig = store.loadConfig()
        assertEquals(false, finalConfig.autoLogin)
        assertEquals(false, finalConfig.startOnBoot)
        assertTrue(finalConfig.portalCache.contains("http://10.234.0.1:8002"))
    }

    @Test
    fun backgroundCoalesceDoesNotReturnStaleOrdinaryWifiWhenNetworkBecomesCaptive() {
        val store = MemoryStore()
        val origin = PortalOrigin(false, "10.234.0.1", 8002)
        val transport = object : PortalTransport {
            override fun probeConnectivity(): ProbeResult = ProbeResult.CaptivePortal(origin)
            override fun checkPortalStatus(origin: PortalOrigin, timeoutMs: Int): PortalStatus =
                PortalStatus.Unauthorized(AuthType.ANONYMOUS)
            override fun submitPortalLogon(origin: PortalOrigin, user: String, password: String): PortalStatus =
                PortalStatus.Authorized()
            override fun discoverPortalFallback(cachedOrigins: List<PortalOrigin>, gatewayIp: String?): Pair<PortalOrigin, PortalStatus>? = null
        }

        val controller = PortalController(store)
        val ordinary = controller.evaluate(
            WifiContext(22L, "192.168.1.1", isValidated = true, isCaptive = false, transport = transport),
            TriggerSource.BACKGROUND,
        )
        assertEquals(CycleOutcome.OrdinaryWifi, ordinary)

        val captiveNow = controller.evaluate(
            WifiContext(22L, "192.168.1.1", isValidated = false, isCaptive = true, transport = transport),
            TriggerSource.BACKGROUND,
        )
        assertEquals(CycleOutcome.ConfirmedOpnsense(origin), captiveNow)
    }

    @Test
    fun validatedCampusSubnetWithoutOpnsenseScansFallbackAtMostOnce() {
        val store = MemoryStore()
        val fallbackCalls = AtomicInteger(0)
        val transport = object : PortalTransport {
            override fun probeConnectivity(): ProbeResult = ProbeResult.Online
            override fun checkPortalStatus(origin: PortalOrigin, timeoutMs: Int): PortalStatus =
                error("unexpected")
            override fun submitPortalLogon(origin: PortalOrigin, user: String, password: String): PortalStatus =
                error("unexpected")
            override fun discoverPortalFallback(cachedOrigins: List<PortalOrigin>, gatewayIp: String?): Pair<PortalOrigin, PortalStatus>? {
                fallbackCalls.incrementAndGet()
                return null
            }
        }

        val controller = PortalController(store)
        val outcome = controller.evaluate(
            WifiContext(33L, "10.99.0.1", isValidated = true, isCaptive = false, transport = transport),
            TriggerSource.IN_APP_MANUAL,
        )
        assertEquals(CycleOutcome.OrdinaryWifi, outcome)
        assertEquals(1, fallbackCalls.get())
    }

    @Test
    fun notificationCheckNowUsesTileTriggerAndVpnFilterExcludesVpnNetworks() {
        assertEquals(TriggerSource.TILE, WifiWatchService.triggerSourceForAction(WifiWatchService.ACTION_CHECK_NOW))
        assertEquals(TriggerSource.BACKGROUND, WifiWatchService.triggerSourceForAction(WifiWatchService.ACTION_START))
        assertTrue(AppContainer.isPhysicalWifiTransport(hasWifi = true, hasNotVpn = true))
        assertEquals(false, AppContainer.isPhysicalWifiTransport(hasWifi = true, hasNotVpn = false))
    }
}

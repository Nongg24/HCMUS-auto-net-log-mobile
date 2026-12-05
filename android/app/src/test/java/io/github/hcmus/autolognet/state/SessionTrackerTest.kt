package io.github.hcmus.autolognet.state

import io.github.hcmus.autolognet.portal.AuthType
import io.github.hcmus.autolognet.portal.PortalOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTrackerTest {

    private fun acceptedConfig() = AppConfig(termsAccepted = true)

    @Test
    fun termsNotAcceptedBlocksBackgroundTileAndManualLogon() {
        val tracker = SessionTracker()
        val cfg = AppConfig(termsAccepted = false)
        val creds = Credentials("gv_demo", "pw")
        val origin = PortalOrigin(false, "10.234.0.1", 8002)

        for (trigger in TriggerSource.entries) {
            assertEquals(
                LoginDecision.NeedTermsConsent,
                tracker.decideAction(origin, cfg, creds, AuthType.ANONYMOUS, trigger)
            )
            assertEquals(
                LoginDecision.NeedTermsConsent,
                tracker.decideAction(origin, cfg, creds, AuthType.PASSWORD, trigger)
            )
        }
    }

    @Test
    fun passwordFailureHaltsBackgroundAndTileUntilCredentialsChangeOrInAppManual() {
        val tracker = SessionTracker()
        val cfg = acceptedConfig()
        val badCreds = Credentials("gv_demo", "wrong")
        val origin = PortalOrigin(false, "10.234.0.1", 8002)

        assertEquals(
            LoginDecision.ProceedPassword("gv_demo", "wrong"),
            tracker.decideAction(origin, cfg, badCreds, AuthType.PASSWORD, TriggerSource.BACKGROUND)
        )

        val fp = credentialsFingerprint(badCreds)
        assertTrue(tracker.recordPasswordFailure(origin.baseUrl(), fp))
        assertFalse(tracker.recordPasswordFailure(origin.baseUrl(), fp))

        assertEquals(
            LoginDecision.HaltedAuthFailed,
            tracker.decideAction(origin, cfg, badCreds, AuthType.PASSWORD, TriggerSource.BACKGROUND)
        )
        assertEquals(
            LoginDecision.HaltedAuthFailed,
            tracker.decideAction(origin, cfg, badCreds, AuthType.PASSWORD, TriggerSource.TILE)
        )

        // Changing password unlocks retry automatically
        val updatedCreds = Credentials("gv_demo", "correct")
        assertEquals(
            LoginDecision.ProceedPassword("gv_demo", "correct"),
            tracker.decideAction(origin, cfg, updatedCreds, AuthType.PASSWORD, TriggerSource.BACKGROUND)
        )

        // Explicit in-app manual retry clears halt even with same credentials
        assertEquals(
            LoginDecision.ProceedPassword("gv_demo", "wrong"),
            tracker.decideAction(origin, cfg, badCreds, AuthType.PASSWORD, TriggerSource.IN_APP_MANUAL)
        )
    }

    @Test
    fun originGuardAllows10SubnetBlocks192CafeOnBackgroundAndTileAllowsInAppManual() {
        val tracker = SessionTracker()
        val cfg = acceptedConfig()
        val creds = Credentials("gv_demo", "secret")
        val campusOrigin = PortalOrigin(false, "10.234.0.1", 8002)
        val cafeOrigin = PortalOrigin(false, "192.168.1.1", 8002)

        assertEquals(
            LoginDecision.ProceedPassword("gv_demo", "secret"),
            tracker.decideAction(campusOrigin, cfg, creds, AuthType.PASSWORD, TriggerSource.BACKGROUND)
        )
        assertEquals(
            LoginDecision.ProceedAnonymous,
            tracker.decideAction(cafeOrigin, cfg, Credentials(), AuthType.ANONYMOUS, TriggerSource.BACKGROUND)
        )

        assertEquals(
            LoginDecision.HaltedUntrustedOrigin,
            tracker.decideAction(cafeOrigin, cfg, creds, AuthType.PASSWORD, TriggerSource.BACKGROUND)
        )
        assertEquals(
            LoginDecision.HaltedUntrustedOrigin,
            tracker.decideAction(cafeOrigin, cfg, creds, AuthType.PASSWORD, TriggerSource.TILE)
        )
        assertEquals(
            LoginDecision.ProceedPassword("gv_demo", "secret"),
            tracker.decideAction(cafeOrigin, cfg, creds, AuthType.PASSWORD, TriggerSource.IN_APP_MANUAL)
        )

        val pinnedCfg = cfg.withTrustedPasswordOrigin(cafeOrigin.baseUrl())
        assertEquals(
            LoginDecision.ProceedPassword("gv_demo", "secret"),
            tracker.decideAction(cafeOrigin, pinnedCfg, creds, AuthType.PASSWORD, TriggerSource.BACKGROUND)
        )
    }

    @Test
    fun portalCacheEvictsOldestBeyond16EntriesAndDeduplicates() {
        var cfg = AppConfig()
        for (i in 1..18) {
            cfg = cfg.withCachedPortal("http://10.234.0.$i:8002")
        }
        assertEquals(16, cfg.portalCache.size)
        assertFalse(cfg.portalCache.contains("http://10.234.0.1:8002"))
        assertFalse(cfg.portalCache.contains("http://10.234.0.2:8002"))
        assertEquals("http://10.234.0.18:8002", cfg.portalCache.first())

        // Re-adding an existing URL moves it to the front without duplicating
        cfg = cfg.withCachedPortal("HTTP://10.234.0.5:8002")
        assertEquals(16, cfg.portalCache.size)
        assertEquals("http://10.234.0.5:8002", cfg.portalCache.first())

        assertNotEquals(
            credentialsFingerprint(Credentials("a", "1")),
            credentialsFingerprint(Credentials("a", "2"))
        )
    }

    @Test
    fun stateHolderNotifiesAndUnsubscribesCleanly() {
        val holder = StateHolder(UiSnapshot())
        val seen = mutableListOf<String>()
        val unsub = holder.subscribe { seen.add(it.headline) }

        assertTrue(holder.update(UiSnapshot(badge = BadgeColor.GREEN, headline = "Đã kết nối")))
        assertFalse(holder.update(UiSnapshot(badge = BadgeColor.GREEN, headline = "Đã kết nối")))
        unsub()
        holder.update(UiSnapshot(badge = BadgeColor.AMBER, headline = "Lỗi"))

        assertEquals(listOf("Chưa kết nối Wi-Fi", "Đã kết nối"), seen)
    }
}

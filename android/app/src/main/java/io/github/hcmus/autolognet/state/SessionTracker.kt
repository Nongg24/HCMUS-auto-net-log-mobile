package io.github.hcmus.autolognet.state

import io.github.hcmus.autolognet.portal.AuthType
import io.github.hcmus.autolognet.portal.PortalOrigin
import io.github.hcmus.autolognet.portal.isCampus10Subnet
import java.util.concurrent.CopyOnWriteArraySet

enum class BadgeColor {
    GREEN,
    AMBER,
    GRAY,
}

enum class TriggerSource {
    BACKGROUND,
    TILE,
    IN_APP_MANUAL,
}

data class UiSnapshot(
    val badge: BadgeColor = BadgeColor.GRAY,
    val headline: String = "Chưa kết nối Wi-Fi",
    val detail: String = "Đang chờ mạng Wi-Fi trường",
    val portalUrl: String? = null,
    val openAppRequired: Boolean = false,
    val alertMessage: String? = null,
    val alertIsWarning: Boolean = false,
)

sealed interface LoginDecision {
    data object NeedTermsConsent : LoginDecision
    data object ProceedAnonymous : LoginDecision
    data class ProceedPassword(val user: String, val pass: String) : LoginDecision
    data object HaltedMissingCreds : LoginDecision
    data object HaltedUntrustedOrigin : LoginDecision
    data object HaltedAuthFailed : LoginDecision
}

class SessionTracker {
    private var authFailedHalt: Pair<String, Long>? = null
    private var missingCredsNotifiedOrigin: String? = null
    private var untrustedOriginNotified: String? = null
    private var lastAuthorizedOrigin: String? = null

    @Synchronized
    fun decideAction(
        origin: PortalOrigin,
        config: AppConfig,
        creds: Credentials,
        authType: AuthType,
        trigger: TriggerSource,
    ): LoginDecision {
        if (!config.termsAccepted) {
            return LoginDecision.NeedTermsConsent
        }

        if (trigger == TriggerSource.IN_APP_MANUAL) {
            clearHalts()
        }

        val originUrl = origin.baseUrl()
        return when (authType) {
            AuthType.ANONYMOUS -> LoginDecision.ProceedAnonymous
            AuthType.PASSWORD -> {
                val cleanUser = creds.username.trim()
                if (cleanUser.isEmpty() || creds.password.isEmpty()) {
                    return LoginDecision.HaltedMissingCreds
                }

                val isTrustedOrigin = isCampus10Subnet(origin.host) ||
                    config.isTrustedPasswordOrigin(originUrl) ||
                    trigger == TriggerSource.IN_APP_MANUAL
                if (!isTrustedOrigin) {
                    return LoginDecision.HaltedUntrustedOrigin
                }

                val fp = credentialsFingerprint(creds)
                val halted = authFailedHalt
                if (halted != null && halted.first.equals(originUrl, ignoreCase = true) && halted.second == fp) {
                    return LoginDecision.HaltedAuthFailed
                }

                LoginDecision.ProceedPassword(user = cleanUser, pass = creds.password)
            }
        }
    }

    @Synchronized
    fun recordPasswordFailure(originUrl: String, fingerprint: Long): Boolean {
        val current = authFailedHalt
        val already = current != null &&
            current.first.equals(originUrl, ignoreCase = true) &&
            current.second == fingerprint
        authFailedHalt = originUrl to fingerprint
        return !already
    }

    @Synchronized
    fun recordMissingCredsNotified(originUrl: String): Boolean {
        val already = missingCredsNotifiedOrigin?.equals(originUrl, ignoreCase = true) == true
        missingCredsNotifiedOrigin = originUrl
        return !already
    }

    @Synchronized
    fun recordUntrustedOriginNotified(originUrl: String): Boolean {
        val already = untrustedOriginNotified?.equals(originUrl, ignoreCase = true) == true
        untrustedOriginNotified = originUrl
        return !already
    }

    @Synchronized
    fun recordAuthorized(originUrl: String) {
        lastAuthorizedOrigin = originUrl
        if (missingCredsNotifiedOrigin?.equals(originUrl, ignoreCase = true) == true) {
            missingCredsNotifiedOrigin = null
        }
        if (untrustedOriginNotified?.equals(originUrl, ignoreCase = true) == true) {
            untrustedOriginNotified = null
        }
    }

    @Synchronized
    fun clearHalts() {
        authFailedHalt = null
        missingCredsNotifiedOrigin = null
        untrustedOriginNotified = null
    }
}

class StateHolder<T>(initial: T) {
    private val lock = Any()
    private val listeners = CopyOnWriteArraySet<(T) -> Unit>()

    @Volatile
    var value: T = initial
        private set

    fun update(newValue: T): Boolean {
        synchronized(lock) {
            if (value == newValue) return false
            value = newValue
        }
        for (listener in listeners) {
            listener(newValue)
        }
        return true
    }

    fun subscribe(listener: (T) -> Unit): () -> Unit {
        listeners.add(listener)
        listener(value)
        return { listeners.remove(listener) }
    }
}

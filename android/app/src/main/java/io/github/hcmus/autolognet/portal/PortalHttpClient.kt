package io.github.hcmus.autolognet.portal

import android.net.Network
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.SocketFactory
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

interface PortalTransport {
    fun probeConnectivity(): ProbeResult
    fun checkPortalStatus(origin: PortalOrigin, timeoutMs: Int = 2500): PortalStatus
    fun submitPortalLogon(origin: PortalOrigin, user: String, password: String): PortalStatus
    fun discoverPortalFallback(
        cachedOrigins: List<PortalOrigin>,
        gatewayIp: String?,
    ): Pair<PortalOrigin, PortalStatus>?
}

class BoundPortalHttpClient(
    private val openConnection: (URL) -> HttpURLConnection = {
        it.openConnection(Proxy.NO_PROXY) as HttpURLConnection
    },
    private val baseSocketFactory: SocketFactory? = null,
    private val probeUrl: String = DEFAULT_PROBE_URL,
    private val fallbackPorts: IntArray = DEFAULT_FALLBACK_PORTS,
) : PortalTransport {

    private data class HttpResponse(
        val statusCode: Int,
        val location: String?,
        val body: String,
    )

    override fun probeConnectivity(): ProbeResult {
        val resp = try {
            executeUrl(
                url = URL(probeUrl),
                originForTls = null,
                method = "GET",
                formBody = null,
                connectTimeoutMs = 2000,
                readTimeoutMs = 2000,
            )
        } catch (_: PortalException) {
            return ProbeResult.Unreachable
        }

        if (resp.statusCode == 200 && resp.body.trim() == "Microsoft Connect Test") {
            return ProbeResult.Online
        }

        if (resp.statusCode in listOf(301, 302, 303, 307, 308)) {
            resp.location?.let { loc ->
                extractPortalOriginFromRedirect(loc)?.let { origin ->
                    return ProbeResult.CaptivePortal(origin)
                }
            }
        }

        extractPortalOriginFromRedirect(resp.body)?.let { origin ->
            return ProbeResult.CaptivePortal(origin)
        }

        return ProbeResult.Unreachable
    }

    override fun checkPortalStatus(origin: PortalOrigin, timeoutMs: Int): PortalStatus {
        val readTimeout = if (timeoutMs < 2000) timeoutMs else maxOf(timeoutMs, 2000)
        val resp = executeOrigin(
            origin = origin,
            method = "POST",
            path = "/api/captiveportal/access/status/",
            formBody = "user=&password=",
            connectTimeoutMs = timeoutMs,
            readTimeoutMs = readTimeout,
        )
        if (resp.statusCode !in 200..299) {
            throw PortalException("HTTP ${resp.statusCode} từ /status/")
        }
        return parseStatusJson(resp.body)
    }

    override fun submitPortalLogon(
        origin: PortalOrigin,
        user: String,
        password: String,
    ): PortalStatus {
        val body = encodeFormBody(user, password)
        val resp = executeOrigin(
            origin = origin,
            method = "POST",
            path = "/api/captiveportal/access/logon/",
            formBody = body,
            connectTimeoutMs = 2500,
            readTimeoutMs = 2500,
        )
        if (resp.statusCode !in 200..299) {
            throw PortalException("HTTP ${resp.statusCode} từ /logon/")
        }
        return parseStatusJson(resp.body)
    }

    override fun discoverPortalFallback(
        cachedOrigins: List<PortalOrigin>,
        gatewayIp: String?,
    ): Pair<PortalOrigin, PortalStatus>? {
        val candidates = ArrayList<PortalOrigin>(cachedOrigins.size + fallbackPorts.size)
        for (cached in cachedOrigins) {
            if (cached !in candidates) {
                candidates.add(cached)
            }
        }

        val gwTrimmed = gatewayIp?.trim().orEmpty()
        if (gwTrimmed.isNotEmpty()) {
            for (port in fallbackPorts) {
                val candidate = PortalOrigin(schemeHttps = false, host = gwTrimmed, port = port)
                if (candidate !in candidates) {
                    candidates.add(candidate)
                }
            }
        }

        for (candidate in candidates) {
            try {
                val status = checkPortalStatus(candidate, timeoutMs = 800)
                return candidate to status
            } catch (_: PortalException) {
                // Probe next candidate port/host
            }
        }
        return null
    }

    private fun executeOrigin(
        origin: PortalOrigin,
        method: String,
        path: String,
        formBody: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpResponse {
        val url = URL("${origin.baseUrl()}$path")
        return executeUrl(
            url = url,
            originForTls = origin,
            method = method,
            formBody = formBody,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
        )
    }

    private fun executeUrl(
        url: URL,
        originForTls: PortalOrigin?,
        method: String,
        formBody: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpResponse {
        var conn: HttpURLConnection? = null
        try {
            conn = openConnection(url)
            conn.requestMethod = method
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Connection", "close")

            if (conn is HttpsURLConnection && originForTls != null &&
                originForTls.schemeHttps && isPrivateIpv4(originForTls.host)
            ) {
                // Scoped strictly to literal RFC1918 IPv4 portal hosts; never installed globally.
                conn.sslSocketFactory = createPrivateIpSslSocketFactory(baseSocketFactory)
                conn.hostnameVerifier = HostnameVerifier { hostname, _ ->
                    hostname == originForTls.host
                }
            }

            if (formBody != null) {
                val payload = formBody.toByteArray(Charsets.UTF_8)
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                conn.setFixedLengthStreamingMode(payload.size)
                conn.outputStream.use { os ->
                    os.write(payload)
                    os.flush()
                }
            }

            val statusCode = conn.responseCode
            val location = conn.getHeaderField("Location")
            val stream = if (statusCode >= 400) conn.errorStream else conn.inputStream
            val body = stream?.use { readCappedUtf8(it, MAX_BODY_BYTES) }.orEmpty()

            return HttpResponse(statusCode = statusCode, location = location, body = body)
        } catch (e: PortalException) {
            throw e
        } catch (e: Exception) {
            throw PortalException("Lỗi kết nối ${url.host}: ${e.message ?: e::class.java.simpleName}", e)
        } finally {
            conn?.disconnect()
        }
    }

    private fun readCappedUtf8(input: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var remaining = maxBytes
        while (remaining > 0) {
            val read = input.read(buf, 0, minOf(buf.size, remaining))
            if (read <= 0) break
            out.write(buf, 0, read)
            remaining -= read
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    companion object {
        private const val USER_AGENT = "AutoLogNet-Android/1.0"
        private const val DEFAULT_PROBE_URL = "http://www.msftconnecttest.com/connecttest.txt"
        private const val MAX_BODY_BYTES = 64 * 1024
        private val DEFAULT_FALLBACK_PORTS = intArrayOf(8002, 8000, 8001, 8003, 8004)

        fun forNetwork(network: Network): BoundPortalHttpClient {
            return BoundPortalHttpClient(
                openConnection = { url ->
                    network.openConnection(url, Proxy.NO_PROXY) as HttpURLConnection
                },
                baseSocketFactory = network.socketFactory,
            )
        }

        private fun createPrivateIpSslSocketFactory(baseFactory: SocketFactory?): SSLSocketFactory {
            val trustManagers = arrayOf<TrustManager>(
                object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }
            )
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, trustManagers, SecureRandom())
            val delegate = sslContext.socketFactory
            return if (baseFactory == null) {
                delegate
            } else {
                DelegatingNetworkSSLSocketFactory(delegate, baseFactory)
            }
        }
    }
}

private class DelegatingNetworkSSLSocketFactory(
    private val sslDelegate: SSLSocketFactory,
    private val baseSocketFactory: SocketFactory,
) : SSLSocketFactory() {

    override fun getDefaultCipherSuites(): Array<String> = sslDelegate.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = sslDelegate.supportedCipherSuites

    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        sslDelegate.createSocket(s, host, port, autoClose)

    override fun createSocket(host: String, port: Int): Socket {
        val raw = baseSocketFactory.createSocket(host, port)
        return sslDelegate.createSocket(raw, host, port, true)
    }

    override fun createSocket(
        host: String,
        port: Int,
        localHost: InetAddress,
        localPort: Int,
    ): Socket {
        val raw = baseSocketFactory.createSocket(host, port, localHost, localPort)
        return sslDelegate.createSocket(raw, host, port, true)
    }

    override fun createSocket(host: InetAddress, port: Int): Socket {
        val raw = baseSocketFactory.createSocket(host, port)
        return sslDelegate.createSocket(raw, host.hostAddress ?: "", port, true)
    }

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int,
    ): Socket {
        val raw = baseSocketFactory.createSocket(address, port, localAddress, localPort)
        return sslDelegate.createSocket(raw, address.hostAddress ?: "", port, true)
    }
}

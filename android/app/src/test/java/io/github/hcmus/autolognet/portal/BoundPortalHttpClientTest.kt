package io.github.hcmus.autolognet.portal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket

class BoundPortalHttpClientTest {

    @Test
    fun studentAndTeacherLogonAgainstLocalMockServer() {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val executor = Executors.newSingleThreadExecutor()
        val serverFuture = executor.submit {
            server.use { srv ->
                repeat(4) { step ->
                    srv.accept().use { sock ->
                        val req = readHttpRequest(sock.getInputStream())
                        val respJson = when (step) {
                            0 -> {
                                assertEquals("POST", req.method)
                                assertEquals("/api/captiveportal/access/status/", req.path)
                                """{"clientState":"NOT_AUTHORIZED","authType":"none"}"""
                            }
                            1 -> {
                                assertEquals("POST", req.method)
                                assertEquals("/api/captiveportal/access/logon/", req.path)
                                assertEquals("user=&password=", req.body)
                                """{"clientState":"AUTHORIZED"}"""
                            }
                            2 -> {
                                assertEquals("POST", req.method)
                                assertEquals("/api/captiveportal/access/status/", req.path)
                                """{"clientState":"NOT_AUTHORIZED","authType":"normal"}"""
                            }
                            3 -> {
                                assertEquals("POST", req.method)
                                assertEquals("/api/captiveportal/access/logon/", req.path)
                                assertEquals("user=gv_demo&password=p%26ss%2Bword%3D1", req.body)
                                """{"clientState":"AUTHORIZED","userName":"gv_demo"}"""
                            }
                            else -> error("unexpected step $step")
                        }
                        val http = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${respJson.toByteArray().size}\r\n" +
                            "Connection: close\r\n\r\n$respJson"
                        sock.getOutputStream().write(http.toByteArray(Charsets.UTF_8))
                        sock.getOutputStream().flush()
                    }
                }
            }
        }

        val client = BoundPortalHttpClient()
        val origin = PortalOrigin(schemeHttps = false, host = "127.0.0.1", port = port)

        assertEquals(
            PortalStatus.Unauthorized(AuthType.ANONYMOUS),
            client.checkPortalStatus(origin, 2000)
        )
        assertEquals(
            PortalStatus.Authorized(null),
            client.submitPortalLogon(origin, "", "")
        )
        assertEquals(
            PortalStatus.Unauthorized(AuthType.PASSWORD),
            client.checkPortalStatus(origin, 2000)
        )
        assertEquals(
            PortalStatus.Authorized("gv_demo"),
            client.submitPortalLogon(origin, "gv_demo", "p&ss+word=1")
        )

        serverFuture.get()
        executor.shutdown()
    }

    @Test
    fun probeHandles200Online302RedirectAnd200HtmlMetaRefresh() {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val executor = Executors.newSingleThreadExecutor()
        val responses = listOf(
            "HTTP/1.1 200 OK\r\nContent-Length: 22\r\nConnection: close\r\n\r\nMicrosoft Connect Test",
            "HTTP/1.1 302 Found\r\nLocation: http://10.234.0.1:8002/index.html?redirurl=www.msftconnecttest.com\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
            """HTTP/1.1 200 OK
Content-Length: 97
Connection: close

<html><head><meta http-equiv="refresh" content="0;url=https://10.232.0.1:8000/index.html"></head></html>""".replace("\n", "\r\n"),
            "HTTP/1.1 200 OK\r\nContent-Length: 27\r\nConnection: close\r\n\r\n<html>Login required</html>"
        )
        val serverFuture = executor.submit {
            server.use { srv ->
                responses.forEach { rawResp ->
                    srv.accept().use { sock ->
                        readHttpRequest(sock.getInputStream())
                        sock.getOutputStream().write(rawResp.toByteArray(Charsets.UTF_8))
                        sock.getOutputStream().flush()
                    }
                }
            }
        }

        val client = BoundPortalHttpClient(probeUrl = "http://127.0.0.1:$port/connecttest.txt")
        assertEquals(ProbeResult.Online, client.probeConnectivity())
        assertEquals(
            ProbeResult.CaptivePortal(PortalOrigin(false, "10.234.0.1", 8002)),
            client.probeConnectivity()
        )
        assertEquals(
            ProbeResult.CaptivePortal(PortalOrigin(true, "10.232.0.1", 8000)),
            client.probeConnectivity()
        )
        assertEquals(ProbeResult.Unreachable, client.probeConnectivity())

        serverFuture.get()
        executor.shutdown()
    }

    @Test
    fun discoverPortalFallbackChecksCachedThenGatewayPorts() {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val activePort = server.localPort
        val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val executor = Executors.newSingleThreadExecutor()
        val serverFuture = executor.submit {
            server.use { srv ->
                srv.accept().use { sock ->
                    val req = readHttpRequest(sock.getInputStream())
                    assertEquals("/api/captiveportal/access/status/", req.path)
                    val body = """{"clientState":"NOT_AUTHORIZED","authType":"none"}"""
                    val http = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    sock.getOutputStream().write(http.toByteArray(Charsets.UTF_8))
                    sock.getOutputStream().flush()
                }
            }
        }

        val client = BoundPortalHttpClient(fallbackPorts = intArrayOf(closedPort, activePort))
        val deadCached = PortalOrigin(false, "127.0.0.1", closedPort)
        val found = client.discoverPortalFallback(listOf(deadCached), "127.0.0.1")
        assertNotNull(found)
        assertEquals(PortalOrigin(false, "127.0.0.1", activePort), found?.first)
        assertEquals(PortalStatus.Unauthorized(AuthType.ANONYMOUS), found?.second)

        assertNull(client.discoverPortalFallback(emptyList(), null))

        serverFuture.get()
        executor.shutdown()
    }

    @Test
    fun scopedSelfSignedTlsSucceedsOnPrivateIpAndRejectsDomainHost() {
        val sslContext = createSelfSignedTestSslContext()
        val tlsServer = sslContext.serverSocketFactory.createServerSocket(
            0,
            10,
            InetAddress.getByName("127.0.0.1")
        ) as SSLServerSocket
        val tlsPort = tlsServer.localPort
        val executor = Executors.newSingleThreadExecutor()
        val serverFuture = executor.submit {
            tlsServer.use { srv ->
                // 1st connection: 127.0.0.1 succeeds
                srv.accept().use { sock ->
                    readHttpRequest(sock.getInputStream())
                    val body = """{"clientState":"AUTHORIZED","userName":"student"}"""
                    val http = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    sock.getOutputStream().write(http.toByteArray(Charsets.UTF_8))
                    sock.getOutputStream().flush()
                }
                // 2nd connection: localhost client fails TLS handshake
                runCatching {
                    srv.accept().use { sock ->
                        sock.getInputStream().read()
                    }
                }
            }
        }

        val client = BoundPortalHttpClient()
        val privateOrigin = PortalOrigin(schemeHttps = true, host = "127.0.0.1", port = tlsPort)
        assertEquals(
            PortalStatus.Authorized("student"),
            client.checkPortalStatus(privateOrigin, 2500)
        )

        val domainOrigin = PortalOrigin(schemeHttps = true, host = "localhost", port = tlsPort)
        assertThrows(PortalException::class.java) {
            client.checkPortalStatus(domainOrigin, 2500)
        }

        serverFuture.get()
        executor.shutdown()
    }

    private data class ParsedReq(val method: String, val path: String, val body: String)

    private fun readHttpRequest(input: InputStream): ParsedReq {
        val raw = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        var headerEnd = -1
        while (headerEnd < 0) {
            val n = input.read(buf)
            if (n <= 0) break
            raw.write(buf, 0, n)
            val arr = raw.toByteArray()
            headerEnd = indexOfHeaderEnd(arr)
        }
        val bytes = raw.toByteArray()
        val headerText = String(bytes, 0, headerEnd, Charsets.ISO_8859_1)
        val lines = headerText.split("\r\n")
        val parts = lines.first().split(' ')
        val contentLength = lines.drop(1)
            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?.toIntOrNull() ?: 0
        val bodyStart = headerEnd + 4
        while (raw.size() < bodyStart + contentLength) {
            val n = input.read(buf)
            if (n <= 0) break
            raw.write(buf, 0, n)
        }
        val full = raw.toByteArray()
        val body = String(full, bodyStart, minOf(contentLength, full.size - bodyStart), Charsets.UTF_8)
        return ParsedReq(parts[0], parts[1], body)
    }

    private fun indexOfHeaderEnd(arr: ByteArray): Int {
        for (i in 0..arr.size - 4) {
            if (arr[i] == '\r'.code.toByte() &&
                arr[i + 1] == '\n'.code.toByte() &&
                arr[i + 2] == '\r'.code.toByte() &&
                arr[i + 3] == '\n'.code.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    private fun createSelfSignedTestSslContext(): SSLContext {
        val ksFile = Files.createTempFile("autolognet-test-", ".p12").toFile()
        ksFile.delete()
        val javaHome = requireNotNull(System.getProperty("java.home")) { "java.home missing" }
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        val keytool = File(javaHome, "bin/keytool" + if (osName.contains("win")) ".exe" else "")
        val proc = ProcessBuilder(
            keytool.absolutePath,
            "-genkeypair",
            "-alias", "portal",
            "-keyalg", "RSA",
            "-keysize", "2048",
            "-validity", "1",
            "-dname", "CN=127.0.0.1",
            "-ext", "SAN=ip:127.0.0.1",
            "-keystore", ksFile.absolutePath,
            "-storetype", "PKCS12",
            "-storepass", "changeit",
            "-keypass", "changeit"
        ).redirectErrorStream(true).start()
        val exit = proc.waitFor()
        check(exit == 0) { "keytool failed ($exit): ${proc.inputStream.bufferedReader().readText()}" }

        val ks = KeyStore.getInstance("PKCS12")
        ksFile.inputStream().use { ks.load(it, "changeit".toCharArray()) }
        ksFile.delete()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, "changeit".toCharArray())
        return SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, null)
        }
    }
}

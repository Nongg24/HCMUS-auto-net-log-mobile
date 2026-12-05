package io.github.hcmus.autolognet.portal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalModelsTest {

    @Test
    fun parsesLiveHcmusAuthorizedAndUnauthorizedJson() {
        val liveJson = """
            {
                "zoneid": 2,
                "sessionId": "dGVzdF9zZXNzaW9uX2lk==",
                "authenticated_via": "Free-dalo-radius",
                "userName": "gv_demo",
                "ipAddress": "10.234.0.100",
                "clientState": "AUTHORIZED"
            }
        """.trimIndent()
        assertEquals(PortalStatus.Authorized("gv_demo"), parseStatusJson(liveJson))

        assertEquals(
            PortalStatus.Authorized(null),
            parseStatusJson("""{"clientState":"authorized","userName":"   "}""")
        )
        assertEquals(
            PortalStatus.Unauthorized(AuthType.ANONYMOUS),
            parseStatusJson("""{"zoneid":1,"clientState":"NOT_AUTHORIZED","authType":"none"}""")
        )
        assertEquals(
            PortalStatus.Unauthorized(AuthType.PASSWORD),
            parseStatusJson("""{"zoneid":2,"clientState":"NOT_AUTHORIZED","authType":"normal"}""")
        )
        assertEquals(
            PortalStatus.Authorized("ng\u00F4"),
            parseStatusJson("""{"clientState":"AUTHORIZED","userName":"ng\u00F4"}""")
        )
        assertThrows(PortalException::class.java) {
            parseStatusJson("""{"authType":"none"}""")
        }
    }

    @Test
    fun extractsRedirectOriginAndIgnoresMicrosoftAndIpv6() {
        val loc = "http://10.234.0.1:8002/index.html?redirurl=www.msftconnecttest.com/redirect?refresh"
        val o1 = extractPortalOriginFromRedirect(loc)
        assertEquals(PortalOrigin(false, "10.234.0.1", 8002), o1)
        assertEquals("http://10.234.0.1:8002", o1?.baseUrl())

        val html = """<html><head><meta http-equiv="refresh" content="0;url=https://10.232.0.1:8000/index.html"></head></html>"""
        assertEquals("https://10.232.0.1:8000", extractPortalOriginFromRedirect(html)?.baseUrl())

        val htmlWithXmlnsAndMeta = """
            <html xmlns="http://www.w3.org/1999/xhtml">
            <head><meta http-equiv="refresh" content="0;url=https://10.232.0.1:8000/index.html"></head>
            <body><a href="https://opnsense.org/">OPNsense</a></body>
            </html>
        """.trimIndent()
        assertEquals(
            "https://10.232.0.1:8000",
            extractPortalOriginFromRedirect(htmlWithXmlnsAndMeta)?.baseUrl()
        )

        val htmlWithJsLocation = """<html><script>window.location.replace("http://10.234.0.1:8002/login");</script></html>"""
        assertEquals(
            "http://10.234.0.1:8002",
            extractPortalOriginFromRedirect(htmlWithJsLocation)?.baseUrl()
        )

        val nonRedirectHtml = """
            <html xmlns="http://www.w3.org/1999/xhtml">
            <body><a href="https://opnsense.org/">Portal Footer</a></body>
            </html>
        """.trimIndent()
        assertNull(extractPortalOriginFromRedirect(nonRedirectHtml))

        assertNull(extractPortalOriginFromRedirect("http://www.msftconnecttest.com/redirect"))
        assertNull(extractPortalOriginFromRedirect("https://go.microsoft.com/fwlink/"))
        assertNull(PortalOrigin.fromUrl("http://[fe80::1]:8002/index.html"))
        assertNull(PortalOrigin.fromUrl("http://10.234.0.1:abc/index.html"))
        assertNull(PortalOrigin.fromUrl("ftp://10.234.0.1:8002"))
    }

    @Test
    fun encodesRfc3986FormAndChecksPrivateIpRanges() {
        assertEquals("user=&password=", encodeFormBody("", ""))
        assertEquals(
            "user=gv_demo&password=p%26ss%2Bword%3D1%25%23%20%21",
            encodeFormBody("gv_demo", "p&ss+word=1%# !")
        )
        assertEquals(
            "user=t%C3%AAn&password=m%E1%BA%ADt",
            encodeFormBody("tên", "mật")
        )
        assertTrue(isPrivateIpv4("10.234.0.1") && isCampus10Subnet("10.234.0.1"))
        assertTrue(isPrivateIpv4("127.0.0.1") && !isCampus10Subnet("127.0.0.1"))
        assertTrue(isPrivateIpv4("172.16.5.10") && !isCampus10Subnet("172.16.5.10"))
        assertTrue(isPrivateIpv4("192.168.1.1") && !isCampus10Subnet("192.168.1.1"))
        assertFalse(isPrivateIpv4("172.32.0.1"))
        assertFalse(isPrivateIpv4("8.8.8.8") || isPrivateIpv4("msftconnecttest.com"))
    }
}

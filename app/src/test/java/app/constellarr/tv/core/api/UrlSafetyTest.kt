package app.constellarr.tv.core.api

import app.constellarr.tv.core.session.SavedConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlSafetyTest {
    @Test
    fun `normalizeServerUrl keeps host and base path and trims trailing slashes`() {
        assertEquals(
            "http://192.168.1.10:8080/constellarr",
            normalizeServerUrl(" HTTP://192.168.1.10:8080/constellarr// ").getOrThrow(),
        )
        assertEquals(
            "https://nas.example.com/Media",
            normalizeServerUrl("https://NAS.Example.com/Media").getOrThrow(),
        )
        assertEquals(
            "http://[fd12::1]:8080",
            normalizeServerUrl("http://[FD12::1]:8080").getOrThrow(),
        )
    }

    @Test
    fun `normalizeServerUrl decodes unreserved escapes and uppercases remaining escapes`() {
        assertEquals("http://nas/Media%20Archive", normalizeServerUrl("http://nas/Media%20Archive").getOrThrow())
        assertEquals("http://nas/media.archive", normalizeServerUrl("http://nas/media%2Earchive").getOrThrow())
        assertEquals("http://nas/caf%C3%A9/media", normalizeServerUrl("http://nas/caf%c3%a9/media").getOrThrow())
        assertEquals("http://nas/caf%C3%A9/%22x%22", normalizeServerUrl("http://nas/café/\"x\"").getOrThrow())
        assertEquals("http://nas/a.b/..c", normalizeServerUrl("http://nas/a.b/..c").getOrThrow())
        assertEquals("http://nas/A~-_0", normalizeServerUrl("http://nas/%41%7e%2d%5F%30").getOrThrow())
        assertEquals("http://nas/media%3Barchive", normalizeServerUrl("http://nas/media%3barchive").getOrThrow())
        assertEquals("http://nas/media;archive", normalizeServerUrl("http://nas/media;archive").getOrThrow())
        assertEquals("http://nas/a%40b%25c%3A%2B", normalizeServerUrl("http://nas/a%40b%25c%3A%2b").getOrThrow())
        assertEquals("http://nas/%5Bx%5D%5E%60%7B%7C%7D", normalizeServerUrl("http://nas/[x]^`{|}").getOrThrow())
    }

    @Test
    fun `normalizeServerUrl rejects zone ids dot segments credentials and malformed urls`() {
        val rejected = listOf(
            "",
            "192.168.1.10:8080",
            "ftp://nas",
            "http://user:pw@nas",
            "http://nas/?x=1",
            "http://nas/#top",
            "http://ex\u0430mple.com", // Cyrillic a
            "http://nas server",
            "http://10.0.0.1%2e.attacker.example",
            "http://nas%2fx",
            "http://[fe80::1%en0]",
            "http://[FE80::1%25en0]:8080/",
            "http://[1:2:3]",
            "http://[::1::2]",
            "http://nas:0",
            "http://nas:70000",
            "http://nas\\@evil.example",
            "http://nas/Media/%2e%2e",
            "http://nas/Media/.%2E",
            "http://nas/Media/..",
            "http://nas/old/../media",
            "http://nas/./Media",
            "http://nas/a//b",
            "http://nas/a%2Fb",
            "http://nas/a%5cb",
            "http://nas/a%00",
            "http://nas/a%1F",
            "http://nas/a%7f",
            "http://nas/a%zz",
            "http://nas/a%",
            "http://nas/a%FF",
            "http://nas/a\u0001b",
            "http://nas/a\\b",
            "http://nas/\ud800",
        )
        for (input in rejected) {
            assertTrue("Expected rejection for: $input", normalizeServerUrl(input).isFailure)
        }
    }

    @Test
    fun `sendsInTheClear allows https and private LAN Tailscale IPv6 and single-label hosts`() {
        val safe = listOf(
            "https://media.example.com",
            "HTTPS://8.8.8.8/constellarr",
            "http://10.0.0.5:8080",
            "http://172.16.0.1",
            "http://172.31.255.255",
            "http://192.168.1.10:8080/constellarr",
            "http://127.0.0.1:8080",
            "http://100.64.0.1",
            "http://100.127.255.255",
            "http://[::1]:8080",
            "http://[0:0:0:0:0:0:0:1]",
            "http://[0000::0001]",
            "http://[fd12:3456::1]",
            "http://[fc00::1]",
            "http://[fe80::1]",
            "http://[febf::1]",
            "http://[::ffff:192.168.1.10]",
            "http://[::ffff:c0a8:10a]",
            "http://[::FFFF:0A00:0001]:8080",
            "http://localhost:8080",
            "http://app.localhost:8080",
            "http://nas.local:8080",
            "http://nas.local.",
            "http://nas.tailnet-1234.ts.net",
            "http://jellyfin:8096",
            "http://nas:8080",
            "http://192.168.1.10:8080/api/v1/stream/7?token=x",
        )
        for (url in safe) {
            assertFalse("Expected safe (not cleartext warning) for: $url", sendsInTheClear(url))
        }
    }

    @Test
    fun `sendsInTheClear flags public or unparseable http URLs`() {
        val cleartext = listOf(
            "http://media.example.com",
            "http://8.8.8.8",
            "HTTP://8.8.8.8",
            "http://172.15.0.1",
            "http://172.32.0.1",
            "http://100.63.255.255",
            "http://100.128.0.1",
            "http://192.169.1.1",
            "http://010.0.0.1",
            "http://167772161",
            "http://0x7f000001",
            "http://[2001:db8::1]",
            "http://[fc::1]",
            "http://[fec0::1]",
            "http://[::ffff:8.8.8.8]",
            "http://[::ffff:808:808]",
            "http://[::2]",
            "http://nas.local.example.com",
            "http://ts.net.example.com",
            "http://10.0.0.1%2e.attacker.example",
            "http://192.168.1.1%25.attacker.example",
            "http://[2001:db8::1%25.local]",
            "http://[fe80::1%25en0]:8080",
            "http://nas\\@evil.example",
            "http://media.example.com/api/v1/stream/7?token=x",
        )
        for (url in cleartext) {
            assertTrue("Expected cleartext warning for: $url", sendsInTheClear(url))
        }
    }

    @Test
    fun `normalizePairingCode strips whitespace and dashes and uppercases`() {
        assertEquals("ABCDEF2345", normalizePairingCode(" abcd-ef23 45 "))
    }

    @Test
    fun `parsePastedToken handles bare token and setup JSON`() {
        assertEquals(
            SavedConnection("http://nas:8080", "ctlr_abc", minted = false),
            parsePastedToken(" ctlr_abc ", "http://nas:8080/").getOrThrow(),
        )
        assertEquals(
            SavedConnection("http://nas:8080", "ctlr_abc", minted = false),
            parsePastedToken(
                """{"version":1,"serverURL":"HTTP://nas:8080/","token":"ctlr_abc"}""",
                "http://nas:8080",
            ).getOrThrow(),
        )
        val mismatch = parsePastedToken(
            """{"version":1,"serverURL":"https://elsewhere.example","token":"ctlr_abc"}""",
            "http://nas:8080",
        )
        assertTrue(mismatch.isFailure)
        assertTrue(mismatch.exceptionOrNull()?.message.orEmpty().contains("https://elsewhere.example"))
    }

    @Test
    fun `parsePairingLink validates server and code`() {
        assertNull(parsePairingLink(null, null))
        assertEquals(
            PairingLink("https://nas.example.com", "ABCDEF23"),
            parsePairingLink("https://NAS.example.com/", "abcd-ef23")?.getOrThrow(),
        )
        assertTrue(parsePairingLink("http://nas", " - ")!!.isFailure)
        assertTrue(parsePairingLink("nas", "ABCD")!!.isFailure)
    }
}

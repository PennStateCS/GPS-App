package io.github.pennstatecs.geokit.receiver.emlid

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ReachNetworkScan.scanReachIndicators] must recognise a Reach device even when the identifying token
 * is in the HTML body that the Reach Panel serves as a single long line AFTER the HTTP headers.
 *
 * Captured from the real RS4 Pro (firmware 34.8): `GET /` returns 8 header lines + a blank line, then
 * the whole `<!doctype html>…<title>Reach Panel</title>…` on line 10. The previous implementation
 * stopped after 10 lines, so the body was detected only by a one-line margin — one extra header (ETag,
 * Last-Modified, a proxy header, …) would have hidden it and broken discovery.
 */
class ReachNetworkScanTest {

    private fun scan(response: String): Boolean =
        ReachNetworkScan.scanReachIndicators(response.reader().buffered())

    /** The real RS4 Pro response shape: Panel HTML (with "Reach Panel") on the body line after headers. */
    private fun reachResponse(extraHeaders: List<String>): String {
        val headers = buildList {
            add("HTTP/1.1 200 OK")
            add("Server: nginx/1.24.0")
            add("Date: Sat, 05 Dec 2026 23:14:21 GMT")
            add("Content-Type: text/html; charset=utf-8")
            add("Content-Length: 1097")
            add("Connection: close")
            add("Vary: Accept-Encoding")
            add("Front-End-Https: on")
            addAll(extraHeaders)
        }
        val body = "<!doctype html><html lang=\"\"><head><meta charset=\"utf-8\">" +
            "<title>Reach Panel</title></head><body></body></html>"
        return headers.joinToString("\r\n") + "\r\n\r\n" + body
    }

    @Test
    fun `detects Reach Panel body on the line after the real header set`() {
        assertTrue(scan(reachResponse(emptyList())))
    }

    @Test
    fun `still detects when extra headers push the body far down (regression)`() {
        // Any realistic number of extra headers (proxy, caching, security) must not hide the body.
        val extra = (1..20).map { "X-Extra-Header-$it: value$it" }
        assertTrue("body must be found regardless of header count", scan(reachResponse(extra)))
    }

    @Test
    fun `detects an indicator that appears in a header line`() {
        val response = "HTTP/1.1 200 OK\r\nServer: ReachView\r\nConnection: close\r\n\r\n<html></html>"
        assertTrue(scan(response))
    }

    @Test
    fun `rejects a non-Reach web server`() {
        val response = "HTTP/1.1 200 OK\r\nServer: Apache\r\nContent-Type: text/html\r\n\r\n" +
            "<html><head><title>Router admin</title></head><body>Login</body></html>"
        assertFalse(scan(response))
    }

    @Test
    fun `stops within the byte budget on a flood with no indicator`() {
        val flood = "HTTP/1.1 200 OK\r\n\r\n" + "x".repeat(ReachNetworkScan.MAX_SCAN_CHARS * 4)
        assertFalse(scan(flood))
    }
}

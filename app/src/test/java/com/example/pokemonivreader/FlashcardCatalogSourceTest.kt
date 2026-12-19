package com.example.pokemonivreader

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.*
import org.junit.Test

class FlashcardCatalogSourceTest {
    private class Fake(
        url: URL,
        private val status: Int,
        private val mime: String = "application/json; charset=utf-8",
        private val payload: ByteArray = """{"version":1}""".toByteArray(),
    ) : HttpURLConnection(url) {
        var disconnected = false
        var bytesRead = false
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun connect() = Unit
        override fun getResponseCode() = status
        override fun getContentType() = mime
        override fun getInputStream() = ByteArrayInputStream(payload).also { bytesRead = true }
    }

    @Test fun canRefreshPublicCatalogWithoutSendingPrivateHeaders() {
        lateinit var request: Fake
        val source = FlashcardCatalogSource { url ->
            assertEquals("https://pokemoniv-web.duckdns.org/reader-api/v1/flashcards", url.toString())
            Fake(url, HTTP_OK).also { request = it }
        }
        val revision = "\"" + "a".repeat(64) + "\""
        val result = source.fetch(revision)
        assertEquals(200, result.status)
        assertEquals("""{"version":1}""", result.bytes.decodeToString())
        assertEquals("GET", request.requestMethod)
        assertEquals(revision, request.getRequestProperty("If-None-Match"))
        assertNull(request.getRequestProperty("Cookie"))
        assertNull(request.getRequestProperty("Authorization"))
        assertFalse(request.instanceFollowRedirects)
        assertTrue(request.disconnected)
    }

    @Test fun notModifiedDoesNotReadBodyOrForwardMalformedEtag() {
        lateinit var request: Fake
        val source = FlashcardCatalogSource { url -> Fake(url, HTTP_NOT_MODIFIED).also { request = it } }
        assertEquals(204, source.fetch("untrusted\nheader").status)
        assertNull(request.getRequestProperty("If-None-Match"))
        assertFalse(request.bytesRead)
        assertTrue(request.disconnected)
    }

    @Test fun redirectServerErrorWrongTypeOversizedAndOfflineFailSafely() {
        val tooLarge = ByteArray(4 * 1024 * 1024 + 1)
        for ((status, type, size) in listOf(
            Triple(302, "text/html", 0), Triple(502, "application/json", 0),
            Triple(200, "text/html", 0), Triple(200, "application/json", tooLarge.size),
        )) {
            lateinit var request: Fake
            val source = FlashcardCatalogSource { url ->
                Fake(url, status, type, if (size > 0) tooLarge else ByteArray(0)).also { request = it }
            }
            assertEquals(502, source.fetch(null).status)
            assertTrue(request.disconnected)
        }
        assertEquals(502, FlashcardCatalogSource { throw IOException("offline") }.fetch(null).status)
    }

    companion object {
        private const val HTTP_OK = HttpURLConnection.HTTP_OK
        private const val HTTP_NOT_MODIFIED = HttpURLConnection.HTTP_NOT_MODIFIED
    }
}

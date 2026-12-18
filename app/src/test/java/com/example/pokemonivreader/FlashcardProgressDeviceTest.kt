package com.example.pokemonivreader

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URL
import java.net.SocketTimeoutException
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.*
import org.junit.Test

class FlashcardProgressDeviceTest {
    private val code = "fc1p." + "x".repeat(43)
    private val token = "fc1d." + "a".repeat(43)
    private val scope = "b".repeat(64)
    private val until = 30L * 24 * 60 * 60 + 10L
    private val https = URL("https://pokemoniv-web.duckdns.org/app-api/flashcards-progress-device")

    private class MemoryStore : FlashcardProgressDevice.CredentialStore {
        var saved: FlashcardProgressDevice.Credential? = null
        var clears = 0
        override fun load() = saved
        override fun save(credential: FlashcardProgressDevice.Credential) { saved = credential }
        override fun clear() { saved = null; clears++ }
    }

    private class Response(url: URL, val status: Int, val raw: String) : HttpsURLConnection(url) {
        val outbound = ByteArrayOutputStream()
        var read = false
        var closed = false
        var mime = "application/json;charset=UTF-8"
        var advertised = -1
        var failingRead = false
        override fun getResponseCode() = status
        override fun getContentType() = mime
        override fun getContentLength() = advertised
        override fun getHeaderField(name: String?) = if (name?.equals("Location", true) == true)
            "https://untrusted.example/path" else null
        override fun getOutputStream() = outbound
        override fun getErrorStream(): InputStream = error("server error bodies are private")
        override fun getInputStream(): InputStream {
            read = true
            if (failingRead) throw SocketTimeoutException("never expose exception")
            return ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8))
        }
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun connect() = Unit
        override fun getCipherSuite() = ""
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate>? = null
        fun body() = JSONObject(outbound.toString("UTF-8"))
    }

    private fun receipt() = JSONObject().put("revision", 12).put("cursor", 12).put("more", false)
        .put("changes", JSONArray()).put("accepted", JSONArray()).put("conflicts", JSONArray())

    private fun push() = JSONObject().put("op", "sync").put("scope", scope).put("since", 10).put("changes", JSONArray())

    @Test fun onlyFixedHttpsRedeemAndBearerSyncAndDisconnect() {
        val store = MemoryStore()
        val requests = mutableListOf<Response>()
        val device = FlashcardProgressDevice(store, now = { 10 },
            open = { url ->
                assertEquals(https, url)
                Response(url, 200, if (requests.isEmpty())
                    JSONObject().put("connection", token).put("expires_at", until).put("scope", scope).toString() else receipt().toString())
                    .also { requests += it }
            }, hasAmbientCookies = { false })
        val pairing = device.pair("  $code\n")
        assertTrue(pairing.getBoolean("ok")); assertFalse(pairing.toString().contains(token))
        assertEquals(until, pairing.getJSONObject("value").getLong("expiresAt"))
        assertEquals(scope, pairing.getJSONObject("value").getString("scope"))
        assertEquals(token, store.saved?.connection)
        assertTrue(device.connection().getJSONObject("value").getBoolean("connected"))
        assertEquals("redeem", requests[0].body().getString("op"))
        assertEquals(code, requests[0].body().getString("code"))
        assertEquals(null, requests[0].getRequestProperty("Authorization"))
        val sync = device.sync(push().toString())
        assertEquals(12, sync.getJSONObject("value").getInt("cursor"))
        assertEquals("Bearer $token", requests[1].getRequestProperty("Authorization"))
        assertEquals(null, requests[1].getRequestProperty("Origin"))
        assertEquals(null, requests[1].getRequestProperty("Cookie"))
        assertEquals("sync", requests[1].body().getString("op"))
        assertEquals(scope, requests[1].body().getString("scope"))
        assertTrue(requests.all { it.closed && !it.instanceFollowRedirects && it.requestMethod == "POST" })
        assertFalse(device.disconnect().getJSONObject("value").getBoolean("connected"))
        assertNull(store.saved)
        assertEquals("not_connected", device.sync(push().toString()).getString("error"))
        assertEquals(2, requests.size) // disconnect and status are never network actions
    }

    @Test fun aDifferentRedemptionScopeCannotReplaceAnActiveToken() {
        val store = MemoryStore().apply { saved = FlashcardProgressDevice.Credential(token, until, scope) }
        val replacement = "fc1d." + "y".repeat(43)
        val response = JSONObject().put("connection", replacement).put("expires_at", until).put("scope", "a".repeat(64))
        val device = FlashcardProgressDevice(store, { 10 }, { Response(it, 200, response.toString()) }, { false })
        val mismatch = device.pair(code)
        assertEquals("owner_scope_mismatch", mismatch.getString("error"))
        assertFalse(mismatch.toString().contains(replacement))
        assertEquals(token, store.saved?.connection)
        assertEquals(scope, device.connection().getJSONObject("value").getString("scope"))
    }

    @Test fun redirectAndUnauthorizedNeverLeakAndOnlyUnauthorizedClearsToken() {
        val store = MemoryStore().apply { saved = FlashcardProgressDevice.Credential(token, until, scope) }
        var status = 307
        val opened = mutableListOf<Response>()
        val device = FlashcardProgressDevice(store, { 10 }, { url ->
            assertEquals(https, url)
            Response(url, status, "should-not-read $token").also { opened += it }
        }, { false })
        val redirect = device.sync(push().toString())
        assertEquals("redirect_blocked", redirect.getString("error")); assertEquals(307, redirect.getInt("status"))
        assertNotNull(store.saved)
        status = 401
        val revoked = device.sync(push().toString())
        assertEquals("session_expired", revoked.getString("error"))
        assertEquals(1, store.clears); assertNull(store.saved)
        assertTrue(opened.all { !it.read && it.closed && !it.instanceFollowRedirects })
        assertEquals(2, opened.size)
        assertFalse(revoked.toString().contains(token))
    }

    @Test fun validationSizeAndAmbientCookieGuardDoNotConnect() {
        val store = MemoryStore().apply { saved = FlashcardProgressDevice.Credential(token, until, scope) }
        val device = FlashcardProgressDevice(store, { 10 }, { error("unexpected network") }, { true })
        assertEquals("invalid_pairing_code", device.pair(token).getString("error"))
        assertEquals("invalid_request", device.sync(push().put("event", "fake").toString()).getString("error"))
        assertEquals("invalid_request", device.sync(push().put("since", -1).toString()).getString("error"))
        assertEquals("invalid_request", device.sync(push().put("since", 9_007_199_254_740_992L).toString()).getString("error"))
        assertEquals("invalid_request", device.sync(push().put("changes",
            JSONArray(List(25) { JSONObject() })).toString()).getString("error"))
        assertEquals("request_too_large", device.sync("あ".repeat(667_000)).getString("error"))
        assertEquals("invalid_request", device.sync(push().put("scope", scope.uppercase()).toString()).getString("error"))
        assertEquals("owner_scope_mismatch", device.sync(push().put("scope", "f".repeat(64)).toString()).getString("error"))
        val guarded = device.sync(push().toString())
        assertEquals("transport_unavailable", guarded.getString("error"))
        assertNotNull(store.saved)
    }

    @Test fun malformedUntrustedBodyAndNetworkTimeoutAreNotAcknowledgements() {
        val store = MemoryStore().apply { saved = FlashcardProgressDevice.Credential(token, until, scope) }
        var next = Response(https, 200, receipt().put("changes",
            JSONArray().put(JSONObject().put("note", "injected $token"))).toString())
        val device = FlashcardProgressDevice(store, { 10 }, { next }, { false })
        val rejected = device.sync(push().toString())
        assertEquals("invalid_response", rejected.getString("error"))
        assertFalse(rejected.toString().contains(token))
        next = Response(https, 200, receipt().toString()).apply { mime = "text/html" }
        assertEquals("invalid_response", device.sync(push().toString()).getString("error"))
        assertFalse(next.read)
        next = Response(https, 200, receipt().toString()).apply { advertised = 4 * 1024 * 1024 }
        assertEquals("invalid_response", device.sync(push().toString()).getString("error"))
        assertFalse(next.read)
        next = Response(https, 200, receipt().toString()).apply { failingRead = true }
        val timedOut = device.sync(push().toString())
        assertEquals("offline", timedOut.getString("error"))
        assertFalse(timedOut.toString().contains("exception"))
        assertNotNull(store.saved)
    }

    @Test fun callbackRoundTripsQuotesAndLineSeparatorsAsData() {
        val label = "日本語' \\\" </script> & \u2028 \u2029"
        val envelope = JSONObject().put("value", label)
        val script = FlashcardProgressDevice.callbackScript(42, envelope)
        assertTrue(script.startsWith("if(typeof window.__readerFlashcardProgressResult==='function')window.__readerFlashcardProgressResult(42,"))
        assertFalse(script.contains("</script>")); assertFalse(script.contains('\u2028')); assertFalse(script.contains('\u2029'))
        val literal = script.substringAfter("Result(42,").removeSuffix(");")
        val roundTrip = JSONTokener(literal).nextValue() as String
        assertEquals(label, JSONObject(roundTrip).getString("value"))
    }
}

package com.example.pokemonivreader

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.CookieHandler
import java.net.Proxy
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Only the explicit flashcard-progress device protocol, never general WebView fetch. */
internal class FlashcardProgressDevice(
    private val store: CredentialStore,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val open: (URL) -> HttpsURLConnection = { it.openConnection(Proxy.NO_PROXY) as HttpsURLConnection },
    private val hasAmbientCookies: () -> Boolean = { CookieHandler.getDefault() != null },
) {
    // Deliberately not a data class: accidental stringification must never expose the secret.
    class Credential(val connection: String, val expiresAt: Long, val scope: String)
    interface CredentialStore {
        fun load(): Credential?
        fun save(credential: Credential)
        fun clear()
    }
    private class Failure(val status: Int, val code: String) : IOException()

    fun pair(rawCode: String): JSONObject = result {
        val code = rawCode.trim()
        if (!PAIR.matches(code)) throw Failure(400, "invalid_pairing_code")
        val reply = post(JSONObject().put("op", "redeem").put("code", code), null)
        val token = reply.opt("connection") as? String
        val expires = safeInteger(reply.opt("expires_at"))
        val scope = reply.opt("scope") as? String
        val currentTime = now()
        if (reply.keys().asSequence().toSet() != setOf("connection", "expires_at", "scope") ||
            token == null || scope == null || !SCOPE.matches(scope) ||
            !DEVICE.matches(token) || expires == null || expires <= currentTime ||
            expires > currentTime + 31L * 24 * 60 * 60
        ) throw Failure(502, "invalid_response")
        // Keep a previous pairing if redeem failed. Store before signalling success.
        // A still-valid enrollment can't be replaced by a different owner.
        val current = current()
        if (current != null && current.scope != scope) throw Failure(409, "owner_scope_mismatch")
        val next = Credential(token, expires, scope)
        store.save(next)
        state(next)
    }

    fun sync(raw: String): JSONObject = result {
        if (raw.length > MAX_BYTES || raw.toByteArray(Charsets.UTF_8).size > MAX_BYTES)
            throw Failure(413, "request_too_large")
        val request = try { jsonObject(raw) } catch (_: Exception) {
            throw Failure(400, "invalid_request")
        }
        val changes = request.optJSONArray("changes")
        val scope = request.opt("scope") as? String
        if (request.keys().asSequence().toSet() != REQUEST_KEYS || request.opt("op") != "sync" ||
            scope == null || !SCOPE.matches(scope) ||
            safeInteger(request.opt("since")) == null || changes == null ||
            changes.length() > MAX_CHANGES || !publicData(changes)
        ) throw Failure(400, "invalid_request")
        val credential = current() ?: throw Failure(401, "not_connected")
        if (credential.scope != scope) throw Failure(409, "owner_scope_mismatch")
        val reply = try {
            post(request, credential.connection)
        } catch (error: Failure) {
            if (error.status == 401) {
                try { store.clear() } catch (_: Exception) { /* return the safe HTTP outcome */ }
                throw Failure(401, "session_expired")
            }
            throw error
        }
        if (reply.keys().asSequence().toSet() != RESPONSE_KEYS || safeInteger(reply.opt("revision")) == null ||
            safeInteger(reply.opt("cursor")) == null ||
            reply.opt("more") !is Boolean || reply.opt("changes") !is JSONArray ||
            reply.opt("accepted") !is JSONArray || reply.opt("conflicts") !is JSONArray ||
            !publicData(reply)
        ) throw Failure(502, "invalid_response")
        reply
    }

    fun connection(): JSONObject = result { state(current()) }

    fun disconnect(): JSONObject = result {
        store.clear() // Never touches IndexedDB, exported backups, or learning/session data.
        state(null)
    }

    private fun current(): Credential? {
        val saved = store.load() ?: return null
        if (!DEVICE.matches(saved.connection) || !SCOPE.matches(saved.scope) || saved.expiresAt <= now()) {
            store.clear()
            return null
        }
        return saved
    }

    private fun post(body: JSONObject, bearer: String?): JSONObject {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) throw Failure(413, "request_too_large")
        // WebView's CookieManager is separate. Fail closed rather than consult
        // an ambient Java cookie provider or changing another feature's settings.
        if (hasAmbientCookies()) throw Failure(503, "transport_unavailable")
        val connection = open(URL(ENDPOINT))
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 7_000
            connection.readTimeout = 12_000
            connection.useCaches = false
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Connection", "close")
            bearer?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            // Read neither error nor redirect bodies (which may include raw credentials).
            if (code !in 100..599) throw Failure(502, "invalid_response")
            if (code != 200) throw Failure(code, when (code) {
                in 300..399 -> "redirect_blocked"
                401 -> if (bearer == null) "pairing_code_expired" else "session_expired"
                410 -> "pairing_code_expired"
                429 -> "rate_limited"
                else -> "request_rejected"
            })
            val contentType = connection.contentType?.substringBefore(';')?.trim()
            if (!"application/json".equals(contentType, ignoreCase = true) ||
                connection.contentLength > MAX_RESPONSE_BYTES
            ) throw Failure(502, "invalid_response")
            val raw = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                val deadline = System.nanoTime() + 12_000_000_000L
                while (true) {
                    if (System.nanoTime() > deadline) throw Failure(504, "timeout")
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (output.size() + n > MAX_RESPONSE_BYTES) throw Failure(502, "invalid_response")
                    output.write(buffer, 0, n)
                }
                output.toByteArray().toString(Charsets.UTF_8)
            }
            return try { jsonObject(raw) } catch (_: Exception) {
                throw Failure(502, "invalid_response")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun jsonObject(text: String): JSONObject {
        // Bound the parser's nesting, including on Android's platform org.json.
        var depth = 0
        var quoted = false
        var escaped = false
        for (ch in text) {
            if (quoted) {
                if (escaped) escaped = false else if (ch == '\\') escaped = true else if (ch == '"') quoted = false
            } else when (ch) {
                '"' -> quoted = true
                '\'' -> throw IllegalArgumentException("JSON quoting")
                '[', '{' -> { depth++; require(depth <= 12) }
                ']', '}' -> { depth--; require(depth >= 0) }
            }
        }
        require(!quoted && depth == 0)
        val parser = JSONTokener(text)
        val output = parser.nextValue() as JSONObject
        require(parser.nextClean() == '\u0000')
        return output
    }

    private fun publicData(value: Any?): Boolean = when (value) {
        is JSONObject -> value.keys().asSequence().all { field ->
            field.lowercase() !in PRIVATE_KEYS && !SECRET.containsMatchIn(field) && publicData(value.opt(field))
        }
        is JSONArray -> (0 until value.length()).all { publicData(value.opt(it)) }
        is String -> !SECRET.containsMatchIn(value)
        else -> true
    }

    private fun result(action: () -> JSONObject): JSONObject = try {
        JSONObject().put("ok", true).put("status", 200).put("value", action())
    } catch (error: Failure) {
        error(error.status, error.code)
    } catch (_: IOException) {
        error(503, "offline")
    } catch (_: Exception) {
        error(503, "transport_unavailable")
    }

    companion object {
        internal const val ENDPOINT = "https://pokemoniv-web.duckdns.org/app-api/flashcards-progress-device"
        const val MAX_BYTES = 2_000_000
        const val MAX_CHANGES = 24
        private const val MAX_RESPONSE_BYTES = 3 * 1024 * 1024
        private const val MAX_REVISION = 9_007_199_254_740_991L
        private val PAIR = Regex("""fc1p\.[A-Za-z0-9_-]{43}""")
        private val DEVICE = Regex("""fc1d\.[A-Za-z0-9_-]{43}""")
        private val SECRET = Regex("""fc1[pd]\.[A-Za-z0-9_-]{43}""")
        private val SCOPE = Regex("""[a-f0-9]{64}""")
        private val REQUEST_KEYS = setOf("op", "scope", "since", "changes")
        private val RESPONSE_KEYS = setOf("revision", "cursor", "more", "changes", "accepted", "conflicts")
        private val PRIVATE_KEYS = setOf("connection", "token", "authorization", "password", "secret", "api_key", "pairing_code")

        private fun safeInteger(value: Any?): Long? = when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> null
        }?.takeIf { it in 0..MAX_REVISION }

        private fun state(credential: Credential?) = JSONObject()
            .put("connected", credential != null)
            .apply { if (credential != null) put("expiresAt", credential.expiresAt).put("scope", credential.scope) }

        fun error(status: Int, code: String): JSONObject = JSONObject()
            .put("ok", false).put("status", status).put("error", code)

        /** The fixed JS callback receives an inert string, not executable server source. */
        fun callbackScript(id: Int, envelope: JSONObject): String {
            require(id > 0)
            val encoded = JSONObject.quote(envelope.toString())
                .replace("<", "\\u003c").replace(">", "\\u003e").replace("&", "\\u0026")
                .replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
            return "if(typeof window.__readerFlashcardProgressResult==='function')window.__readerFlashcardProgressResult($id,$encoded);"
        }
    }
}

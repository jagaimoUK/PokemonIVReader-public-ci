package com.example.pokemonivreader

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A single public GET on the current Web origin, independent of the WebView's storage origin. */
internal class FlashcardCatalogSource(
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    data class Result(val status: Int, val reason: String, val bytes: ByteArray = ByteArray(0))

    fun fetch(etag: String?): Result = try {
        val connection = open(URL(ENDPOINT))
        try {
            connection.apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 5000
                readTimeout = 6000
                setRequestProperty("Accept", "application/json")
                if (etag != null && ETAG.matches(etag)) setRequestProperty("If-None-Match", etag)
            }
            when (connection.responseCode) {
                // WebResourceResponse forbids synthetic redirects, including HTTP 304.
                HttpURLConnection.HTTP_NOT_MODIFIED -> Result(204, "No Content")
                HttpURLConnection.HTTP_OK -> {
                    if (connection.contentType?.substringBefore(';')?.trim()?.lowercase() != "application/json") {
                        throw IOException("Invalid catalog content type")
                    }
                    val bytes = connection.inputStream.use { input ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (out.size() + count > MAX_BYTES) throw IOException("Catalog too large")
                            out.write(buffer, 0, count)
                        }
                        out.toByteArray()
                    }
                    Result(200, "OK", bytes)
                }
                else -> Result(502, "Bad Gateway")
            }
        } finally {
            connection.disconnect()
        }
    } catch (_: IOException) {
        Result(502, "Bad Gateway")
    }

    companion object {
        const val PATH = "/reader-api/v1/flashcards"
        const val ENDPOINT = ReaderWebEndpoints.ORIGIN + PATH
        private const val MAX_BYTES = 4 * 1024 * 1024
        private val ETAG = Regex("\"[0-9a-fA-F]{64}\"")
    }
}

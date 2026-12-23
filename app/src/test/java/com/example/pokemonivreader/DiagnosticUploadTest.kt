package com.example.pokemonivreader

import android.util.AtomicFile
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class DiagnosticUploadTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val contract by lazy {
        context.assets.open("diagnostics_contract.json").bufferedReader().use { JSONObject(it.readText()) }
    }
    private val now=1_797_165_000_000L
    private val epoch="fixture-epoch"
    private val id="123e4567-e89b-42d3-a456-426614174000"
    private val op="123e4567-e89b-42d3-a456-426614174001"

    private fun row(id: String = this.id, whenMs: Long = now, generation: String = epoch): JSONObject {
        val doc=DiagnosticUpload.payload(contract,"BOX","READING_BOX_PAGE","PLACEMENT_FAILED",
            "unspecified",op,whenMs,"1.5.1082",1082,36,0,
            listOf(DiagnosticUpload.Event("BOX_PAGE","READING_BOX_PAGE",collected=24,missing=3)),id)
        return JSONObject().put("epoch",generation).put("row",doc)
    }

    @get:Rule val temp=TemporaryFolder()

    @Test fun noRawDeviceOrIndividualDataAndUnknownCodesAreNotExported() {
        val payload=DiagnosticUpload.payload(contract,"BOX","secret-person","name-like-secret",
            "sensitive",op,now,"bad version secret",1082,36,3,
            listOf(DiagnosticUpload.Event("RAW_SEARCH_SECRET","OTHER"),DiagnosticUpload.Event("BOX_PAGE","private-phase",collected=2)),id)
        assertEquals("OTHER",payload.getString("phase"))
        assertEquals("OTHER",payload.getString("reason"))
        assertEquals("unspecified",payload.getString("detailCode"))
        assertEquals("0.0",payload.getString("version"))
        assertTrue(payload.getBoolean("redacted"))
        assertEquals(4,payload.getInt("omittedEvents"))
        assertEquals(1,payload.getJSONArray("events").length())
        assertEquals("OTHER",payload.getJSONArray("events").getJSONObject(0).getString("phase"))
        assertFalse(payload.toString().contains("secret",ignoreCase=true))
        assertFalse(payload.toString().contains("private"))
    }

    @Test fun diskRereadPreservesOriginalIdAndPayloadForRetry() {
        val target=File(temp.root,"queue")
        val outbound=row()
        DiagnosticUpload.storeRows(AtomicFile(target),listOf(outbound))
        val restored=DiagnosticUpload.readRows(AtomicFile(target)).single()
        assertEquals(id,restored.getJSONObject("row").getString("logId"))
        assertEquals(outbound.toString(),restored.toString())
        assertEquals(DiagnosticUpload.Delivery.RETRY,DiagnosticUpload.delivery(503,id,""))
        assertEquals(DiagnosticUpload.Delivery.ACCEPTED,
            DiagnosticUpload.delivery(200,id,"""{"logId":"$id","chunks":2}"""))
        assertEquals(DiagnosticUpload.Delivery.RETRY,
            DiagnosticUpload.delivery(201,id,"""{"logId":"other","chunks":2}"""))
    }

    @Test fun campaignQueueBoundsRejectOldAndOtherEpochAndKeepNewest() {
        val current=(1..50).map { row(UUID.randomUUID().toString(),now-it) }
        val old=row(whenMs=now-DiagnosticUpload.MAX_RESIDENCE_MS-1)
        val wrong=row(generation="retired")
        val fresh=row()
        val retained=DiagnosticUpload.boundedRows(current+old+wrong,fresh,epoch,now)
        assertEquals(DiagnosticUpload.MAX_ITEMS,retained.size)
        assertTrue(retained.none { it === old || it === wrong })
        assertEquals(fresh,retained.last())
    }

    @Test fun maintenancePrunesExpiredAndOtherEpochWithoutReorderingCurrentRows() {
        val file=AtomicFile(File(temp.root,"maintenance-queue"))
        val old=row(whenMs=now-DiagnosticUpload.MAX_RESIDENCE_MS-1)
        val boundary=row(id=UUID.randomUUID().toString(),whenMs=now-DiagnosticUpload.MAX_RESIDENCE_MS)
        val wrong=row(generation="retired")
        val fresh=row(id=UUID.randomUUID().toString())
        DiagnosticUpload.storeRows(file,listOf(old,boundary,wrong,fresh))
        val expected=listOf(boundary,fresh).map { it.toString() }
        assertEquals(expected,DiagnosticUpload.pruneCurrentRows(file,epoch,now).map { it.toString() })
        assertEquals(expected,DiagnosticUpload.readRows(file).map { it.toString() })
        val bytes=file.readFully()
        assertEquals(expected,DiagnosticUpload.pruneCurrentRows(file,epoch,now).map { it.toString() })
        assertTrue(bytes.contentEquals(file.readFully()))
    }

    @Test fun onlyExplicitCloudRunOriginAndNoRedirectOrCredentialPropagation() {
        assertFalse(DiagnosticUpload.enabled)
        assertEquals("https://my-service.run.app",DiagnosticUpload.validOrigin("https://my-service.run.app:443/"))
        listOf("http://my-service.run.app","https://fake.run.app.web.example", "https://user@my-service.run.app",
            "https://my-service.run.app/path","https://my-service.run.app/?x=1","https://my-service.run.app:80",
            "https://example.com").forEach { assertNull(DiagnosticUpload.validOrigin(it)) }
        for (status in listOf(301,307,401,403,404)) {
            assertEquals(DiagnosticUpload.Delivery.AUTH,DiagnosticUpload.delivery(status,id,""))
        }
        for (status in listOf(409,413,415)) {
            assertEquals(DiagnosticUpload.Delivery.REJECTED,DiagnosticUpload.delivery(status,id,""))
        }
        assertEquals(DiagnosticUpload.Delivery.RETRY,DiagnosticUpload.delivery(429,id,""))
    }

    @Test fun boxCorrelationIsOpaqueStableAndDoesNotReuseAcrossAttempts() {
        val first=DiagnosticUpload.boxOperation("abcdef12","7890abcd")
        assertEquals(first,DiagnosticUpload.boxOperation("abcdef12","7890abcd"))
        assertNotEquals(first,DiagnosticUpload.boxOperation("abcdef13","7890abcd"))
        assertEquals(5,UUID.fromString(first).version())
        assertEquals(2,UUID.fromString(first).variant())
        assertNull(DiagnosticUpload.boxOperation("include:a-secret","7890abcd"))
    }
}

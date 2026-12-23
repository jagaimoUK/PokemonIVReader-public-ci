package com.example.pokemonivreader

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.File
import java.net.URI
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject

/**
 * Only typed diagnostic observations cross here; the existing formatted reports are never a source.
 * No configuration, disk I/O, scheduling or network work on recognition / accessibility callbacks.
 */
internal object DiagnosticUpload {
    const val MAX_ITEMS = 40
    const val MAX_RESIDENCE_MS = 7L * 24 * 60 * 60 * 1000
    private const val MAX_ITEM_BYTES = 64 * 1024
    private const val WORK = "reader-diagnostics-upload-v1"
    private const val ALIAS = "reader-diagnostics-upload-key-v1"
    private val tokenPattern = Regex("[0-9a-f]{64}")
    private val versionPattern = Regex("[0-9]{1,5}(\\.[0-9]{1,5}){1,3}(-debug)?")
    private val uuidPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[45][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    private val shortId = Regex("[a-f0-9]{8,24}")
    private val lock = Any()
    private val tasks = ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS, ArrayBlockingQueue(48),
        ThreadPoolExecutor.AbortPolicy())
    private data class Config(val origin: String, val token: String, val epoch: String)
    data class Event(val event: String, val phase: String, val elapsedMs: Long = 0, val repeat: Int = 1,
        val collected: Int? = null, val missing: Int? = null, val saved: Int? = null, val automatic: Boolean? = null)
    enum class Delivery { ACCEPTED, RETRY, AUTH, REJECTED }
    @Volatile private var active = false
    @Volatile private var epoch: String? = null
    @Volatile private var authPaused = false
    private var loaded = false
    private var config: Config? = null
    private var contract: JSONObject? = null
    val enabled: Boolean get() = active
    val needsCredentials: Boolean get() = authPaused

    fun install(context: Context) {
        val app = context.applicationContext
        submit {
            synchronized(lock) {
                if (!loaded) {
                    config = readConfig(app)
                    epoch = config?.epoch
                    authPaused = authFile(app).baseFile.isFile
                    active = config != null
                    loaded = true
                }
                val current = config?.epoch ?: return@synchronized
                val keep = pruneCurrentRows(queueFile(app), current, System.currentTimeMillis())
                if (!authPaused && keep.isNotEmpty()) schedule(app, false)
            }
        }
    }

    fun validOrigin(value: String): String? = runCatching {
        val uri = URI(value.trim())
        val host = uri.host?.lowercase() ?: return null
        if (uri.scheme?.lowercase() != "https" || uri.userInfo != null || uri.port !in listOf(-1,443) ||
            uri.rawQuery != null || uri.rawFragment != null || uri.rawPath !in listOf("", "/") ||
            !host.endsWith(".run.app") || host.removeSuffix(".run.app").isBlank()) return null
        // Only explicitly configured Cloud Run origin. No redirects or arbitrary credential destinations.
        "https://" + host
    }.getOrNull()

    fun configure(context: Context, originInput: String?, tokenInput: String?, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        val newConfig = if (originInput == null && tokenInput == null) null else {
            val checkedOrigin = originInput?.let(::validOrigin)
            val checkedToken = tokenInput?.trim()?.takeIf(tokenPattern::matches)
            if (checkedOrigin == null || checkedToken == null) { done(false); return }
            Config(checkedOrigin, checkedToken, UUID.randomUUID().toString())
        }
        if (!submit {
            val saved = runCatching {
                synchronized(lock) {
                    // Old queued rows must not reach a newly configured recipient.
                    // Persist an epoch in every row as a second independent barrier.
                    if (newConfig == null) configFile(app).delete() else writeConfig(app, newConfig)
                    config = newConfig
                    epoch = newConfig?.epoch
                    active = newConfig != null
                    loaded = true
                    authPaused = false
                    authFile(app).delete()
                    queueFile(app).delete()
                    WorkManager.getInstance(app).cancelUniqueWork(WORK)
                }
            }.isSuccess
            done(saved)
        }) done(false)
    }

    fun offer(context: Context, feature: String, phase: String, reason: String, operationId: String? = null,
        detailCode: String = "unspecified", omitted: Int = 0, events: () -> List<Event> = { emptyList() }) {
        val current = epoch ?: return
        if (!active) return
        val app = context.applicationContext
        val occurred = System.currentTimeMillis()
        // Snapshot trace at the event boundary, not after later UI changes. No raw detail fields.
        val snapshot = runCatching { events().take(512) }.getOrDefault(emptyList())
        submit {
            synchronized(lock) {
                if (!active || config?.epoch != current) return@synchronized
                val contract = contract ?: app.assets.open("diagnostics_contract.json")
                    .bufferedReader().use { JSONObject(it.readText()) }.also { contract = it }
                @Suppress("DEPRECATION")
                val info = app.packageManager.getPackageInfo(app.packageName, 0)
                val op = operationId?.takeIf(uuidPattern::matches) ?: UUID.randomUUID().toString()
                val row = payload(contract, feature, phase, reason, detailCode, op, occurred,
                    info.versionName.orEmpty(), info.longVersionCode, Build.VERSION.SDK_INT, omitted, snapshot)
                val bytes = row.toString().toByteArray(Charsets.UTF_8)
                if (bytes.size > MAX_ITEM_BYTES) return@synchronized
                val old = queue(app)
                val keep = boundedRows(old, JSONObject().put("epoch",current).put("row",row),
                    current, occurred)
                saveQueue(app, keep)
                if (!authPaused) schedule(app, old.none { isCurrent(it,current,occurred) })
            }
        }
    }

    internal fun payload(contract: JSONObject, feature: String, phase: String, reason: String, detailCode: String,
        operationId: String, occurred: Long, version: String, build: Long, sdk: Int, omitted: Int,
        snapshot: List<Event>, logId: String = UUID.randomUUID().toString()): JSONObject {
        fun allowed(name: String, value: String): Boolean {
            val list=contract.getJSONArray(name)
            return (0 until list.length()).any { list.optString(it)==value }
        }
        fun code(name: String, value: String, fallback: String) = value.takeIf { allowed(name,it) } ?: fallback
        val events = JSONArray()
        var discarded = (snapshot.size - 512).coerceAtLeast(0)
        snapshot.take(512).forEach { e ->
            if (!allowed("event",e.event)) { discarded++; return@forEach }
            val clean = JSONObject().put("event",e.event).put("phase",code("phase",e.phase,"OTHER"))
                .put("elapsedMs",e.elapsedMs.coerceIn(0,86_400_000)).put("repeat",e.repeat.coerceIn(1,1_000_000))
            e.collected?.let { clean.put("collected", it.coerceIn(0,100_000)) }
            e.missing?.let { clean.put("missing", it.coerceIn(0,100_000)) }
            e.saved?.let { clean.put("saved", it.coerceIn(0,100_000)) }
            e.automatic?.let { clean.put("automatic",it) }
            events.put(clean)
        }
        return JSONObject().put("schema",1).put("logId",logId).put("operationId",operationId)
            .put("occurredAtMs",occurred).put("version",version.takeIf(versionPattern::matches) ?: "0.0")
            .put("build",build.coerceIn(1,Int.MAX_VALUE.toLong())).put("androidApi",sdk)
            .put("feature",code("feature",feature,"READER")).put("phase",code("phase",phase,"OTHER"))
            .put("reason",code("reason",reason,"OTHER")).put("detailCode",code("detailCode",detailCode,"unspecified"))
            .put("redacted",true).put("omittedEvents",(omitted.toLong()+discarded).coerceIn(0,1_000_000))
            .put("events",events)
    }

    fun boxOperation(attempt: String, session: String): String? {
        if (!shortId.matches(attempt) || !shortId.matches(session)) return null
        val h = java.security.MessageDigest.getInstance("SHA-256").digest(("reader-box:" + session + ":" + attempt).toByteArray())
        val b = java.nio.ByteBuffer.wrap(h)
        return UUID((b.long and -61441L) or 20480L, (b.long and 0x3fffffffffffffffL) or Long.MIN_VALUE).toString()
    }

    internal fun isCurrent(item: JSONObject, current: String, now: Long): Boolean =
        item.optString("epoch")==current &&
            item.optJSONObject("row")?.optLong("occurredAtMs",0)?.let { it in (now-MAX_RESIDENCE_MS)..(now+120_000) }==true

    internal fun boundedRows(rows: List<JSONObject>, item: JSONObject, current: String, now: Long): List<JSONObject> =
        (rows.filter { isCurrent(it,current,now) } + item).takeLast(MAX_ITEMS)

    private fun submit(work: () -> Unit): Boolean = try {
        tasks.execute { runCatching(work) }
        true
    } catch (_: java.util.concurrent.RejectedExecutionException) { false }

    private fun schedule(app: Context, append: Boolean) {
        // Only an empty->nonempty transition appends after a finishing worker.
        // KEEP otherwise preserves network backoff instead of replacing running work.
        val request = OneTimeWorkRequestBuilder<DiagnosticUploadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60L, TimeUnit.SECONDS).build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK,
            if (append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, request)
    }

    private fun configFile(app: Context) = AtomicFile(File(app.noBackupFilesDir,"diagnostic-upload-config-v1.json"))
    private fun queueFile(app: Context) = AtomicFile(File(app.noBackupFilesDir,"diagnostic-upload-queue-v1.json"))
    private fun authFile(app: Context) = AtomicFile(File(app.noBackupFilesDir,"diagnostic-upload-auth-paused-v1"))

    private fun write(file: AtomicFile, bytes: ByteArray) {
        val stream = file.startWrite()
        try { stream.write(bytes); file.finishWrite(stream) }
        catch (e: Exception) { file.failWrite(stream); throw e }
    }

    internal fun readRows(file: AtomicFile): List<JSONObject> = runCatching {
        val arr=JSONArray(String(file.readFully(),Charsets.UTF_8))
        (0 until arr.length()).mapNotNull(arr::optJSONObject)
    }.getOrDefault(emptyList())

    internal fun storeRows(file: AtomicFile, rows: List<JSONObject>) {
        val arr=JSONArray()
        rows.forEach { arr.put(it) }
        write(file,arr.toString().toByteArray(Charsets.UTF_8))
    }

    internal fun pruneCurrentRows(file: AtomicFile, current: String, now: Long): List<JSONObject> {
        val rows = readRows(file)
        val keep = rows.filter { isCurrent(it,current,now) }
        if (rows.size != keep.size) storeRows(file,keep)
        return keep
    }

    private fun queue(app: Context) = readRows(queueFile(app))
    private fun saveQueue(app: Context, rows: List<JSONObject>) = storeRows(queueFile(app),rows)

    private fun key(generate: Boolean): SecretKey? {
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS,null) as? SecretKey)?.let { return it }
        if (!generate) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun writeConfig(app: Context, value: Config) {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,requireNotNull(key(true)))
        val clear=JSONObject().put("origin",value.origin).put("token",value.token)
            .put("epoch",value.epoch).toString().toByteArray(Charsets.UTF_8)
        try {
            val doc=JSONObject().put("iv",Base64.encodeToString(cipher.iv,Base64.NO_WRAP))
                .put("cipher",Base64.encodeToString(cipher.doFinal(clear),Base64.NO_WRAP))
            write(configFile(app),doc.toString().toByteArray(Charsets.UTF_8))
        } finally { clear.fill(0) }
    }

    private fun readConfig(app: Context): Config? = runCatching {
        val doc=JSONObject(String(configFile(app).readFully(),Charsets.UTF_8))
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,requireNotNull(key(false)),
            GCMParameterSpec(128,Base64.decode(doc.getString("iv"),Base64.NO_WRAP)))
        val clear=cipher.doFinal(Base64.decode(doc.getString("cipher"),Base64.NO_WRAP))
        try {
            val parsed=JSONObject(String(clear,Charsets.UTF_8))
            Config(requireNotNull(validOrigin(parsed.getString("origin"))),
                parsed.getString("token").also { require(tokenPattern.matches(it)) },
                parsed.getString("epoch").also { require(uuidPattern.matches(it)) })
        } finally { clear.fill(0) }
    }.getOrNull()

    internal fun delivery(status: Int, id: String, response: String): Delivery = when (status) {
        200,201 -> if (runCatching {
            val doc=JSONObject(response)
            doc.optString("logId")==id && doc.optInt("chunks") in 1..11
        }.getOrDefault(false)) Delivery.ACCEPTED else Delivery.RETRY
        301,302,303,307,308,401,403,404,405 -> Delivery.AUTH
        400,409,413,415 -> Delivery.REJECTED
        else -> Delivery.RETRY
    }

    private fun upload(value: Config, row: JSONObject): Delivery {
        val connection=URL(value.origin+"/v1/diagnostics").openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects=false
            connection.requestMethod="POST"
            connection.connectTimeout=7_000
            connection.readTimeout=10_000
            connection.doOutput=true
            connection.setRequestProperty("Authorization","Bearer "+value.token)
            connection.setRequestProperty("Content-Type","application/json")
            val body=row.toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val status=connection.responseCode
            val response=if (status==200 || status==201) connection.inputStream.use {
                val buf=ByteArray(1025)
                var count=0
                while (count<buf.size) {
                    val n=it.read(buf,count,buf.size-count)
                    if (n<0) break
                    count+=n
                }
                if (count>=buf.size) "" else String(buf,0,count,Charsets.UTF_8)
            } else ""
            return delivery(status,row.getString("logId"),response)
        } catch (_: Exception) {
            return Delivery.RETRY
        } finally { connection.disconnect() }
    }

    fun drain(app: Context, stopped: () -> Boolean): Boolean {
        val value=synchronized(lock) {
            val current = readConfig(app) ?: return true
            if (authFile(app).baseFile.isFile) {
                // Even when paused, expire diagnostic rows without retrying authentication.
                runCatching { pruneCurrentRows(queueFile(app), current.epoch, System.currentTimeMillis()) }
                return true
            }
            current
        }
        repeat(MAX_ITEMS) {
            if (stopped()) return false
            val row=synchronized(lock) {
                if (readConfig(app)!=value) return true
                val keep=pruneCurrentRows(queueFile(app), value.epoch, System.currentTimeMillis())
                keep.firstOrNull()?.getJSONObject("row") ?: return true
            }
            val id=row.getString("logId")
            val result=upload(value,row)
            if (stopped()) return false
            synchronized(lock) {
                if (readConfig(app)!=value) return true
                when (result) {
                    Delivery.RETRY -> return false
                    Delivery.AUTH -> {
                        write(authFile(app),byteArrayOf(1))
                        authPaused=true
                        return true
                    }
                    Delivery.ACCEPTED,Delivery.REJECTED -> saveQueue(app,queue(app).filterNot {
                        it.optJSONObject("row")?.optString("logId")==id
                    })
                }
            }
        }
        return synchronized(lock) { queue(app).isEmpty() }
    }
}

class DiagnosticUploadWorker(context: Context, parameters: WorkerParameters) : Worker(context,parameters) {
    override fun doWork(): Result = if (runCatching {
        DiagnosticUpload.drain(applicationContext) { isStopped }
    }.getOrDefault(false)) Result.success() else Result.retry()
}

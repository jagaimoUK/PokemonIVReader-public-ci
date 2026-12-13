package com.example.pokemonivreader

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import rikka.shizuku.Shizuku

internal const val SHIZUKU_MANAGER = "moe.shizuku.privileged.api"
internal const val TOAST_REQUEST_CODE = 132
internal enum class ToastConnection { MISSING, STOPPED, PERMISSION, READY, UNSUPPORTED }

internal class FileToastJournal(context: Context) : ToastJournal {
    private val file = AtomicFile(File(context.noBackupFilesDir, "system-toast-restore-v1.txt"))
    override fun get(): ToastReceipt? {
        val data = try { file.readFully().toString(Charsets.UTF_8).trim().split(':') }
        catch (e: java.io.FileNotFoundException) {
            if (file.baseFile.exists()) throw e
            return null
        }
        check(data.size == 3 && data[0] == "systemui-toast-v1")
        val id = data[1].toInt().also { check(it >= 0) }
        val original = checkNotNull(ToastMode.from(data[2])).also { check(it != ToastMode.IGNORE) }
        return ToastReceipt(id, original)
    }

    override fun put(receipt: ToastReceipt) {
        val out = file.startWrite()
        try {
            out.write("systemui-toast-v1:${receipt.user}:${receipt.original.wire}".toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
            check(get() == receipt)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    override fun clear() {
        file.delete()
        check(get() == null)
    }
}

internal data class SystemToastObservation(val mode: ToastMode, val time: Long)

internal class SystemToastClient(private val context: Context) {
    val user = android.os.Process.myUid() / 100000
    val journal = FileToastJournal(context)
    private val observed = AtomicFile(File(context.noBackupFilesDir, "system-toast-observed-v1.txt"))
    fun canRestore(): Boolean = runCatching { journal.get()?.user == user }.getOrDefault(false)
    fun lastVerified(): SystemToastObservation? = runCatching {
        val fields = observed.readFully().toString(Charsets.UTF_8).split(':')
        if (fields.size != 3 || fields[0].toInt() != user) null
        else ToastMode.from(fields[1])?.let { SystemToastObservation(it, fields[2].toLong()) }
    }.getOrNull()
    suspend fun rememberVerified(record: SystemToastObservation) = withContext(Dispatchers.IO) {
        runCatching {
            val stream = observed.startWrite()
            try {
                stream.write("$user:${record.mode.wire}:${record.time}".toByteArray(Charsets.UTF_8))
                observed.finishWrite(stream)
            } catch (e: Exception) {
                observed.failWrite(stream)
                throw e
            }
        }
        Unit
    }
    fun connection(): ToastConnection {
        val installed = try {
            context.packageManager.getPackageInfo(SHIZUKU_MANAGER, 0); true
        } catch (_: PackageManager.NameNotFoundException) { false }
        if (!installed) return ToastConnection.MISSING
        return try {
            when {
                !Shizuku.pingBinder() -> ToastConnection.STOPPED
                Shizuku.isPreV11() || Shizuku.getVersion() < 13 -> ToastConnection.UNSUPPORTED
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ToastConnection.PERMISSION
                Shizuku.getUid() != 2000 -> ToastConnection.UNSUPPORTED
                else -> ToastConnection.READY
            }
        } catch (_: RuntimeException) { ToastConnection.STOPPED }
    }

    fun request() = Shizuku.requestPermission(TOAST_REQUEST_CODE)

    suspend fun perform(action: ToastAction): ToastChange {
        if (connection() != ToastConnection.READY) return ToastChange(null, "Shizukuに接続できません。")
        val args = Shizuku.UserServiceArgs(ComponentName(context, SystemToastUserService::class.java))
            .processNameSuffix("toast_ops").tag("reader-toast-132").version(1).daemon(false)
        var active: ServiceConnection? = null
        return try {
            val binder = withTimeout(5000) {
                suspendCancellableCoroutine<IBinder> { continuation ->
                    val connection = object : ServiceConnection {
                        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                            if (continuation.isActive) continuation.resume(binder)
                        }
                        override fun onServiceDisconnected(name: ComponentName) {
                            if (continuation.isActive) continuation.resumeWithException(IllegalStateException("Shizuku disconnected"))
                        }
                    }
                    active = connection
                    Shizuku.bindUserService(args, connection)
                }
            }
            withContext(Dispatchers.IO) {
                val remote = ISystemToastService.Stub.asInterface(binder)
                val access = object : SystemToastAccess {
                    override fun read(user: Int) = ToastMode.from(remote.mode(user))
                    override fun compareAndSet(user: Int, before: ToastMode, after: ToastMode) =
                        remote.setIfMatches(user, before.wire, after.wire)
                }
                synchronized(operationLock) { SystemToastPolicy(journal, access).perform(user, action) }
            }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            ToastChange(null, "接続が時間内に完了しませんでした。")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            ToastChange(null, "結果を確認できません。Shizukuの接続と復元用の記録を確認してください。")
        } finally {
            active?.let { runCatching { Shizuku.unbindUserService(args, it, true) } }
        }
    }

    private companion object { val operationLock = Any() }
}

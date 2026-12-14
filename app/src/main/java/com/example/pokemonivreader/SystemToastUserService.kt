package com.example.pokemonivreader

import androidx.annotation.Keep
import java.util.concurrent.TimeUnit

/** Shizuku UserService. No generic shell endpoint and no shell interpolation. */
@Keep
class SystemToastUserService : ISystemToastService.Stub() {
    override fun destroy() { kotlin.system.exitProcess(0) }

    @Synchronized
    override fun mode(user: Int): String? = readMode(user)?.wire

    @Synchronized
    override fun setIfMatches(user: Int, expected: String?, target: String?): Boolean {
        val before = ToastMode.from(expected) ?: return false
        val after = ToastMode.from(target) ?: return false
        if (before == after || before != ToastMode.IGNORE && after != ToastMode.IGNORE) return false
        if (!ownsUser(user) || readMode(user) != before) return false
        if (!ownsUser(user)) return false
        return runFixed("/system/bin/cmd", "appops", "set", "--user", user.toString(),
            "com.android.systemui", "TOAST_WINDOW", after.wire) != null
    }

    private fun readMode(user: Int): ToastMode? {
        if (!ownsUser(user)) return null
        val text = runFixed("/system/bin/cmd", "appops", "get", "--user", user.toString(),
            "com.android.systemui", "TOAST_WINDOW") ?: return null
        return parseToastMode(text)
    }

    private fun ownsUser(user: Int): Boolean {
        // Support the ordinary ADB shell path only, and never touch another user's SystemUI.
        if (android.os.Process.myUid() != 2000 || user < 0) return false
        // The Binder is returned by Shizuku only to its authorized owner; also reject a different Android user.
        val caller = android.os.Binder.getCallingUid()
        if (caller < 10000 || caller / 100000 != user) return false
        return runFixed("/system/bin/am", "get-current-user")?.trim()?.toIntOrNull() == user
    }

    private fun runFixed(vararg args: String): String? {
        return try {
            val process = ProcessBuilder(*args).redirectErrorStream(true).start()
            try {
                // The two fixed reads return a few lines. If the process hangs or
                // floods its pipe, it is terminated before any output is consumed.
                if (!process.waitFor(2, TimeUnit.SECONDS) || process.exitValue() != 0) null
                else process.inputStream.use { input ->
                    val data = ByteArray(4097)
                    var used = 0
                    while (used < data.size) {
                        val n = input.read(data, used, data.size - used)
                        if (n < 0) break
                        used += n
                    }
                    if (used == data.size) null else String(data, 0, used, Charsets.UTF_8)
                }
            } finally { process.destroyForcibly() }
        } catch (_: Exception) { null }
    }
}

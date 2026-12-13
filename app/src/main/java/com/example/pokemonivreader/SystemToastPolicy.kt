package com.example.pokemonivreader

internal enum class ToastMode(val wire: String) {
    DEFAULT("default"), ALLOW("allow"), IGNORE("ignore"), DENY("deny"), FOREGROUND("foreground");
    companion object {
        fun from(value: String?): ToastMode? = entries.firstOrNull { it.wire == value }
    }
}

internal data class ToastReceipt(val user: Int, val original: ToastMode)
internal data class ToastChange(val mode: ToastMode?, val result: String)

internal interface ToastJournal {
    fun get(): ToastReceipt?
    fun put(receipt: ToastReceipt)
    fun clear()
}

internal interface SystemToastAccess {
    fun read(user: Int): ToastMode?
    // Must compare again in the privileged process, immediately before mutation.
    fun compareAndSet(user: Int, before: ToastMode, after: ToastMode): Boolean
}

internal class SystemToastPolicy(private val journal: ToastJournal, private val access: SystemToastAccess) {
    fun perform(user: Int, action: ToastAction): ToastChange {
        val current = access.read(user) ?: return ToastChange(null, "端末の設定を確認できません。")
        return when (action) {
            ToastAction.READ -> ToastChange(current, "")
            ToastAction.SUPPRESS -> {
                val old = journal.get()
                if (old != null && (old.user != user || current != ToastMode.IGNORE)) {
                    return ToastChange(current, "前回の保存記録と端末の状態が異なります。設定は変更していません。")
                }
                if (current == ToastMode.IGNORE) return ToastChange(current, "すでに非表示です。")
                journal.put(ToastReceipt(user, current))
                write(user, current, ToastMode.IGNORE, "画面下部のシステムトーストを非表示にしました。")
            }
            ToastAction.RESTORE -> {
                val old = journal.get()
                if (old == null || old.user != user) return ToastChange(current, "この端末ユーザーの元設定は記録されていません。")
                if (current == old.original) {
                    journal.clear()
                    return ToastChange(current, "元の設定になっていることを確認しました。")
                }
                if (current != ToastMode.IGNORE) return ToastChange(current, "端末で別の設定に変更されています。上書きしていません。")
                val changed = write(user, current, old.original, "元の設定に戻しました。")
                if (changed.mode == old.original) journal.clear()
                changed
            }
            ToastAction.ALLOW -> {
                if (journal.get() != null) return ToastChange(current, "元の設定が記録されています。「元の設定に戻す」を使ってください。")
                if (current != ToastMode.IGNORE) return ToastChange(current, "端末の状態が変わったため、設定は変更していません。")
                write(user, current, ToastMode.ALLOW, "画面下部のシステムトーストの表示を許可しました。")
            }
        }
    }

    private fun write(user: Int, before: ToastMode, after: ToastMode, success: String): ToastChange {
        val accepted = before == after || access.compareAndSet(user, before, after)
        val verified = access.read(user)
        return ToastChange(verified, if (accepted && verified == after) success
            else "変更を確認できません。復元用の記録がある場合は保持しています。")
    }
}

internal enum class ToastAction { READ, SUPPRESS, RESTORE, ALLOW }

internal fun parseToastMode(output: String): ToastMode? {
    val lines = output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    if (lines == listOf("No operations.")) return ToastMode.DEFAULT
    // Do not claim the effective setting when there are competing or unknown entries.
    val pattern = Regex("""^TOAST_WINDOW:\s*([a-z]+)(?:\s*;.*)?$""")
    val modes = lines.mapNotNull { pattern.matchEntire(it)?.groupValues?.get(1) }
    if (modes.size != 1 || lines.any { it.startsWith("Uid mode:", ignoreCase = true) }) return null
    return ToastMode.from(modes.single())
}

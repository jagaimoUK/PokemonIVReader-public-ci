package com.example.pokemonivreader

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** No caller-supplied file is ever opened for writing. Only support the local
 * Android documents provider, whose child IDs, regular files and rename we can check. */
internal object BattleReviewExport {
    private const val LOCAL = "com.android.externalstorage.documents"
    private const val FOLDER = "端末内の保存先フォルダを選んでください。"
    private const val UNSAFE = "新規ファイルの安全を確認できません。別のフォルダを選んでください。"

    private fun StructStat.sameFile(other: StructStat) = st_dev == other.st_dev && st_ino == other.st_ino

    suspend fun save(resolver: ContentResolver, source: Uri, tree: Uri, bytes: ByteArray): String {
        require(bytes.size in 1..240_000)
        requireRecording(tree != source && tree.scheme == "content" && tree.authority == LOCAL &&
            DocumentsContract.isTreeUri(tree), FOLDER)
        val parent = DocumentsContract.getTreeDocumentId(tree)
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, parent)
        val original = resolver.openFileDescriptor(source, "r")?.use { Os.fstat(it.fileDescriptor) }
            ?: throw java.io.FileNotFoundException()
        val name = "GO-battle-review-${UUID.randomUUID()}"
        val temporary = "$name.pending.json"
        currentCoroutineContext().ensureActive()
        val output = DocumentsContract.createDocument(resolver, folder, "application/json", temporary)
            ?: throw IOException()
        val expected = if (parent.endsWith(':')) parent + temporary else "$parent/$temporary"
        requireRecording(output != source && output.authority == LOCAL &&
            DocumentsContract.getDocumentId(output) == expected, UNSAFE)
        fun stat() = resolver.openFileDescriptor(output, "r")?.use { Os.fstat(it.fileDescriptor) }
            ?: throw IOException()
        val created = stat()
        requireRecording(!created.sameFile(original) && OsConstants.S_ISREG(created.st_mode) &&
            created.st_size == 0L && created.st_nlink == 1L, UNSAFE)
        var published = false
        try {
            currentCoroutineContext().ensureActive()
            // "rw" never requests truncation. Verify the opened descriptor too.
            requireNotNull(resolver.openFileDescriptor(output, "rw")).use {
                val fd = it.fileDescriptor
                val opened = Os.fstat(fd)
                requireRecording(opened.sameFile(created) && opened.st_size == 0L, UNSAFE)
                transferFully(bytes.size) { offset, count -> Os.pwrite(fd, bytes, offset, count, offset.toLong()) }
                Os.fsync(fd)
                val check = ByteArray(bytes.size)
                transferFully(check.size) { offset, count -> Os.pread(fd, check, offset, count, offset.toLong()) }
                if (Os.fstat(fd).st_size != bytes.size.toLong() || !bytes.contentEquals(check)) throw IOException()
            }
            requireRecording(stat().sameFile(created), UNSAFE)
            currentCoroutineContext().ensureActive()
            val finalName = "$name.json"
            DocumentsContract.renameDocument(resolver, output, finalName) ?: throw IOException()
            published = true
            return finalName
        } finally {
            if (!published) {
                val removed = runCatching {
                    val now = stat()
                    now.sameFile(created) && now.st_nlink == 1L && DocumentsContract.deleteDocument(resolver, output)
                }.getOrDefault(false)
                if (!removed) throw RecordingInputError("保存を完了できませんでした。保存先の $temporary を確認してください。")
            }
        }
    }

    internal suspend fun transferFully(size: Int, transfer: (Int, Int) -> Int) {
        var offset = 0
        while (offset < size) {
            currentCoroutineContext().ensureActive()
            val count = minOf(16384, size - offset)
            val n = transfer(offset, count)
            if (n !in 1..count) throw IOException()
            offset += n
        }
    }
}

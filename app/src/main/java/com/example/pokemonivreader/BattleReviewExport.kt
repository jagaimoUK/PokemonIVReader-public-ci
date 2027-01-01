package com.example.pokemonivreader

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** No caller-supplied file is ever opened for writing. Only support the local
 * Android documents provider, whose child IDs, regular files and rename we can check. */
internal object BattleReviewExport {
    private const val LOCAL = "com.android.externalstorage.documents"
    private const val FOLDER = "端末内の保存先フォルダを選んでください。"
    private const val UNSAFE = "新規ファイルの安全を確認できません。別のフォルダを選んでください。"

    private fun StructStat.sameFile(other: StructStat) = st_dev == other.st_dev && st_ino == other.st_ino

    suspend fun save(resolver: ContentResolver, source: Uri, tree: Uri, bytes: ByteArray, partial: Boolean = false,
                     naming:BattleOutputNameCandidate.Allocated?=null): String {
        require(bytes.size in 1..240_000)
        requireRecording(tree != source && tree.scheme == "content" && tree.authority == LOCAL &&
            DocumentsContract.isTreeUri(tree), FOLDER)
        val parent = DocumentsContract.getTreeDocumentId(tree)
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, parent)
        val original = resolver.openFileDescriptor(source, "r")?.use { Os.fstat(it.fileDescriptor) }
            ?: throw java.io.FileNotFoundException()
        val base = if (partial) "GO-battle-partial-review-${UUID.randomUUID()}" else "GO-battle-review-${UUID.randomUUID()}"
        val finalName=naming?.finalName ?: "$base.json"
        val temporary=naming?.pendingName ?: "$base.pending.json"
        if(naming!=null)require(BattleOutputNameCandidate.isGeneratedName(finalName,"json")&&
            temporary==finalName.removeSuffix(".json")+".pending.json")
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
        var publicationAttempted = false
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
            publicationAttempted = true
            val renamed = runCatching { DocumentsContract.renameDocument(resolver, output, finalName) }.getOrNull()
            if (renamed == null) {
                // A lost provider response is not proof that a rename failed.
                // Check only the generated name and bytes; never rewrite it.
                val confirmed = try { matchesSaved(resolver, tree, finalName, bytes) }
                    catch (_: CancellationException) { false }
                if (!confirmed) throw BattleReviewPublishUncertain()
            }
            if(naming!=null){
                val finalId=if(parent.endsWith(':'))parent+finalName else "$parent/$finalName"
                val finalUri=DocumentsContract.buildDocumentUriUsingTree(tree,finalId)
                val returnedMatches=renamed==null||(renamed.authority==LOCAL&&
                    runCatching{DocumentsContract.getDocumentId(renamed)==finalId}.getOrDefault(false))
                val inodeMatches=runCatching{
                    resolver.openFileDescriptor(finalUri,"r")?.use{fd->
                        val now=Os.fstat(fd.fileDescriptor)
                        now.sameFile(created)&&now.st_nlink==1L&&OsConstants.S_ISREG(now.st_mode)
                    }==true
                }.getOrDefault(false)
                if(!returnedMatches||!inodeMatches||!matchesSaved(resolver,tree,finalName,bytes))
                    throw BattleReviewPublishUncertain()
            }
            published = true
            return finalName
        } finally {
            if (!published && !publicationAttempted) {
                val removed = runCatching {
                    val now = stat()
                    now.sameFile(created) && now.st_nlink == 1L && DocumentsContract.deleteDocument(resolver, output)
                }.getOrDefault(false)
                if (!removed) throw RecordingInputError("保存を完了できませんでした。保存先の $temporary を確認してください。")
            }
        }
    }

    /** Read back an exact prior receipt, not arbitrary files in a folder. */
    suspend fun matchesSaved(resolver: ContentResolver, tree: Uri, name: String, bytes: ByteArray): Boolean {
        if (bytes.size !in 1..240_000 || tree.scheme != "content" || tree.authority != LOCAL ||
            !DocumentsContract.isTreeUri(tree) || !BattleOutputNameCandidate.isReviewReceiptName(name)) return false
        return try {
            val parent = DocumentsContract.getTreeDocumentId(tree)
            val child = if (parent.endsWith(':')) parent + name else "$parent/$name"
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, child)
            resolver.openFileDescriptor(uri, "r")?.use {
                val fd = it.fileDescriptor
                val stat = Os.fstat(fd)
                if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != bytes.size.toLong()) return@use false
                val check = ByteArray(bytes.size)
                transferFully(check.size) { offset, count -> Os.pread(fd, check, offset, count, offset.toLong()) }
                Os.fstat(fd).st_size == bytes.size.toLong() && bytes.contentEquals(check)
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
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

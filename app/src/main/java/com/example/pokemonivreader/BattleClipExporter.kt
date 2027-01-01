package com.example.pokemonivreader

import android.content.ContentValues
import android.content.ContentUris
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.Video.Media as VideoMedia
import java.nio.ByteBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class BattleClipSource(val durationUs: Long, val hasAudio: Boolean, val rotation: Int, val displayRatio: Float) {
    val previewRatio get() = displayRatio.coerceIn(0.48f, 2f)
    fun checkAnalysisLayout() = requireRecording(displayRatio in 0.418f..0.482f, LAYOUT_ERROR)

    companion object {
        const val LAYOUT_ERROR = "分析は9:20に近い縦長の録画に対応しています。再生・切り出しは引き続き利用できます。"
    }
}
internal data class SavedBattleClip(val uri: Uri, val createdMs: Long, val durationMs: Long, val displayName: String? = null)

internal object BattleClipExporter {
    private const val MaxSampleBytes = 32 * 1024 * 1024
    private val clipFolder = Environment.DIRECTORY_MOVIES + "/GO Clips"

    fun savedClips(context: Context): List<SavedBattleClip> {
        if (Build.VERSION.SDK_INT < 29) return emptyList()
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        return context.contentResolver.query(collection,
            arrayOf(VideoMedia._ID, VideoMedia.DATE_ADDED, VideoMedia.DURATION, VideoMedia.DISPLAY_NAME),
            "${VideoMedia.RELATIVE_PATH} = ? AND ${VideoMedia.IS_PENDING} = 0 AND ${VideoMedia.OWNER_PACKAGE_NAME} = ?",
            arrayOf("$clipFolder/", context.packageName),
            "${VideoMedia.DATE_ADDED} DESC, ${VideoMedia._ID} DESC",
        )?.use { items ->
            buildList {
                while (items.moveToNext()) add(SavedBattleClip(
                    ContentUris.withAppendedId(collection, items.getLong(0)),
                    items.getLong(1) * 1000, items.getLong(2), items.getString(3),
                ))
            }
        }.orEmpty()
    }

    /** Verify only the already allocated, app-owned output. Never write or query
     * another recording when resolving a previously returned save receipt. */
    private fun ownedRow(context:Context,uri:Uri,pending:Boolean,expectedName:String?=null):Boolean = runCatching {
        if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return@runCatching false
        context.contentResolver.query(uri,
            arrayOf(VideoMedia.IS_PENDING, VideoMedia.OWNER_PACKAGE_NAME, VideoMedia.RELATIVE_PATH, VideoMedia.DISPLAY_NAME),
            null,null,null)?.use { row ->
            row.moveToFirst() && row.getInt(0)==(if(pending)1 else 0) &&
                row.getString(1)==context.packageName && row.getString(2)=="$clipFolder/" &&
                (expectedName==null||row.getString(3)==expectedName) && !row.moveToNext()
        }?:false
    }.getOrDefault(false)
    fun isPublishedClip(context:Context,uri:Uri,expectedName:String?=null):Boolean =
        ownedRow(context,uri,false,expectedName)
    fun outputDisplayName(context:Context,uri:Uri):String? {
        if(!isPublishedClip(context,uri))return null
        return runCatching{context.contentResolver.query(uri,arrayOf(VideoMedia.DISPLAY_NAME),null,null,null)?.use{
            if(it.moveToFirst())it.getString(0) else null
        }}.getOrNull()
    }

    private inline fun <T> withExtractor(context: Context, source: Uri, block: (MediaExtractor) -> T): T {
        require(source.scheme == "content")
        val input = MediaExtractor()
        try {
            input.setDataSource(context, source, emptyMap())
            return block(input)
        } finally {
            input.release()
        }
    }

    private fun track(input: MediaExtractor, prefix: String): Int? =
        (0 until input.trackCount).firstOrNull { input.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true }

    fun inspect(context: Context, source: Uri): BattleClipSource {
        require(source.scheme == "content")
        val retriever = MediaMetadataRetriever()
        val rotation: Int
        val durationUs: Long
        try {
            retriever.setDataSource(context, source)
            rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            require(durationMs in 1..Int.MAX_VALUE.toLong()) { "Unsupported video duration" }
            durationUs = durationMs * 1000
        } finally {
            retriever.release()
        }
        return withExtractor(context, source) { input ->
            val video = requireNotNull(track(input, "video/")) { "No video track" }
            // Prefer the video track duration; a slightly longer audio track must not
            // make the interface offer video that is not in the recording.
            val fmt = input.getTrackFormat(video)
            val videoUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else durationUs
            require(videoUs in 1L..Int.MAX_VALUE.toLong() * 1000)
            val width = fmt.getInteger(MediaFormat.KEY_WIDTH).coerceAtLeast(1)
            val height = fmt.getInteger(MediaFormat.KEY_HEIGHT).coerceAtLeast(1)
            val ratio = if (rotation == 90 || rotation == 270) height.toFloat() / width else width.toFloat() / height
            BattleClipSource(videoUs, track(input, "audio/") != null, rotation, ratio)
        }
    }

    fun boundaries(context: Context, source: Uri, info: BattleClipSource, startUs: Long, endUs: Long): BattleClipPlan =
        withExtractor(context, source) { input ->
            val video = requireNotNull(track(input, "video/"))
            input.selectTrack(video)
            input.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            check(input.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) { "No sync sample at the start" }
            val first = input.sampleTime
            input.seekTo(endUs, MediaExtractor.SEEK_TO_NEXT_SYNC)
            val next = input.sampleTime.takeIf {
                it >= endUs && input.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            }
            BattleClipPlan.resolve(startUs, endUs, info.durationUs, first, next)
        }

    suspend fun export(context: Context, source: Uri, info: BattleClipSource, plan: BattleClipPlan,
                       naming:BattleOutputNameCandidate.Allocated?=null): Uri {
        check(Build.VERSION.SDK_INT >= 29) { "MediaStore export requires Android 10" }
        val resolver = context.contentResolver
        val expectedName=naming?.finalName
        if(naming!=null)require(naming.pendingName==null&&BattleOutputNameCandidate.isGeneratedName(naming.finalName,"mp4"))
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, expectedName ?: "GO-match-" + java.util.UUID.randomUUID() + ".mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, clipFolder)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        // New MediaStore row, never opening the selected recording for writing.
        val result = requireNotNull(resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values))
        var published = false
        var publicationAttempted = false
        try {
            require(result != source) { "Output must be separate from source" }
            if(expectedName!=null&&!ownedRow(context,result,true,expectedName))
                throw RecordingInputError("予定した動画名を新規作成できません。既存ファイルは変更していません。")
            requireNotNull(resolver.openFileDescriptor(result, "rw")).use { descriptor ->
                val mux = MediaMuxer(descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    if (info.rotation in listOf(0, 90, 180, 270)) mux.setOrientationHint(info.rotation)
                    val tracks = withExtractor(context, source) { input ->
                        val video = requireNotNull(track(input, "video/"))
                        val audio = track(input, "audio/")
                        require((audio != null) == info.hasAudio) { "Source audio changed" }
                        listOfNotNull(video, audio).map { index -> index to mux.addTrack(input.getTrackFormat(index)) }
                    }
                    mux.start()
                    tracks.forEachIndexed { ordinal, (inputIndex, outputIndex) ->
                        copyTrack(context, source, inputIndex, outputIndex, ordinal == 0, mux, plan)
                    }
                    mux.stop()
                } finally {
                    mux.release()
                }
            }
            currentCoroutineContext().ensureActive()
            // An update can succeed remotely before throwing. Verify the same
            // row once if the acknowledgement is ambiguous. Do not delete any
            // row after publication was attempted unless its state is known.
            publicationAttempted = true
            val acknowledged = runCatching {
                resolver.update(result, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) == 1
            }.getOrDefault(false)
            if (!acknowledged && !isPublishedClip(context, result, expectedName)) throw BattleClipPublishUncertain()
            if(expectedName!=null&&!isPublishedClip(context,result,expectedName))throw BattleClipPublishUncertain()
            published = true
            return result
        } finally {
            if (!published && !publicationAttempted && result != source &&
                (expectedName==null||ownedRow(context,result,true)))
                runCatching { resolver.delete(result, null, null) }
        }
    }

    private suspend fun copyTrack(
        context: Context, source: Uri, inputIndex: Int, outputIndex: Int, isVideo: Boolean,
        mux: MediaMuxer, plan: BattleClipPlan,
    ) {
        val coroutineContext = currentCoroutineContext()
        withExtractor(context, source) { input ->
            input.selectTrack(inputIndex)
            input.seekTo(plan.startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var data = ByteBuffer.allocateDirect(256 * 1024)
            var written = 0
            val bufferInfo = MediaCodec.BufferInfo()
            while (input.sampleTrackIndex != -1) {
                coroutineContext.ensureActive()
                val sourceUs = input.sampleTime
                val flags = input.sampleFlags
                val sync = flags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                // For encoded video, stop at the next GOP boundary, not an
                // arbitrary packet in a decode-order sequence.
                if (sourceUs >= plan.endUs && (!isVideo || sync)) break
                val outputUs = plan.relativeTimeUs(sourceUs)
                if (outputUs != null) {
                    check(flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) == 0) {
                        "Unsupported sample format"
                    }
                    if (isVideo && written == 0) check(sync && sourceUs == plan.startUs)
                    val sampleSize = input.sampleSize
                    require(sampleSize in 1L..MaxSampleBytes.toLong()) { "Unsupported sample size" }
                    if (data.capacity() < sampleSize) data = ByteBuffer.allocateDirect(sampleSize.toInt())
                    data.clear()
                    val read = input.readSampleData(data, 0)
                    check(read.toLong() == sampleSize)
                    bufferInfo.set(0, read, outputUs, if (isVideo && sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    mux.writeSampleData(outputIndex, data, bufferInfo)
                    written++
                }
                if (!input.advance()) break
            }
            check(written > 0) { if (isVideo) "Clip has no video samples" else "Clip has no audio samples in this range" }
        }
    }
}

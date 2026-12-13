package com.metrolist.android.cast

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Surface
import com.metrolist.shared.api.lyrics.LyricsUtils
import com.metrolist.shared.cast.castLocalFile
import com.metrolist.shared.cast.createCastTemporaryFile
import com.metrolist.shared.cast.deleteCastTemporaryFile
import com.metrolist.shared.cast.downloadCastStreamToFile
import com.metrolist.shared.model.LyricsEntry
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.previewThumbnailUrl
import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Locale
import kotlin.math.roundToInt

internal object CastLyricsVideoGenerator {
    private const val TAG = "CastLyricsVideo"
    private const val WIDTH = 848
    private const val HEIGHT = 480
    private const val FPS = 4
    private const val ENCODER_FRAME_RATE = 15
    private const val FRAME_STEP_US = 1_000_000L / FPS
    private const val VIDEO_BITRATE = 400_000
    private const val I_FRAME_INTERVAL_SEC = 1
    private const val DRAIN_TIMEOUT_US = 10_000L
    private const val MAX_AUDIO_BYTES = 48L * 1024L * 1024L
    private const val EGL_RECORDABLE_ANDROID = 0x3142

    suspend fun generate(
        song: SongItem,
        audioResource: PlaybackResource,
        entries: List<LyricsEntry>,
        offsetMs: Int,
        workDirectory: File,
        httpClient: OkHttpClient,
    ): File? =
        withContext(Dispatchers.IO) {
            if (!LyricsUtils.hasPlaybackTiming(entries)) return@withContext null
            workDirectory.mkdirs()

            val localSource = audioResource.castLocalFile()
            var downloadedAudio: File? = null
            var outputFile: File? = null
            var artwork: Bitmap? = null

            try {
                val audioFile =
                    if (localSource != null) {
                        localSource
                    } else {
                        downloadAudioToTemp(audioResource, workDirectory)?.also {
                            downloadedAudio = it
                        } ?: run {
                            Timber.tag(TAG).w("Audio download for lyrics video returned null")
                            PlaybackEventLog.error(
                                PlaybackEventKind.NETWORK,
                                TAG,
                                "Audio download for lyrics video failed",
                                IllegalStateException("downloadAudioToTemp returned null"),
                            )
                            return@withContext null
                        }
                    }

                val callerContext = currentCoroutineContext()
                callerContext.ensureActive()
                artwork = fetchArtworkBitmap(song.previewThumbnailUrl, httpClient)
                val rawMuxFile = File.createTempFile("cast-lyrics-mux-", ".mp4", workDirectory)
                val finalOutput = createCastTemporaryFile(workDirectory, "video/mp4").also { outputFile = it }

                val success =
                    try {
                        val muxed =
                            muxLyricsVideo(
                                song = song,
                                audioFile = audioFile,
                                outputFile = rawMuxFile,
                                entries = entries,
                                offsetMs = offsetMs,
                                artwork = artwork,
                            ) {
                                callerContext.ensureActive()
                            }
                        if (!muxed || !rawMuxFile.isFile || rawMuxFile.length() <= 0L) {
                            false
                        } else if (!relocateMoovToFront(rawMuxFile, finalOutput)) {
                            rawMuxFile.inputStream().use { input ->
                                FileOutputStream(finalOutput).use { out -> input.copyTo(out) }
                            }
                            finalOutput.length() > 0L
                        } else {
                            finalOutput.length() > 0L
                        }
                    } finally {
                        rawMuxFile.delete()
                    }
                if (!success || !finalOutput.isFile || finalOutput.length() <= 0L) {
                    deleteCastTemporaryFile(finalOutput)
                    return@withContext null
                }
                finalOutput
            } catch (e: CancellationException) {
                deleteCastTemporaryFile(outputFile)
                throw e
            } catch (error: Throwable) {
                Timber.tag(TAG).w(error, "Failed to generate cast lyrics video")
                PlaybackEventLog.error(PlaybackEventKind.STREAM, TAG, "Failed to generate cast lyrics video", error)
                deleteCastTemporaryFile(outputFile)
                null
            } finally {
                artwork?.recycle()
                downloadedAudio?.delete()
            }
        }

    private suspend fun downloadAudioToTemp(
        resource: PlaybackResource,
        workDirectory: File,
    ): File? {
        val tempFile = File.createTempFile("cast-lyrics-src-", ".m4a", workDirectory)
        return try {
            if (downloadCastStreamToFile(resource, tempFile, MAX_AUDIO_BYTES)) {
                tempFile
            } else {
                tempFile.delete()
                null
            }
        } catch (e: CancellationException) {
            tempFile.delete()
            throw e
        } catch (error: Exception) {
            tempFile.delete()
            Timber.tag(TAG).w(error, "Audio download for lyrics mux failed")
            null
        }
    }

    private fun fetchArtworkBitmap(
        url: String?,
        httpClient: OkHttpClient,
    ): Bitmap? {
        if (url.isNullOrBlank()) return null
        return runCatching {
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@runCatching null
                val bytes = res.body.bytes()
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                val sampleSize = if (maxDim > 256) (maxDim / 128).coerceAtLeast(1) else 1
                val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            }
        }.getOrNull()
    }

    private fun muxLyricsVideo(
        song: SongItem,
        audioFile: File,
        outputFile: File,
        entries: List<LyricsEntry>,
        offsetMs: Int,
        artwork: Bitmap?,
        checkActive: () -> Unit,
    ): Boolean {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var encoder: MediaCodec? = null
        var inputSurface: Surface? = null
        var egl: EglTextureRenderer? = null
        var muxerStarted = false
        val frameBitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frameBitmap)
        val renderer = LyricsFramePainter(song, entries, artwork)

        try {
            extractor.setDataSource(audioFile.absolutePath)
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }
            val selectedAudioFormat = audioFormat ?: return false
            val audioMime = selectedAudioFormat.getString(MediaFormat.KEY_MIME).orEmpty()
            if (audioMime != MediaFormat.MIMETYPE_AUDIO_AAC) {
                Timber.tag(TAG).d("Unsupported audio mime for direct MP4 mux: %s", audioMime)
                return false
            }

            extractor.selectTrack(audioTrackIndex)
            val durationUs =
                when {
                    selectedAudioFormat.containsKey(MediaFormat.KEY_DURATION) ->
                        selectedAudioFormat.getLong(MediaFormat.KEY_DURATION)
                    (song.duration ?: 0L) > 0L -> (song.duration ?: 0L) * 1_000_000L
                    else -> 0L
                }
            if (durationUs <= 0L) return false

            val activeMuxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            val muxerAudioTrack = activeMuxer.addTrack(selectedAudioFormat)
            var muxerVideoTrack = -1

            val activeEncoder = createConfiguredAvcEncoder().also { encoder = it }
            val activeInputSurface = activeEncoder.createInputSurface().also { inputSurface = it }
            val activeEgl = EglTextureRenderer(activeInputSurface).also { egl = it }
            activeEncoder.start()

            val videoBufferInfo = MediaCodec.BufferInfo()
            val audioBuffer = ByteBuffer.allocateDirect(256 * 1024)
            val audioBufferInfo = MediaCodec.BufferInfo()
            var audioEnded = false
            var lastAudioPtsUs = 0L

            fun drainAudioUpTo(limitPtsUs: Long) {
                if (!muxerStarted || audioEnded) return
                while (true) {
                    val sampleTime = extractor.sampleTime
                    if (sampleTime == -1L) {
                        audioEnded = true
                        break
                    }
                    if (sampleTime > limitPtsUs) break
                    audioBuffer.clear()
                    val sampleSize = extractor.readSampleData(audioBuffer, 0)
                    if (sampleSize < 0) {
                        audioEnded = true
                        break
                    }
                    val monotonicPtsUs = maxOf(sampleTime.coerceAtLeast(0L), lastAudioPtsUs)
                    lastAudioPtsUs = monotonicPtsUs
                    audioBufferInfo.offset = 0
                    audioBufferInfo.size = sampleSize
                    audioBufferInfo.presentationTimeUs = monotonicPtsUs
                    audioBufferInfo.flags =
                        if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else {
                            0
                        }
                    audioBuffer.position(0)
                    audioBuffer.limit(sampleSize)
                    activeMuxer.writeSampleData(muxerAudioTrack, audioBuffer, audioBufferInfo)
                    extractor.advance()
                }
            }

            fun drainVideo(endOfStream: Boolean) {
                if (endOfStream) {
                    activeEncoder.signalEndOfInputStream()
                }
                val timeoutUs = if (endOfStream) DRAIN_TIMEOUT_US else 0L
                var eosWaitAttempts = 0
                while (true) {
                    val status = activeEncoder.dequeueOutputBuffer(videoBufferInfo, timeoutUs)
                    when {
                        status == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream || ++eosWaitAttempts > 500) break
                        }
                        status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                muxerVideoTrack = activeMuxer.addTrack(activeEncoder.outputFormat)
                                activeMuxer.start()
                                muxerStarted = true
                            }
                        }
                        status >= 0 -> {
                            eosWaitAttempts = 0
                            val encoded = activeEncoder.getOutputBuffer(status)
                            if (encoded != null) {
                                if ((videoBufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                    videoBufferInfo.size = 0
                                }
                                if (videoBufferInfo.size > 0 && muxerStarted) {
                                    encoded.position(videoBufferInfo.offset)
                                    encoded.limit(videoBufferInfo.offset + videoBufferInfo.size)
                                    activeMuxer.writeSampleData(muxerVideoTrack, encoded, videoBufferInfo)
                                }
                            }
                            activeEncoder.releaseOutputBuffer(status, false)
                            if ((videoBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                break
                            }
                        }
                    }
                }
            }

            var lastVisualKey = ""
            var ptsUs = 0L
            while (ptsUs <= durationUs) {
                checkActive()
                drainVideo(endOfStream = false)
                drainAudioUpTo(ptsUs)

                val playbackMs = ptsUs / 1_000L
                val lyricPosMs = LyricsUtils.lyricsPositionForOffset(playbackMs, offsetMs)
                val visualKey = renderer.visualKey(lyricPosMs, playbackMs, durationUs / 1_000L)
                val needsUpload = visualKey != lastVisualKey
                if (needsUpload) {
                    renderer.draw(canvas, lyricPosMs, playbackMs, durationUs / 1_000L)
                    lastVisualKey = visualKey
                }
                activeEgl.drawFrame(frameBitmap, uploadTexture = needsUpload, presentationTimeNs = ptsUs * 1_000L)
                ptsUs += FRAME_STEP_US
            }

            checkActive()
            drainVideo(endOfStream = true)
            drainAudioUpTo(Long.MAX_VALUE)
            return muxerStarted
        } finally {
            frameBitmap.recycle()
            val _ = runCatching { encoder?.stop() }
            val _ = runCatching { encoder?.release() }
            val _ = runCatching { egl?.release() }
            val _ = runCatching { inputSurface?.release() }
            val _ =
                runCatching {
                    if (muxerStarted) muxer?.stop()
                    muxer?.release()
                }
            val _ = runCatching { extractor.release() }
        }
    }

    private fun createConfiguredAvcEncoder(): MediaCodec {
        val configs =
            listOf(
                Triple(FPS, true, true),
                Triple(ENCODER_FRAME_RATE, true, true),
                Triple(ENCODER_FRAME_RATE, true, false),
                Triple(ENCODER_FRAME_RATE, false, false),
            )
        var lastError: Throwable? = null
        for ((frameRate, useBaselineProfile, noBFrames) in configs) {
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val format =
                MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
                    setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SEC)
                    if (useBaselineProfile) {
                        setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                        setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
                    }
                    if (noBFrames && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    }
                }
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                return codec
            } catch (error: Throwable) {
                lastError = error
                val _ = runCatching { codec.release() }
            }
        }
        throw checkNotNull(lastError)
    }

    private data class Mp4Box(
        val type: String,
        val offset: Long,
        val size: Long,
        val headerSize: Long,
    )

    private fun relocateMoovToFront(
        sourceFile: File,
        destinationFile: File,
    ): Boolean {
        val fileLength = sourceFile.length()
        if (fileLength < 16L) return false
        val boxes = ArrayList<Mp4Box>()
        RandomAccessFile(sourceFile, "r").use { raf ->
            var pos = 0L
            val hdr = ByteArray(16)
            while (pos + 8L <= fileLength) {
                raf.seek(pos)
                if (raf.read(hdr, 0, 8) != 8) return false
                val size32 = readUInt32BE(hdr, 0)
                val type = String(hdr, 4, 4, Charsets.US_ASCII)
                var headerSize = 8L
                val boxSize =
                    when (size32) {
                        1L -> {
                            if (pos + 16L > fileLength) return false
                            if (raf.read(hdr, 8, 8) != 8) return false
                            headerSize = 16L
                            readInt64BE(hdr, 8)
                        }
                        0L -> fileLength - pos
                        else -> size32
                    }
                if (boxSize < headerSize || pos + boxSize > fileLength) return false
                boxes.add(Mp4Box(type, pos, boxSize, headerSize))
                pos += boxSize
            }
            if (pos != fileLength) return false

            val moovIndex = boxes.indexOfFirst { it.type == "moov" }
            val mdatIndices = boxes.indices.filter { boxes[it].type == "mdat" }
            if (moovIndex < 0 || mdatIndices.size != 1) return false
            val mdatIndex = mdatIndices[0]
            if (moovIndex < mdatIndex) return false
            val moov = boxes[moovIndex]
            val mdat = boxes[mdatIndex]
            if (moov.size > 32L * 1024L * 1024L) return false

            val moovBytes = ByteArray(moov.size.toInt())
            raf.seek(moov.offset)
            raf.readFully(moovBytes)

            val prefixBytes = boxes.subList(0, mdatIndex).sumOf { it.size }
            val shift = (prefixBytes + moov.size) - mdat.offset
            if (!patchMoovChunkOffsets(moovBytes, moov.headerSize.toInt(), moovBytes.size, shift)) {
                return false
            }

            FileOutputStream(destinationFile).use { out ->
                val buffer = ByteArray(64 * 1024)
                for (i in 0 until mdatIndex) {
                    copyRange(raf, boxes[i].offset, boxes[i].size, out, buffer)
                }
                out.write(moovBytes)
                for (i in mdatIndex until boxes.size) {
                    if (i != moovIndex) {
                        copyRange(raf, boxes[i].offset, boxes[i].size, out, buffer)
                    }
                }
            }
        }
        return destinationFile.length() == fileLength
    }

    private fun copyRange(
        raf: RandomAccessFile,
        offset: Long,
        size: Long,
        out: FileOutputStream,
        buffer: ByteArray,
    ) {
        raf.seek(offset)
        var remaining = size
        while (remaining > 0L) {
            val read = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read <= 0) throw IllegalStateException("Unexpected EOF copying MP4 box")
            out.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun patchMoovChunkOffsets(
        buf: ByteArray,
        start: Int,
        end: Int,
        shift: Long,
    ): Boolean {
        var cursor = start
        while (cursor + 8 <= end) {
            val size32 = readUInt32BE(buf, cursor)
            val type = String(buf, cursor + 4, 4, Charsets.US_ASCII)
            var hdrSize = 8
            val boxSize =
                when (size32) {
                    1L -> {
                        if (cursor + 16 > end) return false
                        hdrSize = 16
                        readInt64BE(buf, cursor + 8)
                    }
                    0L -> (end - cursor).toLong()
                    else -> size32
                }
            if (boxSize < hdrSize || cursor + boxSize > end) return false
            val childEnd = (cursor + boxSize).toInt()
            when (type) {
                "moov", "trak", "mdia", "minf", "stbl" -> {
                    if (!patchMoovChunkOffsets(buf, cursor + hdrSize, childEnd, shift)) return false
                }
                "stco" -> {
                    val dataStart = cursor + hdrSize
                    if (dataStart + 8 > childEnd) return false
                    val count = readInt32BE(buf, dataStart + 4)
                    if (count < 0 || dataStart + 8L + count.toLong() * 4L > childEnd) return false
                    for (i in 0 until count) {
                        val off = dataStart + 8 + i * 4
                        val oldVal = readUInt32BE(buf, off)
                        val newVal = oldVal + shift
                        if (newVal !in 0L..0xFFFFFFFFL) return false
                        writeInt32BE(buf, off, newVal.toInt())
                    }
                }
                "co64" -> {
                    val dataStart = cursor + hdrSize
                    if (dataStart + 8 > childEnd) return false
                    val count = readInt32BE(buf, dataStart + 4)
                    if (count < 0 || dataStart + 8L + count.toLong() * 8L > childEnd) return false
                    for (i in 0 until count) {
                        val off = dataStart + 8 + i * 8
                        val oldVal = readInt64BE(buf, off)
                        writeInt64BE(buf, off, oldVal + shift)
                    }
                }
            }
            cursor = childEnd
        }
        return cursor == end
    }

    private fun readInt32BE(buf: ByteArray, off: Int): Int =
        ((buf[off].toInt() and 0xFF) shl 24) or
            ((buf[off + 1].toInt() and 0xFF) shl 16) or
            ((buf[off + 2].toInt() and 0xFF) shl 8) or
            (buf[off + 3].toInt() and 0xFF)

    private fun readUInt32BE(buf: ByteArray, off: Int): Long = readInt32BE(buf, off).toLong() and 0xFFFFFFFFL

    private fun readInt64BE(buf: ByteArray, off: Int): Long =
        ((readUInt32BE(buf, off)) shl 32) or readUInt32BE(buf, off + 4)

    private fun writeInt32BE(buf: ByteArray, off: Int, value: Int) {
        buf[off] = (value ushr 24).toByte()
        buf[off + 1] = (value ushr 16).toByte()
        buf[off + 2] = (value ushr 8).toByte()
        buf[off + 3] = value.toByte()
    }

    private fun writeInt64BE(buf: ByteArray, off: Int, value: Long) {
        writeInt32BE(buf, off, (value ushr 32).toInt())
        writeInt32BE(buf, off + 4, value.toInt())
    }

    private class LyricsFramePainter(
        private val song: SongItem,
        private val entries: List<LyricsEntry>,
        private val artwork: Bitmap?,
    ) {
        private val accentColor = extractAccentColor(artwork)
        private val bgPaint = Paint()
        private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val progressTrackPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(45, 255, 255, 255)
            }
        private val progressFillPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(220, 255, 255, 255)
            }
        private val titlePaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 20f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
        private val artistPaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(180, 255, 255, 255)
                textSize = 15f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
        private val timePaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(165, 255, 255, 255)
                textSize = 14f
                textAlign = Paint.Align.RIGHT
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            }
        private val prevLinePaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(95, 255, 255, 255)
                textSize = 21f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
        private val activeLinePaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 34f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
        private val subTranslationPaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(215, 165, 216, 255)
                textSize = 18f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
        private val nextLinePaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(125, 255, 255, 255)
                textSize = 21f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
        private val farLinePaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(65, 255, 255, 255)
                textSize = 19f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
        private val dotsPaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(180, 255, 255, 255)
                textSize = 36f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }

        private val artistLabel = song.artists.joinToString(", ") { it.name }.ifBlank { song.customArtist.orEmpty() }
        private val textWidth = WIDTH - 112

        init {
            bgPaint.shader =
                LinearGradient(
                    0f,
                    0f,
                    WIDTH.toFloat(),
                    HEIGHT.toFloat(),
                    intArrayOf(accentColor, Color.rgb(11, 15, 26), Color.rgb(7, 9, 16)),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
        }

        fun visualKey(
            lyricPosMs: Long,
            playbackMs: Long,
            durationMs: Long,
        ): String {
            val activeIndex = resolveActiveIndex(lyricPosMs)
            val progressBucket = (playbackMs / 2_000L)
            val hasDuration = durationMs > 0L
            return "$activeIndex:$progressBucket:$hasDuration"
        }

        private fun resolveActiveIndex(lyricPosMs: Long): Int {
            val rawIndex = LyricsUtils.findCurrentLineIndex(entries, lyricPosMs)
            if (rawIndex !in entries.indices) return -1
            val current = entries[rawIndex]
            val next = entries.getOrNull(rawIndex + 1)
            val endTime = LyricsUtils.getLineEndTime(current, next, LyricsUtils.FINAL_DYNAMIC_LINE_DURATION_MS)
            if (lyricPosMs > endTime + 1_500L) return -1
            if (current.text.isBlank()) return -1
            return rawIndex
        }

        fun draw(
            canvas: Canvas,
            lyricPosMs: Long,
            playbackMs: Long,
            durationMs: Long,
        ) {
            canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), bgPaint)

            // Header with overscan-safe padding (56px horizontal, 36px top)
            val left = 56f
            val right = WIDTH - 56f
            var titleLeft = left
            if (artwork != null) {
                val artRect = RectF(left, 34f, left + 48f, 82f)
                val save = canvas.save()
                val clipPath = android.graphics.Path().apply { addRoundRect(artRect, 8f, 8f, android.graphics.Path.Direction.CW) }
                canvas.clipPath(clipPath)
                canvas.drawBitmap(artwork, null, artRect, artPaint)
                canvas.restoreToCount(save)
                titleLeft = left + 62f
            }

            val timeLabel =
                if (durationMs > 0L) {
                    "${formatTime(playbackMs)} / ${formatTime(durationMs)}"
                } else {
                    formatTime(playbackMs)
                }
            val timeWidth = timePaint.measureText(timeLabel)
            val titleMaxW = (right - titleLeft - timeWidth - 16f).coerceAtLeast(120f)
            val elidedTitle = TextUtils.ellipsize(song.title, titlePaint, titleMaxW, TextUtils.TruncateAt.END).toString()
            val elidedArtist = TextUtils.ellipsize(artistLabel, artistPaint, titleMaxW, TextUtils.TruncateAt.END).toString()

            canvas.drawText(elidedTitle, titleLeft, 54f, titlePaint)
            if (elidedArtist.isNotEmpty()) {
                canvas.drawText(elidedArtist, titleLeft, 76f, artistPaint)
            }
            canvas.drawText(timeLabel, right, 62f, timePaint)

            // Subtle progress bar under header
            val barTop = 96f
            val barRect = RectF(left, barTop, right, barTop + 3f)
            canvas.drawRoundRect(barRect, 2f, 2f, progressTrackPaint)
            if (durationMs > 0L) {
                val fraction = (playbackMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                val fillRight = left + (right - left) * fraction
                canvas.drawRoundRect(RectF(left, barTop, fillRight, barTop + 3f), 2f, 2f, progressFillPaint)
            }

            // Center lyrics area (y = 122 .. 446)
            val activeIndex = resolveActiveIndex(lyricPosMs)
            if (activeIndex < 0) {
                canvas.drawText("•   •   •", WIDTH / 2f, 275f, dotsPaint)
                val upcoming = entries.firstOrNull { it.time >= lyricPosMs && it.text.isNotBlank() }
                if (upcoming != null) {
                    val layout = buildCenteredLayout(upcoming.text, nextLinePaint, textWidth, maxLines = 2)
                    drawLayoutCentered(canvas, layout, top = 320f)
                }
                return
            }

            val prevEntry = (activeIndex - 1).takeIf { it >= 0 }?.let { entries[it] }?.takeIf { it.text.isNotBlank() }
            val activeEntry = entries[activeIndex]
            val nextEntry = entries.getOrNull(activeIndex + 1)?.takeIf { it.text.isNotBlank() }
            val farEntry = entries.getOrNull(activeIndex + 2)?.takeIf { it.text.isNotBlank() }

            val activeLayout = buildCenteredLayout(activeEntry.text, activeLinePaint, textWidth, maxLines = 3)
            val subText =
                activeEntry.translatedText?.takeIf { it.isNotBlank() }
                    ?: activeEntry.romanizedText?.takeIf { it.isNotBlank() }
            val subLayout = subText?.let { buildCenteredLayout(it, subTranslationPaint, textWidth, maxLines = 2) }

            val activeBlockHeight = activeLayout.height + (subLayout?.let { it.height + 10 } ?: 0)
            val centerY = 266f
            val activeTop = (centerY - activeBlockHeight / 2f).coerceIn(155f, 315f)

            if (prevEntry != null) {
                val prevLayout = buildCenteredLayout(prevEntry.text, prevLinePaint, textWidth, maxLines = 1)
                val prevTop = (activeTop - prevLayout.height - 20f).coerceAtLeast(118f)
                drawLayoutCentered(canvas, prevLayout, prevTop)
            }

            drawLayoutCentered(canvas, activeLayout, activeTop)
            var cursorY = activeTop + activeLayout.height + 10f
            if (subLayout != null) {
                drawLayoutCentered(canvas, subLayout, cursorY)
                cursorY += subLayout.height + 16f
            } else {
                cursorY += 14f
            }

            if (nextEntry != null && cursorY + 28f < HEIGHT - 34f) {
                val nextLayout = buildCenteredLayout(nextEntry.text, nextLinePaint, textWidth, maxLines = 2)
                drawLayoutCentered(canvas, nextLayout, cursorY)
                cursorY += nextLayout.height + 12f
                if (farEntry != null && cursorY + 24f < HEIGHT - 28f) {
                    val farLayout = buildCenteredLayout(farEntry.text, farLinePaint, textWidth, maxLines = 1)
                    drawLayoutCentered(canvas, farLayout, cursorY)
                }
            }
        }

        private fun buildCenteredLayout(
            text: String,
            paint: TextPaint,
            maxWidth: Int,
            maxLines: Int,
        ): StaticLayout =
            StaticLayout.Builder
                .obtain(text, 0, text.length, paint, maxWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(2f, 1.05f)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()

        private fun drawLayoutCentered(
            canvas: Canvas,
            layout: StaticLayout,
            top: Float,
        ) {
            val save = canvas.save()
            canvas.translate((WIDTH - layout.width) / 2f, top)
            layout.draw(canvas)
            canvas.restoreToCount(save)
        }

        private fun formatTime(ms: Long): String {
            val totalSec = (ms / 1_000L).coerceAtLeast(0L)
            val min = totalSec / 60L
            val sec = totalSec % 60L
            return String.format(Locale.US, "%d:%02d", min, sec)
        }

        private fun extractAccentColor(bitmap: Bitmap?): Int {
            if (bitmap == null) return Color.rgb(22, 32, 56)
            var r = 0L
            var g = 0L
            var b = 0L
            var count = 0L
            val stepX = (bitmap.width / 8).coerceAtLeast(1)
            val stepY = (bitmap.height / 8).coerceAtLeast(1)
            var y = 0
            while (y < bitmap.height) {
                var x = 0
                while (x < bitmap.width) {
                    val px = bitmap.getPixel(x, y)
                    r += Color.red(px)
                    g += Color.green(px)
                    b += Color.blue(px)
                    count++
                    x += stepX
                }
                y += stepY
            }
            if (count == 0L) return Color.rgb(22, 32, 56)
            val darkR = ((r / count) * 0.28f).roundToInt().coerceIn(12, 64)
            val darkG = ((g / count) * 0.28f).roundToInt().coerceIn(14, 68)
            val darkB = ((b / count) * 0.28f).roundToInt().coerceIn(24, 88)
            return Color.rgb(darkR, darkG, darkB)
        }
    }

    private class EglTextureRenderer(
        surface: Surface,
    ) {
        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private val programId: Int
        private val textureId: Int
        private val positionHandle: Int
        private val texCoordHandle: Int
        private val textureUniformHandle: Int

        private val vertexBuffer: FloatBuffer =
            ByteBuffer
                .allocateDirect(VERTICES.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(VERTICES)
                    position(0)
                }

        private val texCoordBuffer: FloatBuffer =
            ByteBuffer
                .allocateDirect(TEX_COORDS.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(TEX_COORDS)
                    position(0)
                }

        init {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "Unable to get EGL14 display" }
            val version = IntArray(2)
            check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "Unable to initialize EGL14" }

            val configAttribs =
                intArrayOf(
                    EGL14.EGL_RED_SIZE,
                    8,
                    EGL14.EGL_GREEN_SIZE,
                    8,
                    EGL14.EGL_BLUE_SIZE,
                    8,
                    EGL14.EGL_ALPHA_SIZE,
                    8,
                    EGL14.EGL_RENDERABLE_TYPE,
                    EGL14.EGL_OPENGL_ES2_BIT,
                    EGL_RECORDABLE_ANDROID,
                    1,
                    EGL14.EGL_NONE,
                )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            check(EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
                "Unable to choose EGLConfig"
            }
            val config = requireNotNull(configs[0])

            val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
            check(eglContext != EGL14.EGL_NO_CONTEXT) { "Unable to create EGLContext" }

            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "Unable to create EGLSurface" }
            check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent failed" }

            val vShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
            val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
            programId = GLES20.glCreateProgram()
            GLES20.glAttachShader(programId, vShader)
            GLES20.glAttachShader(programId, fShader)
            GLES20.glLinkProgram(programId)
            GLES20.glDeleteShader(vShader)
            GLES20.glDeleteShader(fShader)

            positionHandle = GLES20.glGetAttribLocation(programId, "aPosition")
            texCoordHandle = GLES20.glGetAttribLocation(programId, "aTexCoord")
            textureUniformHandle = GLES20.glGetUniformLocation(programId, "uTexture")

            val textures = IntArray(1)
            GLES20.glGenTextures(1, textures, 0)
            textureId = textures[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        }

        fun drawFrame(
            bitmap: Bitmap,
            uploadTexture: Boolean,
            presentationTimeNs: Long,
        ) {
            GLES20.glViewport(0, 0, WIDTH, HEIGHT)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            GLES20.glUseProgram(programId)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            if (uploadTexture) {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            }
            GLES20.glUniform1i(textureUniformHandle, 0)

            GLES20.glEnableVertexAttribArray(positionHandle)
            GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)
            GLES20.glEnableVertexAttribArray(texCoordHandle)
            GLES20.glVertexAttribPointer(texCoordHandle, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            GLES20.glDisableVertexAttribArray(positionHandle)
            GLES20.glDisableVertexAttribArray(texCoordHandle)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)

            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, presentationTimeNs)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        }

        fun release() {
            if (textureId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            }
            if (programId != 0) {
                GLES20.glDeleteProgram(programId)
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
        }

        private fun compileShader(
            type: Int,
            source: String,
        ): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            check(status[0] != 0) { "Shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}" }
            return shader
        }

        private companion object {
            val VERTICES = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
            val TEX_COORDS = floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)

            const val VERTEX_SHADER =
                """
                attribute vec4 aPosition;
                attribute vec2 aTexCoord;
                varying vec2 vTexCoord;
                void main() {
                    gl_Position = aPosition;
                    vTexCoord = aTexCoord;
                }
                """

            const val FRAGMENT_SHADER =
                """
                precision mediump float;
                varying vec2 vTexCoord;
                uniform sampler2D uTexture;
                void main() {
                    gl_FragColor = texture2D(uTexture, vTexCoord);
                }
                """
        }
    }
}

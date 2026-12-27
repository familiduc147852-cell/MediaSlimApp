package com.mediaslim.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import androidx.annotation.OptIn
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.coroutines.resume

enum class MediaKind { PHOTO, VIDEO }

data class MediaEntry(
    val file: File,
    val kind: MediaKind,
    val sizeBytes: Long,
    val selected: Boolean = true
)

sealed class CompressOutcome {
    data class Compressed(val savedBytes: Long) : CompressOutcome()
    data class Skipped(val reason: String) : CompressOutcome()
    data class Failed(val error: String) : CompressOutcome()
}

object MediaCompressor {
    private val PHOTO_EXTS = setOf("jpg", "jpeg")
    private val VIDEO_EXTS = setOf("mp4", "mov", "mkv", "3gp")
    private const val MIN_SAVING_RATIO = 0.85 // Must be at least 15% smaller to overwrite
    private const val JPEG_QUALITY = 82
    private const val VIDEO_SHORT_SIDE = 1080
    private const val VIDEO_TARGET_FPS = 24f

    private val EXIF_TAGS = arrayOf(
        ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_BRIGHTNESS_VALUE,
        ExifInterface.TAG_COLOR_SPACE,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_EXPOSURE_MODE,
        ExifInterface.TAG_EXPOSURE_PROGRAM,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MAX_APERTURE_VALUE,
        ExifInterface.TAG_METERING_MODE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_ORIENTATION,
        ExifInterface.TAG_SCENE_CAPTURE_TYPE,
        ExifInterface.TAG_SHUTTER_SPEED_VALUE,
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_USER_COMMENT,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_X_RESOLUTION,
        ExifInterface.TAG_Y_RESOLUTION,
        ExifInterface.TAG_RESOLUTION_UNIT
    )

    suspend fun scanMedia(
        db: HistoryDb,
        minPhotoBytes: Long,
        minVideoBytes: Long
    ): Pair<List<MediaEntry>, Int> = withContext(Dispatchers.IO) {
        val roots = listOf(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        ).filter { it.exists() && it.isDirectory }

        val candidates = mutableListOf<MediaEntry>()
        var skippedRemembered = 0

        for (root in roots) {
            root.walkTopDown()
                .onEnter { dir ->
                    !dir.name.startsWith(".") &&
                        dir.name != ".thumbnails" &&
                        dir.name != ".trashed"
                }
                .filter { it.isFile && !it.name.startsWith(".") && !it.name.endsWith(".tmp_mediaslim") }
                .forEach { file ->
                    val ext = file.extension.lowercase()
                    val kind = when {
                        ext in PHOTO_EXTS -> MediaKind.PHOTO
                        ext in VIDEO_EXTS -> MediaKind.VIDEO
                        else -> return@forEach
                    }
                    val size = file.length()
                    if (size <= 0L) return@forEach
                    if (kind == MediaKind.PHOTO && size < minPhotoBytes) return@forEach
                    if (kind == MediaKind.VIDEO && size < minVideoBytes) return@forEach

                    if (db.isProcessed(file)) {
                        skippedRemembered++
                        return@forEach
                    }

                    candidates += MediaEntry(file = file, kind = kind, sizeBytes = size)
                }
        }

        // Largest files first so user sees biggest space wins immediately
        candidates.sortByDescending { it.sizeBytes }
        candidates to skippedRemembered
    }

    suspend fun compressInPlace(
        context: Context,
        entry: MediaEntry,
        db: HistoryDb
    ): CompressOutcome {
        return when (entry.kind) {
            MediaKind.PHOTO -> compressPhotoInPlace(context, entry.file, db)
            MediaKind.VIDEO -> compressVideoInPlace(context, entry.file, db)
        }
    }

    private suspend fun compressPhotoInPlace(
        context: Context,
        file: File,
        db: HistoryDb
    ): CompressOutcome = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.canWrite()) {
            return@withContext CompressOutcome.Failed("Không có quyền ghi file")
        }

        // Skip Motion Photo / Live Photo so embedded video is never stripped
        if (isMotionPhoto(file)) {
            db.markProcessed(file, 0L, "SKIPPED_MOTION")
            return@withContext CompressOutcome.Skipped("Ảnh động (Motion Photo)")
        }

        val origSize = file.length()
        val origModified = file.lastModified()
        val tempFile = File(context.cacheDir, "slim_img_${System.nanoTime()}.jpg")

        try {
            val origExif = ExifInterface(file.absolutePath)
            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
                ?: return@withContext CompressOutcome.Failed("Không đọc được ảnh")

            FileOutputStream(tempFile).use { out ->
                val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                out.flush()
                if (!ok) {
                    bitmap.recycle()
                    return@withContext CompressOutcome.Failed("Lỗi nén JPEG")
                }
            }
            bitmap.recycle()

            // Copy all EXIF metadata (date, GPS, camera specs, orientation)
            val newExif = ExifInterface(tempFile.absolutePath)
            for (tag in EXIF_TAGS) {
                origExif.getAttribute(tag)?.let { newExif.setAttribute(tag, it) }
            }
            newExif.saveAttributes()

            val newSize = tempFile.length()
            if (newSize <= 0L || !isValidImage(tempFile)) {
                return@withContext CompressOutcome.Failed("File nén không hợp lệ")
            }

            if (newSize >= (origSize * MIN_SAVING_RATIO).toLong()) {
                db.markProcessed(file, 0L, "SKIPPED_NO_GAIN")
                return@withContext CompressOutcome.Skipped("Đã tối ưu (giảm <15%)")
            }

            atomicReplace(context, tempFile, file, origModified)
            val saved = origSize - file.length()
            db.markProcessed(file, saved, "COMPRESSED")
            CompressOutcome.Compressed(saved)
        } catch (e: Exception) {
            CompressOutcome.Failed(e.message ?: "Lỗi không xác định")
        } finally {
            tempFile.delete()
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun compressVideoInPlace(
        context: Context,
        file: File,
        db: HistoryDb
    ): CompressOutcome {
        if (!file.exists() || !file.canWrite()) {
            return@withContext CompressOutcome.Failed("Không có quyền ghi file")
        }

        val origSize = file.length()
        val origModified = file.lastModified()
        val tempFile = File(context.cacheDir, "slim_vid_${System.nanoTime()}.mp4")

        val exportError: String? = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val videoEffects = mutableListOf<Effect>(
                    FrameDropEffect.createDefaultFrameDropEffect(VIDEO_TARGET_FPS),
                    Presentation.createForShortSide(VIDEO_SHORT_SIDE)
                )

                val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(file)))
                    .setEffects(Effects(/* audioProcessors = */ emptyList(), videoEffects))
                    .build()

                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H265)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (cont.isActive) cont.resume(null)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            if (cont.isActive) cont.resume(exportException.message ?: "Lỗi nén video")
                        }
                    })
                    .build()

                cont.invokeOnCancellation { transformer.cancel() }
                transformer.start(editedItem, tempFile.absolutePath)
            }
        }

        return withContext(Dispatchers.IO) {
            try {
                if (exportError != null) {
                    return@withContext CompressOutcome.Failed(exportError)
                }
                val newSize = tempFile.length()
                if (newSize <= 0L || !isValidVideo(tempFile)) {
                    return@withContext CompressOutcome.Failed("Video nén không hợp lệ")
                }
                if (newSize >= (origSize * MIN_SAVING_RATIO).toLong()) {
                    db.markProcessed(file, 0L, "SKIPPED_NO_GAIN")
                    return@withContext CompressOutcome.Skipped("Đã tối ưu (giảm <15%)")
                }

                atomicReplace(context, tempFile, file, origModified)
                val saved = origSize - file.length()
                db.markProcessed(file, saved, "COMPRESSED")
                CompressOutcome.Compressed(saved)
            } catch (e: Exception) {
                CompressOutcome.Failed(e.message ?: "Lỗi ghi đè video")
            } finally {
                tempFile.delete()
            }
        }
    }

    /**
     * Atomic same-directory swap so a sudden crash/power loss never leaves a half-written file,
     * followed by restoring the exact original lastModified timestamp.
     */
    private fun atomicReplace(context: Context, tempSource: File, target: File, origModified: Long) {
        val parent = target.parentFile ?: throw IllegalStateException("Không tìm thấy thư mục gốc")
        val staging = File(parent, "${target.name}.tmp_mediaslim")
        try {
            FileInputStream(tempSource).use { input ->
                FileOutputStream(staging).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                    output.fd.sync()
                }
            }
            if (!staging.renameTo(target)) {
                // Fallback direct overwrite if rename across same dir fails on some filesystems
                FileInputStream(staging).use { input ->
                    FileOutputStream(target, false).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                        output.fd.sync()
                    }
                }
                staging.delete()
            }
            // Restore original filesystem modified time
            target.setLastModified(origModified)
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), null, null)
        } finally {
            if (staging.exists()) staging.delete()
        }
    }

    /** Quick header scan for Google/Android Motion Photo markers inside JPEG. */
    private fun isMotionPhoto(file: File): Boolean {
        return try {
            val buf = ByteArray(65536)
            val read = FileInputStream(file).use { it.read(buf) }
            if (read <= 0) return false
            val header = String(buf, 0, read, Charsets.ISO_8859_1)
            header.contains("MotionPhoto") || header.contains("MicroVideo")
        } catch (_: Exception) {
            false
        }
    }

    private fun isValidImage(file: File): Boolean {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        return opts.outWidth > 0 && opts.outHeight > 0
    }

    private fun isValidVideo(file: File): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            duration > 0L
        } catch (_: Exception) {
            false
        } finally {
            retriever.release()
        }
    }
}

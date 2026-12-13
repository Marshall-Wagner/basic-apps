package dev.montb.basiccamera.media

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.BaseColumns
import android.provider.MediaStore
import android.util.Size
import androidx.camera.core.ImageCapture
import androidx.camera.video.MediaStoreOutputOptions
import androidx.heifwriter.HeifWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Where captures go and how we read them back. Everything lands in DCIM/BasicCamera via
 * the MediaStore, so shots show up in any gallery app and we need no storage permission
 * (scoped storage, API 29+). Kept separate from the UI so the capture wiring stays small.
 */
object CaptureStore {

    /** Sub-folder under DCIM. Stored by MediaStore as "DCIM/BasicCamera/". */
    private const val FOLDER = "DCIM/BasicCamera"

    private fun stamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    /** Output options for a still photo saved into the gallery. */
    fun imageOutput(resolver: ContentResolver): ImageCapture.OutputFileOptions {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_${stamp()}.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
        }
        return ImageCapture.OutputFileOptions.Builder(
            resolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()
    }

    /**
     * Encodes an in-memory captured JPEG to HEIF/HEIC and saves it to the gallery, returning
     * the saved Uri (or null on failure, so the caller can surface an error). HEIC is
     * HEVC-based, so files are roughly half the size of JPEG at similar quality, and the
     * ROG's hardware HEVC encoder makes it fast.
     *
     * Must run off the main thread. [rotationDegrees] is the capture's orientation hint
     * (0/90/180/270), written into the HEIF so viewers display it upright, we don't rotate
     * the (large) bitmap itself. We encode to a temp cache file first because HeifWriter's
     * file-descriptor constructor needs API 30 while our minSdk is 29; the path constructor
     * works on 29, then we copy the bytes into the MediaStore entry.
     */
    fun saveHeic(
        context: Context,
        jpegBytes: ByteArray,
        rotationDegrees: Int,
        quality: Int = 92,
    ): Uri? = runCatching {
        val bitmap = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
            ?: error("Couldn't decode captured image")
        val temp = File.createTempFile("heic_", ".heic", context.cacheDir)
        try {
            // Closed and recycled however encoding ends: a timeout in stop() used to skip both,
            // leaking a hardware HEVC encoder (later HEIC saves and recordings then failed).
            val writer = HeifWriter.Builder(
                temp.absolutePath, bitmap.width, bitmap.height, HeifWriter.INPUT_MODE_BITMAP
            )
                .setQuality(quality)
                .setMaxImages(1)
                .setRotation(((rotationDegrees % 360) + 360) % 360)
                .build()
            try {
                writer.start()
                writer.addBitmap(bitmap)
                writer.stop(/* timeoutMs = */ 10_000)
            } finally {
                writer.close()
            }
            publish(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "IMG_${stamp()}.heic", "image/heic") { out ->
                temp.inputStream().use { it.copyTo(out) }
            } ?: error("Couldn't save to the gallery")
        } finally {
            bitmap.recycle()
            temp.delete()
        }
    }.getOrNull()

    /**
     * Re-encodes an in-memory captured JPEG to a fresh, **metadata-free** JPEG and saves it to
     * the gallery (returns the Uri, or null on failure). `Bitmap.compress` writes no EXIF at
     * all, no location, timestamp, camera model, or exposure, so this matches HEIC's
     * near-zero metadata for our own shots. A bare JPEG can't carry an orientation tag, so we
     * bake [rotationDegrees] into the pixels to keep the photo upright. Off the main thread.
     */
    fun saveStrippedJpeg(
        context: Context,
        jpegBytes: ByteArray,
        rotationDegrees: Int,
        quality: Int = 95,
    ): Uri? = runCatching {
        var bitmap = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
            ?: error("Couldn't decode captured image")
        val rot = ((rotationDegrees % 360) + 360) % 360
        if (rot != 0) {
            val matrix = Matrix().apply { postRotate(rot.toFloat()) }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) {
                bitmap.recycle()
                bitmap = rotated
            }
        }

        try {
            publish(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "IMG_${stamp()}.jpg", "image/jpeg") { out ->
                // compress() reports failure by returning false; that used to be ignored, leaving
                // an empty "photo" in the gallery.
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) error("JPEG encode failed")
            } ?: error("Couldn't save to the gallery")
        } finally {
            bitmap.recycle()
        }
    }.getOrNull()

    /**
     * Write a new gallery item without ever leaving a broken one: it is created hidden
     * (IS_PENDING), written, then revealed; if anything fails it is deleted. Items used to be
     * visible from the moment they were created, so a failed or half-done save left a 0-byte or
     * truncated photo that galleries (and this app's preview button) showed as the newest shot.
     */
    private fun publish(
        context: Context, collection: Uri, name: String, mime: String, write: (java.io.OutputStream) -> Unit
    ): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use(write) ?: error("Couldn't open output stream for $uri")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    /**
     * Output options that write straight to a caller-supplied URI, used when another app
     * launches us with ACTION_IMAGE_CAPTURE + EXTRA_OUTPUT and wants the file in its place.
     */
    /** The options and the open stream (the caller closes it once the save has finished; CameraX
     *  doesn't), or null when the caller's [target] can't be written: a missing write grant or a
     *  provider refusing, which used to crash the app on the shutter. */
    fun streamOutput(resolver: ContentResolver, target: Uri): Pair<ImageCapture.OutputFileOptions, java.io.OutputStream>? {
        val out = runCatching { resolver.openOutputStream(target) }.getOrNull() ?: return null
        return ImageCapture.OutputFileOptions.Builder(out).build() to out
    }

    /** Output options for a video clip saved into the gallery. */
    fun videoOutput(resolver: ContentResolver): MediaStoreOutputOptions {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "VID_${stamp()}.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
        }
        return MediaStoreOutputOptions
            .Builder(resolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values)
            .build()
    }

    /** A small bitmap for the gallery-preview button. Safe to call off the main thread. */
    fun thumbnail(context: Context, uri: Uri): Bitmap? = runCatching {
        context.contentResolver.loadThumbnail(uri, Size(256, 256), null)
    }.getOrNull()

    /** Thumbnail of the newest capture (photo OR video), for the preview button on launch. */
    fun latestThumbnail(context: Context): Bitmap? =
        latestMediaUri(context)?.let { thumbnail(context, it) }

    /** Newest photo in our folder, or null if none yet. */
    fun latestImageUri(context: Context): Uri? =
        latestIn(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)?.first

    /** Newest video in our folder, or null if none yet. */
    fun latestVideoUri(context: Context): Uri? =
        latestIn(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)?.first

    /** Newest capture in our folder, photo or video, whichever was added most recently. */
    fun latestMediaUri(context: Context): Uri? {
        val img = latestIn(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        val vid = latestIn(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        return when {
            img == null -> vid?.first
            vid == null -> img.first
            else -> (if (vid.second >= img.second) vid else img).first
        }
    }

    /** (uri, DATE_ADDED) of the newest item in [collection] under our folder, or null. */
    private fun latestIn(context: Context, collection: Uri): Pair<Uri, Long>? {
        val projection = arrayOf(BaseColumns._ID, MediaStore.MediaColumns.DATE_ADDED)
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("$FOLDER%")
        val sort = "${MediaStore.MediaColumns.DATE_ADDED} DESC"
        context.contentResolver.query(collection, projection, selection, args, sort)?.use { c ->
            if (c.moveToFirst()) {
                val id = c.getLong(c.getColumnIndexOrThrow(BaseColumns._ID))
                val date = c.getLong(c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED))
                return Uri.withAppendedPath(collection, id.toString()) to date
            }
        }
        return null
    }
}

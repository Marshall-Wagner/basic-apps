package dev.montb.basiccamera.media

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * Overwrites a recording with its processed version (de-click, Boost) without ever risking the
 * original.
 *
 * The processed file used to be copied straight over the original on a plain background thread.
 * If the app was closed or killed during that copy (a long 4K clip, the app swiped away), the
 * original was already cut short and the recording was lost for good. Now a copy of the original
 * stays in the app's own storage, with a note of which recording it belongs to, until the
 * overwrite has finished. If it never finishes, the next app start puts the original back.
 */
object SafeRewrite {

    @Volatile private var recovered = false

    private fun dir(context: Context) = File(context.filesDir, "rewrite").apply { mkdirs() }

    private fun noteFor(backup: File) = File(backup.path.removeSuffix(".mp4") + ".uri")

    /** A fresh file in app storage for a copy of the original: the input to processing, and the
     *  backup while the result is written over the recording. */
    fun newBackup(context: Context): File = File(dir(context), "${System.nanoTime()}.mp4")

    /** Copy [processed] over the recording at [uri]. [backup] holds the original until the
     *  recording is whole again, one way or the other. */
    fun replace(context: Context, uri: Uri, processed: File, backup: File) {
        val note = noteFor(backup)
        // The note goes down first, and whole (written aside, then renamed into place): from this
        // point an interrupted copy gets put right on the next start.
        val tmp = File(note.path + ".tmp")
        tmp.writeText(uri.toString())
        if (!tmp.renameTo(note)) error("Couldn't record the backup note")
        val ok = runCatching { copy(context, processed, uri) }.isSuccess
        // A failed copy: put the original back now rather than wait for the next start.
        if (ok || runCatching { copy(context, backup, uri) }.isSuccess) {
            note.delete()
            backup.delete()
        }
    }

    /** Drop [backup] if it isn't needed for a restore (processing failed before overwriting). */
    fun discard(backup: File) {
        if (!noteFor(backup).exists()) backup.delete()
    }

    /**
     * Put back any original whose overwrite the app didn't live to finish, and clear leftovers.
     * Once per process: a job still running in this process must not have its backup removed.
     */
    fun recover(context: Context) {
        if (recovered) return
        recovered = true
        val files = dir(context).listFiles() ?: return
        for (f in files) {
            when {
                f.name.endsWith(".tmp") -> f.delete()
                f.name.endsWith(".uri") -> {
                    val backup = File(f.path.removeSuffix(".uri") + ".mp4")
                    val uri = runCatching { Uri.parse(f.readText()) }.getOrNull()
                    if (!backup.exists()) {
                        f.delete()
                    } else if (uri != null && runCatching { copy(context, backup, uri) }.isSuccess) {
                        f.delete()
                        backup.delete()
                    }
                }
            }
        }
        // A backup with no note: processing stopped before overwriting, so the original is whole.
        files.filter { it.name.endsWith(".mp4") && !noteFor(it).exists() }.forEach { it.delete() }
    }

    private fun copy(context: Context, from: File, to: Uri) {
        context.contentResolver.openOutputStream(to, "wt")?.use { out ->
            from.inputStream().use { it.copyTo(out) }
        } ?: error("Couldn't open $to")
    }
}

package io.github.valnrys.teambayes.backup

import android.content.ContentResolver
import androidx.core.net.toUri
import io.github.valnrys.teambayes.data.backup.readLimited
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException

/**
 * Reads and writes the file the organiser picked in the system file picker.
 *
 * A file is named by its picker address (a `content://` address, as text). Behind an
 * interface so the ViewModel can be tested on the laptop with files in memory; the app
 * uses [ContentResolverDocuments]. Both calls block: run them off the main thread.
 */
interface BackupDocuments {
    /**
     * Replaces everything in [document] with [bytes].
     *
     * @throws IOException (including FileNotFoundException) or SecurityException if the
     *   file can't be written.
     */
    fun write(document: String, bytes: ByteArray)

    /**
     * The whole of [document], or `null` if it is bigger than the largest backup allowed
     * (it stops reading there, so a huge file can't fill memory).
     *
     * @throws IOException (including FileNotFoundException) or SecurityException if the
     *   file can't be read.
     */
    fun read(document: String): ByteArray?
}

/**
 * [BackupDocuments] through Android's [ContentResolver], for whatever the system file
 * picker returned: a file on the phone, on an SD card, or in a cloud drive's app.
 *
 * No permission is needed or kept: the picker grants access to that one file for as long
 * as the app is open, which is all a backup or restore needs. Also works with `file://`
 * addresses, which the instrumented round-trip test uses.
 */
class ContentResolverDocuments(private val resolver: ContentResolver) : BackupDocuments {

    override fun write(document: String, bytes: ByteArray) {
        // "wt": write and truncate, so saving over a longer file leaves no old tail behind.
        val out = resolver.openOutputStream(document.toUri(), "wt")
            ?: throw FileNotFoundException("The file picker's file couldn't be opened for writing")
        out.use { stream ->
            stream.write(bytes)
            stream.flush()
            if (stream is FileOutputStream) {
                // Some providers ignore the "t". When the file is a real file on the phone,
                // cut it to length ourselves and make sure it's on disk. A cloud drive
                // usually hands over a pipe, which can't do either; that's fine.
                try {
                    stream.channel.truncate(bytes.size.toLong())
                    stream.fd.sync()
                } catch (_: Exception) {
                    // A pipe or socket (an IOException, or an unchecked error on some
                    // versions): nothing to cut, and the provider does its own saving.
                }
            }
        }
    }

    override fun read(document: String): ByteArray? {
        val input = resolver.openInputStream(document.toUri())
            ?: throw FileNotFoundException("The file picker's file couldn't be opened for reading")
        return input.use { readLimited(it) }
    }
}

package io.github.noobsquirr3l.hoerstuebchen

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Lädt Titelbilder im Hintergrund und hebt sie auf, damit sie auch ohne Internet da sind. */
object Covers {
    private const val WIDTH = 192
    private const val MOST_FILES = 600       // rund 15 MB
    private val loaded = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val workers = Executors.newFixedThreadPool(3)
    private val mainThread = Handler(Looper.getMainLooper())

    fun show(image: String, view: ImageView) {
        view.tag = image                   // Zeilen werden wiederverwendet; ein verspätetes Bild darf nicht hinein
        view.setImageBitmap(loaded.get(image))
        if (image.isEmpty() || loaded.get(image) != null) return
        val folder = File(view.context.cacheDir, "titelbilder")
        workers.execute {
            if (view.tag != image) return@execute        // schon weitergescrollt
            val picture = try {
                loaded.get(image) ?: read(folder, image)
            } catch (_: Exception) {       // dann eben ohne Bild
                null
            } ?: return@execute
            loaded.put(image, picture)
            mainThread.post { if (view.tag == image) view.setImageBitmap(picture) }
        }
    }

    private fun read(folder: File, image: String): Bitmap? {
        val name = MessageDigest.getInstance("SHA-256").digest(image.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(folder, name)
        if (file.exists()) BitmapFactory.decodeFile(file.path)?.let { return it }
        val bytes = Ard.fetch(Ard.coverUrl(image, WIDTH))
        val picture = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        folder.mkdirs()
        val files = folder.listFiles().orEmpty()
        if (files.size > MOST_FILES) files.sortedBy { it.lastModified() }.take(MOST_FILES / 3).forEach(File::delete)
        val partial = File(folder, "$name.${Thread.currentThread().id}")
        partial.writeBytes(bytes)
        partial.renameTo(file)
        return picture
    }
}

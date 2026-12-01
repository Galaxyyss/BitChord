package com.music.bitchord.data

import android.content.Context
import android.graphics.BitmapFactory
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.download.Downloads
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A release and its on-device download share a logo; local playlist IDs keep their namespace. */
internal fun titleLogoKey(type: BrowseType, browseId: String?): String? {
    val id = browseId?.takeIf { it.isNotBlank() } ?: return null
    val collectionId = Downloads.recordIdOf(id) ?: id
    return when (type) {
        BrowseType.ALBUM -> {
            val albumId = if (collectionId.startsWith("VLOLAK")) collectionId.removePrefix("VL") else collectionId
            "album:$albumId"
        }
        BrowseType.PLAYLIST -> when {
            collectionId.startsWith(Downloads.PLAYLIST_PREFIX) ||
                collectionId.startsWith(OfflinePlaylists.PREFIX) -> "playlist:$collectionId"
            collectionId.startsWith("local:") -> null // Device folders aren't playlists.
            else -> collectionId.removePrefix("VL").takeIf { it.isNotBlank() }?.let { "playlist:$it" }
        }
        else -> null
    }
}

internal data class TitleLogo(val file: File, val revision: Long)

/** The PNG itself is the persisted record; nothing in the cover-art store is touched. */
internal class TitleLogoStore(
    private val directory: File,
    private val isDecodable: (File) -> Boolean,
) {
    private val revisions = MutableStateFlow<Map<String, Long>>(emptyMap())
    private val writes = Mutex()

    fun observe(key: String): Flow<TitleLogo?> = revisions
        .map { it[key] ?: 0L }
        .distinctUntilChanged()
        .map { revision ->
            withContext(Dispatchers.IO) {
                logoFile(key).takeIf { it.isFile && it.canRead() }?.let { TitleLogo(it, revision) }
            }
        }

    /** Copy inside the picker's URI grant, without holding or re-encoding the PNG in memory. */
    suspend fun setLogo(key: String, open: () -> InputStream?): Result<TitleLogo> = mutate {
        require(key.isNotBlank())
        if (!directory.isDirectory && !directory.mkdirs()) error("Could not create the title logo folder")
        val target = logoFile(key)
        val temporary = File.createTempFile(".import-", ".png", directory)
        try {
            val input = open() ?: error("Could not open the selected image")
            input.use { source ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val count = source.read(buffer)
                        if (count == -1) break
                        total += count
                        require(total <= MAX_BYTES) { "The title logo exceeds 16 MiB" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            require(hasCompleteTitleLogoPng(temporary) && isDecodable(temporary)) { "Choose a valid PNG" }
            // Never delete the old logo first: a rejected import or failed write must leave it intact.
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            TitleLogo(target, advanceRevision(key))
        } finally {
            temporary.delete()
        }
    }

    suspend fun removeLogo(key: String): Result<Unit> = mutate {
        require(key.isNotBlank())
        Files.deleteIfExists(logoFile(key).toPath())
        advanceRevision(key)
        Unit
    }

    private suspend fun <T> mutate(action: () -> T): Result<T> = withContext(Dispatchers.IO) {
        writes.withLock {
            try {
                Result.success(action())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
        }
    }

    private fun advanceRevision(key: String): Long {
        val revision = (revisions.value[key] ?: 0L) + 1
        revisions.value = revisions.value + (key to revision)
        return revision
    }

    private fun logoFile(key: String): File {
        // Unlike sanitizing/truncating an ID, hashing does not alias punctuation or long local names.
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        return File(directory, "$hash.png")
    }

    companion object {
        private const val MAX_BYTES = 16L * 1024 * 1024
        private var instance: TitleLogoStore? = null

        @Synchronized
        fun get(context: Context): TitleLogoStore = instance ?: TitleLogoStore(
            File(context.applicationContext.filesDir, "title_logos"),
            ::isDecodableTitleLogo,
        ).also { instance = it }
    }
}

/** Bounds-check and sample-decode before publishing; the saved file stays untouched. */
internal fun isDecodableTitleLogo(file: File): Boolean {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (bounds.outMimeType != "image/png" || !validTitleLogoSize(width, height)) return false
    var sample = 1
    while (maxOf(width, height) > 512 * sample) sample *= 2
    val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
        inSampleSize = sample
    }) ?: return false
    bitmap.recycle()
    return true
}

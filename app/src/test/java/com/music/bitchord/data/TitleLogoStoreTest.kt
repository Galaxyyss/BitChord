package com.music.bitchord.data

import com.music.bitchord.data.model.BrowseType
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TitleLogoStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `import replace restart and remove preserve the exact PNG`() = runBlocking {
        val directory = temporary.newFolder()
        val store = TitleLogoStore(directory) { true }
        val key = titleLogoKey(BrowseType.ALBUM, "MPREb_one")!!
        val initial = store.setLogo(key) { red.inputStream() }.getOrThrow()
        assertArrayEquals(red, initial.file.readBytes())

        val replacement = store.setLogo(key) { green.inputStream() }.getOrThrow()
        assertNotEquals(initial, replacement)
        assertEquals(replacement, store.observe(key).first())
        val restarted = TitleLogoStore(directory) { true }
        assertArrayEquals(green, restarted.observe(key).first()!!.file.readBytes())

        restarted.removeLogo(key).getOrThrow()
        assertNull(restarted.observe(key).first())
        assertNull(TitleLogoStore(directory) { true }.observe(key).first())
    }

    @Test fun `invalid inaccessible or oversized replacement leaves the prior logo intact`() = runBlocking {
        val store = TitleLogoStore(temporary.newFolder()) { file -> !file.readBytes().contentEquals(green) }
        val key = titleLogoKey(BrowseType.PLAYLIST, "VLPLone")!!
        val original = store.setLogo(key) { red.inputStream() }.getOrThrow()
        assertTrue(store.setLogo(key) { "not a PNG".byteInputStream() }.isFailure)
        assertTrue(store.setLogo(key) { red.copyOf(30).inputStream() }.isFailure)
        assertTrue(store.setLogo(key) { green.inputStream() }.isFailure)
        assertTrue(store.setLogo(key) { throw IOException("document went away") }.isFailure)
        assertTrue(store.setLogo(key) { ByteArray(16 * 1024 * 1024 + 1).inputStream() }.isFailure)
        assertEquals(original, store.observe(key).first())
        assertArrayEquals(red, original.file.readBytes())
        assertEquals(listOf(original.file), original.file.parentFile!!.listFiles()!!.toList())
    }

    @Test fun `an open header observes import replacement and removal without reopening`() = runBlocking {
        val store = TitleLogoStore(temporary.newFolder()) { true }
        val key = titleLogoKey(BrowseType.PLAYLIST, "VLPLone")!!
        withTimeout(5_000) {
            coroutineScope {
                val updates = Channel<TitleLogo?>()
                launch { store.observe(key).take(4).collect { updates.send(it) } }
                assertNull(updates.receive())
                val initial = store.setLogo(key) { red.inputStream() }.getOrThrow()
                assertEquals(initial, updates.receive())
                val replacement = store.setLogo(key) { green.inputStream() }.getOrThrow()
                assertEquals(replacement, updates.receive())
                store.removeLogo(key).getOrThrow()
                assertNull(updates.receive())
            }
        }
    }

    @Test fun `missing file falls back while album playlist and local album stay isolated`() = runBlocking {
        val store = TitleLogoStore(temporary.newFolder()) { true }
        val albumKey = titleLogoKey(BrowseType.ALBUM, "PLone")!!
        val playlistKey = titleLogoKey(BrowseType.PLAYLIST, "PLone")!!
        val localKey = titleLogoKey(BrowseType.ALBUM, "local:group:album:music:A/B")!!
        val otherLocalKey = titleLogoKey(BrowseType.ALBUM, "local:group:album:music:A_B")!!
        val album = store.setLogo(albumKey) { red.inputStream() }.getOrThrow()
        val playlist = store.setLogo(playlistKey) { green.inputStream() }.getOrThrow()
        val local = store.setLogo(localKey) { green.inputStream() }.getOrThrow()
        val otherLocal = store.setLogo(otherLocalKey) { red.inputStream() }.getOrThrow()
        assertEquals(4, setOf(album.file, playlist.file, local.file, otherLocal.file).size)

        assertTrue(local.file.delete())
        assertNull(store.observe(localKey).first())
        assertArrayEquals(red, otherLocal.file.readBytes())
        assertArrayEquals(red, album.file.readBytes())
        assertArrayEquals(green, playlist.file.readBytes())
    }

    @Test fun `page ids and their downloaded or browse aliases share a key`() {
        assertEquals(titleLogoKey(BrowseType.PLAYLIST, "PLone"), titleLogoKey(BrowseType.PLAYLIST, "VLPLone"))
        assertEquals(titleLogoKey(BrowseType.PLAYLIST, "PLone"), titleLogoKey(BrowseType.PLAYLIST, "local:playlist:VLPLone"))
        assertEquals(titleLogoKey(BrowseType.ALBUM, "MPREb_one"), titleLogoKey(BrowseType.ALBUM, "local:playlist:MPREb_one"))
        assertEquals(titleLogoKey(BrowseType.ALBUM, "OLAK_one"), titleLogoKey(BrowseType.ALBUM, "VLOLAK_one"))
        assertEquals(titleLogoKey(BrowseType.ALBUM, "OLAK_one"), titleLogoKey(BrowseType.ALBUM, "local:playlist:VLOLAK_one"))
        assertNotEquals(titleLogoKey(BrowseType.PLAYLIST, "sp_local_one"), titleLogoKey(BrowseType.PLAYLIST, "local:playlist:sp_local_one"))
        assertNull(titleLogoKey(BrowseType.ARTIST, "UCone"))
        assertNull(titleLogoKey(BrowseType.PLAYLIST, "local:downloads"))
        assertNull(titleLogoKey(BrowseType.PLAYLIST, "local:group:folder:music:Albums"))
        assertNull(titleLogoKey(BrowseType.ALBUM, null))
    }

    @Test fun `incomplete IDAT with a valid CRC and IEND cannot replace a logo`() = runBlocking {
        val store = TitleLogoStore(temporary.newFolder()) { true }
        val key = "album:test"
        val initial = store.setLogo(key) { red.inputStream() }.getOrThrow()
        val idat = red.copyOfRange(41, red.size - 16)
        // Full zlib stream, but only one RGBA pixel for a declared two-pixel row.
        val shortRow = deflate(byteArrayOf(0, -1, 0, 0, -1))
        val invalidFilter = deflate(byteArrayOf(5, -1, 0, 0, -1, 0, 0, 0, 0))
        for (invalid in listOf(idat.copyOf(idat.size - 2), shortRow, invalidFilter)) {
            assertTrue(store.setLogo(key) { pngWithIdat(invalid).inputStream() }.isFailure)
            assertArrayEquals(red, initial.file.readBytes())
        }
        // A legal multi-chunk PNG can split the stream anywhere, even its checksum.
        val split = pngWithIdat(idat.dropLast(1).toByteArray(), idat.takeLast(1).toByteArray())
        assertArrayEquals(split, store.setLogo(key) { split.inputStream() }.getOrThrow().file.readBytes())
    }

    @Test fun `import accepts a transparent Adam7 PNG with empty passes`() = runBlocking {
        val store = TitleLogoStore(temporary.newFolder()) { true }
        val interlaced = png("iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAYAAAGDJU8cAAAAD0lEQVR4nGP4z8DQwAACAAwBAYAfh1mmAAAAAElFTkSuQmCC")
        val logo = store.setLogo("album:adam7") { interlaced.inputStream() }.getOrThrow()
        assertArrayEquals(interlaced, logo.file.readBytes())
    }

    @Test fun `final IDAT padding is allowed but its CRC is still checked`() = runBlocking {
        val store = TitleLogoStore(temporary.newFolder()) { true }
        val idat = red.copyOfRange(41, red.size - 16)
        val padded = pngWithIdat(idat + ByteArray(10_000))
        val key = "album:padded"
        assertArrayEquals(padded, store.setLogo(key) { padded.inputStream() }.getOrThrow().file.readBytes())
        val badCrc = padded.copyOf().apply { this[size - 13] = (this[size - 13].toInt() xor 1).toByte() }
        assertTrue(store.setLogo(key) { badCrc.inputStream() }.isFailure)
        val extraChunk = pngWithIdat(idat + byteArrayOf(0), byteArrayOf(0))
        assertTrue(store.setLogo(key) { extraChunk.inputStream() }.isFailure)
        val extraChunkAfterChecksum = pngWithIdat(idat, byteArrayOf(0))
        assertTrue(store.setLogo(key) { extraChunkAfterChecksum.inputStream() }.isFailure)
    }

    private fun deflate(raw: ByteArray): ByteArray = ByteArrayOutputStream().also { output ->
        DeflaterOutputStream(output).use { it.write(raw) }
    }.toByteArray()

    private fun pngWithIdat(vararg parts: ByteArray): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { output ->
            output.write(red, 0, 33) // PNG signature and IHDR.
            val type = "IDAT".toByteArray()
            for (part in parts) {
                val crc = CRC32().apply { update(type); update(part) }
                output.writeInt(part.size)
                output.write(type)
                output.write(part)
                output.writeInt(crc.value.toInt())
            }
            output.write(red, red.size - 12, 12) // IEND.
        }
    }.toByteArray()

    private val red = png("iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAYAAAD0In+KAAAAEUlEQVR4nGP4z8DQwMDAwAAACoEBgI+olVIAAAAASUVORK5CYII=")
    private val green = png("iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAYAAAD0In+KAAAAEUlEQVR4nGNg+M/QwMDAwAAACYIBgEFdPVsAAAAASUVORK5CYII=")

    private fun png(base64: String) = Base64.getDecoder().decode(base64)
}

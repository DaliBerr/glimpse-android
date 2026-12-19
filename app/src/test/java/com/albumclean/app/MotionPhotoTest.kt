package com.albumclean.app

import com.albumclean.app.data.MotionClip
import com.albumclean.app.data.MotionPhoto
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.channels.FileChannel

class MotionPhotoTest {
    private val video = box("ftyp", "isom0000isom".toByteArray()) + box("mdat", ByteArray(128))
    private fun box(type: String, data: ByteArray) = ByteBuffer.allocate(data.size + 8)
        .putInt(data.size + 8).put(type.toByteArray()).put(data).array()
    private fun find(bytes: ByteArray): MotionClip? {
        val path = Files.createTempFile("motion", ".bin")
        return try {
            Files.write(path, bytes)
            FileChannel.open(path).use(MotionPhoto::find)
        } finally { Files.delete(path) }
    }

    @Test fun legacyAndModernOffsetsPointToTheVideoNotTheStill() {
        for (xmp in listOf(
            """<rdf:Description GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${video.size}"/>""",
            """<Container:Item Item:Length='${video.size}' Item:Semantic='MotionPhoto' Item:Mime='video/mp4'/>""",
            """<Container:Item Item:Mime="video/mp4" Item:Length="${video.size}"/>"""
        )) {
            val image = xmp.toByteArray() + ByteArray(220_000)
            assertEquals(MotionClip(image.size.toLong(), video.size.toLong()), find(image + video))
        }
    }

    @Test fun samsungDirectoryExcludesTrailingMetadata() {
        val image = ByteArray(200)
        val block = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putInt(0xa300000)
            .putInt(16).put("MotionPhoto_Data".toByteArray()).array() + video
        val directory = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            .put("SEFH".toByteArray()).putInt(1).putInt(1).putInt(0xa300000)
            .putInt(block.size).putInt(block.size).putInt(24).put("SEFT".toByteArray()).array()
        assertEquals(MotionClip(224, video.size.toLong()), find(image + block + directory))
    }

    @Test fun heicSkipsThePrimaryImageAndMpvdHeader() {
        val image = box("ftyp", "heic0000mif1".toByteArray()) + box("mdat", ByteArray(250_000))
        assertEquals(MotionClip(image.size + 8L, video.size.toLong()), find(image + box("mpvd", video)))
    }

    @Test fun ordinaryDisabledTruncatedAndBogusPhotosStayStatic() {
        val xmp = """<x GCamera:MicroVideoOffset="${video.size}"/>""".toByteArray()
        assertNull(find(ByteArray(1024) + video))
        assertNull(find(xmp + video.copyOf(60)))
        assertNull(find(xmp + ByteArray(video.size)))
        assertNull(find("""<x Camera:MotionPhoto="0"/>""".toByteArray() + xmp + video))
        assertNull(find("""<x Camera:MicroVideoOffset="999999999999999999"/>""".toByteArray() + video))
    }
}

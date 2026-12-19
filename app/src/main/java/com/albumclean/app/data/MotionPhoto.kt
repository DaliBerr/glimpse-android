package com.albumclean.app.data

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

internal data class MotionClip(val offset: Long, val length: Long)

internal fun Photo.motionClip(resolver: ContentResolver): MotionClip? {
    if (mimeType !in setOf("image/jpeg", "image/heic", "image/heif", "image/avif")) return null
    val fd = resolver.openFileDescriptor(Uri.parse(uri), "r") ?: return null
    return ParcelFileDescriptor.AutoCloseInputStream(fd).use { MotionPhoto.find(it.channel) }
}

/** Read the metadata and a few box headers, never copy the video or scan the whole gallery. */
internal object MotionPhoto {
    private val item = Regex("""<[^<>]{0,2048}:Mime\s*=\s*["']video/mp4["'][^<>]{0,2048}>""")
    private val length = Regex(""":Length\s*=\s*["'](\d{1,18})["']""")
    private val legacy = Regex(""":MicroVideoOffset\s*=\s*["'](\d{1,18})["']""")
    private val disabled = Regex(""":MotionPhoto\s*=\s*["']0["']""")
    private val samsungName = "MotionPhoto_Data".toByteArray()

    fun find(channel: FileChannel): MotionClip? {
        val size = channel.size()
        if (size < 32) return null
        val head = channel.readBytesAt(0, minOf(size, 192 * 1024L).toInt()) ?: return null
        val metadata = String(head, Charsets.ISO_8859_1)
        if (disabled.containsMatchIn(metadata)) return null

        // Samsung may store a SEF directory after the video. Its record gives the exact end.
        val footer = channel.readBytesAt(size - 8, 8) ?: return null
        if (String(footer, 4, 4, Charsets.US_ASCII) == "SEFT") {
            val directorySize = footer.littleInt(0)
            if (directorySize in 12..65536 && directorySize + 8L < size) {
                val start = size - 8 - directorySize
                val directory = channel.readBytesAt(start, directorySize) ?: return null
                for (i in 12..directorySize - 12 step 12) {
                    if (directory[i + 2] != 0x30.toByte() || directory[i + 3] != 0x0a.toByte()) continue
                    val record = start - directory.littleInt(i + 4)
                    val recordSize = directory.littleInt(i + 8)
                    if (record < 2 || recordSize < 40 || record + recordSize > start) continue
                    val name = channel.readBytesAt(record + 8, samsungName.size)
                    if (samsungName.contentEquals(name)) {
                        checked(channel, record + 24, recordSize - 24L)?.let { return it }
                    }
                }
            }
        }
        // Prefer the container directory over stale legacy offsets in dual-format photos.
        val video = if ("video/mp4" in metadata) item.find(metadata)?.value else null
        val lengths = listOfNotNull(video?.let { length.find(it) }, legacy.find(metadata))
        for (match in lengths) {
            val bytes = match.groupValues[1].toLongOrNull() ?: continue
            checked(channel, size - bytes, bytes)?.let { return it }
        }
        // HEIC/AVIF use a top-level mpvd box. Skip the image data by seeking over each box.
        if (metadata.startsWith("ftyp", 4)) {
            var offset = 0L
            repeat(128) {
                val box = channel.readBytesAt(offset, 16) ?: return null
                val buffer = ByteBuffer.wrap(box)
                val shortSize = buffer.int.toLong() and 0xffffffffL
                val header = if (shortSize == 1L) 16 else 8
                val bytes = if (header == 16) buffer.getLong(8) else shortSize
                if (bytes < header || bytes > size - offset) return null
                if (String(box, 4, 4, Charsets.US_ASCII) == "mpvd") {
                    return checked(channel, offset + header, bytes - header)
                }
                offset += bytes
            }
        }
        return null
    }

    private fun checked(channel: FileChannel, start: Long, bytes: Long): MotionClip? {
        if (start < 2 || bytes < 24 || bytes > channel.size() - start) return null
        val header = channel.readBytesAt(start, 12) ?: return null
        val boxSize = ByteBuffer.wrap(header).int
        if (boxSize < 16 || boxSize > bytes || String(header, 4, 4, Charsets.US_ASCII) != "ftyp") return null
        return MotionClip(start, bytes)
    }

    private fun ByteArray.littleInt(index: Int) = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).getInt(index)

    private fun FileChannel.readBytesAt(start: Long, count: Int): ByteArray? {
        val buffer = ByteBuffer.allocate(count)
        while (buffer.hasRemaining()) {
            if (read(buffer, start + buffer.position()) <= 0) return null
        }
        return buffer.array()
    }
}

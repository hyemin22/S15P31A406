package kr.co.gscode.deployment.thumbnail

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ThumbnailKeyTest {
    @Test
    fun `파일 앞부분으로 PNG·JPG·WebP만 알아본다`() {
        assertEquals(
            ThumbnailImageType.PNG,
            ThumbnailImageType.detect(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)),
        )
        assertEquals(ThumbnailImageType.JPEG, ThumbnailImageType.detect(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())))
        assertEquals(
            ThumbnailImageType.WEBP,
            ThumbnailImageType.detect("RIFF\u0001\u0002\u0003\u0004WEBP".toByteArray(Charsets.ISO_8859_1)),
        )
        assertNull(ThumbnailImageType.detect("GIF89a".toByteArray()))
        assertNull(ThumbnailImageType.detect("<svg/>".toByteArray()))
        assertNull(ThumbnailImageType.detect("RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray()))
        assertNull(ThumbnailImageType.detect(ByteArray(0)))
    }

    @Test
    fun `만든 키를 다시 읽으면 같고, 주소의 버전은 파일 이름이다`() {
        val key = ThumbnailKey.create(7, ThumbnailSource.AUTO, ThumbnailImageType.JPEG)

        assertEquals(key, ThumbnailKey.parse(key.value))
        assertEquals("/api/v1/projects/7/thumbnail?v=${key.version}", ThumbnailKey.url(7, key.value))
        assertEquals(ThumbnailSource.AUTO, ThumbnailKey.parse(key.value)?.source)
    }

    @Test
    fun `형식이 다르거나 다른 앱의 키는 없는 썸네일로 본다`() {
        val key = ThumbnailKey.create(7, ThumbnailSource.MANUAL, ThumbnailImageType.PNG).value

        assertNull(ThumbnailKey.url(8, key))
        assertNull(ThumbnailKey.url(7, null))
        assertNull(ThumbnailKey.parse("thumbnails/7/manual-x.png"))
        assertNull(ThumbnailKey.parse("thumbnails/7/../8/manual-00000000-0000-0000-0000-000000000000.png"))
        assertNull(ThumbnailKey.parse("thumbnails/7/manual-00000000-0000-0000-0000-000000000000.svg"))
    }
}

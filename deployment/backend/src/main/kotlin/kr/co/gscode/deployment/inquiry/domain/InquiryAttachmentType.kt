package kr.co.gscode.deployment.inquiry.domain

/**
 * 문의 첨부로 받는 파일 형식입니다(INQ-08, S15P31A406-491). 확장자로 형식을 고른 뒤 파일 앞부분(시그니처)이 그 형식인지 확인합니다.
 * 응답 · 내려받기의 `Content-Type`은 브라우저가 보낸 값이 아니라 이 형식의 값입니다.
 */
enum class InquiryAttachmentType(
    val contentType: String,
    private val extensions: Set<String>,
) {
    PNG("image/png", setOf("png")),
    JPEG("image/jpeg", setOf("jpg", "jpeg")),
    GIF("image/gif", setOf("gif")),
    WEBP("image/webp", setOf("webp")),
    PDF("application/pdf", setOf("pdf")),
    TEXT("text/plain", setOf("txt")),
    ;

    private fun matches(head: ByteArray): Boolean =
        when (this) {
            PNG -> head.startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
            JPEG -> head.startsWith(0xFF, 0xD8, 0xFF)
            GIF -> head.startsWith(*"GIF87a".codes()) || head.startsWith(*"GIF89a".codes())
            WEBP -> head.startsWith(*"RIFF".codes()) && head.size >= 12 && head.copyOfRange(8, 12).contentEquals("WEBP".toByteArray())
            PDF -> head.startsWith(*"%PDF-".codes())
            // 텍스트는 시그니처가 없으므로 앞부분에 NUL 바이트가 없으면 받습니다.
            TEXT -> head.none { it == 0.toByte() }
        }

    companion object {
        /** 형식을 확인할 때 읽는 파일 앞부분의 크기입니다. */
        const val HEAD_BYTES = 8192

        /** [fileName]의 확장자와 파일 앞부분 [head]가 맞는 형식입니다. 확장자가 없거나 맞지 않으면 null입니다. */
        fun detect(
            fileName: String,
            head: ByteArray,
        ): InquiryAttachmentType? {
            val extension = fileName.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { extension in it.extensions }?.takeIf { it.matches(head) }
        }

        private fun ByteArray.startsWith(vararg bytes: Int): Boolean =
            size >= bytes.size && bytes.indices.all { this[it] == bytes[it].toByte() }

        private fun String.codes(): IntArray = map { it.code }.toIntArray()
    }
}

package kr.co.gscode.deployment.thumbnail

import java.util.UUID

/** 썸네일로 받는 이미지 형식입니다. 브라우저가 보내는 Content-Type은 믿지 않고 파일 앞부분(매직 바이트)으로 정합니다. SVG는 스크립트를 담을 수 있어 받지 않습니다. */
enum class ThumbnailImageType(
    val contentType: String,
    val extension: String,
) {
    PNG("image/png", "png"),
    JPEG("image/jpeg", "jpg"),
    WEBP("image/webp", "webp"),
    ;

    companion object {
        private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        fun detect(bytes: ByteArray): ThumbnailImageType? =
            when {
                bytes.startsWith(PNG_SIGNATURE) -> PNG
                bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte() -> JPEG
                bytes.size >= 12 && bytes.ascii(0, 4) == "RIFF" && bytes.ascii(8, 12) == "WEBP" -> WEBP
                else -> null
            }

        fun ofExtension(extension: String): ThumbnailImageType? = entries.firstOrNull { it.extension == extension }

        private fun ByteArray.startsWith(prefix: ByteArray) = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

        private fun ByteArray.ascii(
            from: Int,
            to: Int,
        ) = String(copyOfRange(from, to), Charsets.US_ASCII)
    }
}

/** 썸네일을 누가 올렸는지입니다. 따로 기록하지 않고 객체 키의 파일 이름 앞부분으로 구분합니다(db-changes 0003). */
enum class ThumbnailSource(
    val prefix: String,
) {
    /** 담당 현업자·관리자가 앱 상세에서 직접 올린 이미지입니다. 자동 촬영이 덮어쓰지 않습니다. */
    MANUAL("manual"),

    /** 확인용 배포 뒤 자동으로 찍은 화면입니다. */
    AUTO("auto"),
}

/**
 * `app.thumbnail_key`의 형식(`thumbnails/<앱 ID>/<manual|auto>-<UUID>.<확장자>`)입니다.
 * 이미지를 바꾸면 키가 바뀌므로 파일 이름([version])을 화면 캐시의 버전으로 씁니다.
 */
data class ThumbnailKey(
    val appId: Long,
    val source: ThumbnailSource,
    val version: String,
    val type: ThumbnailImageType,
) {
    val value: String
        get() = "$PREFIX$appId/$version.${type.extension}"

    companion object {
        const val PREFIX = "thumbnails/"
        private val PATTERN = Regex("""thumbnails/(\d+)/((manual|auto)-[0-9a-f-]{36})\.(png|jpg|webp)""")

        fun create(
            appId: Long,
            source: ThumbnailSource,
            type: ThumbnailImageType,
        ) = ThumbnailKey(appId, source, "${source.prefix}-${UUID.randomUUID()}", type)

        /** 형식이 다른 값(직접 고친 DB 값 등)은 null입니다. 그런 키는 없는 썸네일로 봅니다. */
        fun parse(value: String?): ThumbnailKey? {
            val match = value?.let(PATTERN::matchEntire) ?: return null
            val (appId, version, source, extension) = match.destructured
            return ThumbnailKey(
                appId.toLong(),
                ThumbnailSource.entries.first { it.prefix == source },
                version,
                checkNotNull(ThumbnailImageType.ofExtension(extension)),
            )
        }

        /** 목록·상세 응답의 썸네일 주소입니다. 키가 바뀌면 `v`가 바뀌어 브라우저가 새 이미지를 받습니다. 썸네일이 없으면 null입니다. */
        fun url(
            appId: Long,
            value: String?,
        ): String? = parse(value)?.takeIf { it.appId == appId }?.let { "/api/v1/projects/$appId/thumbnail?v=${it.version}" }
    }
}

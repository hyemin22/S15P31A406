package kr.co.gscode.deployment.thumbnail

import java.io.InputStream

/** 썸네일 이미지 저장소입니다. 운영은 가이드 버킷(AWS S3), 로컬은 SeaweedFS 규칙 버킷이고, 테스트는 가짜로 바꿉니다. */
interface ThumbnailStore {
    /** 버킷 설정이 없으면 false이고, 그때는 올리기·지우기를 ERR-COMMON-07로 거절하고 읽기는 없는 것으로 봅니다. */
    val isEnabled: Boolean

    fun put(
        key: String,
        bytes: ByteArray,
        contentType: String,
    )

    /**
     * 객체를 읽기 시작합니다. 객체가 없으면 null입니다. 이미지를 힙에 다 올리지 않고 응답으로 바로 흘려 보내도록 스트림으로 돌려주며,
     * 받은 쪽이 [ThumbnailObject.stream]을 닫습니다(S15P31A406-602).
     */
    fun open(key: String): ThumbnailObject?

    /** 없는 객체를 지워도 성공합니다. */
    fun delete(key: String)
}

/**
 * 저장소에서 읽기 시작한 썸네일입니다.
 *
 * @property stream 이미지 본문. 다 읽으면 닫습니다.
 * @property length 이미지 크기(바이트)
 */
class ThumbnailObject(
    val stream: InputStream,
    val length: Long,
)

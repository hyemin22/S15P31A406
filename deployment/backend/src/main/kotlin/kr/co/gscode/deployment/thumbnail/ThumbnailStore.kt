package kr.co.gscode.deployment.thumbnail

/** 썸네일 이미지 저장소입니다. 운영은 가이드 버킷(AWS S3), 로컬은 SeaweedFS 규칙 버킷이고, 테스트는 가짜로 바꿉니다. */
interface ThumbnailStore {
    /** 버킷 설정이 없으면 false이고, 그때는 올리기·지우기를 ERR-COMMON-07로 거절하고 읽기는 없는 것으로 봅니다. */
    val isEnabled: Boolean

    fun put(
        key: String,
        bytes: ByteArray,
        contentType: String,
    )

    /** 객체가 없으면 null입니다. */
    fun get(key: String): ByteArray?

    /** 없는 객체를 지워도 성공합니다. */
    fun delete(key: String)
}

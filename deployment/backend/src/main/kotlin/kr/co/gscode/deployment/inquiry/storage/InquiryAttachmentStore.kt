package kr.co.gscode.deployment.inquiry.storage

import java.io.InputStream

/** 문의 첨부 파일 저장소입니다(INQ-08~10, S15P31A406-491). 키는 `inquiries/{inquiryId}/{UUID}`입니다. 빼도 파일은 지우지 않습니다. */
interface InquiryAttachmentStore {
    /** 버킷 설정이 없으면 false이고, 그때는 올리기 · 내려받기를 ERR-COMMON-07로 거절합니다. */
    val isEnabled: Boolean

    /** [content]를 [size]바이트만큼 흘려보내 저장합니다. 파일 전체를 메모리에 올리지 않습니다. */
    fun put(
        key: String,
        content: InputStream,
        size: Long,
        contentType: String,
    )

    /** 객체를 읽는 스트림입니다. 객체가 없으면 null이고, 다 읽은 뒤 닫아야 합니다. */
    fun open(key: String): InputStream?
}

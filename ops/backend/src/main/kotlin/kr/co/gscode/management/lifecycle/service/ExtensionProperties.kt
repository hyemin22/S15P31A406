package kr.co.gscode.management.lifecycle.service

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 사용 기간 연장 설정입니다(`gscode.extension.*`, 기능 명세서 9.3.4).
 *
 * @property adminContact 연장 화면(LC-05)이 중지된 앱의 담당자에게 보여 줄 관리자 연락 방법. 사내 주소·계정을 넣지 않습니다.
 *   비어 있으면 [DEFAULT_ADMIN_CONTACT]를 씁니다.
 */
@ConfigurationProperties("gscode.extension")
data class ExtensionProperties(
    private val adminContact: String = "",
) {
    /** 화면에 보여 줄 관리자 연락 방법 */
    val contact: String
        get() = adminContact.ifBlank { DEFAULT_ADMIN_CONTACT }

    companion object {
        const val DEFAULT_ADMIN_CONTACT = "플랫폼 관리자"
    }
}

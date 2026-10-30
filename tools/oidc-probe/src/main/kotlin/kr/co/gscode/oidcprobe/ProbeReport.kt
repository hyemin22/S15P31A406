package kr.co.gscode.oidcprobe

import org.springframework.web.util.HtmlUtils

/** 토큰 전체 대신 필요한 사용자 값과 클레임 이름만 브라우저에 일회성으로 표시합니다. */
data class ProbeReport(
    val html: String,
) {
    companion object {
        private val fields = listOf("tid", "oid", "sub", "name", "email", "preferred_username")

        fun from(claims: Map<String, Any>): ProbeReport {
            val rows =
                fields.joinToString("") { key ->
                    val value = claims[key] as? String
                    val cell = if (value.isNullOrBlank()) "누락 또는 문자열 아님" else escape(value)
                    "<tr><th>$key</th><td>$cell</td></tr>"
                }
            val names = claims.keys.sorted().joinToString(", ") { escape(it) }
            return ProbeReport(
                "<h2>로그인 성공 · ID 토큰 검증 완료</h2>" +
                    "<table><caption>수신한 사용자 정보</caption><tbody>$rows</tbody></table>" +
                    "<p>수신한 전체 클레임 이름: $names</p>" +
                    "<p>필수 정보가 없어도 이 진단에서는 표시합니다. 실제 플랫폼 로그인 조건은 별도로 확인해야 합니다.</p>",
            )
        }

        fun failure(code: String): ProbeReport =
            ProbeReport(
                "<h2>로그인 실패</h2><p>오류 코드: ${escape(code)}</p>" +
                    "<p>Entra 화면에 AADSTS 오류가 있으면 그 코드를 확인하세요. 콜백 직접 접속은 실패합니다.</p>",
            )

        private fun escape(value: String): String = HtmlUtils.htmlEscape(value)
    }
}

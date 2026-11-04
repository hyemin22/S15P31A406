package kr.co.gscode.deployment.securityscan

import kr.co.gscode.deployment.publish.domain.TrivyResult
import org.slf4j.LoggerFactory
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper

/**
 * 확인용 배포 빌드 로그(Jenkins consoleText)에 남은 Trivy 검사 결과 줄을 읽습니다(DEP-17).
 * 앱 Job의 Security Scan 단계(infra/jenkins/ci/security-scan.sh)가 공개 요청의 `trivy_result`와 같은 모양의 JSON을
 * [MARKER] 뒤에 한 줄로 남깁니다(trivy.sh의 trivy_print_result). 여러 줄이면 마지막 줄을 씁니다.
 */
object TrivyResultLog {
    /** infra/jenkins/ci/trivy.sh의 TRIVY_RESULT_MARKER와 같은 값입니다. */
    const val MARKER = "[gscode-trivy-result] "

    private val log = LoggerFactory.getLogger(javaClass)
    private val json: JsonMapper = JsonMapper.builder().findAndAddModules().build()

    /** 로그에서 마지막 결과 줄을 읽습니다. 결과 줄이 없거나(이 기능 전의 빌드, 보안 검사 전에 끝난 빌드) 읽을 수 없으면 null입니다. */
    fun find(text: String): TrivyResult? {
        val line =
            text
                .lineSequence()
                .filter { it.startsWith(MARKER) }
                .lastOrNull() ?: return null
        return try {
            json.readValue(line.removePrefix(MARKER).trim(), TrivyResult::class.java)
        } catch (e: JacksonException) {
            // 로그 앞부분이 잘려 줄 가운데부터 읽었거나 형식이 바뀐 경우입니다. 결과를 찾지 못한 것으로 봅니다.
            log.warn("빌드 로그의 보안 검사 결과 줄을 읽지 못했습니다: {}", e.originalMessage)
            null
        }
    }
}

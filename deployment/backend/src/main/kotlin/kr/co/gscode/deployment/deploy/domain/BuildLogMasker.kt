package kr.co.gscode.deployment.deploy.domain

/**
 * 빌드 로그(DEP-10)에 남은 비밀값을 가립니다. Jenkins는 자격 증명 바인딩(withCredentials)으로 넘긴 값만 `****`로 가리므로,
 * 사용자 코드가 출력했거나 오류 메시지에 섞인 토큰은 그대로 남을 수 있습니다. 화면과 AI 도구로 보내기 전에 흔한 형식을 한 번 더 가립니다.
 * 넓게 가리는 쪽을 택합니다. 잘못 가려도 로그를 읽는 데 지장이 적지만, 놓치면 비밀값이 새기 때문입니다.
 */
object BuildLogMasker {
    const val MASK = "****"

    /** 값 전체를 가리는 형식입니다. */
    private val WHOLE =
        listOf(
            // PEM 개인키
            Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----"),
            // GitLab 토큰(glpat-, gldt-, glrt- 등)
            Regex("\\bgl(?:pat|dt|rt|cbt|ptt|ft|imt|agent|oas|soat|ffct)-[0-9A-Za-z_-]{20,}"),
            // GitHub 토큰
            Regex("\\bgh[pousr]_[0-9A-Za-z]{30,}"),
            // AWS 액세스 키 ID
            Regex("\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b"),
            // JWT
            Regex("\\beyJ[0-9A-Za-z_-]{8,}\\.eyJ[0-9A-Za-z_-]{8,}\\.[0-9A-Za-z_-]{8,}"),
            // Slack 토큰
            Regex("\\bxox[abposr]-[0-9A-Za-z-]{10,}"),
        )

    /** 앞부분(이름)은 남기고 값만 가리는 형식입니다. 첫 번째 묶음이 남길 부분입니다. */
    private val VALUE =
        listOf(
            // Authorization: Bearer <토큰>
            Regex("(?i)(authorization\\s*[:=]\\s*(?:bearer|basic|token)\\s+)[^\\s\"']+"),
            // https://user:password@host
            Regex("(?i)(\\b[a-z][a-z0-9+.-]*://[^/\\s:@]+:)[^/\\s@]+(?=@)"),
            // PASSWORD=..., api_key: ..., client-secret="..."
            Regex(
                "(?i)(\\b[a-z0-9_.-]*(?:password|passwd|secret|token|api[_-]?key|access[_-]?key|private[_-]?key)" +
                    "[a-z0-9_.-]*\"?\\s*[:=]\\s*\"?)(?!\\*{4})[^\\s\"',;]{4,}",
            ),
        )

    fun mask(text: String): String {
        var masked = text
        WHOLE.forEach { masked = it.replace(masked, MASK) }
        VALUE.forEach { pattern -> masked = pattern.replace(masked) { it.groupValues[1] + MASK } }
        return masked
    }
}

package kr.co.gscode.deployment.gitlab

import java.net.URI

/**
 * 사용자가 넣은 저장소 주소를 GitLab 경로(`group/sub-group/project`)로 바꿉니다.
 * `https://{GitLab}/group/project(.git)`, 웹 화면 주소(`.../-/tree/main`), `group/project`를 모두 받습니다.
 * `app.repo_url`에는 Base URL을 뺀 이 경로를 저장합니다.
 */
object GitLabRepoPath {
    private val SEGMENT = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*$")

    /** 형식이 틀리거나 다른 GitLab의 주소면 null입니다. [allowedHost]가 null이면 호스트를 확인하지 않습니다. */
    fun parse(
        input: String,
        allowedHost: String?,
    ): String? {
        val trimmed = input.trim()
        val rawPath =
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                val uri = runCatching { URI.create(trimmed) }.getOrNull() ?: return null
                if (allowedHost != null && !uri.host.equals(allowedHost, ignoreCase = true)) return null
                uri.path.orEmpty()
            } else {
                trimmed
            }
        val path =
            rawPath
                .substringBefore("/-/")
                .trim('/')
                .removeSuffix(".git")
        val segments = path.split('/')
        return path.takeIf { segments.size >= 2 && segments.all { SEGMENT.matches(it) } }
    }
}

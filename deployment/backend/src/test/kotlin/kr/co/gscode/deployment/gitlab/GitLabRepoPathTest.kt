package kr.co.gscode.deployment.gitlab

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GitLabRepoPathTest {
    @ParameterizedTest
    @CsvSource(
        "group/app, group/app",
        "group/sub/app, group/sub/app",
        "https://gitlab.example.com/group/app, group/app",
        "https://gitlab.example.com/group/app.git, group/app",
        "https://gitlab.example.com/group/app/, group/app",
        "https://gitlab.example.com/group/app/-/tree/main, group/app",
        "' /group/app/ ', group/app",
    )
    fun `URL과 경로를 GitLab 경로로 바꾼다`(
        input: String,
        expected: String,
    ) {
        assertEquals(expected, GitLabRepoPath.parse(input, HOST))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "app", // 그룹 없음
            "https://other.example.com/group/app", // 다른 GitLab
            "group/../app", // 상대 경로
            "group/app name", // 공백
            "https://gitlab.example.com/", // 경로 없음
            "",
        ],
    )
    fun `형식이 틀리거나 다른 GitLab의 주소는 null이다`(input: String) {
        assertNull(GitLabRepoPath.parse(input, HOST))
    }

    @ParameterizedTest
    @ValueSource(strings = ["https://other.example.com/group/app"])
    fun `호스트를 정하지 않으면 다른 호스트도 받는다`(input: String) {
        assertEquals("group/app", GitLabRepoPath.parse(input, null))
    }

    private companion object {
        const val HOST = "gitlab.example.com"
    }
}

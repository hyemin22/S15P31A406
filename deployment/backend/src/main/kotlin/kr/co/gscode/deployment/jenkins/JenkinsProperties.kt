package kr.co.gscode.deployment.jenkins

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Jenkins 연동 설정입니다. 값은 환경 변수(`JENKINS_BASE_URL`, `JENKINS_USERNAME`, `JENKINS_API_TOKEN`,
 * `JENKINS_DISPATCH_JOB`, `JENKINS_APP_FOLDER`, `JENKINS_WEBHOOK_TOKEN`)로 넣습니다.
 */
@ConfigurationProperties("gscode.jenkins")
data class JenkinsProperties(
    val baseUrl: String = "",
    /** Jenkins API를 호출하는 계정입니다. Jenkins 설정(infra/jenkins)의 `gscode-platform` 계정을 씁니다. */
    val username: String = "",
    /** [username] 계정으로 Jenkins에서 발급한 API 토큰입니다. 비밀번호는 쓰지 않습니다. */
    val apiToken: String = "",
    /** 배포 플랫폼이 실행하는 입구 Job 이름입니다. 입구 Job이 앱 Job을 만들고 실행합니다. */
    val dispatchJob: String = "gscode-dispatch",
    /** 앱 Job을 담는 폴더 이름입니다. */
    val appFolder: String = "apps",
    /** Jenkins가 웹훅(HOOK-01)을 보낼 때 헤더에 담는 시크릿 토큰입니다. Jenkins의 `PLATFORM_WEBHOOK_TOKEN`과 같은 값입니다. */
    val webhookToken: String = "",
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && username.isNotBlank() && apiToken.isNotBlank()
}

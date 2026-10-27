package kr.co.gscode.deployment.thumbnail

import kr.co.gscode.common.auth.ThumbnailCaptureJwt
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * 썸네일 자동 촬영 설정입니다([ADR 0029](docs/wiki/02-architecture/adr/0029-thumbnail-capture-token-playwright.md)).
 * [key]가 없으면 촬영을 요청하지 않습니다. data class의 toString에 비밀키가 나오지 않도록 일반 클래스로 둡니다.
 */
@ConfigurationProperties("gscode.thumbnails.capture")
class ThumbnailCaptureProperties(
    /** 촬영 토큰의 HS256 비밀키입니다. 인증 서버의 `auth.app-access.service-tokens.thumbnail-capture-key`와 같은 값입니다. */
    val key: String = "",
    /** 배포 플랫폼이 실행하는 Jenkins 촬영 Job(infra/jenkins/jobs/apps.groovy)입니다. */
    val job: String = "gscode-thumbnail",
    /** 웹훅을 받은 뒤 Argo CD 반영을 다시 확인하는 간격입니다. */
    val pollInterval: Duration = Duration.ofSeconds(20),
    /** 이 시간 안에 반영되지 않으면 이번 배포는 찍지 않습니다. 개발 배포 시간 초과(DeployManifestService.SYNC_TIMEOUT)와 같습니다. */
    val timeout: Duration = Duration.ofMinutes(10),
    /** 「자동으로 찍기」(PROJ-15)를 같은 앱에 다시 요청할 수 있을 때까지의 시간입니다. 촬영은 보통 1~2분 걸립니다. */
    val manualCooldown: Duration = Duration.ofMinutes(1),
) {
    init {
        if (key.isNotEmpty()) ThumbnailCaptureJwt.requireValidKey(key)
        require(job.matches(Regex("[A-Za-z0-9._-]+"))) { "촬영 Job 이름이 올바르지 않습니다: $job" }
        require(!pollInterval.isNegative && !pollInterval.isZero && !timeout.isNegative && !manualCooldown.isNegative)
    }

    val isEnabled: Boolean
        get() = key.isNotEmpty()
}

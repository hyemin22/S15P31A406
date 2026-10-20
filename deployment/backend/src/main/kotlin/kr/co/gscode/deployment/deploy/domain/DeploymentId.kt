package kr.co.gscode.deployment.deploy.domain

import kr.co.gscode.deployment.project.domain.App
import java.util.UUID

/**
 * 개발 배포 한 건의 ID입니다(`{프로젝트 ID}-{UUID 32자리}`, 예: `3-5f0c2a7e4b1d4a8e9a570d7f3c2b9e11`).
 * 배포 기록은 DB가 아니라 Jenkins 빌드 기록에 있으므로, ID만으로 어느 앱 Job에서 찾을지 알 수 있게 프로젝트 ID를 앞에 둡니다.
 * Jenkins에는 빌드 파라미터 REQUEST_ID로 넘기고, 웹훅(HOOK-01)의 requestId로 돌려받습니다.
 */
@JvmInline
value class DeploymentId private constructor(
    val value: String,
) {
    val projectId: Long
        get() = value.substringBefore('-').toLong()

    override fun toString(): String = value

    companion object {
        private val FORMAT = Regex("^[1-9][0-9]{0,18}-[0-9a-f]{32}$")

        fun create(projectId: Long): DeploymentId = DeploymentId("$projectId-${UUID.randomUUID().toString().replace("-", "")}")

        /** 형식이 틀리면 null입니다. */
        fun parse(value: String): DeploymentId? =
            value.takeIf { FORMAT.matches(it) && it.substringBefore('-').toLongOrNull() != null }?.let(::DeploymentId)
    }
}

/**
 * 앱 Job 이름(Jenkins apps 폴더 안)입니다. 도메인은 폐기된 앱의 것을 다시 쓸 수 있으므로 프로젝트 ID를 붙여 앱마다 다르게 합니다.
 * 입구 Job(infra/jenkins/pipelines/dispatch.Jenkinsfile)은 영문 소문자, 숫자, 하이픈만 받습니다. 도메인 규칙([kr.co.gscode.deployment.project.domain.ServiceDomainRule])이 이를 지킵니다.
 */
val App.pipelineJobName: String
    get() = "$domain-${checkNotNull(id)}"

package kr.co.gscode.deployment.appenv

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 앱 환경 변수 저장소 설정입니다([ADR 0034](docs/wiki/02-architecture/adr/0034-app-env-parameter-store-external-secrets.md)).
 * 둘 다 비우면 저장소가 꺼져 환경 변수 API가 ERR-ENV-04를 돌려줍니다. 둘 다 넣으면 Parameter Store를 씁니다.
 */
@ConfigurationProperties("gscode.app-env")
data class AppEnvProperties(
    /** 운영: Parameter Store 경로 접두어(예: `/gscode-apps/prod`). 앱 변수는 `<접두어>/<프로젝트 ID>/<이름>`에 둡니다. */
    val ssmPrefix: String = "",
    val region: String = "ap-northeast-2",
    /** 로컬 E2E: 값을 Secret으로 둘 Kubernetes 컨텍스트(예: `docker-desktop`). 운영 클러스터 컨텍스트를 넣지 않습니다. */
    val kubeContext: String = "",
    /** 로컬 E2E: kubectl 실행 파일입니다. */
    val kubectl: String = "kubectl",
) {
    init {
        require(ssmPrefix.isEmpty() || SSM_PREFIX.matches(ssmPrefix)) { "gscode.app-env.ssm-prefix는 /로 시작하고 /로 끝나지 않는 경로여야 합니다." }
    }

    private companion object {
        val SSM_PREFIX = Regex("^(/[A-Za-z0-9_.-]+)+$")
    }
}

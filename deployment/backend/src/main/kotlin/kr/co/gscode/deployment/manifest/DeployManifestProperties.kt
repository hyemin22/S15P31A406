package kr.co.gscode.deployment.manifest

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI

/**
 * 배포 정의 저장소(gscode-deploy-manifests) 설정입니다([ADR 0014](docs/wiki/02-architecture/adr/0014-gitops-deploy-repo-argocd.md)).
 * 값은 환경 변수(`DEPLOY_REPO_URL`, `DEPLOY_REPO_BRANCH`)로 넣습니다. 저장소 주소가 없으면 배포 정의를 커밋하지 않습니다.
 * 커밋은 GitLab 연동 토큰(`GITLAB_TOKEN`)으로 하므로, 그 계정에 이 저장소 쓰기 권한이 있어야 합니다.
 */
@ConfigurationProperties("gscode.deploy-manifests")
data class DeployManifestProperties(
    /** 저장소 Clone 주소입니다(예: `https://lab.ssafy.com/group/gscode-deploy-manifests.git`). */
    val repoUrl: String = "",
    /** 이 환경의 브랜치입니다. 운영은 `master`, 로컬은 `e2e/<사용자>`입니다. */
    val branch: String = "master",
) {
    val isEnabled: Boolean
        get() = repoUrl.isNotBlank() && branch.isNotBlank()

    /** GitLab API에 넣을 저장소 경로(`group/project`)입니다. */
    val projectPath: String
        get() =
            URI
                .create(repoUrl)
                .path
                .trim('/')
                .removeSuffix(".git")
}

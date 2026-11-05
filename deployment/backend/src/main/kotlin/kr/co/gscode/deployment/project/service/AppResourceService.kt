package kr.co.gscode.deployment.project.service

import kr.co.gscode.deployment.appenv.AppEnvStore
import kr.co.gscode.deployment.deploy.domain.pipelineJobName
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.staticfile.StaticFileStore
import org.springframework.stereotype.Service

/**
 * 앱이 클러스터와 S3에 쓰는 실행 자원을 지웁니다. 프로젝트 삭제(PROJ-09)가 쓰고, 운영 관리(ops)의 보관(ARCHIVE)·폐기 절차가
 * 같은 일을 요청할 때(`DELETE /internal/projects/{projectId}/resources`, 호출자 인증이 정해진 뒤 연결)에도 이 서비스를 씁니다.
 *
 * - 배포 정의 저장소에서 앱 디렉터리를 지워 Argo CD가 개발·운영 pod와 주소를 지우게 합니다.
 * - 정적 앱 파일(`<버킷>/<도메인>-<프로젝트 ID>/`)을 모두 지웁니다. 컨테이너 앱도 같은 경로를 확인하므로 앱 타입을 따지지 않습니다.
 * - 앱 환경 변수(Parameter Store의 `<접두어>/<프로젝트 ID>/`)를 모두 지웁니다(ADR 0034). 배포 정의를 먼저 지워 ExternalSecret이 사라진 뒤에 지웁니다.
 * - 이미 없는 자원은 건너뛰므로 같은 앱에 다시 불러도 안전합니다(멱등). 중간에 실패하면 ERR-COMMON-07(502)을 던지고, 다시 부르면 남은 것부터 지웁니다.
 *
 * 앱 데이터(공용 DB 테이블·볼륨), 이미지(ECR), GitLab 저장소, Namespace는 지우지 않습니다. 보관(ARCHIVE)은 이미지로 다시 띄우므로 남겨야 합니다.
 * 이미지 저장소는 프로젝트 삭제·이관과 최종 삭제가 [kr.co.gscode.deployment.appdb.AppPurgeResources]로 따로 지웁니다(S15P31A406-520).
 * 같은 앱을 동시에 지우지 않도록 호출하는 쪽이 앱 행을 잠급니다.
 */
@Service
class AppResourceService(
    private val deployManifestService: DeployManifestService,
    private val staticFileStore: StaticFileStore,
    private val appEnvStore: AppEnvStore,
) {
    fun removeResources(app: App) {
        deployManifestService.removeApp(app)
        staticFileStore.deleteDirectory(app.pipelineJobName)
        appEnvStore.deleteAll(checkNotNull(app.id))
    }
}

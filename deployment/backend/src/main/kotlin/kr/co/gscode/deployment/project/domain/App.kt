package kr.co.gscode.deployment.project.domain

import jakarta.persistence.CascadeType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.OneToMany
import jakarta.persistence.Table
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.member.domain.Member
import kr.co.gscode.deployment.template.domain.Template
import org.hibernate.annotations.Generated
import org.hibernate.annotations.JdbcType
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType
import org.hibernate.generator.EventType
import java.time.OffsetDateTime

/** 앱(프로젝트)입니다. ERD와 테이블 이름은 `app`이고, API에서는 프로젝트라고 부릅니다. */
@Entity
@Table(name = "app")
class App(
    /** 화면에 보이는 이름입니다. 담당 현업자가 바꿀 수 있고(PROJ-05), 배포에는 [domain]을 씁니다. */
    @Column(nullable = false)
    var name: String,
    @Column(nullable = false)
    val domain: String,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val type: AppType,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val category: AppCategory,
    var description: String?,
    /** 담당 현업자. 운영 관리의 담당 변경(OPS-12)이 내부 API로 바꿉니다. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id")
    var owner: Member,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "template_id")
    val template: Template,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "app_id")
    var id: Long? = null

    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    var status: AppStatus = AppStatus.DEVELOPING

    /** 저장소를 연결하기 전에는 비어 있습니다. */
    @Column(name = "repo_url")
    var repoUrl: String? = null

    @Column(name = "deploy_image_name")
    var deployImageName: String? = null

    @Column(name = "develop_image_name")
    var developImageName: String? = null

    @Column(name = "last_accessed_at")
    var lastAccessedAt: OffsetDateTime? = null

    @Column(name = "expires_at")
    var expiresAt: OffsetDateTime? = null

    /** 썸네일 이미지의 객체 키입니다([kr.co.gscode.deployment.thumbnail.ThumbnailKey]). 없으면 화면이 기본 그림을 보여 줍니다. */
    @Column(name = "thumbnail_key")
    var thumbnailKey: String? = null

    /**
     * 최근 확인용(개발) 배포의 상태입니다. 목록 화면이 앱마다 Jenkins를 부르지 않도록 최근 한 건의 요약만 DB에 둡니다([ADR 0031](docs/wiki/02-architecture/adr/0031-dev-deploy-status-summary-in-db.md)).
     * 배포 요청(DEP-01)이 [startDevelopDeploy]로 정하고, Jenkins 웹훅(HOOK-01)·Argo CD 웹훅(HOOK-04)·배포 취소(DEP-16)가 [advanceDevelopDeploy]로 바꿉니다.
     * 반영 판정이 실패로 끝낸 배포가 나중에 반영되면 Argo CD 웹훅이 [correctFailedDevelopDeploy]로 바로잡습니다.
     */
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(name = "develop_deploy_status")
    var developDeployStatus: DevelopDeployStatus? = null
        protected set

    /** 최근 확인용 배포의 배포 ID([kr.co.gscode.deployment.deploy.domain.DeploymentId])입니다. 요청한 적이 없으면 null입니다. */
    @Column(name = "develop_deployment_id")
    var developDeploymentId: String? = null
        protected set

    /**
     * 최근 확인용 배포의 테스트 DB 단계입니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 6절, DB 변경 0012).
     * 앱 DB를 쓰는 배포만 있고, 실패했으면 실패한 단계에 머뭅니다. 새 배포를 요청하면 지웁니다.
     */
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(name = "develop_deploy_db_step")
    var developDeployDbStep: DevelopDeployDbStep? = null
        protected set

    /** 최근 확인용 배포를 플랫폼 쪽에서 실패로 끝낸 사유입니다(테스트 DB 단계 실패, 마이그레이션 로그 끝부분, 비밀값 가림). */
    @Column(name = "develop_deploy_error")
    var developDeployError: String? = null
        protected set

    /**
     * 확인용 주소에서 마지막으로 정상 기동한(Argo CD 반영이 성공한) release의 배포 ID입니다(DB 변경 0014, S15P31A406-398).
     * 운영 관리 재시작은 이 release로 띄웁니다. 새 배포를 요청해도 지우지 않습니다. 기록한 적이 없으면 null입니다.
     */
    @Column(name = "develop_healthy_deployment_id")
    var developHealthyDeploymentId: String? = null
        protected set

    /** DB 기본값으로 정해지고, 저장한 뒤 다시 읽어 옵니다. */
    @Generated(event = [EventType.INSERT])
    @Column(name = "created_at", insertable = false, updatable = false)
    var createdAt: OffsetDateTime? = null

    /** DB 기본값과 수정 트리거로 정해집니다. */
    @Generated(event = [EventType.INSERT, EventType.UPDATE])
    @Column(name = "updated_at", insertable = false, updatable = false)
    var updatedAt: OffsetDateTime? = null

    @OneToMany(mappedBy = "app", cascade = [CascadeType.ALL], orphanRemoval = true)
    val dataSources: MutableList<AppDataSource> = mutableListOf()

    /** 폐기된 앱은 목록·상세·배포 요청·웹훅 어디에서도 다루지 않습니다. */
    val isDisposed: Boolean
        get() = status == AppStatus.DISPOSED

    /** 프로젝트 삭제(PROJ-09)로 폐기합니다. 실행 자원은 호출하는 쪽이 먼저 지웁니다. 이름·도메인은 다른 앱이 다시 쓸 수 있습니다. */
    fun dispose() {
        status = AppStatus.DISPOSED
    }

    /** 확인용 배포를 요청하면 그 배포를 최근 배포로 두고 빌드 중으로 기록합니다. 앞선 배포의 결과는 더 이상 이 앱의 상태를 바꾸지 않습니다. */
    fun startDevelopDeploy(deploymentId: String) {
        developDeploymentId = deploymentId
        developDeployStatus = DevelopDeployStatus.BUILDING
        developDeployDbStep = null
        developDeployError = null
    }

    /** 최근 확인용 배포가 [deploymentId]이고 진행 중이면 테스트 DB 단계를 [step]으로 바꿉니다. 끝난 뒤 정리(성공·실패 처리)에서는 [force]로 바꿉니다. */
    fun moveDevelopDeployDbStep(
        deploymentId: String,
        step: DevelopDeployDbStep,
        force: Boolean = false,
    ): Boolean {
        if (developDeploymentId != deploymentId) return false
        if (!force && developDeployStatus?.inProgress != true) return false
        developDeployDbStep = step
        return true
    }

    /** 최근 확인용 배포가 [deploymentId]이고 진행 중이면 [error] 사유로 실패로 끝냅니다. */
    fun failDevelopDeploy(
        deploymentId: String,
        error: String,
    ): Boolean {
        if (!advanceDevelopDeploy(deploymentId, DevelopDeployStatus.FAILED)) return false
        developDeployError = error
        return true
    }

    /** 이미 실패로 끝난 최근 확인용 배포에 사유를 남깁니다(반영 판정이 실패로 끝낸 뒤 마이그레이션 로그를 읽은 때). */
    fun recordDevelopDeployError(
        deploymentId: String,
        error: String,
    ): Boolean {
        if (developDeploymentId != deploymentId || developDeployStatus != DevelopDeployStatus.FAILED) return false
        developDeployError = error
        return true
    }

    /**
     * 최근 확인용 배포가 [deploymentId]이고 아직 진행 중이면 상태를 [next]로 바꾸고 true를 돌려줍니다.
     * 앞선 배포의 알림, 이미 끝난 배포에 늦게 온 알림, 거꾸로 가는 변경(반영 중 → 빌드 중)은 무시하므로 알림이 겹치거나 순서가 바뀌어도 결과가 같습니다.
     */
    fun advanceDevelopDeploy(
        deploymentId: String,
        next: DevelopDeployStatus,
    ): Boolean {
        val current = developDeployStatus
        if (developDeploymentId != deploymentId || current == null || !current.inProgress) return false
        if (next == current || (current == DevelopDeployStatus.DEPLOYING && next == DevelopDeployStatus.BUILDING)) return false
        developDeployStatus = next
        return true
    }

    /**
     * 실패로 끝난 최근 확인용 배포가 [deploymentId]이면 성공으로 바로잡고 true를 돌려줍니다. 반영 판정이 일시적인 상태로 실패를 확정했는데
     * 나중에 반영된 것이 확인됐을 때만 부릅니다(S15P31A406-372). 다른 상태나 앞선 배포는 바꾸지 않습니다.
     */
    fun correctFailedDevelopDeploy(deploymentId: String): Boolean {
        if (developDeploymentId != deploymentId || developDeployStatus != DevelopDeployStatus.FAILED) return false
        developDeployStatus = DevelopDeployStatus.SUCCEEDED
        return true
    }

    /** 확인용 배포 [deploymentId]의 release가 확인용 주소에서 정상으로 떴다고 기록합니다. 재시작이 이 release로 띄웁니다. */
    fun recordHealthyDevelopRelease(deploymentId: String) {
        developHealthyDeploymentId = deploymentId
    }

    /**
     * 중지된(`STOPPED`) 앱에 확인용 배포를 요청하면 앱을 쓴 것으로 보아 마지막 사용 일시를 [now]로 남깁니다(S15P31A406-399).
     * 운영 관리는 중단 앱의 삭제 예정일을 중단일과 마지막 사용일 중 늦은 날 + 90일로 잡으므로(공유 DB 함수 `ops_app_lifecycle`), 고치는 동안 삭제되지 않습니다.
     * 다른 상태의 앱이나 더 늦은 기록은 바꾸지 않습니다.
     */
    fun markUsedWhileStopped(now: OffsetDateTime) {
        if (status != AppStatus.STOPPED) return
        if (lastAccessedAt?.isAfter(now) == true) return
        lastAccessedAt = now
    }

    /** 등록할 때 고른 데이터 소스입니다. 운영 데이터 권한은 공개 배포 승인 때 따로 부여합니다. */
    fun addDataSource(dataSource: DataSource) {
        dataSources.add(AppDataSource(this, dataSource))
    }

    /**
     * 공개 배포가 승인되면 심사한 개발 pod를 운영 pod로 승격합니다. 다시 빌드하거나 배포하지 않으므로 승인과 함께 운영 중이 되고,
     * 인증 서버는 운영 중인 앱을 로그인한 사내 사용자 모두에게 엽니다.
     *
     * 앱의 데이터 소스는 승인된 요청의 데이터 소스([approvedDataSources])와 같게 맞춥니다. 요청에서 빠진 데이터 소스는 앱에서 지우고,
     * 새로 승인된 데이터 소스는 [grantedAt]에 권한을 받은 것으로 기록합니다. 이미 권한을 받은 데이터 소스는 처음 받은 일시를 그대로 둡니다.
     * 중지 때 회수한(`granted_at`을 비운) 권한도 이때 다시 받습니다.
     *
     * 중지된(`STOPPED`) 앱은 승인과 함께 새 버전으로 다시 운영합니다(S15P31A406-399). 운영 관리 재시작(9.3.10)과 같이 사용 기한을
     * 지금부터 [RESTART_EXPIRES_AFTER_DAYS]일로 새로 잡아, 중지 전의 미접속 알림으로 바로 다시 중단 대상이 되지 않게 합니다.
     */
    fun publish(
        imageName: String,
        approvedDataSources: Collection<DataSource>,
        grantedAt: OffsetDateTime,
    ) {
        if (status == AppStatus.STOPPED) expiresAt = grantedAt.plusDays(RESTART_EXPIRES_AFTER_DAYS)
        status = AppStatus.OPERATING
        deployImageName = imageName

        val approvedIds = approvedDataSources.map { it.id }.toSet()
        dataSources.removeIf { it.dataSource.id !in approvedIds }
        dataSources.forEach { if (it.grantedAt == null) it.grantedAt = grantedAt }
        val currentIds = dataSources.map { it.dataSource.id }.toSet()
        approvedDataSources
            .filterNot { it.id in currentIds }
            .forEach { dataSources.add(AppDataSource(this, it).apply { this.grantedAt = grantedAt }) }
    }

    /**
     * 롤백(DEP-13)으로 공개 주소를 이전에 승인된 버전([imageName])으로 되돌렸습니다. 공개 이미지만 바꾸고, 데이터 소스 권한과 공개 범위는
     * 가장 최근 승인 그대로 둡니다. 운영 중인 앱만 되돌리므로 상태도 그대로입니다.
     */
    fun rollBackTo(imageName: String) {
        check(status == AppStatus.OPERATING) { "운영 중인 앱만 되돌릴 수 있습니다. status=$status" }
        deployImageName = imageName
    }

    private companion object {
        /** 중지된 앱을 다시 운영할 때의 사용 기한(운영 관리 기능 명세서 9.3.10, 지금 + 30일) */
        const val RESTART_EXPIRES_AFTER_DAYS = 30L
    }
}

/** 배포 방식과 앱 데이터 저장 방법입니다. 뜻은 docs/wiki/02-architecture/erd.md의 「앱 타입」을 봅니다. */
enum class AppType { STATIC_WEBSITE, FE_ONLY, FE_BE, FE_BE_DB }

enum class AppCategory { DASHBOARD, ETC }

/**
 * 최근 확인용(개발) 배포의 상태입니다. 빌드 중 → (빌드 실패) 실패 / (빌드 성공, 배포 정의 커밋) 반영 중 → (Argo CD 반영) 성공·실패로 갑니다.
 * 빌드 중에 취소하면 취소입니다. 이름은 DEP-06의 배포 상태와 맞춥니다.
 */
enum class DevelopDeployStatus {
    BUILDING,
    DEPLOYING,
    SUCCEEDED,
    FAILED,
    CANCELED,
    ;

    /** 아직 끝나지 않은 상태입니다. 화면은 이 동안만 다시 읽습니다. */
    val inProgress: Boolean
        get() = this == BUILDING || this == DEPLOYING
}

/**
 * 확인용 배포의 테스트 DB 단계입니다(ADR 0035 3·6절). 플랫폼 DB의 `dev_deploy_db_step`과 같습니다.
 * 앱 준비 → 테스트 DB 만들기·복제 → release 커밋·마이그레이션 → 새 pod 기동·테스트 DB 교체 순서로 갑니다.
 */
enum class DevelopDeployDbStep {
    /** `app.yaml`의 `appDatabase: true` 커밋, 라우팅 Application 대기, DB 역할·Pod Identity 연결(로컬 Secret). */
    PREPARE_APP,

    /** 테스트 DB 예약(2차 용량 확인)·만들기·공개 DB 복제. */
    CREATE_DATABASE,

    /** release 커밋과 PreSync 마이그레이션 Job. */
    MIGRATE,

    /** 마이그레이션이 끝났습니다. 새 확인용 pod가 뜨면 새 테스트 DB를 쓰는 것으로 바꾸고(activate) 이전 테스트 DB를 지웁니다. 성공하면 이 단계에 머뭅니다. */
    ACTIVATE,
}

/** 앱의 생애 단계입니다. 폐기(DISPOSED)된 앱은 이름·도메인 중복 검사와 1인당 개수에서 빠집니다. */
enum class AppStatus { DEVELOPING, OPERATING, STOPPED, ARCHIVED, DISPOSED }

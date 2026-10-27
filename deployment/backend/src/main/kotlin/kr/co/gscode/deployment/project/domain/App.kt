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
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id")
    val owner: Member,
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
     */
    fun publish(
        imageName: String,
        approvedDataSources: Collection<DataSource>,
        grantedAt: OffsetDateTime,
    ) {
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
}

/** 배포 방식과 앱 데이터 저장 방법입니다. 뜻은 docs/wiki/02-architecture/erd.md의 「앱 타입」을 봅니다. */
enum class AppType { STATIC_WEBSITE, FE_ONLY, FE_BE, FE_BE_DB }

enum class AppCategory { DASHBOARD, ETC }

/** 앱의 생애 단계입니다. 폐기(DISPOSED)된 앱은 이름·도메인 중복 검사와 1인당 개수에서 빠집니다. */
enum class AppStatus { DEVELOPING, OPERATING, STOPPED, ARCHIVED, DISPOSED }

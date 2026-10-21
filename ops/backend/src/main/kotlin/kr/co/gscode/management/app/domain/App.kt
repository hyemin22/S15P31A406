package kr.co.gscode.management.app.domain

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
import jakarta.persistence.Table
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.template.domain.Template
import org.hibernate.annotations.Generated
import org.hibernate.annotations.JdbcType
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType
import org.hibernate.generator.EventType
import java.time.OffsetDateTime

/**
 * 앱입니다. 운영 관리의 관리 단위이며, API에서는 `projectId`(= `app_id`)로 가리킵니다.
 * 운영 관리가 직접 바꾸는 열은 `status`(정리 단계), `lastAccessedAt`, `expiresAt`이고, 나머지는 배포 플랫폼이 관리합니다.
 */
@Entity
@Table(name = "app")
class App(
    @Column(nullable = false)
    val name: String,
    /** 배포 도메인입니다. 주소는 DEV `{domain}.dev.gscode.co.kr`, PROD `{domain}.gscode.co.kr`입니다. */
    @Column(nullable = false)
    val domain: String,
    /** 실행 형태입니다. 헬스체크·지표·백업·중지 방식을 고를 때 씁니다. */
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val type: AppType,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val category: AppCategory,
    /** 담당 현업자입니다. 바꿀 때는 배포 플랫폼 API(PROJ-06)를 부릅니다. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id")
    val owner: Member,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "template_id")
    val template: Template,
    val description: String? = null,
    /** 저장소 위치(`조직명/프로젝트명`)입니다. 저장소를 연결하기 전에는 비어 있습니다. */
    @Column(name = "repo_url")
    val repoUrl: String? = null,
    /** 운영 배포 산출물입니다. 있으면 운영(PROD) 환경이 있습니다. 공개 배포를 승인하면 배포 플랫폼이 바꿉니다. */
    @Column(name = "deploy_image_name")
    val deployImageName: String? = null,
    /** 개발 배포 산출물입니다. 있으면 개발(DEV) 환경이 있습니다. */
    @Column(name = "develop_image_name")
    val developImageName: String? = null,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "app_id")
    var id: Long? = null
        protected set

    /** 정리 단계(중지·보관·폐기, 재시작·복구)는 운영 관리가, 공개 승인(`OPERATING`)은 배포 플랫폼이 바꿉니다. 양쪽 모두 앱 행을 잠그고 바꿉니다. */
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    var status: AppStatus = AppStatus.DEVELOPING
        protected set

    @Column(name = "last_accessed_at")
    var lastAccessedAt: OffsetDateTime? = null
        protected set

    /** 사용 기간 만료일입니다. 연장하면 갱신됩니다. */
    @Column(name = "expires_at")
    var expiresAt: OffsetDateTime? = null
        protected set

    /** DB 기본값으로 정해지고, 저장한 뒤 다시 읽어 옵니다. */
    @Generated(event = [EventType.INSERT])
    @Column(name = "created_at", insertable = false, updatable = false)
    var createdAt: OffsetDateTime? = null
        protected set

    /** DB 기본값과 수정 트리거로 정해집니다. 단계 진입 시각으로 쓰지 않습니다(기능 명세서 0.3). */
    @Generated(event = [EventType.INSERT, EventType.UPDATE])
    @Column(name = "updated_at", insertable = false, updatable = false)
    var updatedAt: OffsetDateTime? = null
        protected set
}

/** 앱 타입(실행 형태)입니다. DB 타입 `app_type`과 값이 같아야 합니다. */
enum class AppType { STATIC_WEBSITE, FE_ONLY, FE_BE, FE_BE_DB }

/** 앱 분류입니다. DB 타입 `app_category`와 값이 같아야 합니다. */
enum class AppCategory { DASHBOARD, ETC }

/** 앱의 생애 단계입니다. DB 타입 `app_status`와 값이 같아야 합니다. 비활성·심사 중·진행 중 작업은 저장하지 않고 계산합니다. */
enum class AppStatus { DEVELOPING, OPERATING, STOPPED, ARCHIVED, DISPOSED }

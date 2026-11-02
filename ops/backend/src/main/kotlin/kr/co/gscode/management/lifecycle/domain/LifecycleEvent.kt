package kr.co.gscode.management.lifecycle.domain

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
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.member.domain.Member
import org.hibernate.annotations.Generated
import org.hibernate.annotations.Immutable
import org.hibernate.annotations.JdbcType
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType
import org.hibernate.generator.EventType
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * 앱 정리 단계 이벤트입니다. 단계 진입 시각·수행자·진행 중 작업·처리 이력의 기준입니다(기능 명세서 0.3).
 * 행은 추가만 하고 수정·삭제하지 않으므로 `@Immutable`로 둡니다.
 */
@Entity
@Immutable
@Table(name = "lifecycle_event")
class LifecycleEvent(
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "app_id")
    val app: App,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(name = "event_type", nullable = false)
    val type: LifecycleEventType,
    /** 수행자입니다. 시스템(배치)이 기록하면 비어 있습니다. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "actor_id")
    val actor: Member? = null,
    /** 사유·실패 단계·이전/새 담당자 등 사람이 읽는 설명입니다. */
    val detail: String? = null,
    /** 폐기 직전에 만든 백업의 S3 키입니다. `DISPOSED`와 백업 뒤 실패한 `DISPOSE_FAILED`에 있습니다(지난 기록은 `STOPPED`). */
    @Column(name = "backup_key")
    val backupKey: String? = null,
    /** 응답 기한(KST 날짜)입니다. `OWNER_NOTIFIED`에만 있습니다. */
    @Column(name = "respond_until")
    val respondUntil: LocalDate? = null,
    /** 실패 단계(API 명세서 `failedStep` 값)입니다. `*_FAILED`에만 있고, 원인 설명은 [detail]에 둡니다. */
    @Column(name = "failed_step")
    val failedStep: String? = null,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "lifecycle_event_id")
    var id: Long? = null
        protected set

    /** 기록 일시입니다. 단계 진입 시각(중지 `S`·폐기 `P`)으로 씁니다. DB 기본값으로 정해집니다. */
    @Generated(event = [EventType.INSERT])
    @Column(name = "created_at", insertable = false, updatable = false)
    var createdAt: OffsetDateTime? = null
        protected set
}

/** 정리 단계 이벤트 종류입니다. DB 타입 `lifecycle_event_type`과 값이 같아야 합니다. `*_STARTED` 뒤에 결과가 없으면 진행 중입니다. */
enum class LifecycleEventType {
    OWNER_NOTIFIED,
    ADMIN_NOTIFIED,
    EXTENDED,
    OWNER_CHANGED,
    STOP_STARTED,
    STOPPED,
    STOP_FAILED,
    RESTART_STARTED,
    RESTARTED,
    RESTART_FAILED,
    ARCHIVE_STARTED,
    ARCHIVED,
    ARCHIVE_FAILED,
    RESTORE_STARTED,
    RESTORED,
    RESTORE_FAILED,
    DISPOSE_STARTED,
    DISPOSED,
    DISPOSE_FAILED,

    /** 폐기 예고(9.3.8). 이번 중지 뒤에 한 번만 보낸다(ADR 0033). */
    DISPOSE_NOTIFIED,

    /** 최종 정리(9.3.14). 비활성 앱의 백업 삭제일에 실행 자원을 지웠다. 이 뒤로는 복구할 수 없다. */
    PURGED,

    /** 정상 복구를 커밋한 뒤 중단 백업을 삭제했다. */
    BACKUP_DELETED,

    /** DB 복원 뒤 최초 실행 재개 시각. 기동 유예는 이 기록부터 센다. */
    EXECUTION_RESUMED,

    /**
     * 중단 작업이 실행 정지를 요청하기 직전에 남기는 표식. 리더가 바뀌어 절차를 처음부터 다시 실행할 때,
     * 이 표식이 있으면 대상 재확인·심사 취소·사전 점검을 건너뛰어 이미 멈추거나 지운 앱을 실패로 닫지 않는다.
     */
    EXECUTION_STOPPED,
}

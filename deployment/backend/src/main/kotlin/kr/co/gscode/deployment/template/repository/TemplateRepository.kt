package kr.co.gscode.deployment.template.repository

import kr.co.gscode.deployment.template.domain.Template
import kr.co.gscode.deployment.template.domain.TemplateStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface TemplateRepository : JpaRepository<Template, Long> {
    fun findAllByStatusOrderByIdAsc(status: TemplateStatus): List<Template>

    /** 관리자 목록(TMPL-04)입니다. 지원이 끝난 템플릿도 넣어 등록한 순서로 읽습니다. 템플릿은 몇 개뿐이라 페이징하지 않습니다. */
    fun findAllByOrderByIdAsc(): List<Template>

    fun countByStatus(status: TemplateStatus): Long

    /** 템플릿마다 쓰는 앱 수입니다. 폐기된 앱은 세지 않고, 쓰는 앱이 없는 템플릿은 결과에 없습니다. */
    @Query(
        value = "SELECT template_id AS templateId, count(*) AS appCount FROM app WHERE status <> 'DISPOSED' GROUP BY template_id",
        nativeQuery = true,
    )
    fun countAppsByTemplate(): List<TemplateAppCount>

    /**
     * 상태 변경을 하나씩 처리하도록 트랜잭션 advisory lock을 겁니다. 두 관리자가 남은 지원 중 템플릿 둘을 동시에 지원 종료해도
     * 뒤의 요청은 앞의 요청이 끝난 뒤에 지원 중 템플릿 수를 셉니다.
     */
    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(3581358)", nativeQuery = true)
    fun lockForStatusChange(): Int
}

interface TemplateAppCount {
    val templateId: Long
    val appCount: Long
}

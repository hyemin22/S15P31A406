package kr.co.gscode.deployment.datasource.repository

import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.datasource.domain.DataSourceTarget
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface DataSourceRepository : JpaRepository<DataSource, Long> {
    /** 선택 목록 순서(종류, 표시명)로 모두 읽습니다. 데이터 소스는 관리자가 등록하는 몇십 개 수준이라 페이징하지 않습니다. */
    @Query("SELECT d FROM DataSource d ORDER BY d.target, d.displayName, d.id")
    fun findAllForList(): List<DataSource>

    /** 같은 종류에 같은 테이블명·버킷이 있는지 봅니다. 대소문자는 구분하지 않습니다. */
    fun existsByTargetAndKeyIgnoreCase(
        target: DataSourceTarget,
        key: String,
    ): Boolean

    /** 수정할 때 쓰는 중복 확인입니다. 자기 자신은 뺍니다. */
    fun existsByTargetAndKeyIgnoreCaseAndIdNot(
        target: DataSourceTarget,
        key: String,
        id: Long,
    ): Boolean

    /** 테이블명·버킷이 없는 데이터 소스가 있는지 봅니다. 수정할 때는 자기 자신을 뺍니다. */
    fun existsByTargetAndKeyIsNull(target: DataSourceTarget): Boolean

    fun existsByTargetAndKeyIsNullAndIdNot(
        target: DataSourceTarget,
        id: Long,
    ): Boolean

    /** 앱이나 공개 요청(끝난 요청 포함)이 이 데이터 소스를 쓰고 있는지 봅니다. 쓰고 있으면 외래 키 때문에 지울 수도 없습니다. */
    @Query(
        value = """
        SELECT EXISTS (SELECT 1 FROM app_data_source WHERE data_source_id = :id)
            OR EXISTS (SELECT 1 FROM publish_request_data_source WHERE data_source_id = :id)
        """,
        nativeQuery = true,
    )
    fun isInUse(id: Long): Boolean

    /**
     * 등록·수정을 하나씩 처리하도록 트랜잭션 advisory lock을 겁니다. 중복 확인을 DB 제약 없이 하므로,
     * 두 관리자가 같은 테이블명(또는 테이블명 없는 앱 전용 테이블)을 동시에 등록해도 뒤의 요청은 앞의 요청이 끝난 뒤에 중복을 확인합니다.
     */
    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(1490149)", nativeQuery = true)
    fun lockForKeyCheck(): Int
}

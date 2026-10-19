package kr.co.gscode.deployment.datasource.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcType
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType

/** 데이터 소스입니다. 관리자가 등록하며, 프로젝트 등록은 읽기만 합니다. */
@Entity
@Table(name = "data_source")
class DataSource(
    @Id
    @Column(name = "data_source_id")
    val id: Long,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val target: DataSourceTarget,
    @Column(name = "display_name", nullable = false)
    val displayName: String,
)

enum class DataSourceTarget { ATHENA_TABLE, SHARED_RDBMS, OBJECT_STORAGE }

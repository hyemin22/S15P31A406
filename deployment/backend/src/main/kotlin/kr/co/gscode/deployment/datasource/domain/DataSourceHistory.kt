package kr.co.gscode.deployment.datasource.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.ColumnTransformer
import org.hibernate.annotations.Immutable
import org.hibernate.annotations.JdbcType
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType
import org.hibernate.type.SqlTypes

/**
 * 데이터 소스 변경 이력(감사 로그)입니다. 관리자가 등록·수정·삭제할 때마다 한 행을 추가하고 고치거나 지우지 않습니다.
 * 변경한 뒤의 값(삭제는 삭제 직전 값)을 그대로 남기므로, 앞뒤 행을 비교하면 무엇이 바뀌었는지 알 수 있습니다.
 * 데이터 소스를 삭제해도 이력은 남아야 하므로 `data_source_id`에는 외래 키를 두지 않습니다.
 */
@Entity
@Immutable
@Table(name = "data_source_history")
class DataSourceHistory(
    @Column(name = "data_source_id", nullable = false)
    val dataSourceId: Long,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val action: DataSourceAction,
    /** 변경한 관리자의 회원 ID입니다. */
    @Column(name = "actor_id", nullable = false)
    val actorId: Long,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val target: DataSourceTarget,
    @Column(name = "key")
    val key: String?,
    @JdbcTypeCode(SqlTypes.ARRAY)
    @ColumnTransformer(read = "permission::text[]", write = "?::data_source_permission[]")
    @Column(name = "permission", nullable = false)
    val permissionNames: Array<String>,
    @Column(name = "display_name", nullable = false)
    val displayName: String,
    val description: String?,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "data_source_history_id")
    var id: Long? = null

    companion object {
        fun of(
            action: DataSourceAction,
            actorId: Long,
            dataSource: DataSource,
        ) = DataSourceHistory(
            dataSourceId = checkNotNull(dataSource.id),
            action = action,
            actorId = actorId,
            target = dataSource.target,
            key = dataSource.key,
            permissionNames = dataSource.permissions.map { it.name }.toTypedArray(),
            displayName = dataSource.displayName,
            description = dataSource.description,
        )
    }
}

enum class DataSourceAction { CREATED, UPDATED, DELETED }

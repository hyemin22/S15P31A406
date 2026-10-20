package kr.co.gscode.management.datasource.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.ColumnTransformer
import org.hibernate.annotations.JdbcType
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType
import org.hibernate.type.SqlTypes

/** 데이터 소스입니다. 관리자가 등록하며, 운영 관리는 앱 중지·재시작 때 권한 회수·재부여 대상을 찾는 데 씁니다. */
@Entity
@Table(name = "data_source")
class DataSource(
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    val target: DataSourceTarget,
    /**
     * 세부 권한입니다. DB에서는 `data_source_permission` 배열이고 1개 이상이어야 합니다.
     * Hibernate는 ENUM 배열을 문자열 배열로 보내므로, 저장할 때 DB 타입으로 형 변환합니다.
     */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.ARRAY)
    @ColumnTransformer(write = "?::data_source_permission[]")
    @Column(name = "permission", nullable = false)
    val permissions: List<DataSourcePermission>,
    @Column(name = "display_name", nullable = false)
    val displayName: String,
    /** 테이블명 또는 버킷입니다. */
    val key: String? = null,
    val description: String? = null,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "data_source_id")
    var id: Long? = null
        protected set
}

/** 데이터 소스의 저장소 종류입니다. DB 타입 `data_source_target`과 값이 같아야 합니다. */
enum class DataSourceTarget { ATHENA_TABLE, SHARED_RDBMS, OBJECT_STORAGE }

/** 데이터 소스의 세부 권한입니다. DB 타입 `data_source_permission`과 값이 같아야 합니다. */
enum class DataSourcePermission { CREATE, READ, UPDATE, DELETE, PRIVATE_APP_TABLE }

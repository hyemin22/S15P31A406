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
import org.hibernate.annotations.JdbcType
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.dialect.type.PostgreSQLEnumJdbcType
import org.hibernate.type.SqlTypes

/**
 * 데이터 소스입니다. 관리자가 등록·수정·삭제하고, 프로젝트 등록과 공개 요청은 이 목록에서 고르기만 합니다.
 * `key`의 필수 여부([isKeyRequired])와 같은 종류 안의 중복은 DB 제약이 없어서 등록·수정 과정에서 확인합니다.
 */
@Entity
@Table(name = "data_source")
class DataSource(
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(nullable = false)
    var target: DataSourceTarget,
    /**
     * 테이블명(Athena·공용 PostgreSQL) 또는 버킷·경로(오브젝트 스토리지, [ObjectStorageLocation])입니다.
     * 앱 전용 DB만 주는 공용 PostgreSQL은 비어 있을 수 있습니다.
     */
    @Column(name = "key")
    var key: String?,
    permissions: Collection<DataSourcePermission>,
    @Column(name = "display_name", nullable = false)
    var displayName: String,
    var description: String?,
    /** 데이터 모양 원문(JSON Schema·XSD·Avro 등)입니다. [dataSchemaFormat]과 함께 있거나 함께 없습니다(`ck_data_source_data_schema`). */
    @Column(name = "data_schema")
    var dataSchema: String? = null,
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType::class)
    @Column(name = "data_schema_format")
    var dataSchemaFormat: DataSchemaFormat? = null,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "data_source_id")
    var id: Long? = null

    /**
     * 세부 권한입니다. 컬럼은 PostgreSQL 열거형 배열(`data_source_permission[]`)이라 문자열 배열로 읽고 쓸 때 형을 바꿉니다.
     * 하나 이상이어야 합니다(`ck_data_source_permission`).
     */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @ColumnTransformer(read = "permission::text[]", write = "?::data_source_permission[]")
    @Column(name = "permission", nullable = false)
    private var permissionNames: Array<String> = toNames(permissions)

    /** 열거형 선언 순서로 정렬해 돌려줍니다. */
    var permissions: List<DataSourcePermission>
        get() = permissionNames.map(DataSourcePermission::valueOf).sorted()
        set(value) {
            permissionNames = toNames(value)
        }

    /** 관리자가 고친 값으로 바꿉니다. 값 검증과 중복 확인은 호출하는 쪽에서 먼저 합니다. */
    fun update(
        target: DataSourceTarget,
        key: String?,
        permissions: Collection<DataSourcePermission>,
        displayName: String,
        description: String?,
        dataSchema: String?,
        dataSchemaFormat: DataSchemaFormat?,
    ) {
        this.target = target
        this.key = key
        this.permissions = permissions.toList()
        this.displayName = displayName
        this.description = description
        this.dataSchema = dataSchema
        this.dataSchemaFormat = dataSchemaFormat
    }

    /** 오브젝트 스토리지면 `key`를 버킷과 경로로 나눈 값이고, 다른 종류나 `key`가 없으면 null입니다. */
    val objectStorageLocation: ObjectStorageLocation?
        get() = key?.takeIf { target == DataSourceTarget.OBJECT_STORAGE }?.let(ObjectStorageLocation::of)

    companion object {
        /**
         * 테이블명·버킷이 있어야 하는지 봅니다. 공용 PostgreSQL에서 앱 전용 DB 권한만 주면 DB는 플랫폼이 앱마다 만들므로
         * 등록할 때는 테이블명이 없습니다. 기존 테이블을 다루는 권한(생성·읽기·수정·삭제)이 섞이거나 다른 종류면 반드시 있어야 합니다.
         */
        fun isKeyRequired(
            target: DataSourceTarget,
            permissions: Collection<DataSourcePermission>,
        ): Boolean = target != DataSourceTarget.SHARED_RDBMS || permissions.toSet() != setOf(DataSourcePermission.PRIVATE_APP_TABLE)

        private fun toNames(permissions: Collection<DataSourcePermission>): Array<String> {
            require(permissions.isNotEmpty()) { "세부 권한은 하나 이상이어야 합니다." }
            return permissions.toSortedSet().map { it.name }.toTypedArray()
        }
    }
}

enum class DataSourceTarget { ATHENA_TABLE, SHARED_RDBMS, OBJECT_STORAGE }

/** 데이터 소스의 세부 권한입니다. `PRIVATE_APP_TABLE`은 플랫폼 PostgreSQL에 앱 전용 DB를 받는 권한입니다(화면 이름 「앱 전용 DB」, ADR 0035). */
enum class DataSourcePermission { CREATE, READ, UPDATE, DELETE, PRIVATE_APP_TABLE }

package kr.co.gscode.management.lifecycle.backup

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

/**
 * 백업 대상은 앱에 연결된 공용 DB의 PRIVATE_APP_TABLE 중 테이블명(key)이 있는 것만이다. 테이블명이 없으면 백업·삭제할 테이블을 알 수 없어
 * 대상에서 뺀다(`ops_app_lifecycle`의 백업 대상과 같은 기준). 권한 회수 후 재실행도 가능하도록 granted_at은 보지 않는다.
 */
@Repository
class SharedBackupTables(
    private val jdbcClient: JdbcClient,
) {
    /** 다른 앱에 등록된 공용 데이터는 권한 회수 여부와 무관하게 삭제할 수 없다. public 생략 표기도 함께 검사한다. */
    fun requireExclusive(
        appId: Long,
        tables: List<BackupTable>,
    ) {
        if (tables.isEmpty()) return
        val keys =
            tables
                .flatMap { table ->
                    listOfNotNull("${table.schema}.${table.name}", table.name.takeIf { table.schema == "public" })
                }.distinct()
        val shared =
            jdbcClient
                .sql(
                    """
                    SELECT EXISTS (
                      SELECT 1 FROM app_data_source ads
                      JOIN data_source ds ON ds.data_source_id = ads.data_source_id
                      WHERE ads.app_id <> :appId AND ds.target = 'SHARED_RDBMS' AND ds.key IN (:keys)
                    )
                    """.trimIndent(),
                ).param("appId", appId)
                .param("keys", keys)
                .query(Boolean::class.java)
                .single()
        check(!shared) { "다른 앱이 참조하는 공용 DB 테이블은 삭제할 수 없습니다" }
    }

    fun find(appId: Long): List<BackupTable> =
        jdbcClient
            .sql(
                """
                SELECT DISTINCT ds.key FROM app_data_source ads
                JOIN data_source ds ON ds.data_source_id = ads.data_source_id
                WHERE ads.app_id = :appId AND ds.target = 'SHARED_RDBMS'
                  AND 'PRIVATE_APP_TABLE' = ANY (ds.permission) AND ds.key IS NOT NULL
                ORDER BY ds.key
                """.trimIndent(),
            ).param("appId", appId)
            .query { rs, _ -> BackupTable.parse(rs.getString("key")) }
            .list()
}

/** 명시한 테이블 하나만 선택한다. pg_dump 패턴·SQL·명령줄 옵션이 될 수 있는 문자열은 받지 않는다. */
data class BackupTable(
    val schema: String,
    val name: String,
) {
    init {
        require(IDENTIFIER.matches(schema) && IDENTIFIER.matches(name)) { "백업 테이블 식별자가 올바르지 않습니다" }
    }

    val pattern: String get() = "\"$schema\".\"$name\""

    companion object {
        private val IDENTIFIER = Regex("[a-zA-Z_][a-zA-Z0-9_$]{0,62}")

        fun parse(key: String?): BackupTable {
            val parts = requireNotNull(key) { "백업 테이블 키가 없습니다" }.split('.')
            require(parts.size in 1..2) { "백업 테이블 키는 table 또는 schema.table이어야 합니다" }
            return when (parts.size) {
                1 -> BackupTable("public", parts[0])
                else -> BackupTable(parts[0], parts[1])
            }
        }
    }
}

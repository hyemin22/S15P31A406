package kr.co.gscode.deployment.datalake

import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.datasource.domain.DataSourcePermission
import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DataLakePolicyTest {
    private val jsonMapper = JsonMapper.builder().build()
    private val policy = DataLakePolicy("gscode-athena-results-1")

    @Test
    fun `Athena 테이블은 작업 그룹·Glue 테이블·데이터 폴더 읽기와 자기 결과 경로만 준다`() {
        val statements =
            render(
                DataLakeGrants(
                    tables =
                        listOf(
                            AthenaTableGrant(
                                "gscode_data",
                                "station_sales",
                                ObjectStorageLocation("gscode-data-1", "tables/station_sales/"),
                            ),
                        ),
                ),
            )

        assertEquals(listOf("arn:aws:rds-db:*:*:dbuser:*/app-12.prod-rw"), resources(statements, "rds-db:connect"))
        assertEquals(
            listOf(
                "arn:aws:athena:*:*:workgroup/gscode-app-12",
                "arn:aws:glue:*:*:catalog",
                "arn:aws:glue:*:*:database/gscode_data",
                "arn:aws:glue:*:*:table/gscode_data/station_sales",
            ),
            resources(statements, "athena:*"),
        )
        assertEquals(listOf("arn:aws:s3:::gscode-athena-results-1/app-12/*"), resources(statements, "s3:PutObject"))
        assertEquals(listOf("arn:aws:s3:::gscode-data-1/tables/station_sales/*"), resources(statements, "s3:GetObject", only = true))
        assertEquals(listOf("tables/station_sales/*"), prefixes(statements, "gscode-data-1"))
        assertEquals(listOf("app-12/*"), prefixes(statements, "gscode-athena-results-1"))
        assertNull(statements.firstOrNull { "s3:DeleteObject" in actions(it) })
    }

    @Test
    fun `오브젝트 스토리지는 세부 권한대로 읽기·쓰기·삭제를 나누고, 버킷 전체를 읽으면 목록 조건을 두지 않는다`() {
        val statements =
            render(
                DataLakeGrants(
                    objects =
                        listOf(
                            ObjectStorageGrant(ObjectStorageLocation("gscode-data-1", "files/news/"), setOf(DataSourcePermission.READ)),
                            ObjectStorageGrant(
                                ObjectStorageLocation("gscode-data-1", "files/upload/"),
                                setOf(DataSourcePermission.CREATE, DataSourcePermission.DELETE),
                            ),
                            ObjectStorageGrant(ObjectStorageLocation("gscode-report-1", null), setOf(DataSourcePermission.READ)),
                        ),
                ),
            )

        assertEquals(
            listOf("arn:aws:s3:::gscode-data-1/files/news/*", "arn:aws:s3:::gscode-report-1/*"),
            resources(statements, "s3:GetObject", only = true),
        )
        assertEquals(listOf("arn:aws:s3:::gscode-data-1/files/upload/*"), resources(statements, "s3:PutObject"))
        assertEquals(listOf("arn:aws:s3:::gscode-data-1/files/upload/*"), resources(statements, "s3:DeleteObject"))
        assertEquals(listOf("files/news/*"), prefixes(statements, "gscode-data-1"), "쓰기만 받은 폴더는 목록을 보지 않습니다.")
        val wholeBucket = listStatement(statements, "gscode-report-1")
        assertTrue(wholeBucket.get("Condition") == null, "버킷 전체를 읽으면 목록 조건이 없습니다.")
        assertNull(statements.firstOrNull { "athena:*" in actions(it) }, "Athena 테이블이 없으면 작업 그룹 권한을 주지 않습니다.")
    }

    @Test
    fun `파일 하나는 그 파일만 주고, 경로의 와일드카드 글자는 글자 그대로 쓴다`() {
        val statements =
            render(
                DataLakeGrants(
                    objects =
                        listOf(
                            ObjectStorageGrant(
                                ObjectStorageLocation("gscode-data-1", "files/a*b?\$c.xml"),
                                setOf(DataSourcePermission.READ),
                            ),
                        ),
                ),
            )

        assertEquals(listOf("arn:aws:s3:::gscode-data-1/files/a\${*}b\${?}\${$}c.xml"), resources(statements, "s3:GetObject", only = true))
        assertEquals(listOf("files/a\${*}b\${?}\${$}c.xml"), prefixes(statements, "gscode-data-1"))
    }

    @Test
    fun `세션 정책이 상한을 넘으면 예외다`() {
        val tables =
            (1..40).map {
                AthenaTableGrant(
                    "gscode_data",
                    "table_$it",
                    ObjectStorageLocation("gscode-data-1", "tables/table_$it/"),
                )
            }

        val error = assertFailsWith<DataLakePolicyTooLargeException> { policy.render(12, DataLakeGrants(tables = tables)) }
        assertTrue(error.length > DataLakePolicy.MAX_LENGTH)
    }

    @Test
    fun `Athena 테이블명과 Glue 위치를 나눈다`() {
        assertEquals(AthenaTableName("gscode_data", "station_sales"), AthenaTableName.parse("Station_Sales", "gscode_data"))
        assertEquals(AthenaTableName("mart", "sales"), AthenaTableName.parse("mart.sales", "gscode_data"))
        assertNull(AthenaTableName.parse("a.b.c", "gscode_data"))
        assertNull(AthenaTableName.parse("sales-daily", "gscode_data"))

        assertEquals(
            ObjectStorageLocation("gscode-data-1", "tables/sales/"),
            AthenaTableCatalog.parseLocation("s3://gscode-data-1/tables/sales"),
        )
        assertEquals(ObjectStorageLocation("gscode-data-1", null), AthenaTableCatalog.parseLocation("s3://gscode-data-1/"))
        assertNull(AthenaTableCatalog.parseLocation("hdfs://cluster/sales"))
        assertNull(AthenaTableCatalog.parseLocation(null))
    }

    @Test
    fun `확인용 pod 샘플 정책은 자기 확인용 계정만 앱 DB에 접속하고 샘플 경로를 읽으며 앱별 공간에만 쓴다`() {
        val statements =
            render(
                DataLakeGrants(
                    tables =
                        listOf(
                            AthenaTableGrant(
                                "gscode_data_sample",
                                "station_sales",
                                ObjectStorageLocation("gscode-sample-data-1", "athena/station_sales/"),
                            ),
                        ),
                    objects =
                        listOf(
                            ObjectStorageGrant(
                                ObjectStorageLocation("gscode-sample-data-1", "objects/news/"),
                                setOf(DataSourcePermission.READ),
                            ),
                            ObjectStorageGrant(
                                ObjectStorageLocation("gscode-sample-data-1", "apps/app-12/objects/news/"),
                                setOf(DataSourcePermission.READ, DataSourcePermission.CREATE),
                            ),
                        ),
                ),
                AppDbEnv.DEV,
            )

        assertEquals(listOf("arn:aws:rds-db:*:*:dbuser:*/app-12.dev-rw"), resources(statements, "rds-db:connect"))
        assertTrue("arn:aws:glue:*:*:table/gscode_data_sample/station_sales" in resources(statements, "athena:*"))
        assertEquals(
            listOf(
                "arn:aws:s3:::gscode-sample-data-1/athena/station_sales/*",
                "arn:aws:s3:::gscode-sample-data-1/objects/news/*",
                "arn:aws:s3:::gscode-sample-data-1/apps/app-12/objects/news/*",
            ),
            resources(statements, "s3:GetObject", only = true),
        )
        val puts = statements.filter { "s3:PutObject" in actions(it) }.flatMap { resourcesOf(it) }
        assertEquals(
            listOf("arn:aws:s3:::gscode-athena-results-1/app-12/*", "arn:aws:s3:::gscode-sample-data-1/apps/app-12/objects/news/*"),
            puts,
        )
    }

    private fun resourcesOf(statement: JsonNode): List<String> {
        val resource = statement.get("Resource")
        return if (resource.isArray) resource.toList().map(JsonNode::asString) else listOf(resource.asString())
    }

    private fun render(
        grants: DataLakeGrants,
        env: AppDbEnv = AppDbEnv.PROD,
    ): List<JsonNode> {
        val text = policy.render(12, grants, env)
        assertTrue(text.length <= DataLakePolicy.MAX_LENGTH)
        return jsonMapper.readTree(text).get("Statement").toList()
    }

    private fun actions(statement: JsonNode): List<String> =
        statement.get("Action").let {
            if (it.isArray) it.toList().map(JsonNode::asString) else listOf(it.asString())
        }

    private fun resources(
        statements: List<JsonNode>,
        action: String,
        only: Boolean = false,
    ): List<String> {
        val statement = statements.first { if (only) actions(it) == listOf(action) else action in actions(it) }
        val resource = statement.get("Resource")
        return if (resource.isArray) resource.toList().map(JsonNode::asString) else listOf(resource.asString())
    }

    private fun listStatement(
        statements: List<JsonNode>,
        bucket: String,
    ): JsonNode = statements.first { actions(it) == listOf("s3:ListBucket") && it.get("Resource").asString() == "arn:aws:s3:::$bucket" }

    private fun prefixes(
        statements: List<JsonNode>,
        bucket: String,
    ): List<String> =
        listStatement(statements, bucket)
            .get("Condition")
            .get("StringLike")
            .get("s3:prefix")
            .toList()
            .map(JsonNode::asString)
}

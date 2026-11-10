package kr.co.gscode.deployment.appdb

import kr.co.gscode.deployment.appdb.guard.SizeGuard
import kr.co.gscode.deployment.appdb.guard.runSizeGuard
import kr.co.gscode.deployment.appenv.KubectlResult
import kr.co.gscode.deployment.appenv.KubectlRunner
import org.junit.jupiter.api.Test
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient
import software.amazon.awssdk.services.cloudwatch.model.Datapoint
import software.amazon.awssdk.services.cloudwatch.model.GetMetricStatisticsRequest
import software.amazon.awssdk.services.cloudwatch.model.GetMetricStatisticsResponse
import software.amazon.awssdk.services.eks.EksClient
import software.amazon.awssdk.services.eks.model.CreatePodIdentityAssociationRequest
import software.amazon.awssdk.services.eks.model.CreatePodIdentityAssociationResponse
import software.amazon.awssdk.services.eks.model.DeletePodIdentityAssociationRequest
import software.amazon.awssdk.services.eks.model.DeletePodIdentityAssociationResponse
import software.amazon.awssdk.services.eks.model.DescribePodIdentityAssociationRequest
import software.amazon.awssdk.services.eks.model.DescribePodIdentityAssociationResponse
import software.amazon.awssdk.services.eks.model.EksException
import software.amazon.awssdk.services.eks.model.ListPodIdentityAssociationsRequest
import software.amazon.awssdk.services.eks.model.ListPodIdentityAssociationsResponse
import software.amazon.awssdk.services.eks.model.PodIdentityAssociation
import software.amazon.awssdk.services.eks.model.PodIdentityAssociationSummary
import tools.jackson.databind.json.JsonMapper
import java.net.URLDecoder
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** 앱 DB 제공 모듈에서 DB 없이 확인할 수 있는 부분(이름, 자격 증명, 설정 값, AWS 호출)입니다. AWS는 가짜 클라이언트로 바꿉니다. */
class AppDbUnitTest {
    @Test
    fun `역할 이름은 Namespace와 ServiceAccount를 점으로 잇는다`() {
        assertEquals("app-12.prod-rw", AppDbNames.role(12, AppDbEnv.PROD, AppDbAccount.RW))
        assertEquals("app-12.dev-admin", AppDbNames.role(12, AppDbEnv.DEV, AppDbAccount.ADMIN))
        assertEquals("app-12.prod-write", AppDbNames.writeRole(12, AppDbEnv.PROD))
        assertEquals(listOf("dev-rw", "dev-admin", "prod-rw", "prod-admin"), AppDbNames.serviceAccounts)
        assertEquals(6, AppDbNames.allRoles(12).toSet().size)
        assertEquals("\"app-12.prod-rw\"", AppDbNames.quote("app-12.prod-rw"))
        assertEquals("app_12_57", AppDbNames.requireDatabaseName("app_12_57"))
        listOf("gscode", "postgres", "app_12", "app_1_2; DROP", "app_0_1").forEach {
            assertFailsWith<IllegalArgumentException> { AppDbNames.requireDatabaseName(it) }
        }
        assertFailsWith<IllegalArgumentException> { AppDbNames.namespace(0) }
    }

    @Test
    fun `로컬 비밀번호는 역할마다 다른 HMAC이고 DB 제공 계정은 설정 값이다`() {
        val credentials = PasswordAppDbCredentials("local-key-0123456789", "gscode_app_provisioner", "provisioner-pw")
        val rw = credentials.password("app-12.prod-rw")
        assertEquals(rw, PasswordAppDbCredentials("local-key-0123456789", "gscode_app_provisioner", "x").password("app-12.prod-rw"))
        assertNotEquals(rw, credentials.password("app-12.prod-admin"))
        assertNotEquals(rw, PasswordAppDbCredentials("other-key-0123456789", "gscode_app_provisioner", "x").password("app-12.prod-rw"))
        assertTrue(Regex("^[0-9a-f]{64}$").matches(rw))
        assertEquals("provisioner-pw", credentials.password("gscode_app_provisioner"))
        assertFailsWith<IllegalArgumentException> { PasswordAppDbCredentials("short", "p", "x") }
        assertTrue("provisioner-pw" !in credentials.toString())
    }

    @Test
    fun `IAM 토큰은 RDS 주소와 DB 사용자로 서명한 connect 요청이다`() {
        val signer =
            IamAppDbCredentials.rdsSigner(
                "us-east-2",
                StaticCredentialsProvider.create(AwsBasicCredentials.create("AKIDEXAMPLE", "secret")),
            )
        val credentials = IamAppDbCredentials("gscode.abc.us-east-2.rds.amazonaws.com", 5432, signer)

        val token = URLDecoder.decode(credentials.password("app-12.prod-admin"), Charsets.UTF_8)

        assertEquals("require", credentials.sslMode)
        assertTrue(token.startsWith("gscode.abc.us-east-2.rds.amazonaws.com:5432/?"))
        assertTrue(token.contains("Action=connect"))
        assertTrue(token.contains("DBUser=app-12.prod-admin"))
        assertTrue(token.contains("X-Amz-Credential=AKIDEXAMPLE/"))
    }

    @Test
    fun `역할 설정은 제한 계정에 문장 시간을 걸고 pgaudit 범위를 계정별로 나눈다`() {
        // 확인용 계정도 개발용 샘플 DB 연결(ADR 0056)을 함께 쓰므로 공개 제한 계정과 같은 5입니다.
        assertEquals(5, AppDbProvisioner.connectionLimit(AppDbEnv.DEV, AppDbAccount.RW))
        assertEquals(5, AppDbProvisioner.connectionLimit(AppDbEnv.PROD, AppDbAccount.RW))
        assertEquals(4, AppDbProvisioner.connectionLimit(AppDbEnv.DEV, AppDbAccount.ADMIN))
        assertEquals(4, AppDbProvisioner.connectionLimit(AppDbEnv.PROD, AppDbAccount.ADMIN))
        assertEquals(
            listOf(
                "statement_timeout" to "30s",
                "temp_file_limit" to "256MB",
                "log_min_duration_statement" to "1s",
                "pgaudit.log" to "ddl, role",
            ),
            AppDbProvisioner.roleSettings(AppDbAccount.RW, pgaudit = true),
        )
        assertEquals(
            listOf("temp_file_limit" to "512MB", "log_min_duration_statement" to "1s", "pgaudit.log" to "ddl, write, role"),
            AppDbProvisioner.roleSettings(AppDbAccount.ADMIN, pgaudit = true),
        )
        assertTrue(AppDbProvisioner.roleSettings(AppDbAccount.ADMIN, pgaudit = false).none { it.first == "pgaudit.log" })
        assertEquals(40, AppDbProperties.Capacity().maxDatabases)
    }

    @Test
    fun `크기 확인 함수는 한도를 숫자로 두고 관리 계정에만 실행 권한을 준다`() {
        val statements = SizeGuard.installStatements(524_288_000, "app-12.prod-admin")
        val function = statements.single { it.startsWith("CREATE OR REPLACE FUNCTION") }
        assertTrue(function.contains("pg_database_size(current_database()) > 524288000"))
        assertTrue(function.contains("ERRCODE = 'GS001'"))
        assertTrue(statements.contains("REVOKE ALL ON FUNCTION gscode_guard.check_size() FROM PUBLIC"))
        assertTrue(statements.contains("GRANT EXECUTE ON FUNCTION gscode_guard.check_size() TO \"app-12.prod-admin\""))
    }

    @Test
    fun `size-guard의 IAM 경로는 AWS_REGION으로 서명한다`() {
        val regions = mutableListOf<String>()
        val output = mutableListOf<String>()
        val exit =
            runSizeGuard(
                mapOf(
                    "PGHOST" to "127.0.0.1",
                    "PGPORT" to "1",
                    "PGDATABASE" to "app_12_57",
                    "PGUSER" to "app-12.prod-admin",
                    "GSCODE_DB_AUTH" to "iam",
                    "AWS_REGION" to "us-east-2",
                ),
                signerFactory = { region ->
                    regions += region
                    RdsTokenSigner { _, _, _ -> "token-secret" }
                },
            ) { output += it }
        // 접속은 실패하지만(포트 1) 토큰을 만들었고 출력에 토큰이 없습니다.
        assertEquals(1, exit)
        assertEquals(listOf("us-east-2"), regions)
        assertTrue(output.none { it.contains("token-secret") })
    }

    @Test
    fun `도구 오류 요약은 첫 오류 줄만 남기고 행 값이 든 DETAIL은 버린다`() {
        val file = Files.createTempFile("err", ".txt").toFile()
        try {
            file.writeText(
                """
                pg_restore: connecting to database for restore
                pg_restore: error: could not execute query: ERROR:  duplicate key value violates unique constraint "u" DETAIL:  Key (email)=(a@b.com)
                DETAIL:  Key (email)=(a@b.com) already exists.
                """.trimIndent(),
            )
            val summary = PgTools.errorSummary(file)
            assertEquals(
                "pg_restore: error: could not execute query: ERROR:  duplicate key value violates unique constraint \"u\"",
                summary,
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun `Pod Identity 연결은 없는 ServiceAccount에만 목적 태그를 붙여 만든다`() {
        val eks = FakeEks()
        eks.existing += association("a-1", "dev-rw")
        val access = PodIdentityWorkloadAccess(eks, "gscode", "arn:aws:iam::1:role/gscode-app-db-connect")

        access.grant(12)

        assertEquals(listOf("dev-admin", "prod-rw", "prod-admin"), eks.created.map { it.serviceAccount() })
        eks.created.forEach {
            assertEquals("app-12", it.namespace())
            assertEquals("gscode", it.clusterName())
            assertEquals("arn:aws:iam::1:role/gscode-app-db-connect", it.roleArn())
            assertEquals(mapOf("gscode:purpose" to "app-db"), it.tags())
        }
        assertEquals("app-12", eks.listed.single().namespace())
    }

    @Test
    fun `Pod Identity 연결은 목적 태그가 있는 것만 지운다`() {
        val eks = FakeEks()
        eks.existing += association("a-1", "dev-rw")
        eks.existing += association("a-2", "prod-rw")
        eks.existing += association("a-3", "other")
        eks.tags["a-1"] = mapOf("gscode:purpose" to "app-db")
        eks.forbidden += "a-2"

        PodIdentityWorkloadAccess(eks, "gscode", "arn").revoke(12)

        assertEquals(listOf("a-1"), eks.deleted)
    }

    @Test
    fun `로컬은 앱 Namespace에 Secret app-db-dev·prod를 표준 입력으로 쓴다`() {
        val credentials = PasswordAppDbCredentials("local-key-0123456789", "gscode_app_provisioner", "provisioner-pw")
        val calls = mutableListOf<Pair<List<String>, String?>>()
        val runner = KubectlRunner { args, stdin -> KubectlResult(0, "", "").also { calls += args to stdin } }
        val jsonMapper = JsonMapper.builder().build()
        val access = KubectlSecretWorkloadAccess("docker-desktop", credentials, jsonMapper, runner)

        access.grant(12)
        access.revoke(12)

        val (applyArgs, stdin) = calls[0]
        assertEquals(listOf("--context", "docker-desktop", "apply", "-f", "-"), applyArgs)
        val items =
            jsonMapper
                .readTree(stdin)
                .path("items")
                .values()
                .toList()
        assertEquals(listOf("app-12", "app-db-dev", "app-db-prod"), items.map { it.path("metadata").path("name").asString() })
        val prod = items[2].path("data")
        assertEquals(
            credentials.password("app-12.prod-rw"),
            String(Base64.getDecoder().decode(prod.path("rw-password").asString())),
        )
        assertEquals(
            credentials.password("app-12.prod-admin"),
            String(Base64.getDecoder().decode(prod.path("admin-password").asString())),
        )
        assertTrue(calls.flatMap { it.first }.none { it.contains(credentials.password("app-12.prod-rw")) })
        assertEquals(
            listOf("--context", "docker-desktop", "delete", "secret", "app-db-dev", "app-db-prod", "-n", "app-12", "--ignore-not-found"),
            calls[1].first,
        )
    }

    @Test
    fun `FreeStorageSpace는 최근 5분 최솟값이고 값이 없으면 실패한다`() {
        val requests = mutableListOf<GetMetricStatisticsRequest>()
        var points = listOf(10.0e9, 12.5e9)
        val cloudWatch =
            object : CloudWatchClient {
                override fun serviceName() = "cloudwatch"

                override fun close() = Unit

                override fun getMetricStatistics(request: GetMetricStatisticsRequest): GetMetricStatisticsResponse {
                    requests += request
                    return GetMetricStatisticsResponse
                        .builder()
                        .datapoints(points.map { Datapoint.builder().minimum(it).build() })
                        .build()
                }
            }
        val now = Instant.parse("2026-10-29T00:10:00Z")
        val probe = CloudWatchFreeStorageProbe(cloudWatch, "gscode", Clock.fixed(now, ZoneOffset.UTC))

        assertEquals(10_000_000_000, probe.freeBytes())
        val request = requests.single()
        assertEquals("AWS/RDS", request.namespace())
        assertEquals("FreeStorageSpace", request.metricName())
        assertEquals("gscode", request.dimensions().single().value())
        assertEquals(now.minusSeconds(300), request.startTime())
        points = emptyList()
        assertFailsWith<IllegalStateException> { probe.freeBytes() }
    }

    private fun association(
        id: String,
        serviceAccount: String,
    ) = PodIdentityAssociationSummary
        .builder()
        .associationId(id)
        .namespace("app-12")
        .serviceAccount(serviceAccount)
        .build()

    private class FakeEks : EksClient {
        val existing = mutableListOf<PodIdentityAssociationSummary>()
        val tags = mutableMapOf<String, Map<String, String>>()
        val forbidden = mutableSetOf<String>()
        val created = mutableListOf<CreatePodIdentityAssociationRequest>()
        val listed = mutableListOf<ListPodIdentityAssociationsRequest>()
        val deleted = mutableListOf<String>()

        override fun serviceName() = "eks"

        override fun close() = Unit

        override fun listPodIdentityAssociations(request: ListPodIdentityAssociationsRequest): ListPodIdentityAssociationsResponse {
            listed += request
            return ListPodIdentityAssociationsResponse.builder().associations(existing).build()
        }

        override fun createPodIdentityAssociation(request: CreatePodIdentityAssociationRequest): CreatePodIdentityAssociationResponse {
            created += request
            return CreatePodIdentityAssociationResponse.builder().build()
        }

        override fun describePodIdentityAssociation(
            request: DescribePodIdentityAssociationRequest,
        ): DescribePodIdentityAssociationResponse {
            if (request.associationId() in forbidden) {
                throw EksException
                    .builder()
                    .statusCode(403)
                    .awsErrorDetails(AwsErrorDetails.builder().errorCode("AccessDeniedException").build())
                    .build()
            }
            return DescribePodIdentityAssociationResponse
                .builder()
                .association(PodIdentityAssociation.builder().tags(tags[request.associationId()].orEmpty()).build())
                .build()
        }

        override fun deletePodIdentityAssociation(request: DeletePodIdentityAssociationRequest): DeletePodIdentityAssociationResponse {
            deleted += request.associationId()
            return DeletePodIdentityAssociationResponse.builder().build()
        }
    }
}

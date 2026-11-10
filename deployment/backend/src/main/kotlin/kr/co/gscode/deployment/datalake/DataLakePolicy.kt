package kr.co.gscode.deployment.datalake

import kr.co.gscode.deployment.appdb.AppDbAccount
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.appdb.AppDbNames
import kr.co.gscode.deployment.datasource.domain.DataSourcePermission
import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.ObjectNode

/** 앱이 읽을 Athena 테이블입니다. [location]은 Glue 테이블의 데이터 위치(버킷과 폴더)입니다. */
data class AthenaTableGrant(
    val database: String,
    val table: String,
    val location: ObjectStorageLocation,
)

/** 앱이 쓸 오브젝트 스토리지 위치와 세부 권한입니다. */
data class ObjectStorageGrant(
    val location: ObjectStorageLocation,
    val permissions: Set<DataSourcePermission>,
)

/** 앱 하나가 받을 Athena·오브젝트 스토리지 권한입니다. 둘 다 비어 있으면 받을 것이 없습니다. */
data class DataLakeGrants(
    val tables: List<AthenaTableGrant> = emptyList(),
    val objects: List<ObjectStorageGrant> = emptyList(),
) {
    val isEmpty: Boolean get() = tables.isEmpty() && objects.isEmpty()
}

/** 세션 정책이 상한을 넘었습니다. 데이터 소스를 줄이거나 폴더로 묶어야 합니다. */
class DataLakePolicyTooLargeException(
    val length: Int,
) : IllegalStateException("Athena·오브젝트 스토리지 세션 정책이 ${DataLakePolicy.MAX_LENGTH}자를 넘습니다: $length")

/**
 * 앱 공개 pod의 Pod Identity 연결에 넣는 세션 정책을 만듭니다(ADR 0043 2절).
 *
 * 공용 역할(Terraform)의 권한과 이 정책의 **교집합**만 pod가 씁니다. 공용 역할이 계정·버킷·작업 그룹·허용 동작을 이미 좁혀 두므로,
 * 이 정책은 앱마다 다른 것(테이블, 버킷 안 경로, 조회 결과 경로, 자기 DB 사용자)만 적습니다. 그래서 ARN의 리전·계정은 `*`로 줄입니다.
 *
 * - 세션 태그를 끈 연결이라(세션 정책을 쓰려면 꺼야 함) 앱 DB 접속(`rds-db:connect`)도 자기 공개 제한 계정 이름으로 적습니다.
 * - Athena는 그 앱의 작업 그룹(`gscode-app-<앱 ID>`)만 씁니다. Athena 테이블은 읽기만 줍니다. 오브젝트 스토리지는 세부 권한대로 읽기(`GetObject`·`ListBucket`), 생성·수정(`PutObject`), 삭제(`DeleteObject`)입니다.
 * - 경로의 `*`·`?`·`$`는 IAM 와일드카드·변수가 아니라 글자 그대로 쓰도록 `${*}`·`${?}`·`${$}`로 바꿉니다.
 * - 같은 입력이면 같은 문자열입니다. 지금 연결의 정책과 비교해 바뀐 때만 고칩니다.
 */
class DataLakePolicy(
    private val resultsBucket: String,
    private val jsonMapper: JsonMapper = JsonMapper.builder().build(),
) {
    /**
     * [env]는 정책을 넣을 연결의 계정입니다. 공개 pod는 [AppDbEnv.PROD](`prod-rw`), 개발용 샘플을 받는 확인용 pod는 [AppDbEnv.DEV](`dev-rw`,
     * [ADR 0054](docs/wiki/02-architecture/adr/0054-dev-sample-datasets.md))입니다. 그 계정의 앱 DB 접속만 엽니다.
     */
    fun render(
        appId: Long,
        grants: DataLakeGrants,
        env: AppDbEnv = AppDbEnv.PROD,
    ): String {
        val root = jsonMapper.createObjectNode().put("Version", "2012-10-17")
        val statements = root.putArray("Statement")

        statements.allow("rds-db:connect", listOf("arn:aws:rds-db:*:*:dbuser:*/${AppDbNames.role(appId, env, AppDbAccount.RW)}"))

        if (grants.tables.isNotEmpty()) {
            val glue =
                listOf("arn:aws:glue:*:*:catalog") +
                    grants.tables.map { "arn:aws:glue:*:*:database/${it.database}" }.distinct() +
                    grants.tables.map { "arn:aws:glue:*:*:table/${it.database}/${it.table}" }.distinct()
            statements.allow(listOf("athena:*", "glue:*"), listOf("arn:aws:athena:*:*:workgroup/${AthenaWorkgroups.name(appId)}") + glue)
            statements.allow(
                listOf("s3:GetObject", "s3:PutObject", "s3:AbortMultipartUpload"),
                listOf("arn:aws:s3:::$resultsBucket/${resultPrefix(appId)}*"),
            )
        }

        val read =
            grants.tables.map { it.location } + grants.objects.filter { DataSourcePermission.READ in it.permissions }.map { it.location }
        val put =
            grants.objects
                .filter { DataSourcePermission.CREATE in it.permissions || DataSourcePermission.UPDATE in it.permissions }
                .map { it.location }
        val delete = grants.objects.filter { DataSourcePermission.DELETE in it.permissions }.map { it.location }
        if (read.isNotEmpty()) statements.allow("s3:GetObject", read.map(::objectArn).distinct())
        if (put.isNotEmpty()) statements.allow(listOf("s3:PutObject", "s3:AbortMultipartUpload"), put.map(::objectArn).distinct())
        if (delete.isNotEmpty()) statements.allow("s3:DeleteObject", delete.map(::objectArn).distinct())
        if (read.isNotEmpty() || grants.tables.isNotEmpty()) statements.allow("s3:GetBucketLocation", listOf("*"))
        // Athena가 조회 결과를 쓰고 읽을 때 결과 버킷의 자기 경로도 목록을 봅니다.
        val results = listOfNotNull(ObjectStorageLocation(resultsBucket, resultPrefix(appId)).takeIf { grants.tables.isNotEmpty() })
        listStatements(read + results).forEach(statements::add)

        val policy = jsonMapper.writeValueAsString(root)
        if (policy.length > MAX_LENGTH) throw DataLakePolicyTooLargeException(policy.length)
        return policy
    }

    /** 버킷마다 목록 조회 문장 하나입니다. 버킷 전체를 읽으면 조건 없이, 아니면 읽을 경로로만 목록을 봅니다. */
    private fun listStatements(read: List<ObjectStorageLocation>): List<ObjectNode> =
        read.groupBy { it.bucket }.toSortedMap().map { (bucket, locations) ->
            val statement = statement(listOf("s3:ListBucket"), listOf("arn:aws:s3:::$bucket"))
            if (locations.all { it.path != null }) {
                val prefixes = locations.mapNotNull { it.path }.map { escape(it) + if (it.endsWith("/")) "*" else "" }.distinct()
                statement
                    .putObject("Condition")
                    .putObject("StringLike")
                    .set("s3:prefix", jsonMapper.valueToTree<ArrayNode>(prefixes))
            }
            statement
        }

    private fun ArrayNode.allow(
        actions: List<String>,
        resources: List<String>,
    ) {
        add(statement(actions, resources))
    }

    private fun ArrayNode.allow(
        action: String,
        resources: List<String>,
    ) = allow(listOf(action), resources)

    /** 값이 하나면 배열 대신 문자열로 적어 글자 수를 줄입니다. */
    private fun statement(
        actions: List<String>,
        resources: List<String>,
    ): ObjectNode =
        jsonMapper.createObjectNode().apply {
            put("Effect", "Allow")
            putOneOrMany("Action", actions)
            putOneOrMany("Resource", resources)
        }

    private fun ObjectNode.putOneOrMany(
        name: String,
        values: List<String>,
    ) {
        if (values.size == 1) put(name, values.single()) else set(name, jsonMapper.valueToTree<ArrayNode>(values))
    }

    companion object {
        /** EKS Pod Identity 세션 정책(STS 인라인 세션 정책)의 글자 수 상한입니다. */
        const val MAX_LENGTH = 2048

        /** 결과 버킷 안에서 앱이 쓰는 경로입니다. */
        fun resultPrefix(appId: Long): String = "${AppDbNames.namespace(appId)}/"

        /** 객체 ARN입니다. 버킷 전체면 버킷 아래 모두, 폴더면 그 폴더 아래 모두, 파일이면 그 파일 하나입니다. */
        fun objectArn(location: ObjectStorageLocation): String {
            val path = location.path ?: return "arn:aws:s3:::${location.bucket}/*"
            return "arn:aws:s3:::${location.bucket}/${escape(path)}" + if (path.endsWith("/")) "*" else ""
        }

        /** IAM 정책에서 글자 그대로 쓰도록 와일드카드(`*`, `?`)와 변수 시작(`$`)을 바꿉니다. */
        fun escape(path: String): String =
            buildString {
                path.forEach {
                    when (it) {
                        '*' -> append("\${*}")
                        '?' -> append("\${?}")
                        '$' -> append("\${$}")
                        else -> append(it)
                    }
                }
            }
    }
}

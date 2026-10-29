package kr.co.gscode.deployment.appdb

import kr.co.gscode.deployment.appenv.KubectlRunner
import org.slf4j.LoggerFactory
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.eks.EksClient
import software.amazon.awssdk.services.eks.model.EksException
import software.amazon.awssdk.services.eks.model.ResourceInUseException
import tools.jackson.databind.json.JsonMapper
import java.util.Base64

/**
 * 앱 pod가 앱 DB에 접속할 수 있게 합니다(ADR 0035 3·9절). 운영은 EKS Pod Identity 연결, 로컬 E2E는 앱 Namespace의 Secret `app-db-<env>`입니다.
 * ServiceAccount 넷(`prod-rw`, `prod-admin`, `dev-rw`, `dev-admin`)은 배포 정의 저장소의 라우팅 차트가 만듭니다.
 */
interface AppDbWorkloadAccess {
    /** 앱 pod의 접속 수단을 만듭니다. 이미 있으면 그대로 둡니다. */
    fun grant(appId: Long)

    /** 앱 pod의 접속 수단을 지웁니다(폐기). 없으면 아무것도 하지 않습니다. */
    fun revoke(appId: Long)

    /** 로컬 E2E에서 Kubernetes 컨텍스트를 넣지 않았을 때입니다. Secret은 사람이 만듭니다. */
    object None : AppDbWorkloadAccess {
        override fun grant(appId: Long) = Unit

        override fun revoke(appId: Long) = Unit
    }
}

/**
 * 운영: ServiceAccount마다 공용 역할(`gscode-app-db-connect`)로 Pod Identity 연결을 만듭니다.
 * 배포 플랫폼 역할은 태그 `gscode:purpose=app-db`가 붙은 연결만 만들고 보고 지울 수 있으므로 만들 때 반드시 태그를 붙입니다.
 * 웹훅은 pod를 만들 때만 자격을 넣으므로, 라우팅 Application이 ServiceAccount를 만든 뒤·DB를 쓰는 release를 커밋하기 전에 부릅니다(3절 「커밋 순서」).
 */
class PodIdentityWorkloadAccess(
    private val eks: EksClient,
    private val clusterName: String,
    private val roleArn: String,
) : AppDbWorkloadAccess {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun grant(appId: Long) {
        val namespace = AppDbNames.namespace(appId)
        val existing = associations(namespace)
        AppDbNames.serviceAccounts.filter { it !in existing }.forEach { serviceAccount ->
            try {
                eks.createPodIdentityAssociation {
                    it
                        .clusterName(clusterName)
                        .namespace(namespace)
                        .serviceAccount(serviceAccount)
                        .roleArn(roleArn)
                        .tags(mapOf(PURPOSE_TAG to PURPOSE))
                }
            } catch (e: ResourceInUseException) {
                // 다른 배포 플랫폼 pod가 먼저 만들었습니다.
                log.info("Pod Identity 연결이 이미 있습니다. namespace={} serviceAccount={}", namespace, serviceAccount)
            }
        }
        log.info("앱 DB Pod Identity 연결을 맞췄습니다. namespace={} created={}", namespace, AppDbNames.serviceAccounts.count { it !in existing })
    }

    override fun revoke(appId: Long) {
        val namespace = AppDbNames.namespace(appId)
        associations(namespace).forEach { (serviceAccount, associationId) ->
            try {
                val tags =
                    eks
                        .describePodIdentityAssociation {
                            it
                                .clusterName(
                                    clusterName,
                                ).associationId(associationId)
                        }.association()
                        .tags()
                if (tags[PURPOSE_TAG] != PURPOSE) return@forEach
                eks.deletePodIdentityAssociation { it.clusterName(clusterName).associationId(associationId) }
            } catch (e: EksException) {
                // 태그가 없는 연결(Terraform 등)은 정책이 막습니다. 앱 DB 연결이 아니므로 건너뜁니다.
                if (e.statusCode() != FORBIDDEN) throw e
                log.warn("앱 DB 연결이 아닌 Pod Identity 연결을 건너뜁니다. namespace={} serviceAccount={}", namespace, serviceAccount)
            }
        }
        log.info("앱 DB Pod Identity 연결을 지웠습니다. namespace={}", namespace)
    }

    /** Namespace의 앱 DB ServiceAccount별 연결 ID입니다. */
    private fun associations(namespace: String): Map<String, String> =
        eks
            .listPodIdentityAssociationsPaginator { it.clusterName(clusterName).namespace(namespace) }
            .associations()
            .filter { it.serviceAccount() in AppDbNames.serviceAccounts }
            .associate { it.serviceAccount() to it.associationId() }

    companion object {
        const val PURPOSE_TAG = "gscode:purpose"
        const val PURPOSE = "app-db"
        private const val FORBIDDEN = 403

        fun createClient(region: String): EksClient =
            EksClient
                .builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .build()
    }
}

/**
 * 로컬 E2E: 앱 Namespace에 Secret `app-db-dev`·`app-db-prod`(키 `rw-password`, `admin-password`)를 kubectl로 씁니다.
 * 앱 차트가 pod에 `rw-password`를, 마이그레이션 Job에 `admin-password`를 넣습니다. 값은 표준 입력으로만 넘깁니다.
 */
class KubectlSecretWorkloadAccess(
    private val context: String,
    private val credentials: PasswordAppDbCredentials,
    private val jsonMapper: JsonMapper,
    private val runner: KubectlRunner,
) : AppDbWorkloadAccess {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun grant(appId: Long) {
        val namespace = AppDbNames.namespace(appId)
        val list = jsonMapper.createObjectNode().put("apiVersion", "v1").put("kind", "List")
        val items = list.putArray("items")
        items.addObject().apply {
            put("apiVersion", "v1")
            put("kind", "Namespace")
            putObject("metadata").put("name", namespace).putObject("labels").put("gscode.co.kr/managed", "true")
        }
        AppDbEnv.entries.forEach { env ->
            items.addObject().apply {
                put("apiVersion", "v1")
                put("kind", "Secret")
                put("type", "Opaque")
                putObject("metadata").put("name", secretName(env)).put("namespace", namespace)
                putObject("data").apply {
                    put(RW_KEY, encode(credentials.rolePassword(AppDbNames.role(appId, env, AppDbAccount.RW))))
                    put(ADMIN_KEY, encode(credentials.rolePassword(AppDbNames.role(appId, env, AppDbAccount.ADMIN))))
                }
            }
        }
        kubectl(listOf("apply", "-f", "-"), jsonMapper.writeValueAsString(list))
        log.info("앱 DB 로컬 Secret을 썼습니다. namespace={}", namespace)
    }

    override fun revoke(appId: Long) {
        val namespace = AppDbNames.namespace(appId)
        kubectl(listOf("delete", "secret") + AppDbEnv.entries.map(::secretName) + listOf("-n", namespace, "--ignore-not-found"), null)
        log.info("앱 DB 로컬 Secret을 지웠습니다. namespace={}", namespace)
    }

    private fun kubectl(
        args: List<String>,
        stdin: String?,
    ) {
        val result = runner.run(listOf("--context", context) + args, stdin)
        check(result.exitCode == 0) {
            "kubectl ${args.first()}이 실패했습니다(exit=${result.exitCode}). ${result.stderr.lineSequence().firstOrNull().orEmpty()}"
        }
    }

    private fun encode(value: String): String = Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

    companion object {
        const val RW_KEY = "rw-password"
        const val ADMIN_KEY = "admin-password"

        fun secretName(env: AppDbEnv): String = "app-db-${env.code}"
    }
}

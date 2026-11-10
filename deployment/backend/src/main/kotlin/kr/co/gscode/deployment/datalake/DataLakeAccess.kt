package kr.co.gscode.deployment.datalake

import kr.co.gscode.deployment.appdb.AppDbAccount
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.appdb.AppDbNames
import kr.co.gscode.deployment.appdb.PodIdentityWorkloadAccess
import org.slf4j.LoggerFactory
import software.amazon.awssdk.services.eks.EksClient
import software.amazon.awssdk.services.eks.model.PodIdentityAssociation
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.net.URLDecoder

/**
 * 앱 공개 pod(ServiceAccount `prod-rw`)의 Pod Identity 연결을 Athena·오브젝트 스토리지 권한에 맞춥니다(ADR 0043 3절).
 * 연결은 앱 DB가 만든 것을 그대로 씁니다(ServiceAccount 하나에는 연결이 하나뿐). 그래서 앱 DB 역할·연결을 먼저 만든 뒤 부릅니다.
 */
interface DataLakeAccess {
    /**
     * [policy]가 있으면 연결을 공용 데이터 역할 + 세션 태그 끔 + [policy]로 바꾸고, null이면 앱 DB 공용 역할(세션 태그 켬, 정책 없음)로 되돌립니다.
     * 이미 같으면 아무것도 하지 않습니다. 연결이 없으면 [policy]가 있을 때 예외입니다(앱 DB 접속 수단을 먼저 만들어야 함).
     */
    fun apply(
        appId: Long,
        policy: String?,
    )

    /** 지금 연결에 들어 있는 세션 정책입니다. 연결이 없거나 앱 DB 역할이면 null입니다. */
    fun currentPolicy(appId: Long): String?
}

/**
 * 운영: EKS Pod Identity 연결을 고칩니다. 세션 정책을 쓰려면 세션 태그를 꺼야 하므로, 정책을 넣을 때 역할도 세션 태그에 기대지 않는
 * 공용 데이터 역할([dataRoleArn])로 바꿉니다. 되돌릴 때는 정책을 지우는 갱신 대신 지우고 다시 만듭니다(목적 태그를 다시 붙임).
 * 자격은 pod가 다음에 새로 받을 때부터 바뀝니다. 이미 받은 자격은 만료될 때까지 그대로입니다.
 */
class PodIdentityDataLakeAccess(
    private val eks: EksClient,
    private val clusterName: String,
    private val dataRoleArn: String,
    private val appDbRoleArn: String,
    private val jsonMapper: JsonMapper,
    /**
     * 연결을 고칠 ServiceAccount입니다. 회사 데이터는 공개 제한 계정 [SERVICE_ACCOUNT](`prod-rw`), 개발용 샘플은 확인용 계정 `dev-rw`와
     * 샘플 공용 역할([dataRoleArn])입니다([ADR 0055](docs/wiki/02-architecture/adr/0055-dev-sample-datasets.md)).
     */
    private val serviceAccount: String = SERVICE_ACCOUNT,
) : DataLakeAccess {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun apply(
        appId: Long,
        policy: String?,
    ) {
        val current = find(appId)
        if (policy != null) {
            checkNotNull(current) { "앱 DB 계정의 Pod Identity 연결이 없습니다: ${AppDbNames.namespace(appId)}/$serviceAccount" }
            if (current.roleArn() == dataRoleArn && current.disableSessionTags() == true && samePolicy(current.policy(), policy)) return
            eks.updatePodIdentityAssociation {
                it
                    .clusterName(clusterName)
                    .associationId(current.associationId())
                    .roleArn(dataRoleArn)
                    .disableSessionTags(true)
                    .policy(policy)
            }
            log.info("Athena·오브젝트 스토리지 세션 정책을 넣었습니다. appId={} serviceAccount={} length={}", appId, serviceAccount, policy.length)
            return
        }
        if (current == null || current.roleArn() != dataRoleArn) return
        eks.deletePodIdentityAssociation { it.clusterName(clusterName).associationId(current.associationId()) }
        eks.createPodIdentityAssociation {
            it
                .clusterName(clusterName)
                .namespace(AppDbNames.namespace(appId))
                .serviceAccount(serviceAccount)
                .roleArn(appDbRoleArn)
                .tags(mapOf(PodIdentityWorkloadAccess.PURPOSE_TAG to PodIdentityWorkloadAccess.PURPOSE))
        }
        log.info("Athena·오브젝트 스토리지 세션 정책을 거두고 앱 DB 역할로 되돌렸습니다. appId={} serviceAccount={}", appId, serviceAccount)
    }

    override fun currentPolicy(appId: Long): String? = find(appId)?.takeIf { it.roleArn() == dataRoleArn }?.policy()

    /**
     * EKS가 돌려주는 정책은 공백이 다르거나 URL 인코딩일 수 있어 JSON으로 비교합니다(IAM API는 URL 인코딩으로 돌려줌, EKS는 미확인).
     * 매분 같은 정책으로 다시 고치지 않게 합니다.
     */
    private fun samePolicy(
        current: String?,
        desired: String,
    ): Boolean {
        if (current.isNullOrBlank()) return false
        return try {
            val text = if (current.startsWith("%")) URLDecoder.decode(current, Charsets.UTF_8) else current
            jsonMapper.readTree(text) == jsonMapper.readTree(desired)
        } catch (e: JacksonException) {
            false
        }
    }

    private fun find(appId: Long): PodIdentityAssociation? {
        val namespace = AppDbNames.namespace(appId)
        val summary =
            eks
                .listPodIdentityAssociationsPaginator { it.clusterName(clusterName).namespace(namespace).serviceAccount(serviceAccount) }
                .associations()
                .firstOrNull() ?: return null
        return eks
            .describePodIdentityAssociation { it.clusterName(clusterName).associationId(summary.associationId()) }
            .association()
    }

    companion object {
        /** 공개 제한 계정 ServiceAccount입니다. 확인용 pod(`dev-*`)와 마이그레이션 Job(`prod-admin`)에는 주지 않습니다. */
        val SERVICE_ACCOUNT: String = AppDbNames.serviceAccount(AppDbEnv.PROD, AppDbAccount.RW)

        /** 개발용 샘플을 받는 확인용 pod의 ServiceAccount입니다(ADR 0055). */
        val SAMPLE_SERVICE_ACCOUNT: String = AppDbNames.serviceAccount(AppDbEnv.DEV, AppDbAccount.RW)
    }
}

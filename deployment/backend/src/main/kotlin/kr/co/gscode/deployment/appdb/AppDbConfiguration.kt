package kr.co.gscode.deployment.appdb

import kr.co.gscode.deployment.appenv.ProcessKubectlRunner
import kr.co.gscode.deployment.sampledata.SampleDataProperties
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper

/**
 * 앱 DB 제공 모듈을 설정에 따라 조립합니다. 기능 플래그가 꺼져 있으면 AWS·DB 서버에 아무것도 만들지 않습니다.
 * 켜면 접속 방식(운영 IAM, 로컬 비밀번호)에 필요한 값을 기동할 때 확인합니다.
 */
@Configuration(proxyBeanMethods = false)
class AppDbConfiguration {
    private val log = LoggerFactory.getLogger(javaClass)

    @Bean
    fun appDatabaseRepository(jdbcTemplate: JdbcTemplate): AppDatabaseRepository = AppDatabaseRepository(jdbcTemplate)

    @Bean
    fun appDatabaseService(
        properties: AppDbProperties,
        repository: AppDatabaseRepository,
        jdbcTemplate: JdbcTemplate,
        transactionManager: PlatformTransactionManager,
        jsonMapper: JsonMapper,
        sampleData: SampleDataProperties,
    ): AppDatabaseService {
        val transactions = TransactionTemplate(transactionManager)
        if (!properties.enabled) {
            log.info("앱 DB 기능이 꺼져 있습니다(APP_DB_ENABLED=false).")
            return AppDatabaseService(repository, transactions, null)
        }
        log.info(
            "앱 DB 기능을 켭니다. auth={} host={} sharedData={} sampleData={}",
            properties.auth,
            properties.host,
            properties.sharedDataDatabase.ifBlank { "(없음)" },
            sampleData.database.ifBlank { "(없음)" },
        )
        return AppDatabaseService(
            repository,
            transactions,
            runtime(properties, repository, jdbcTemplate, transactions, jsonMapper, sampleDataDatabase = sampleData.database),
        )
    }

    companion object {
        /** 설정으로 구성 요소를 만듭니다. 통합 테스트도 이 함수로 조립합니다. */
        fun runtime(
            properties: AppDbProperties,
            repository: AppDatabaseRepository,
            jdbcTemplate: JdbcTemplate,
            transactions: TransactionTemplate,
            jsonMapper: JsonMapper,
            iamSigner: RdsTokenSigner? = null,
            freeStorage: FreeStorageProbe? = null,
            workloadAccess: AppDbWorkloadAccess? = null,
            sampleDataDatabase: String = "",
        ): AppDatabaseService.Runtime {
            require(properties.host.isNotBlank()) { "APP_DB_HOST가 필요합니다." }
            val credentials: AppDbCredentials =
                when (properties.auth) {
                    AppDbAuth.IAM -> {
                        require(properties.rdsInstanceId.isNotBlank()) { "APP_DB_RDS_INSTANCE_ID가 필요합니다." }
                        require(properties.eksCluster.isNotBlank()) { "APP_DB_EKS_CLUSTER가 필요합니다." }
                        require(properties.connectRoleArn.isNotBlank()) { "APP_DB_CONNECT_ROLE_ARN이 필요합니다." }
                        require(properties.backup.bucket.isNotBlank()) { "APP_DB_BACKUP_BUCKET이 필요합니다." }
                        IamAppDbCredentials(properties.host, properties.port, iamSigner ?: IamAppDbCredentials.rdsSigner(properties.region))
                    }
                    AppDbAuth.PASSWORD ->
                        PasswordAppDbCredentials(properties.localPasswordKey, properties.provisionerUser, properties.provisionerPassword)
                }
            val connector = AppDbConnector(properties.host, properties.port, credentials)
            val probe =
                freeStorage ?: when (properties.auth) {
                    AppDbAuth.IAM ->
                        CloudWatchFreeStorageProbe(CloudWatchFreeStorageProbe.createClient(properties.region), properties.rdsInstanceId)
                    AppDbAuth.PASSWORD -> FreeStorageProbe.NOT_MEASURED
                }
            val access =
                workloadAccess ?: when {
                    credentials is IamAppDbCredentials ->
                        PodIdentityWorkloadAccess(
                            PodIdentityWorkloadAccess.createClient(properties.region),
                            properties.eksCluster,
                            properties.connectRoleArn,
                        )
                    credentials is PasswordAppDbCredentials && properties.kubeContext.isNotBlank() ->
                        KubectlSecretWorkloadAccess(
                            properties.kubeContext,
                            credentials,
                            jsonMapper,
                            ProcessKubectlRunner(properties.kubectl),
                        )
                    else -> AppDbWorkloadAccess.None
                }
            return AppDatabaseService.Runtime(
                capacity = AppDbCapacity(jdbcTemplate, transactions, repository, probe, properties.capacity),
                provisioner = AppDbProvisioner(connector, credentials, properties),
                connector = connector,
                tools = PgTools(properties.pgBin, properties.toolTimeout),
                backups = S3AppDbBackupStore(properties.backup, properties.region),
                workloadAccess = access,
                sharedData =
                    properties.sharedDataDatabase
                        .takeIf { it.isNotBlank() }
                        ?.let { SharedDataGrants(connector, properties.provisionerUser, it) },
                sampleData =
                    sampleDataDatabase
                        .takeIf { it.isNotBlank() }
                        ?.let { SharedDataGrants(connector, properties.provisionerUser, it, AppDbEnv.DEV) },
            )
        }
    }
}

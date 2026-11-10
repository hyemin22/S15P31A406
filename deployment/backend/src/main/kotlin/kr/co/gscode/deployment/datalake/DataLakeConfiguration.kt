package kr.co.gscode.deployment.datalake

import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDbAuth
import kr.co.gscode.deployment.appdb.AppDbProperties
import kr.co.gscode.deployment.appdb.PodIdentityWorkloadAccess
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.sampledata.SampleDataProperties
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcTemplate
import tools.jackson.databind.json.JsonMapper

/**
 * Athena·오브젝트 스토리지 연결(ADR 0043)을 설정에 따라 조립합니다. 공용 역할 ARN이 없거나 앱 DB 기능이 운영 IAM 방식이 아니면 꺼집니다.
 * 켜면 필요한 값을 기동할 때 확인합니다.
 */
@Configuration(proxyBeanMethods = false)
class DataLakeConfiguration {
    private val log = LoggerFactory.getLogger(javaClass)

    @Bean
    fun dataLakeService(
        properties: DataLakeProperties,
        appDbProperties: AppDbProperties,
        appDatabaseService: AppDatabaseService,
        deployManifestService: DeployManifestService,
        jdbcTemplate: JdbcTemplate,
        eventPublisher: ApplicationEventPublisher,
        coordinator: kr.co.gscode.deployment.appdb.AppGrantCoordinator,
        jsonMapper: JsonMapper,
        sampleData: SampleDataProperties,
    ): DataLakeService {
        val runtime =
            when {
                !properties.isConfigured -> null
                !appDbProperties.enabled || appDbProperties.auth != AppDbAuth.IAM -> {
                    log.warn("앱 DB 기능이 운영 IAM 방식으로 켜져 있지 않아 Athena·오브젝트 스토리지 연결을 끕니다.")
                    null
                }
                else -> runtime(properties, appDbProperties, jsonMapper, sampleData)
            }
        if (runtime == null) {
            log.info("Athena·오브젝트 스토리지 연결이 꺼져 있습니다(DATA_LAKE_ROLE_ARN).")
        } else {
            log.info(
                "Athena·오브젝트 스토리지 연결을 켭니다. bucket={} glueDatabase={} bytesPerQuery={} dailyQuota={}",
                properties.bucket,
                properties.glueDatabase,
                properties.bytesPerQuery,
                properties.dailyQuota,
            )
            log.info(
                "Athena·오브젝트 스토리지 개발용 샘플: {}",
                runtime.sample?.let { "켬 bucket=${it.bucket} glueDatabase=${it.glueDatabase}" } ?: "꺼짐(SAMPLE_DATA_ROLE_ARN)",
            )
        }
        return DataLakeService(appDatabaseService, deployManifestService, jdbcTemplate, eventPublisher, runtime, coordinator)
    }

    private fun runtime(
        properties: DataLakeProperties,
        appDbProperties: AppDbProperties,
        jsonMapper: JsonMapper,
        sampleData: SampleDataProperties,
    ): DataLakeService.Runtime {
        require(properties.bucket.isNotBlank()) { "DATA_LAKE_BUCKET이 필요합니다." }
        require(properties.resultsBucket.isNotBlank()) { "DATA_LAKE_RESULTS_BUCKET이 필요합니다." }
        require(appDbProperties.eksCluster.isNotBlank()) { "APP_DB_EKS_CLUSTER가 필요합니다." }
        require(appDbProperties.connectRoleArn.isNotBlank()) { "APP_DB_CONNECT_ROLE_ARN이 필요합니다." }
        return DataLakeService.Runtime(
            properties = properties,
            region = appDbProperties.region,
            catalog = GlueAthenaTableCatalog(GlueAthenaTableCatalog.createClient(appDbProperties.region), properties.tableCacheTtl),
            access =
                PodIdentityDataLakeAccess(
                    PodIdentityWorkloadAccess.createClient(appDbProperties.region),
                    appDbProperties.eksCluster,
                    properties.roleArn,
                    appDbProperties.connectRoleArn,
                    jsonMapper,
                ),
            workgroups =
                AwsAthenaWorkgroups(
                    AwsAthenaWorkgroups.createClient(appDbProperties.region),
                    properties.resultsBucket,
                    properties.bytesPerQuery.toBytes(),
                ),
            uploadUsage =
                properties.uploadBlockPolicyArn.takeIf { it.isNotBlank() }?.let {
                    S3ObjectStorageUsage(S3ObjectStorageUsage.createClient(appDbProperties.region))
                },
            uploadBlockPolicy =
                properties.uploadBlockPolicyArn.takeIf { it.isNotBlank() }?.let {
                    IamUploadBlockPolicy(IamUploadBlockPolicy.createClient(), it)
                },
            sample =
                sampleData.roleArn.takeIf { it.isNotBlank() }?.let { roleArn ->
                    require(sampleData.bucket.isNotBlank()) { "SAMPLE_DATA_ROLE_ARN을 쓰려면 SAMPLE_DATA_BUCKET이 필요합니다." }
                    DataLakeService.Sample(
                        bucket = sampleData.bucket,
                        glueDatabase = sampleData.glueDatabase,
                        access =
                            PodIdentityDataLakeAccess(
                                PodIdentityWorkloadAccess.createClient(appDbProperties.region),
                                appDbProperties.eksCluster,
                                roleArn,
                                appDbProperties.connectRoleArn,
                                jsonMapper,
                                PodIdentityDataLakeAccess.SAMPLE_SERVICE_ACCOUNT,
                            ),
                        uploadUsage =
                            sampleData.uploadBlockPolicyArn.takeIf { it.isNotBlank() }?.let {
                                S3ObjectStorageUsage(S3ObjectStorageUsage.createClient(appDbProperties.region))
                            },
                        uploadBlockPolicy =
                            sampleData.uploadBlockPolicyArn.takeIf { it.isNotBlank() }?.let {
                                IamUploadBlockPolicy(IamUploadBlockPolicy.createClient(), it)
                            },
                        uploadAppQuota = sampleData.uploadAppQuota.toBytes(),
                        uploadDailyLimit = sampleData.uploadDailyLimit,
                        uploadMaxFiles = sampleData.uploadMaxFiles,
                    )
                },
        )
    }
}

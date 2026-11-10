package kr.co.gscode.deployment.sampledata

import kr.co.gscode.deployment.appdb.AppDbProperties
import kr.co.gscode.deployment.datalake.DataLakeService
import kr.co.gscode.deployment.datasource.repository.DataSourceRepository
import kr.co.gscode.deployment.shareddata.SharedDataService
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.databind.json.JsonMapper

/** 개발용 샘플 데이터셋(ADR 0054)을 조립합니다. 샘플 버킷이 없으면 내려받기 주소 없이 미리보기만 줍니다. */
@Configuration(proxyBeanMethods = false)
class SampleDataConfiguration {
    private val log = LoggerFactory.getLogger(javaClass)

    @Bean
    fun sampleDataService(
        properties: SampleDataProperties,
        appDbProperties: AppDbProperties,
        dataSourceRepository: DataSourceRepository,
        sharedDataService: SharedDataService,
        dataLakeService: DataLakeService,
        jsonMapper: JsonMapper,
    ): SampleDataService {
        val store = properties.bucket.takeIf { it.isNotBlank() }?.let { S3SampleDataStore(properties, appDbProperties.region) }
        log.info(
            "개발용 샘플 데이터: 샘플 DB={} Athena·오브젝트 스토리지={} 샘플 버킷={}",
            if (sharedDataService.isSampleEnabled) properties.database else "꺼짐(SAMPLE_DATA_DATABASE)",
            if (dataLakeService.isSampleEnabled) "켬" else "꺼짐(SAMPLE_DATA_ROLE_ARN)",
            properties.bucket.ifBlank { "없음(SAMPLE_DATA_BUCKET, 내려받기 주소 없음)" },
        )
        return SampleDataService(properties, dataSourceRepository, sharedDataService, dataLakeService, store, jsonMapper)
    }
}

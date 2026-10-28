package kr.co.gscode.deployment.project.service

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 백엔드가 있는 앱(`FE_BE`·`FE_BE_DB`) pod 하나의 리소스 상한입니다(`gscode.app-resources.*`).
 * 앱마다 상한을 저장하지 않고 앱 차트 기본값을 쓰므로, 운영 관리 배포 정보(`deploy-info`)에 그 기본값을 알려 줍니다.
 * 기본값은 표준 템플릿 `gscode.yaml`의 `resources.limit`(500m, 512Mi)과 같고, 차트 기본값이 바뀌면 이 값을 함께 바꿉니다.
 *
 * @property cpuMillicores CPU 상한(밀리코어)
 * @property memoryMiB 메모리 상한(MiB)
 */
@ConfigurationProperties("gscode.app-resources")
data class AppResourceLimitsProperties(
    val cpuMillicores: Int = 500,
    val memoryMiB: Int = 512,
)

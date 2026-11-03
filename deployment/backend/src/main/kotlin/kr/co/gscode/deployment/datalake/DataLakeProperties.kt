package kr.co.gscode.deployment.datalake

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.util.unit.DataSize
import java.time.Duration

/**
 * Athena 테이블·오브젝트 스토리지 데이터 소스를 앱에 연결하는 설정입니다([ADR 0043](docs/wiki/02-architecture/adr/0043-athena-s3-pod-identity-session-policy.md)).
 *
 * - [roleArn]을 비우면 기능이 꺼지고, 두 종류의 데이터 소스는 지금처럼 등록·심사만 됩니다(읽기 전용 등록 규칙은 그대로).
 * - 앱 DB 기능(`gscode.app-db`)이 운영 IAM 방식으로 켜져 있어야 씁니다. 앱 pod의 Pod Identity 연결을 앱 DB와 함께 쓰기 때문입니다.
 *   로컬 E2E(비밀번호 방식)에는 Athena가 없어 켜지 않습니다.
 * - 값은 Terraform 출력(`data_lake_*`)을 platform-apps 차트 `dataLake`에 넣습니다.
 */
@ConfigurationProperties("gscode.data-lake")
data class DataLakeProperties(
    /** 앱 공개 pod가 맡는 공용 역할 ARN(Terraform 출력 `data_lake_app_role_arn`)입니다. 비우면 기능이 꺼집니다. */
    val roleArn: String = "",
    /** 회사 데이터 버킷입니다. Athena 테이블 위치와 오브젝트 스토리지 데이터 소스는 이 버킷 안이어야 합니다. */
    val bucket: String = "",
    /** 테이블명에 DB를 적지 않은 Athena 테이블이 있는 Glue DB입니다. */
    val glueDatabase: String = "gscode_data",
    /** Athena 조회 결과 버킷입니다. 앱마다 `app-<앱 ID>/` 아래만 쓰고 읽습니다. */
    val resultsBucket: String = "",
    /** 앱 작업 그룹(`gscode-app-<앱 ID>`)의 조회 1회 스캔 한도입니다. 넘으면 Athena가 그 조회를 실패시킵니다(1겹, ADR 0043 4절). */
    val bytesPerQuery: DataSize = DataSize.ofMegabytes(100),
    /**
     * 앱 하나의 하루(한국 시간) Athena 과금량 한도입니다. 넘으면 그 앱의 작업 그룹을 끄고 다음 날 다시 켭니다(2겹).
     * 조회마다 최소 10MB로 세므로 5GB는 약 500건입니다.
     */
    val dailyQuota: DataSize = DataSize.ofGigabytes(5),
    /**
     * 오브젝트 스토리지 업로드 차단 정책 ARN(Terraform 출력 `data_lake_upload_block_policy_arn`)입니다. 비우면 업로드 한도를 세지 않습니다.
     * 쓰기 권한으로 승인된 폴더마다 아래 세 한도 중 하나라도 넘으면 그 폴더의 업로드를 막습니다(ADR 0043 4절).
     */
    val uploadBlockPolicyArn: String = "",
    /** 폴더 전체 용량(지난 버전 포함) 한도입니다. */
    val uploadFolderQuota: DataSize = DataSize.ofGigabytes(1),
    /** 폴더 하나의 하루(한국 시간) 업로드 수 한도입니다. */
    val uploadDailyLimit: Long = 1000,
    /** 폴더 파일 수(지난 버전 포함) 한도입니다. 세는 목록 요청을 한 번에 10번 안쪽으로 묶습니다. */
    val uploadMaxFiles: Long = 10_000,
    /** Glue 테이블 위치를 다시 읽기 전까지 기억하는 시간입니다. 주기 정리가 Glue 요청을 무료 범위 안에서 쓰게 합니다. */
    val tableCacheTtl: Duration = Duration.ofMinutes(10),
) {
    val isConfigured: Boolean get() = roleArn.isNotBlank()
}

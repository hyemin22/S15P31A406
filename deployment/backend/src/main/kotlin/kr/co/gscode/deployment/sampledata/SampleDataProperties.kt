package kr.co.gscode.deployment.sampledata

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.util.unit.DataSize
import java.time.Duration

/**
 * 데이터 소스의 개발용 샘플 데이터셋 설정입니다([ADR 0056](docs/wiki/02-architecture/adr/0056-dev-sample-datasets.md)).
 *
 * - 샘플은 관리자(사람)가 샘플 DB·버킷·Glue DB에 직접 넣습니다. 배포 플랫폼은 확인용 pod에 연결하고 로컬 개발에 내려받기 주소를 줍니다.
 * - [database]를 비우면 공용 PostgreSQL 샘플이 꺼집니다. 앱 DB 기능(`gscode.app-db`)이 켜져 있어야 합니다.
 * - [roleArn]을 비우면 Athena·오브젝트 스토리지 샘플이 꺼집니다. Athena·오브젝트 스토리지 연결(`gscode.data-lake`)이 켜져 있어야 합니다.
 * - [bucket]을 비우면 내려받기(DS-06)가 미리보기만 줍니다. 로컬 E2E는 [endpoint]로 SeaweedFS를 씁니다.
 */
@ConfigurationProperties("gscode.sample-data")
data class SampleDataProperties(
    /** 공용 PostgreSQL 샘플 DB(같은 서버, 운영·로컬 `gscode_data_sample`)입니다. */
    val database: String = "",
    /** 샘플 버킷(Terraform 출력 `sample_data_bucket`)입니다. Athena 샘플 테이블 데이터, 오브젝트 스토리지 샘플, 앱별 쓰기 공간, 내보낸 CSV를 둡니다. */
    val bucket: String = "",
    /** Athena 샘플 테이블이 있는 Glue DB입니다. */
    val glueDatabase: String = "gscode_data_sample",
    /** 확인용 pod(`dev-rw`)가 맡는 샘플 공용 역할 ARN(Terraform 출력 `sample_data_app_role_arn`)입니다. */
    val roleArn: String = "",
    /** 로컬 E2E만: S3 호환 저장소 주소입니다. 비우면 AWS S3입니다. */
    val endpoint: String = "",
    val accessKey: String = "",
    val secretKey: String = "",
    /** 내려받기 주소(S3 presigned URL)를 쓸 수 있는 시간입니다. */
    val downloadUrlTtl: Duration = Duration.ofMinutes(15),
    /** 공용 PostgreSQL 샘플을 CSV로 내보낼 때 최대 행 수입니다. */
    val exportMaxRows: Int = 10_000,
    /** 미리보기 행 수입니다. MCP 응답 한도(약 4KB) 안에 들게 작게 둡니다. */
    val previewRows: Int = 20,
    /** 한 번에 내려받기 주소를 줄 파일 수입니다. */
    val maxFiles: Int = 20,
    /**
     * 샘플 공용 역할에 붙은 업로드 차단 정책 ARN(Terraform 출력 `sample_data_upload_block_policy_arn`)입니다. 비우면 앱별 공간 업로드 한도를 세지 않습니다.
     * 확인용 pod의 앱별 공간마다 아래 세 한도 중 하나라도 넘으면 그 앱 공간의 업로드를 막습니다(ADR 0056 2절).
     */
    val uploadBlockPolicyArn: String = "",
    /** 앱별 공간 하나의 용량(지난 버전 포함) 한도입니다. */
    val uploadAppQuota: DataSize = DataSize.ofMegabytes(200),
    /** 앱별 공간 하나의 하루(한국 시간) 업로드 수 한도입니다. */
    val uploadDailyLimit: Long = 500,
    /** 앱별 공간 하나의 파일 수(지난 버전 포함) 한도입니다. 세는 목록 요청을 한 번에 두 번 안쪽으로 묶습니다. */
    val uploadMaxFiles: Long = 2_000,
) {
    val hasBucket: Boolean get() = bucket.isNotBlank()

    companion object {
        /** 오브젝트 스토리지 샘플을 두는 접두사입니다. 실제 버킷의 경로가 그대로 이어 붙습니다. */
        const val OBJECTS_PREFIX = "objects/"

        /** 공용 PostgreSQL 샘플을 내보낸 CSV를 두는 접두사입니다(1일 뒤 삭제). */
        const val EXPORTS_PREFIX = "exports/"

        /** 앱별 공간들을 두는 접두사입니다. 업로드를 모두 막을 때 이 아래만 막습니다. */
        const val APPS_PREFIX = "apps/"

        /** 확인용 pod가 쓰는 앱별 공간입니다(`apps/app-<앱 ID>/objects/`, 7일 뒤 삭제). */
        fun appSpacePrefix(appId: Long): String = "${APPS_PREFIX}app-$appId/$OBJECTS_PREFIX"
    }
}

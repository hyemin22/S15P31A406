package kr.co.gscode.deployment.applog

import kr.co.gscode.deployment.manifest.RouteEnv
import kr.co.gscode.deployment.project.domain.AppType
import java.time.OffsetDateTime

/**
 * LOG-01 앱 로그입니다. AI 도구가 한 번에 읽도록 앱·환경·이미지, 중요도별 건수, 같은 오류를 묶은 최근 로그를 함께 줍니다.
 *
 * @property imageName 지금 그 환경에 배포된 이미지. 이 이미지의 로그만 담습니다.
 * @property counts 기간 안의 중요도별 줄 수. [level]과 관계없이 모든 중요도를 셉니다.
 * @property entries 같은 오류를 묶은 로그. 마지막 시각이 최근인 것부터이고 비밀값은 가렸습니다.
 * @property scannedLines 묶기 전에 읽은 줄 수(최대 limit)
 * @property truncated 기간 안의 로그가 limit줄보다 많아 오래된 줄을 읽지 않았을 수 있으면 true
 */
data class AppLogsResponse(
    val projectId: Long,
    val projectName: String,
    val appType: AppType,
    val env: RouteEnv,
    val imageName: String,
    val range: String,
    val level: AppLogLevelFilter,
    val from: OffsetDateTime,
    val to: OffsetDateTime,
    val counts: Map<AppLogLevel, Long>,
    val entries: List<AppLogEntryResponse>,
    val scannedLines: Int,
    val truncated: Boolean,
)

/**
 * 같은 오류를 묶은 로그 항목입니다.
 *
 * @property source `BE`(서버) 또는 `FE`(브라우저 오류를 백엔드가 받아 남긴 것, 가드레일 G-12)
 * @property message 최대 1,000자
 * @property stackTrace 예외 줄마다 위치 몇 줄만 남긴 예외 스택. 최대 약 4,000자, 없으면 null
 * @property count 기간 안에서 읽은 줄 가운데 같은 오류의 횟수
 */
data class AppLogEntryResponse(
    val level: AppLogLevel,
    val source: String,
    val logger: String?,
    val message: String,
    val stackTrace: String?,
    val count: Int,
    val firstAt: OffsetDateTime,
    val lastAt: OffsetDateTime,
)

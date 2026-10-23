package kr.co.gscode.management.global.leader

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 리더 선출 설정입니다(`gscode.leader.*`, 기능 명세서 0.7).
 *
 * @property lockKey PostgreSQL advisory lock 키. 같은 DB를 쓰는 다른 모듈의 키(인증 서버 290029, 배포 플랫폼 1490149)와 겹치지 않아야 합니다.
 */
@ConfigurationProperties("gscode.leader")
data class LeaderElectionProperties(
    val lockKey: Long,
)

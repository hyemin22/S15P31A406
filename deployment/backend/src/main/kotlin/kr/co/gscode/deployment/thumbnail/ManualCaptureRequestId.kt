package kr.co.gscode.deployment.thumbnail

import kr.co.gscode.deployment.deploy.domain.DeploymentId
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 「자동으로 찍기」(PROJ-15, S15P31A406-291)로 실행한 촬영의 요청 ID입니다. 촬영 결과(HOOK-03)가 이 ID로 오면 직접 올린 썸네일도 바꿉니다.
 *
 * 촬영 Job과 HOOK-03이 받는 배포 ID 형식(`{프로젝트 ID}-{16진수 32자리}`)을 그대로 지켜 Jenkins는 바꾸지 않습니다. 16진수 32자리는
 * 요청 시각(초, 8자리)과 서명(24자리)입니다. 서명은 촬영 토큰 비밀키로 만든 HMAC-SHA256이고 프로젝트 ID, 요청 시각, 요청할 때의 썸네일 키를
 * 묶습니다. 그래서
 *
 * - 배포 뒤 자동 촬영(무작위 배포 ID)은 이 ID로 볼 수 없어 직접 올린 썸네일을 바꾸지 못합니다.
 * - 요청한 뒤 썸네일이 바뀌었으면(그 사이 이미지를 다시 올림) 서명이 맞지 않아 나중에 올린 이미지를 지키고, 자동 촬영 규칙만 따릅니다.
 * - [VALID_FOR]가 지난 결과는 직접 올린 썸네일을 바꾸지 않습니다. 촬영 토큰(10분)과 업로드 재시도를 넉넉히 덮는 시간입니다.
 *
 * 서명을 확인하므로 DB에 요청을 기록하지 않고, 어느 pod가 결과를 받아도 같습니다.
 */
object ManualCaptureRequestId {
    val VALID_FOR: Duration = Duration.ofMinutes(15)

    /** pod 사이 시계 차이로 요청 시각이 조금 미래여도 받습니다. */
    private val CLOCK_SKEW: Duration = Duration.ofMinutes(1)
    private const val DOMAIN = "gscode-thumbnail-manual-capture-v1"
    private const val TIME_HEX = 8
    private const val MAC_HEX = 24

    fun issue(
        key: String,
        projectId: Long,
        thumbnailKey: String?,
        now: Instant,
    ): DeploymentId {
        val issuedAt = "%08x".format(now.epochSecond)
        return checkNotNull(DeploymentId.parse("$projectId-$issuedAt${mac(key, projectId, issuedAt, thumbnailKey)}"))
    }

    /** [requestId]가 지금 썸네일([thumbnailKey])일 때 [VALID_FOR] 안에 만든 수동 촬영 요청이면 true입니다. 키가 없으면 늘 false입니다. */
    fun matches(
        key: String,
        requestId: DeploymentId,
        thumbnailKey: String?,
        now: Instant,
    ): Boolean {
        if (key.isEmpty()) return false
        val hex = requestId.value.substringAfter('-')
        val issuedAt = hex.take(TIME_HEX)
        val age = Duration.between(Instant.ofEpochSecond(issuedAt.toLong(16)), now)
        if (age < CLOCK_SKEW.negated() || age > VALID_FOR) return false
        val expected = mac(key, requestId.projectId, issuedAt, thumbnailKey)
        return MessageDigest.isEqual(expected.toByteArray(), hex.substring(TIME_HEX).toByteArray())
    }

    private fun mac(
        key: String,
        projectId: Long,
        issuedAt: String,
        thumbnailKey: String?,
    ): String {
        val hmac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256")) }
        val digest = hmac.doFinal("$DOMAIN\n$projectId\n$issuedAt\n${thumbnailKey.orEmpty()}".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(MAC_HEX)
    }
}

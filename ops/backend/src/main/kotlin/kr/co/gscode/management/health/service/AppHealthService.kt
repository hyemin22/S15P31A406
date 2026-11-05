package kr.co.gscode.management.health.service

import jakarta.persistence.EntityManager
import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.AppHealth
import kr.co.gscode.management.health.domain.AppHealthId
import kr.co.gscode.management.health.domain.AppHealthStatus
import kr.co.gscode.management.health.domain.HealthAlert
import kr.co.gscode.management.health.domain.HealthCheckTarget
import kr.co.gscode.management.health.repository.AppHealthRepository
import kr.co.gscode.management.notification.service.NotificationMessage
import kr.co.gscode.management.notification.service.NotificationRecipients
import kr.co.gscode.management.notification.service.NotificationSender
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * 앱·환경별 헬스 상태(`app_health`)를 바꾸고 읽습니다(기능 명세서 9.1.4, 9.1.5).
 * 헬스체크 결과를 남기고 장애·복구 알림을 같은 트랜잭션에서 보내므로, 알림 발송 여부(`alert_sent`)와 플랫폼 알림이 함께 커밋됩니다.
 * 리더가 바뀌어도 같은 장애 알림이 두 번 가지 않습니다. 재시작(정리)은 [markStarting]과 [healthOf]로 기동을 확인합니다.
 */
@Service
@Transactional(readOnly = true)
class AppHealthService(
    private val appRepository: AppRepository,
    private val appHealthRepository: AppHealthRepository,
    private val notificationSender: NotificationSender,
    private val entityManager: EntityManager,
    private val clock: Clock,
) {
    /**
     * 헬스체크 결과 하나를 남긴다. 처음 검사하는 환경(첫 배포)은 기동 중으로 시작한다.
     * 재시작 작업 중이면 상태만 남기고 장애·복구 알림은 보내지 않는다. 결과는 그 작업의 알림으로 알린다.
     *
     * @param target 검사한 앱 환경
     * @param url 검사 주소. 알림에 넣는다.
     * @param success 검사가 성공했는지
     * @param at 검사한 시각
     */
    @Transactional
    fun record(
        target: HealthCheckTarget,
        url: String,
        success: Boolean,
        at: OffsetDateTime,
    ) {
        // 중단·재시작 실패와 같은 앱 잠금을 잡고 재확인하여 늦게 끝난 검사가 지운 헬스를 되살리지 않게 한다.
        // 다른 작업(배포 플랫폼의 승인·DB 전환 등)이 앱 행을 잡고 있으면 기다리지 않고 이번 결과를 버린다. 기다리면 검사 스레드와
        // DB 연결이 함께 묶여 다른 앱의 검사까지 밀린다. 다음 주기(1분)에 다시 검사한다(S15P31A406-525).
        val locked =
            entityManager
                .createNativeQuery("SELECT app_id FROM app WHERE app_id = :appId FOR UPDATE SKIP LOCKED")
                .setParameter("appId", target.appId)
                .resultList
        if (locked.isEmpty()) return
        val app = entityManager.find(App::class.java, target.appId) ?: return
        if (appHealthRepository.isHealthChecked(target.appId) != true) return
        val health = lockOrCreate(target.appId, target.env, at) { app }
        if (at.isBefore(health.changedAt)) return
        val alert = health.recordCheck(success, at, notify = !target.operationInProgress) ?: return
        // 확인용(DEV) 주소는 만드는 중인 화면이라 외부로 보내지 않고 플랫폼 알림만 남깁니다(S15P31A406-444).
        if (target.env == AppEnv.PROD) {
            notificationSender.send(message(app, target, alert, at), recipients(app, target.env))
        } else {
            notificationSender.record(message(app, target, alert, at), recipients(app, target.env))
        }
    }

    /**
     * 환경을 기동 중으로 바꾼다. 재시작이 실행을 다시 켠 뒤 부른다.
     * 이후 헬스체크가 첫 성공에 정상으로, 기동 유예(5분)가 지나도 성공이 없으면 장애로 바꾼다.
     *
     * [unlessChangedSince]가 있으면 그 시각 이후에 상태가 바뀐 환경은 그대로 둔다. 리더가 바뀌어 작업을 처음 단계부터 다시 실행할 때,
     * 이미 기동 중이거나 정상이 된 환경을 다시 기동 중으로 되돌리지 않기 위해서다.
     *
     * @param appId 앱 ID
     * @param env 다시 켠 환경
     * @param unlessChangedSince 작업 시작 시각. null이면 항상 기동 중으로 바꾼다
     */
    @Transactional
    fun markStarting(
        appId: Long,
        env: AppEnv,
        unlessChangedSince: OffsetDateTime? = null,
    ) {
        val now = OffsetDateTime.now(clock)
        val health = lockOrCreate(appId, env, now) { appRepository.getReferenceById(appId) }
        if (unlessChangedSince != null && !health.changedAt.isBefore(unlessChangedSince)) return
        health.markStarting(now)
    }

    /**
     * 앱의 헬스 기록을 지운다. 중단을 마칠 때 부른다. 중단된 앱은 헬스체크하지 않으므로 기록이 그대로 남는데,
     * 공개 승인으로 다시 운영되면(S15P31A406-399) 재시작([markStarting])을 거치지 않아 중단 전 장애·알림 여부를 이어받는다.
     * 지우면 다시 운영될 때 첫 검사가 기동 중으로 새로 시작한다(기동 유예 5분).
     *
     * @param appId 앱 ID
     */
    @Transactional
    fun forget(appId: Long) {
        appHealthRepository.deleteAllByAppId(appId)
    }

    /**
     * 환경의 헬스 상태를 조회한다.
     *
     * @param appId 앱 ID
     * @param env 환경
     * @return 저장된 헬스 상태. 한 번도 검사하지 않았으면 null
     */
    fun healthOf(
        appId: Long,
        env: AppEnv,
    ): AppHealthStatus? = appHealthRepository.findById(AppHealthId(appId, env)).orElse(null)?.health

    /** 헬스 행을 잠그고 읽는다. 없으면(첫 검사) [at]부터 기동 중인 행을 만든다. */
    private fun lockOrCreate(
        appId: Long,
        env: AppEnv,
        at: OffsetDateTime,
        app: () -> App,
    ): AppHealth =
        appHealthRepository.findWithLockById(AppHealthId(appId, env))
            ?: AppHealth(app(), env, at).also(entityManager::persist)

    private fun message(
        app: App,
        target: HealthCheckTarget,
        alert: HealthAlert,
        at: OffsetDateTime,
    ): NotificationMessage =
        when (alert) {
            is HealthAlert.Unhealthy ->
                NotificationMessage.forApp(
                    NotificationMessage.title("장애", app.name, target.env.name),
                    "${addressLabel(target.env)}가 ${format(at)}부터 열리지 않습니다.",
                    target.appId,
                )
            is HealthAlert.Recovered ->
                NotificationMessage.forApp(
                    NotificationMessage.title("복구", app.name, target.env.name),
                    "${addressLabel(target.env)}가 ${format(at)}에 다시 열렸습니다(${durationText(alert.unhealthySince, at)} 동안 장애).",
                    target.appId,
                )
        }

    // PROD는 담당자와 모든 관리자, DEV는 담당자만 받습니다. 퇴사한 담당자의 DEV 알림은 관리자에게 돌리지 않습니다(9.1.5).
    private fun recipients(
        app: App,
        env: AppEnv,
    ): NotificationRecipients =
        if (env == AppEnv.PROD) {
            NotificationRecipients(listOf(app.owner), admins = true)
        } else {
            NotificationRecipients(listOf(app.owner), redirectInactiveOwnersToAdmins = false)
        }

    /** 장애·복구 알림의 주소 이름입니다. 포털 화면의 「공개 주소」「확인용 주소」와 맞춥니다. */
    private fun addressLabel(env: AppEnv): String = if (env == AppEnv.PROD) "공개 주소" else "확인용 주소"

    private fun format(at: OffsetDateTime): String = at.atZoneSameInstant(clock.zone).format(TIME_FORMAT)

    private fun durationText(
        from: OffsetDateTime,
        to: OffsetDateTime,
    ): String {
        val minutes = Duration.between(from, to).toMinutes()
        return when {
            minutes < 1 -> "1분 미만"
            minutes < 60 -> "${minutes}분"
            else -> "${minutes / 60}시간 ${minutes % 60}분"
        }
    }

    private companion object {
        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }
}

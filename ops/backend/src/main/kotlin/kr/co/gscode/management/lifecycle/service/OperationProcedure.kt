package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.lifecycle.client.DeploymentPendingException
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import org.slf4j.Logger
import java.time.Duration

/**
 * 작업 하나의 절차(예: 중지 9.3.6). 빈으로 등록하면 [OperationExecutor]가 [operation]의 시작 기록을 가져가 [steps]를 차례로 실행하고,
 * 모두 끝나면 [complete]로 마무리한다.
 *
 * 단계 진행 위치는 리더의 메모리에만 있다. 리더가 바뀌면 새 리더가 처음 단계부터 다시 실행하므로, 각 단계는 다시 실행해도 안전해야 한다
 * (이미 끝났으면 확인 후 통과, 기능 명세서 0.7).
 */
interface OperationProcedure {
    val operation: Operation

    val steps: List<OperationStep>

    /**
     * 모든 단계가 끝난 뒤 앱 행을 잠근 트랜잭션 안에서 부른다. 앱 상태를 바꾸고, 성공 기록에 남길 값을 돌려준다.
     * 성공 기록은 실행기가 시작 기록과 같은 수행자로 남긴다.
     *
     * @param operation 진행 중인 작업
     * @return 성공 기록에 남길 값
     */
    fun complete(operation: RunningOperation): Completion

    /**
     * 작업이 실패로 닫힐 때, 실패 기록을 남긴 트랜잭션 안에서 부른다(앱 행 잠금 유지). 실패 알림처럼 기록과 함께 커밋할 일을 한다.
     *
     * @param operation 실패한 작업
     * @param failedStep 실패한 단계 이름
     * @param detail 원인
     */
    fun failed(
        operation: RunningOperation,
        failedStep: String,
        detail: String,
    ) = Unit

    /**
     * 실패 기록에 남길 백업 S3 키. 다시 시작한 작업이 앞서 만든 백업을 다시 쓸 수 있게 한다(폐기 9.3.9).
     *
     * @param operation 실패한 작업
     * @return 백업 키. 없으면 null
     */
    fun failureBackupKey(operation: RunningOperation): String? = null
}

/**
 * 절차의 한 단계.
 *
 * @property name 실패 단계 이름(API 명세서 `failedStep` 값, 예: `BACKUP`)
 * @property run 단계 실행. 외부 호출 실패는 예외 대신 [StepResult]로 돌려준다
 */
class OperationStep(
    val name: String,
    val run: (RunningOperation) -> StepResult,
)

/** 단계 하나의 결과. */
sealed interface StepResult {
    /** 다음 단계로 간다. */
    data object Next : StepResult

    /** 작업을 실패로 닫는다. 실패 기록의 `failed_step`은 단계 이름, `detail`은 [detail]이다. 되돌릴 것이 있으면 단계가 먼저 되돌린다. */
    data class Fail(
        val detail: String,
    ) : StepResult

    /** 작업을 열어 둔 채 [after] 뒤에 이 단계부터 다시 실행한다(예: 실행 정지·권한 회수 실패, 기동 대기). */
    data class Retry(
        val reason: String,
        val after: Duration = DEFAULT_RETRY_DELAY,
    ) : StepResult

    companion object {
        val DEFAULT_RETRY_DELAY: Duration = Duration.ofMinutes(1)
    }
}

/**
 * 단계 안의 외부 호출을 실행하고 성공하면 다음 단계로 간다. 예외가 나면 원인을 로그에만 남기고 [failure] 설명으로 [onFailure] 결과를 정한다.
 * 실패 기록의 설명은 화면(OPS-10)에 그대로 보이므로 예외 메시지(내부 주소, SQL 등)를 넣지 않는다.
 * 배포 플랫폼이 앞 단계를 기다린다고 답한 것([DeploymentPendingException])은 실패가 아니므로 스택 없이 WARN 한 줄로 남기고, 결과는 같게 [onFailure]로 정한다.
 */
internal inline fun Logger.callStep(
    operation: RunningOperation,
    failure: String,
    onFailure: (String) -> StepResult = { StepResult.Fail(it) },
    block: () -> Unit,
): StepResult =
    try {
        block()
        StepResult.Next
    } catch (e: DeploymentPendingException) {
        warn("{}. appId={} reason={}", failure, operation.appId, e.reason)
        onFailure(failure)
    } catch (e: Exception) {
        error("{}. appId={}", failure, operation.appId, e)
        onFailure(failure)
    }

/**
 * 성공 기록에 남길 값.
 *
 * @property backupKey 백업 S3 키(`DISPOSED`는 만든 백업, `RESTORED`는 되살린 백업)
 */
data class Completion(
    val detail: String? = null,
    val backupKey: String? = null,
    val purged: Boolean = false,
)

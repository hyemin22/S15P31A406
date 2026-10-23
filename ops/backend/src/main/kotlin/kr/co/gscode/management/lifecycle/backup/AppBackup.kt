package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.RunningOperation

/**
 * 중지 전 백업(기능 명세서 9.3.5). 백업은 S3 `backup/{projectId}/{yyyyMMddHHmmss}.dump`에 두고, 실패하면 예외를 던진다.
 * 대상이 [BackupTarget.NONE]인 앱에는 부르지 않는다.
 */
interface AppBackup {
    /**
     * 사전 점검(9.3.6 3단계): 백업 대상에 접속할 수 있는지, S3에 쓸 수 있는지 확인한다.
     *
     * @param appId 앱 ID
     * @param target 백업 대상
     */
    fun precheck(
        appId: Long,
        target: BackupTarget,
    )

    /**
     * 백업하고 검증한 뒤 S3 키를 돌려준다. 리더가 바뀌면 절차를 처음부터 다시 실행하므로,
     * 같은 작업에서 이미 만든 백업이 있으면 새로 만들지 않고 그 키를 돌려준다.
     *
     * @param operation 진행 중인 중지 작업
     * @param target 백업 대상
     * @return 백업 S3 키
     */
    fun backup(
        operation: RunningOperation,
        target: BackupTarget,
    ): String

    /**
     * 작업에서 만든 백업의 S3 키를 조회한다.
     *
     * @param operation 진행 중인 중지 작업
     * @return 백업 S3 키. 없으면 null
     */
    fun findBackup(operation: RunningOperation): String?

    /**
     * 폐기한 앱의 백업 객체(`backup/{projectId}/`) 모두에 태그 `disposed=true`를 단다(9.3.9). S3 수명 주기가 태그 기준 90일 뒤 지운다.
     * 이미 태그가 있거나 백업이 없으면 그대로 성공한다.
     *
     * @param appId 앱 ID
     */
    fun tagDisposed(appId: Long)
}

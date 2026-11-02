package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.RunningOperation

/**
 * 폐기 전 백업(기능 명세서 9.3.5)과 백업 복구(9.3.12). 폐기 절차(9.3.9)가 데이터를 지우기 직전에 한 번 만들고, 복구 절차가 되살린다. 백업은 S3 `backup/{projectId}/{yyyyMMddHHmmss}.dump`에 두고, 실패하면 예외를 던진다.
 * 대상이 [BackupTarget.NONE]인 앱에는 부르지 않는다.
 */
interface AppBackup {
    /** 정상 복구한 중단 백업을 정리한다. 이전 백업 구현은 기존 보관 정책을 따른다. */
    fun deleteRestored(
        appId: Long,
        key: String,
    ) = Unit

    /**
     * 사전 점검(9.3.9 폐기 2단계): 백업 대상에 접속할 수 있는지, S3에 쓸 수 있는지 확인한다.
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
     * @param operation 진행 중인 폐기 작업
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
     * @param operation 진행 중인 폐기 작업
     * @return 백업 S3 키. 없으면 null
     */
    fun findBackup(operation: RunningOperation): String?

    /**
     * 복구 사전 점검(9.3.12): 백업 파일이 있는지, 되살릴 테이블을 다른 앱이 쓰지 않는지 확인한다.
     *
     * @param appId 앱 ID
     * @param key 되살릴 백업 S3 키
     * @param target 백업 대상
     */
    fun precheckRestore(
        appId: Long,
        key: String,
        target: BackupTarget,
    )

    /**
     * 백업으로 앱 데이터를 되살린다. 테이블을 지우고 다시 만드는 한 트랜잭션이라, 실패하면 바뀌지 않고 다시 실행해도 같은 결과다.
     *
     * @param appId 앱 ID
     * @param key 되살릴 백업 S3 키
     * @param target 백업 대상
     */
    fun restore(
        appId: Long,
        key: String,
        target: BackupTarget,
    )
}

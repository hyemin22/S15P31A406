package kr.co.gscode.management.global.leader

/**
 * 리더 판단(기능 명세서 0.7). 백엔드는 1대로 띄우지만 배포 교체 중 옛·새 인스턴스가 잠깐 함께 돌 수 있어,
 * 헬스체크·배치·비동기 작업은 리더 한 대만 실행한다. 실행할 때마다 이 값을 확인하고, 리더가 아니면 실행하지 않는다.
 * 구현은 [AdvisoryLockLeaderElection]이다.
 */
fun interface LeaderElection {
    /**
     * 이 인스턴스가 지금 리더인지 확인한다.
     *
     * @return 리더면 true
     */
    fun isLeader(): Boolean
}

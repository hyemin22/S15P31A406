package kr.co.gscode.management.global.leader

import org.springframework.stereotype.Component

/**
 * 리더 판단(기능 명세서 0.7). 백엔드는 여러 대로 돌고, 헬스체크·배치·비동기 작업은 리더 한 대만 실행한다.
 * 실행할 때마다 이 값을 확인하고, 리더가 아니면 실행하지 않는다.
 */
fun interface LeaderElection {
    /**
     * 이 인스턴스가 지금 리더인지 확인한다.
     *
     * @return 리더면 true
     */
    fun isLeader(): Boolean
}

/** 한 대만 띄울 때(로컬)의 리더 판단. 항상 리더다. 리더 선출(Kubernetes Lease)을 만들면 그 구현으로 바꾼다. */
@Component
class AlwaysLeader : LeaderElection {
    override fun isLeader(): Boolean = true
}

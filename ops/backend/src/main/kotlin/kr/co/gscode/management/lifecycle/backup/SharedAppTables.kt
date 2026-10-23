package kr.co.gscode.management.lifecycle.backup

/**
 * 공용 PostgreSQL의 앱 전용 테이블(`FE_BE`의 백업 대상, 기능 명세서 9.3.5). 생성은 배포 플랫폼이, 백업·삭제는 운영 관리가 맡는다(미결 9).
 * 백업(`pg_dump`)과 같은 관리 계정을 쓴다.
 */
interface SharedAppTables {
    /**
     * 앱 전용 테이블을 모두 지운다(폐기, 9.3.9). 이미 없으면 그대로 성공하고, 실패하면 예외를 던진다.
     *
     * @param appId 앱 ID
     */
    fun drop(appId: Long)
}

package kr.co.gscode.management.service.client

/**
 * 배포 플랫폼의 프로젝트 API입니다(기능 명세서 9.1.8·9.4.4). 담당자 열은 배포 플랫폼이 관리하므로 운영 관리는 이 API로만 바꿉니다.
 * 같은 요청을 두 번 보내도 안전해야 하고, 실패하면 예외를 던집니다.
 */
interface DeploymentProjectClient {
    /**
     * 프로젝트 소유자(담당 현업자)를 바꾼다(PROJ-06, `PATCH /projects/{projectId}/owner`).
     *
     * @param projectId 앱 ID
     * @param ownerId 새 담당자 회원 ID
     * @throws kr.co.gscode.management.global.exception.BusinessException 요청이 실패했을 때 (502, ERR-COMMON-07)
     */
    fun changeOwner(
        projectId: Long,
        ownerId: Long,
    )
}

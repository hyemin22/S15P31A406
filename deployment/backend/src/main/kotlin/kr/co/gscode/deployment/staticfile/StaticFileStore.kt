package kr.co.gscode.deployment.staticfile

/** 정적 앱 파일 저장소입니다. 운영은 AWS S3, 로컬은 SeaweedFS이고, 테스트는 가짜로 바꿉니다. */
interface StaticFileStore {
    /** 버킷 설정이 없으면 false이고, 그때는 아무것도 지우지 않습니다. */
    val isEnabled: Boolean

    /**
     * [directory] 아래(`<directory>/` 로 시작하는 키) 파일을 모두 지우고 지운 개수를 돌려줍니다.
     * 지울 파일이 없으면 0을 돌려주므로 같은 요청을 다시 해도 안전합니다. 실패하면 ERR-COMMON-07(502)을 던집니다.
     */
    fun deleteDirectory(directory: String): Int
}

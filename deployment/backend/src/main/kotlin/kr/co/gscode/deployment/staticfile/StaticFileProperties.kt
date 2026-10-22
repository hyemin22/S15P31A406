package kr.co.gscode.deployment.staticfile

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 정적 앱 파일 버킷 설정입니다([ADR 0017](docs/wiki/02-architecture/adr/0017-platform-deletes-static-files-with-aws-sdk.md)).
 * Jenkins가 `<앱 Job>/sha256-<digest>/` 아래에 올린 파일을 프로젝트를 삭제할 때 지웁니다. 버킷 이름이 없으면 지우지 않습니다.
 *
 * - 운영(EKS)은 [endpoint]와 키를 비우고 Pod Identity(기본 자격 증명)로 AWS S3에 접근합니다.
 * - 로컬은 SeaweedFS 주소와 키를 넣고 경로 방식(path-style)으로 접근합니다.
 */
@ConfigurationProperties("gscode.static-files")
data class StaticFileProperties(
    /** 정적 앱 파일 버킷입니다. 운영은 `<이름>-static-<계정 ID>`, 로컬은 `gscode-static`입니다. */
    val bucket: String = "",
    /** S3 호환 저장소 주소입니다. 비우면 AWS S3를 씁니다. */
    val endpoint: String = "",
    val region: String = "ap-northeast-2",
    /** 접근 키입니다. 비우면 기본 자격 증명(Pod Identity 등)을 씁니다. */
    val accessKey: String = "",
    val secretKey: String = "",
) {
    val isEnabled: Boolean
        get() = bucket.isNotBlank()
}

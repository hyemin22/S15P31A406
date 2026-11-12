package kr.co.gscode.deployment.global.error

import org.springframework.http.HttpStatus

/**
 * API 명세의 오류 코드 목록입니다(docs/wiki/02-architecture/api-spec.md#오류-코드).
 * 메시지는 명세의 이름과 같은 문구를 씁니다. 기능을 구현하면서 해당 분류의 코드를 추가합니다.
 */
enum class ErrorCode(
    val status: HttpStatus,
    val code: String,
    val message: String,
) {
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "ERR-COMMON-01", "잘못된 요청입니다."),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "ERR-COMMON-02", "로그인이 필요합니다."),
    FORBIDDEN(HttpStatus.FORBIDDEN, "ERR-COMMON-03", "요청한 자원에 대한 접근 권한이 없습니다."),
    ENDPOINT_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-COMMON-04", "Endpoint가 존재하지 않습니다."),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "ERR-COMMON-05", "알 수 없는 오류가 발생했습니다."),
    NOT_IMPLEMENTED(HttpStatus.NOT_IMPLEMENTED, "ERR-COMMON-06", "해당 기능은 아직 구현되지 않았습니다."),
    EXTERNAL_SYSTEM_ERROR(HttpStatus.BAD_GATEWAY, "ERR-COMMON-07", "외부 시스템 연동에 실패했습니다."),

    PROJECT_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-PROJ-01", "요청한 프로젝트를 찾을 수 없습니다."),
    PROJECT_NAME_DUPLICATED(HttpStatus.CONFLICT, "ERR-PROJ-02", "이미 사용 중인 프로젝트 이름입니다."),
    TEMPLATE_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-PROJ-03", "요청한 템플릿을 찾을 수 없습니다."),
    PROJECT_DOMAIN_DUPLICATED(HttpStatus.CONFLICT, "ERR-PROJ-04", "이미 사용 중인 도메인입니다."),
    DATA_SOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-PROJ-05", "요청한 데이터 소스를 찾을 수 없습니다."),
    PROJECT_LIMIT_EXCEEDED(HttpStatus.CONFLICT, "ERR-PROJ-06", "만들 수 있는 프로젝트 개수를 모두 사용했습니다. 쓰지 않는 프로젝트를 정리하거나 관리자에게 상한 조정을 요청하세요."),
    PROJECT_UNDER_REVIEW(HttpStatus.CONFLICT, "ERR-PROJ-07", "승인 대기 중인 공개 요청이 있어 삭제하거나 이관할 수 없습니다. 요청을 먼저 취소해 주세요."),
    THUMBNAIL_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-PROJ-08", "등록된 썸네일이 없습니다."),
    THUMBNAIL_INVALID_TYPE(HttpStatus.BAD_REQUEST, "ERR-PROJ-09", "썸네일은 PNG, JPG, WebP 이미지만 올릴 수 있습니다."),
    THUMBNAIL_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "ERR-PROJ-10", "썸네일은 2MB 이하여야 합니다."),
    THUMBNAIL_CAPTURE_DISABLED(HttpStatus.SERVICE_UNAVAILABLE, "ERR-PROJ-11", "화면 자동 촬영이 준비되지 않았습니다. 담당자에게 문의해 주세요."),
    THUMBNAIL_CAPTURE_NOT_DEPLOYED(HttpStatus.CONFLICT, "ERR-PROJ-12", "확인용 배포가 없어 화면을 찍을 수 없습니다. 먼저 개발 배포를 해 주세요."),
    THUMBNAIL_CAPTURE_TOO_SOON(HttpStatus.TOO_MANY_REQUESTS, "ERR-PROJ-13", "방금 화면 촬영을 요청했습니다. 잠시 뒤 다시 시도해 주세요."),
    APP_NOT_OPERATING(HttpStatus.CONFLICT, "ERR-PROJ-14", "운영 중인 앱만 운영을 중지할 수 있습니다."),

    MEMBER_LOOKUP_TOO_MANY(HttpStatus.TOO_MANY_REQUESTS, "ERR-SCOPE-01", "사용자 확인을 너무 자주 했습니다. 1분 뒤 다시 시도해 주세요."),

    FAVORITE_NOT_OPERATING(HttpStatus.CONFLICT, "ERR-FAV-01", "운영 중인 앱만 즐겨찾기할 수 있습니다."),

    INQUIRY_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-INQ-01", "요청한 문의를 찾을 수 없습니다."),
    INQUIRY_CLOSED(HttpStatus.CONFLICT, "ERR-INQ-02", "종료된 문의입니다. 새 문의를 써 주세요."),
    INQUIRY_REPLY_REQUIRED(HttpStatus.BAD_REQUEST, "ERR-INQ-03", "이 상태로 바꾸려면 답을 함께 남겨 주세요."),
    INQUIRY_APP_NOT_OWNED(HttpStatus.FORBIDDEN, "ERR-INQ-04", "내가 만든 앱만 문의에 연결할 수 있습니다."),
    INQUIRY_DUPLICATED(HttpStatus.CONFLICT, "ERR-INQ-05", "같은 문의가 이미 있습니다."),
    INQUIRY_ATTACHMENT_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "ERR-INQ-06", "첨부 파일은 글 · 답마다 합계 100MB까지 올릴 수 있습니다."),
    INQUIRY_ATTACHMENT_INVALID_TYPE(
        HttpStatus.UNSUPPORTED_MEDIA_TYPE,
        "ERR-INQ-07",
        "이미지(PNG · JPG · GIF · WebP), PDF, TXT 파일만 올릴 수 있습니다.",
    ),
    INQUIRY_ATTACHMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-INQ-08", "요청한 첨부 파일이나 답을 찾을 수 없습니다."),

    REPO_ALREADY_LINKED(HttpStatus.CONFLICT, "ERR-REPO-01", "이미 저장소가 연결된 프로젝트입니다."),
    REPO_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-REPO-02", "GitLab 저장소를 찾을 수 없습니다."),
    REPO_NOT_LINKED(HttpStatus.BAD_REQUEST, "ERR-REPO-03", "아직 연결된 저장소가 없습니다."),
    REPO_PATH_DUPLICATED(HttpStatus.CONFLICT, "ERR-REPO-04", "GitLab에 같은 이름이나 경로의 저장소가 이미 있습니다. 잠시 후 다시 시도해 주세요."),

    DEPLOYMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-DEP-01", "요청한 배포 요청을 찾을 수 없습니다."),
    GIT_REF_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-DEP-02", "요청한 브랜치 또는 커밋을 찾을 수 없습니다."),
    DEPLOYMENT_ALREADY_IN_PROGRESS(HttpStatus.CONFLICT, "ERR-DEP-03", "이미 진행 중인 배포 요청이 있습니다."),
    PUBLISH_REQUEST_NOT_CANCELABLE(HttpStatus.CONFLICT, "ERR-DEP-05", "승인 전인 배포 요청만 취소할 수 있습니다."),
    DEV_DEPLOY_BLOCKED_BY_REVIEW(HttpStatus.CONFLICT, "ERR-DEP-08", "공개 심사 중에는 개발 배포를 할 수 없습니다."),
    RELEASE_VERSION_NOT_DEPLOYED(HttpStatus.CONFLICT, "ERR-DEP-09", "개발 환경에 배포된 버전이 아닙니다."),
    RELEASE_COMMITS_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-DEP-11", "공개할 버전의 커밋을 찾을 수 없습니다."),
    DEV_DEPLOY_NOT_CANCELABLE(HttpStatus.CONFLICT, "ERR-DEP-12", "이미 확인용 주소에 반영 중이라 취소할 수 없습니다."),
    RESTART_RELEASE_NOT_FOUND(HttpStatus.CONFLICT, "ERR-DEP-13", "확인용 주소에서 정상으로 뜬 release가 없습니다. 확인용 배포를 다시 해야 합니다."),
    STOPPED_APP_NOT_REDEPLOYED(
        HttpStatus.CONFLICT,
        "ERR-DEP-14",
        "중단된 앱은 확인용 배포를 다시 해 확인용 주소에서 확인한 뒤 공개 요청할 수 있습니다.",
    ),
    DEV_RELEASE_ALREADY_HEALTHY(
        HttpStatus.CONFLICT,
        "ERR-DEP-15",
        "확인용 주소가 이미 마지막으로 정상 기동한 release를 가리킵니다. 정리할 실패한 release가 없습니다.",
    ),
    DEV_RELEASE_DATABASE_MISSING(
        HttpStatus.CONFLICT,
        "ERR-DEP-16",
        "마지막으로 정상 기동한 release가 쓰는 테스트 DB가 없어 되돌릴 수 없습니다. 확인용 배포를 다시 해야 합니다.",
    ),
    ROLLBACK_IN_PROGRESS(
        HttpStatus.CONFLICT,
        "ERR-DEP-17",
        "공개 버전을 이전 버전으로 되돌리는 중이라 받을 수 없습니다. 롤백이 끝난 뒤 다시 시도해 주세요.",
    ),
    ROLLBACK_NOT_ALLOWED(
        HttpStatus.CONFLICT,
        "ERR-DEP-18",
        "지금은 되돌릴 수 없습니다. 운영 중인 앱이고, 공개 심사·확인용 배포가 진행 중이 아닐 때 되돌릴 수 있습니다.",
    ),
    ROLLBACK_VERSION_UNAVAILABLE(
        HttpStatus.CONFLICT,
        "ERR-DEP-19",
        "되돌릴 수 없는 버전입니다. 버전 목록(DEP-12)에서 되돌릴 수 있는 버전을 골라 주세요.",
    ),
    SECURITY_FINDING_NOT_FOUND(
        HttpStatus.NOT_FOUND,
        "ERR-DEP-20",
        "보안 검사 결과에 요청한 취약점이 없습니다. 취약점 목록에서 식별자(id)를 확인해 주세요.",
    ),

    APPROVAL_ALREADY_DECIDED(HttpStatus.CONFLICT, "ERR-APR-01", "이미 처리된 승인 요청입니다."),
    APP_IN_CLEANUP(
        HttpStatus.CONFLICT,
        "ERR-SVC-01",
        "운영 관리 작업(중단·재시작·삭제 등)이 진행 중이거나 보관된 앱입니다. 작업이 끝난 뒤 다시 시도하고, 보관된 앱은 관리자에게 재시작을 요청해 주세요.",
    ),
    APP_LIFECYCLE_PENDING(
        HttpStatus.CONFLICT,
        "ERR-SVC-05",
        "앞 단계가 아직 반영되지 않았습니다. 잠시 뒤 다시 시도해 주세요.",
    ),
    APPROVAL_REASON_REQUIRED(HttpStatus.BAD_REQUEST, "ERR-APR-02", "사유를 입력해야 합니다."),
    SECURITY_REVIEW_NOT_READY(
        HttpStatus.CONFLICT,
        "ERR-APR-03",
        "보안 검사 결과가 나오기 전이거나 검사하지 못해 승인할 수 없습니다. 결과를 기다리거나 「보안 검사 다시 하기」로 다시 검사해 주세요.",
    ),
    SECURITY_SCAN_ALREADY_DONE(HttpStatus.CONFLICT, "ERR-APR-04", "보안 검사 결과가 이미 있어 다시 검사하지 않습니다."),
    SECURITY_SCAN_FAILED(
        HttpStatus.CONFLICT,
        "ERR-APR-05",
        "보안 검사(Trivy)에서 실패 기준(고칠 버전이 있는 Critical·High)에 해당하는 취약점이 나와 승인할 수 없습니다. 보완 요청으로 의존성 버전을 올리게 해 주세요.",
    ),

    DATA_SOURCE_NOT_REGISTERED(HttpStatus.NOT_FOUND, "ERR-DS-01", "요청한 데이터 소스를 찾을 수 없습니다."),
    DATA_SOURCE_KEY_DUPLICATED(HttpStatus.CONFLICT, "ERR-DS-02", "같은 종류에 같은 테이블명·버킷의 데이터 소스가 이미 있습니다."),
    DATA_SOURCE_IN_USE(HttpStatus.CONFLICT, "ERR-DS-03", "사용 중인 데이터 소스는 삭제할 수 없습니다."),
    PRIVATE_APP_TABLE_DATA_SOURCE_DUPLICATED(
        HttpStatus.CONFLICT,
        "ERR-DS-04",
        "앱 전용 DB 데이터 소스는 이미 있습니다. 기존 항목을 고쳐 쓰세요.",
    ),
    DATA_LAKE_POLICY_TOO_LARGE(
        HttpStatus.CONFLICT,
        "ERR-DS-05",
        "Athena 테이블·오브젝트 스토리지 데이터 소스가 너무 많아 권한을 줄 수 없습니다. 폴더로 묶거나 줄여서 다시 요청해 주세요.",
    ),

    TEMPLATE_NOT_REGISTERED(HttpStatus.NOT_FOUND, "ERR-TMPL-01", "요청한 템플릿을 찾을 수 없습니다."),
    LAST_ACTIVE_TEMPLATE(HttpStatus.CONFLICT, "ERR-TMPL-02", "지원 중인 템플릿이 하나는 있어야 합니다. 다른 템플릿을 먼저 지원 중으로 바꿔 주세요."),

    LOG_STATIC_APP(HttpStatus.CONFLICT, "ERR-LOG-01", "정적 앱은 서버가 없어 로그가 없습니다."),
    LOG_ENV_NOT_DEPLOYED(HttpStatus.CONFLICT, "ERR-LOG-02", "이 환경에 배포한 앱이 없어 로그가 없습니다. 먼저 배포해 주세요."),
    LOG_STORE_NOT_READY(HttpStatus.SERVICE_UNAVAILABLE, "ERR-LOG-03", "로그 저장소가 준비되지 않아 앱 로그를 조회할 수 없습니다."),

    APP_ENV_STATIC_APP(HttpStatus.CONFLICT, "ERR-ENV-01", "정적 앱은 환경 변수를 쓸 수 없습니다. 키가 필요하면 백엔드가 있는 앱으로 만들어 주세요."),
    APP_ENV_LIMIT_EXCEEDED(HttpStatus.CONFLICT, "ERR-ENV-02", "환경 변수는 앱마다 최대 50개까지 등록할 수 있습니다."),
    APP_ENV_SECRET_NOT_ALLOWED(
        HttpStatus.BAD_REQUEST,
        "ERR-ENV-03",
        "비밀정보는 AI 도구로 받지 않습니다. 포털의 앱 관리 「환경 변수」에서 비밀정보로 등록해 주세요.",
    ),
    APP_ENV_STORE_DISABLED(HttpStatus.SERVICE_UNAVAILABLE, "ERR-ENV-04", "환경 변수 저장소가 준비되지 않았습니다. 담당자에게 문의해 주세요."),

    APP_DB_SPACE_EXHAUSTED(HttpStatus.CONFLICT, "ERR-ADB-01", "앱 DB 공간이 부족합니다. 관리자에게 문의해 주세요."),
    APP_DB_SIZE_LIMIT_EXCEEDED(
        HttpStatus.CONFLICT,
        "ERR-ADB-02",
        "앱 DB가 한도(500MB)를 넘어 저장할 수 없습니다. 데이터를 지운 뒤 관리자에게 공간 정리를 요청해 주세요.",
    ),
    APP_DB_WRITE_CONFIRM_REQUIRED(
        HttpStatus.CONFLICT,
        "ERR-ADB-03",
        "공개 DB의 데이터를 바꾸는 문장입니다. 확인 창에서 앱 이름을 입력한 뒤 다시 실행해 주세요.",
    ),
    APP_DB_STATEMENT_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "ERR-ADB-04", "SQL 콘솔에서 실행할 수 없는 문장입니다."),
    APP_DB_STATEMENT_FAILED(HttpStatus.BAD_REQUEST, "ERR-ADB-05", "SQL을 실행하지 못했습니다."),
    APP_DB_NOT_AVAILABLE(HttpStatus.CONFLICT, "ERR-ADB-06", "이 환경에는 쓸 수 있는 앱 DB가 없습니다."),
    APP_DB_BUSY(HttpStatus.CONFLICT, "ERR-ADB-07", "이미 실행 중인 SQL이 있거나 앱 DB 연결이 모두 쓰이고 있습니다. 잠시 뒤 다시 실행해 주세요."),
    APP_DB_PROMOTING(HttpStatus.CONFLICT, "ERR-ADB-08", "공개 승인 전환 중이라 공개 DB는 조회만 할 수 있습니다. 전환이 끝난 뒤 다시 실행해 주세요."),
    APP_DB_UNSUPPORTED_APP_TYPE(HttpStatus.CONFLICT, "ERR-ADB-09", "앱 전용 DB는 백엔드가 있는 앱(FE_BE)만 쓸 수 있습니다."),
    APP_DB_PUBLIC_DATABASE_EXISTS(HttpStatus.CONFLICT, "ERR-ADB-10", "공개 DB가 있는 앱은 앱 전용 DB를 끌 수 없습니다."),
    APP_DB_NOT_READY(HttpStatus.SERVICE_UNAVAILABLE, "ERR-ADB-11", "앱 전용 DB가 준비되지 않았습니다. 담당자에게 문의해 주세요."),
    APP_DB_PROMOTION_IN_PROGRESS(
        HttpStatus.CONFLICT,
        "ERR-ADB-12",
        "공개 승인 전환(공개 DB 복제·마이그레이션) 중이라 받을 수 없습니다. 전환이 끝난 뒤 다시 시도해 주세요.",
    ),
    APP_DB_MIGRATE_ONLY_UNSUPPORTED(
        HttpStatus.CONFLICT,
        "ERR-ADB-13",
        "이 앱은 앱 전용 DB의 마이그레이션 전용 실행을 지원하지 않습니다. 저장소의 gscode.yaml에 " +
            "capabilities: [app-db-migrate-only]가 있는 표준 템플릿으로 갱신한 뒤 다시 요청해 주세요.",
    ),
    APP_DB_SOURCE_REQUIRED(
        HttpStatus.CONFLICT,
        "ERR-ADB-14",
        "심사한 버전이 앱 전용 DB를 쓰는데 공개 요청에 「앱 전용 DB」가 없습니다. 보완 요청으로 돌려보내 「앱 전용 DB」를 넣어 다시 요청하게 해 주세요.",
    ),
    APP_DB_BACKUP_TARGET_MISMATCH(
        HttpStatus.CONFLICT,
        "ERR-ADB-15",
        "공개 주소가 공개 DB가 아닌 다른 DB를 써서 중단 백업이 실제 데이터를 담지 못합니다. 앱 DB 설정과 공개 release를 확인한 뒤 다시 중단해 주세요.",
    ),

    WEBHOOK_UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "ERR-HOOK-01", "웹훅 인증에 실패했습니다."),

    PLUGIN_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-PLUGIN-01", "요청한 플러그인을 찾을 수 없습니다."),
    PLUGIN_BUNDLE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "ERR-PLUGIN-02", "설치 파일의 서버 설정이 준비되지 않았습니다. 담당자에게 문의해 주세요."),
    PLUGIN_DOWNLOAD_TICKET_INVALID(HttpStatus.FORBIDDEN, "ERR-PLUGIN-03", "다운로드 주소가 만료되었거나 유효하지 않습니다. 포털에서 다운로드를 다시 눌러 주세요."),
    PLUGIN_IDENTITY_TICKET_INVALID(HttpStatus.FORBIDDEN, "ERR-PLUGIN-04", "사용자 연결 요청이 만료되었거나 유효하지 않습니다. 포털에서 설치 여부 확인을 다시 눌러 주세요."),

    RULE_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR-RULE-01", "요청한 개발 규칙을 찾을 수 없습니다."),
    RULE_STORE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "ERR-RULE-03", "개발 규칙을 불러올 수 없습니다."),
    RULES_NOT_PUBLISHED(HttpStatus.SERVICE_UNAVAILABLE, "ERR-RULE-06", "개발 규칙이 아직 준비되지 않았습니다. 관리자에게 문의해 주세요."),

    RAG_NOT_READY(HttpStatus.SERVICE_UNAVAILABLE, "ERR-RAG-03", "보안 검토 기능이 준비되지 않았습니다. 관리자에게 문의해 주세요."),
    PUBLISH_PLAN_NOT_FOUND(HttpStatus.CONFLICT, "ERR-RAG-04", "공개할 버전의 저장소에 기획서(PLAN.md)가 없어 보안 검사를 할 수 없습니다."),
    SECURITY_CHECK_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "ERR-RAG-06", "보안 검사를 하지 못해 공개 요청을 받지 않았습니다. 잠시 뒤 다시 요청해 주세요."),
}

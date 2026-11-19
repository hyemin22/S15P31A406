{{/* 이미지 주소: <ECR>/<저장소>:<태그>. 태그가 비어 있으면 렌더링을 멈춥니다. */}}
{{- define "platform-apps.image" -}}
{{- $root := index . 0 -}}
{{- $image := index . 1 -}}
{{- required "global.imageRegistry가 필요합니다(bootstrap.sh)" $root.Values.global.imageRegistry -}}/{{ $image.repository }}:{{ required (printf "%s 이미지 태그가 필요합니다(배포 정의 저장소 platform/values.yaml)" $image.repository) $image.tag }}
{{- end -}}

{{- define "platform-apps.labels" -}}
app.kubernetes.io/part-of: gscode-platform
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end -}}

{{/* JDBC 주소. RDS는 TLS만 받습니다. */}}
{{- define "platform-apps.jdbcUrl" -}}
jdbc:postgresql://{{ required "global.db.host가 필요합니다(bootstrap.sh)" .Values.global.db.host }}:5432/{{ .Values.global.db.name }}?sslmode=require
{{- end -}}

{{/* 켜고 끄는 비밀값: secrets.<앱>.<값 키>가 true인 것만 ExternalSecret data(환경 변수 이름, SSM 경로)로 냅니다.
     SSM에 값이 없으면 ExternalSecret이 실패해 pod가 뜨지 못하므로, 값을 등록한 뒤 켭니다.
     서비스 토큰은 인증 서버가 발급한 계측 JWT이고 인증·운영 관리가 같은 경로를 읽습니다(ADR 0021).
     알림 웹훅(Teams·Outlook)은 운영 관리와 배포 플랫폼이 같은 경로를 읽습니다(S15P31A406-275).
     인자: (list $ "auth"|"deployment"|"ops"), 결과: JSON 배열 */}}
{{- define "platform-apps.optionalEnvData" -}}
{{- $root := index . 0 -}}
{{- $app := index . 1 -}}
{{- $table := dict
  "auth" (list
    (list "healthCheckToken" "AUTH_APP_ACCESS_HEALTH_CHECK_TOKEN" "service-tokens/health-check")
    (list "prometheusToken" "AUTH_APP_ACCESS_PROMETHEUS_TOKEN" "service-tokens/prometheus")
    (list "thumbnailCaptureKey" "THUMBNAIL_CAPTURE_KEY" "service-tokens/thumbnail-capture-key")
    (list "loginStateKey" "AUTH_LOGIN_STATE_KEY" "auth/login-state-key")
    (list "loginStatePreviousKey" "AUTH_LOGIN_STATE_PREVIOUS_KEY" "auth/login-state-previous-key"))
  "deployment" (list
    (list "teamsWebhookUrl" "TEAMS_WEBHOOK_URL" "ops/teams-webhook-url")
    (list "outlookWebhookUrl" "OUTLOOK_WEBHOOK_URL" "ops/outlook-webhook-url")
    (list "argocdWebhookToken" "ARGOCD_WEBHOOK_TOKEN" "deployment/argocd-webhook-token")
    (list "thumbnailCaptureKey" "THUMBNAIL_CAPTURE_KEY" "service-tokens/thumbnail-capture-key")
    (list "ragLlmApiKey" "RAG_LLM_API_KEY" "deployment/rag-llm-api-key")
    (list "ragLlmBaseUrl" "RAG_LLM_BASE_URL" "deployment/rag-llm-base-url")
    (list "ragLlmModel" "RAG_LLM_MODEL" "deployment/rag-llm-model"))
  "ops" (list
    (list "healthCheckToken" "HEALTH_CHECK_TOKEN" "service-tokens/health-check")
    (list "metricsTargetsToken" "METRICS_TARGETS_TOKEN" "service-tokens/metrics-targets")
    (list "prometheusUrl" "PROMETHEUS_URL" "ops/prometheus-url")
    (list "prometheusUsername" "PROMETHEUS_USERNAME" "ops/prometheus-username")
    (list "prometheusPassword" "PROMETHEUS_PASSWORD" "ops/prometheus-password")
    (list "lokiUrl" "LOKI_URL" "ops/loki-url")
    (list "lokiUsername" "LOKI_USERNAME" "ops/loki-username")
    (list "lokiPassword" "LOKI_PASSWORD" "ops/loki-password")
    (list "teamsWebhookUrl" "TEAMS_WEBHOOK_URL" "ops/teams-webhook-url")
    (list "outlookWebhookUrl" "OUTLOOK_WEBHOOK_URL" "ops/outlook-webhook-url"))
-}}
{{- $on := index $root.Values.secrets $app | default dict -}}
{{- $names := list -}}
{{- $data := list -}}
{{- range index $table $app -}}
{{- $names = append $names (index . 0) -}}
{{- if index $on (index . 0) -}}
{{- $data = append $data (dict "key" (index . 1) "path" (index . 2)) -}}
{{- end -}}
{{- end -}}
{{- range $name, $_ := $on -}}
{{- if not (has $name $names) -}}
{{- fail (printf "secrets.%s.%s는 없는 비밀값입니다. 쓸 수 있는 키: %s" $app $name (join ", " $names)) -}}
{{- end -}}
{{- end -}}
{{- toJson $data -}}
{{- end -}}

{{/*
  백엔드 공통: 플랫폼 노드, 비루트, 헬스 체크. 인자: (list $ 컨테이너포트)
  시작 확인만 DB·Redis까지 보는 전체 상태(/actuator/health)를 써서, 연결이 안 되는 새 pod가 기존 pod를 대신하지 않게 합니다.
  준비·생존 확인은 앱 상태만 보는 프로브 그룹을 써서, 바쁘거나 DB·Redis가 느리다는 이유로 빠지거나 재시작하지 않게 합니다.
  응답 제한은 Kubernetes 기본 1초 대신 3초입니다(S15P31A406-596).
*/ -}}
{{- define "platform-apps.backendProbes" -}}
startupProbe:
  httpGet: {path: /actuator/health, port: http}
  periodSeconds: 5
  timeoutSeconds: 3
  failureThreshold: 36
readinessProbe:
  httpGet: {path: /actuator/health/readiness, port: http}
  periodSeconds: 10
  timeoutSeconds: 3
livenessProbe:
  httpGet: {path: /actuator/health/liveness, port: http}
  periodSeconds: 20
  timeoutSeconds: 3
  failureThreshold: 3
{{- end -}}

{{/* 운영 관리 버킷 이름: global.aws.opsBucket(bootstrap.sh), 비우면 가이드 버킷 이름의 -guides-를 -ops-로 바꿉니다. 정할 수 없으면 빈 문자열입니다. */}}
{{- define "platform-apps.opsBucket" -}}
{{- $g := .Values.global -}}
{{- $guides := $g.aws.guidesBucket | default "" -}}
{{- $g.aws.opsBucket | default (ternary (replace "-guides-" "-ops-" $guides) "" (contains "-guides-" $guides)) -}}
{{- end -}}

{{/* 운영 관리의 폐기 전 백업과 공용 DB 앱 전용 테이블 삭제(S15P31A406-329, 운영 관리 README 「공용 PostgreSQL 백업」).
     같은 RDS를 앱 전용 계정(gscode_app, 테이블 소유자)으로 덤프·삭제하고, 백업은 운영 관리 버킷의 backup/ 아래에 둡니다.
     버킷은 global.aws.opsBucket, 비우면 가이드 버킷 이름(<이름>-guides-<계정>)에서 만듭니다(infra/terraform/platform/s3.tf와 같은 규칙).
     버킷을 정할 수 없으면 넣지 않습니다. 그러면 가짜 백업이 남아, 가짜를 허용하지 않는 한 운영 관리가 기동하지 않습니다. */}}
{{- define "platform-apps.opsBackupEnv" -}}
{{- $g := .Values.global -}}
{{- $bucket := include "platform-apps.opsBucket" . -}}
{{- if $bucket }}
- {name: OPS_BACKUP_MODE, value: {{ ternary "app-db" "shared-db" (eq (toString .Values.appDb.enabled) "true") | quote }}}
- {name: OPS_BACKUP_DB_AUTH, value: "iam"}
- {name: OPS_SHARED_TABLES_MODE, value: "jdbc"}
- {name: OPS_BACKUP_DB_HOST, value: {{ $g.db.host | quote }}}
- {name: OPS_BACKUP_DB_NAME, value: {{ $g.db.name | quote }}}
- {name: OPS_BACKUP_DB_USERNAME, value: {{ $g.db.username | quote }}}
- {name: OPS_BACKUP_DB_SSL_MODE, value: "require"}
- {name: OPS_BACKUP_S3_BUCKET, value: {{ $bucket | quote }}}
- {name: OPS_BACKUP_S3_REGION, value: {{ $g.aws.region | quote }}}
- name: OPS_BACKUP_DB_PASSWORD
  valueFrom: {secretKeyRef: {name: db-app, key: password}}
{{- end }}
{{- end -}}

{{/* 배포 플랫폼의 앱 전용 DB 설정(gscode.app-db.*, ADR 0035 15절). appDb.enabled가 기능 플래그이고, 켜면 운영 RDS IAM 인증 값을 모두 넣습니다.
     주소는 플랫폼 DB(global.db.host)와 같은 RDS이고, CloudWatch 차원인 인스턴스 이름은 RDS 주소의 첫 부분(<인스턴스>.<…>.rds.amazonaws.com)입니다.
     백업은 운영 관리 버킷의 backup/{앱 ID}/db/ 아래에 씁니다(Terraform app-db.tf platform_app_db). AWS_REGION은 Deployment env에 이미 있습니다. */}}
{{- define "platform-apps.appDbEnv" -}}
{{- $a := .Values.appDb -}}
- {name: APP_DB_ENABLED, value: {{ ternary "true" "false" (eq (toString $a.enabled) "true") | quote }}}
{{- if eq (toString $a.enabled) "true" }}
{{- $host := $a.host | default .Values.global.db.host }}
- {name: APP_DB_AUTH, value: "iam"}
- {name: APP_DB_HOST, value: {{ required "appDb.host 또는 global.db.host가 필요합니다(bootstrap.sh)" $host | quote }}}
- {name: APP_DB_PORT, value: {{ $a.port | toString | quote }}}
- {name: APP_DB_RDS_INSTANCE_ID, value: {{ $a.rdsInstanceId | default (first (splitList "." $host)) | quote }}}
- {name: APP_DB_EKS_CLUSTER, value: {{ required "appDb.eksCluster가 필요합니다(bootstrap.sh, Terraform cluster_name)" $a.eksCluster | quote }}}
- {name: APP_DB_CONNECT_ROLE_ARN, value: {{ required "appDb.connectRoleArn이 필요합니다(bootstrap.sh, Terraform app_db_connect_role_arn)" $a.connectRoleArn | quote }}}
- {name: APP_DB_BACKUP_BUCKET, value: {{ required "appDb.backupBucket 또는 운영 관리 버킷(global.aws.opsBucket)이 필요합니다(bootstrap.sh)" ($a.backupBucket | default (include "platform-apps.opsBucket" .)) | quote }}}
{{- with $a.sharedDataDatabase }}
- {name: APP_DB_SHARED_DATA_DATABASE, value: {{ . | quote }}}
{{- end }}
{{- /* Athena·오브젝트 스토리지(ADR 0043). 앱 DB의 Pod Identity 연결을 같이 쓰므로 앱 DB가 켜져 있을 때만, 공용 역할이 있을 때만 넣습니다. */}}
{{- with $.Values.dataLake }}
{{- if .roleArn }}
- {name: DATA_LAKE_ROLE_ARN, value: {{ .roleArn | quote }}}
- {name: DATA_LAKE_BUCKET, value: {{ required "dataLake.bucket이 필요합니다(bootstrap.sh, Terraform data_lake_bucket)" .bucket | quote }}}
- {name: DATA_LAKE_RESULTS_BUCKET, value: {{ required "dataLake.resultsBucket이 필요합니다(bootstrap.sh, Terraform data_lake_results_bucket)" .resultsBucket | quote }}}
- {name: DATA_LAKE_GLUE_DATABASE, value: {{ .glueDatabase | quote }}}
- {name: DATA_LAKE_BYTES_PER_QUERY, value: {{ .bytesPerQuery | quote }}}
- {name: DATA_LAKE_DAILY_QUOTA, value: {{ .dailyQuota | quote }}}
{{- with .uploadBlockPolicyArn }}
- {name: DATA_LAKE_UPLOAD_BLOCK_POLICY_ARN, value: {{ . | quote }}}
{{- end }}
- {name: DATA_LAKE_UPLOAD_FOLDER_QUOTA, value: {{ .uploadFolderQuota | quote }}}
- {name: DATA_LAKE_UPLOAD_DAILY_LIMIT, value: {{ .uploadDailyLimit | toString | quote }}}
- {name: DATA_LAKE_UPLOAD_MAX_FILES, value: {{ .uploadMaxFiles | toString | quote }}}
{{- end }}
{{- end }}
{{- /* 개발용 샘플 데이터셋(ADR 0056). 샘플 DB는 앱 DB가 켜져 있을 때, Athena·오브젝트 스토리지 샘플은 그 기능(dataLake.roleArn)도 켜져 있을 때만 씁니다. */}}
{{- with $.Values.sampleData }}
{{- with .database }}
- {name: SAMPLE_DATA_DATABASE, value: {{ . | quote }}}
{{- end }}
{{- with .bucket }}
- {name: SAMPLE_DATA_BUCKET, value: {{ . | quote }}}
{{- end }}
- {name: SAMPLE_DATA_GLUE_DATABASE, value: {{ .glueDatabase | quote }}}
{{- if and .roleArn $.Values.dataLake.roleArn }}
- {name: SAMPLE_DATA_ROLE_ARN, value: {{ .roleArn | quote }}}
{{- with .uploadBlockPolicyArn }}
- {name: SAMPLE_DATA_UPLOAD_BLOCK_POLICY_ARN, value: {{ . | quote }}}
{{- end }}
- {name: SAMPLE_DATA_UPLOAD_APP_QUOTA, value: {{ .uploadAppQuota | quote }}}
- {name: SAMPLE_DATA_UPLOAD_DAILY_LIMIT, value: {{ .uploadDailyLimit | toString | quote }}}
- {name: SAMPLE_DATA_UPLOAD_MAX_FILES, value: {{ .uploadMaxFiles | toString | quote }}}
{{- end }}
{{- end }}
{{- end }}
{{- end -}}

{{/* 배포 플랫폼의 거버넌스 RAG(gscode.rag.*, ADR 0044·0047·0048). rag.enabled가 기능 플래그이고, 켜면 판정 LLM 주소와 모델 이름을 넣습니다.
     모델 이름이 비어 있으면 넣지 않아, RAG를 켜도 공개 요청이 ERR-RAG-06으로 거절됩니다. 판정 LLM key는 비밀값이라 여기 넣지 않고
     Secret deployment-env(secrets.deployment.ragLlmApiKey)로 넣습니다.
     주소·모델도 SSM에서 읽게 켜면(secrets.deployment.ragLlmBaseUrl·ragLlmModel, S15P31A406-572) 여기서는 빼고 deployment-env 값을 씁니다.
     Deployment env가 envFrom보다 앞서므로, 둘 다 넣으면 차트 값이 SSM 값을 가립니다. */}}
{{- define "platform-apps.ragEnv" -}}
{{- $r := .Values.rag -}}
{{- $fromSsm := .Values.secrets.deployment | default dict -}}
- {name: RAG_ENABLED, value: {{ ternary "true" "false" (eq (toString $r.enabled) "true") | quote }}}
{{- if eq (toString $r.enabled) "true" }}
{{- if not $fromSsm.ragLlmBaseUrl }}
- {name: RAG_LLM_BASE_URL, value: {{ required "rag.llm.baseUrl이 필요합니다" $r.llm.baseUrl | quote }}}
{{- end }}
{{- if not $fromSsm.ragLlmModel }}
{{- with $r.llm.model }}
- {name: RAG_LLM_MODEL, value: {{ . | quote }}}
{{- end }}
{{- end }}
{{- end }}
{{- end -}}

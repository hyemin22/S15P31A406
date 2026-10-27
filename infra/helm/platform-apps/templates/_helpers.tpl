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
    (list "thumbnailCaptureKey" "THUMBNAIL_CAPTURE_KEY" "service-tokens/thumbnail-capture-key"))
  "deployment" (list
    (list "teamsWebhookUrl" "TEAMS_WEBHOOK_URL" "ops/teams-webhook-url")
    (list "outlookWebhookUrl" "OUTLOOK_WEBHOOK_URL" "ops/outlook-webhook-url")
    (list "argocdWebhookToken" "ARGOCD_WEBHOOK_TOKEN" "deployment/argocd-webhook-token")
    (list "thumbnailCaptureKey" "THUMBNAIL_CAPTURE_KEY" "service-tokens/thumbnail-capture-key"))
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

{{/* 백엔드 공통: 플랫폼 노드, 비루트, 헬스 체크. 인자: (list $ 컨테이너포트) */}}
{{- define "platform-apps.backendProbes" -}}
startupProbe:
  httpGet: {path: /actuator/health, port: http}
  periodSeconds: 5
  failureThreshold: 36
readinessProbe:
  httpGet: {path: /actuator/health, port: http}
  periodSeconds: 10
livenessProbe:
  httpGet: {path: /actuator/health, port: http}
  periodSeconds: 20
  failureThreshold: 3
{{- end -}}

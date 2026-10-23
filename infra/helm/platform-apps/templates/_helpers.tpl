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

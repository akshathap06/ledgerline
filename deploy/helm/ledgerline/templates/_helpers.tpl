{{- define "ledgerline.labels" -}}
app.kubernetes.io/part-of: ledgerline
app.kubernetes.io/managed-by: {{ .Release.Service }}
helm.sh/chart: {{ .Chart.Name }}-{{ .Chart.Version }}
{{- end -}}

{{- define "ledgerline.image" -}}
{{- $registry := .root.Values.image.registry -}}
{{- if $registry }}{{ $registry }}/{{ end }}{{ .svc.image }}:{{ .root.Values.image.tag }}
{{- end -}}

{{- define "ledgerline.dbPasswordEnv" -}}
{{- if .Values.dev.enabled }}
- name: DB_PASSWORD
  value: ledger
{{- else }}
- name: DB_PASSWORD
  valueFrom:
    secretKeyRef:
      name: {{ required "postgres.existingSecret is required when dev.enabled is false" .Values.postgres.existingSecret }}
      key: password
{{- end }}
{{- end -}}

{{/* Per-service environment. Keys match each service's application.yml placeholders. */}}
{{- define "ledgerline.env" -}}
{{- $v := .root.Values -}}
- name: PORT
  value: {{ .svc.port | quote }}
{{- if eq .name "ledger" }}
- name: LEDGER_DB_URL
  value: jdbc:postgresql://{{ $v.postgres.host }}:{{ $v.postgres.port }}/{{ $v.postgres.ledgerDatabase }}
- name: LEDGER_DB_USER
  value: {{ $v.postgres.user }}
- name: LEDGER_DB_PASSWORD
  value: $(DB_PASSWORD)
{{- else if eq .name "fx" }}
- name: GRPC_PORT
  value: {{ .svc.grpcPort | quote }}
{{- else if eq .name "payments" }}
- name: PAYMENTS_DB_URL
  value: jdbc:postgresql://{{ $v.postgres.host }}:{{ $v.postgres.port }}/{{ $v.postgres.paymentsDatabase }}
- name: PAYMENTS_DB_USER
  value: {{ $v.postgres.user }}
- name: PAYMENTS_DB_PASSWORD
  value: $(DB_PASSWORD)
- name: LEDGER_URL
  value: http://ledgerline-ledger:{{ $v.services.ledger.port }}
- name: FX_TARGET
  value: static://ledgerline-fx:{{ $v.services.fx.grpcPort }}
{{- else if eq .name "reconciler" }}
- name: KAFKA_BOOTSTRAP
  value: {{ $v.kafka.bootstrap }}
- name: LEDGER_URL
  value: http://ledgerline-ledger:{{ $v.services.ledger.port }}
{{- end }}
{{- range $k, $val := .svc.env }}
- name: {{ $k }}
  value: {{ $val | quote }}
{{- end }}
{{- end -}}

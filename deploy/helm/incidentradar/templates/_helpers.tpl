{{- define "ir.name" -}}{{ .Release.Name }}{{- end -}}

{{- define "ir.labels" -}}
app.kubernetes.io/name: incidentradar
app.kubernetes.io/instance: {{ .Release.Name }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end -}}

{{- define "ir.selector" -}}
app.kubernetes.io/instance: {{ .root.Release.Name }}
app.kubernetes.io/component: {{ .component }}
{{- end -}}

{{- define "ir.image" -}}
{{ .root.Values.image.registry }}incidentradar-{{ .component }}:{{ .root.Values.image.tag }}
{{- end -}}

{{- define "ir.secretName" -}}
{{ .Values.secrets.existingSecret | default (printf "%s-secrets" .Release.Name) }}
{{- end -}}

{{/* Hardened container defaults: non-root, no privilege escalation, no capabilities, read-only root. */}}
{{- define "ir.containerSecurity" -}}
securityContext:
  runAsNonRoot: true
  allowPrivilegeEscalation: false
  readOnlyRootFilesystem: true
  capabilities: { drop: ["ALL"] }
  seccompProfile: { type: RuntimeDefault }
{{- end -}}

{{- define "ir.databaseEnv" -}}
- name: DATABASE_URL
  value: {{ if .Values.postgresql.enabled }}{{ printf "jdbc:postgresql://%s-postgresql:5432/incidentradar" .Release.Name | quote }}{{ else }}{{ required "externalDatabase.url is required when postgresql.enabled=false" .Values.externalDatabase.url | quote }}{{ end }}
- name: DATABASE_USER
  value: {{ if .Values.postgresql.enabled }}incidentradar{{ else }}{{ .Values.externalDatabase.user }}{{ end }}
- name: DATABASE_PASSWORD
  valueFrom: { secretKeyRef: { name: {{ include "ir.secretName" . }}, key: database-password } }
{{- end -}}

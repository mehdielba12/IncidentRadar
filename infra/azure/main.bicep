// IncidentRadar on Azure: Container Apps + Azure Database for PostgreSQL (Flexible Server).
//
// Only the frontend is exposed to the Internet (HTTPS, managed certificate). The API, the worker
// and the demo services are reachable only inside the Container Apps environment; the frontend's
// nginx proxies /api to the API. See infra/azure/README.md for the deployment steps.

targetScope = 'resourceGroup'

@description('Azure region, e.g. francecentral or westeurope.')
param location string = resourceGroup().location

@description('Prefix of every resource name (lowercase letters and digits).')
@minLength(3)
@maxLength(12)
param prefix string = 'incradar'

@description('Container registry hosting the images, e.g. ghcr.io/<github-user>.')
param registry string

@description('Image tag to deploy (the CI uses the commit SHA).')
param imageTag string

@description('Registry credentials, needed when the images are private.')
param registryUsername string = ''
@secure()
param registryPassword string = ''

@secure()
param postgresPassword string
@secure()
@minLength(32)
param jwtSecret string
param adminEmail string
@secure()
@minLength(12)
param adminPassword string

@description('Anthropic API key for the incident analysis assistant; empty disables it.')
@secure()
param anthropicApiKey string = ''

@description('Webhook receiving incident notifications (Slack/Teams incoming webhook URL); empty disables it.')
param notifyWebhookUrl string = ''

@description('Deploy the demo shop (catalogue + commandes with simulated traffic).')
param deployDemo bool = true
@description('Public showcase: visitors get a read-only session and may break the demo catalogue for 2 minutes.')
param publicDemo bool = false
@secure()
param catalogueIngestionKey string = ''
@secure()
param commandesIngestionKey string = ''

var postgresUser = 'incidentradar'
var databaseName = 'incidentradar'
var useRegistryCredentials = !empty(registryUsername)

resource logs 'Microsoft.OperationalInsights/workspaces@2023-09-01' = {
  name: '${prefix}-logs'
  location: location
  properties: {
    sku: { name: 'PerGB2018' }
    retentionInDays: 30
  }
}

resource environment 'Microsoft.App/managedEnvironments@2024-03-01' = {
  name: '${prefix}-env'
  location: location
  properties: {
    appLogsConfiguration: {
      destination: 'log-analytics'
      logAnalyticsConfiguration: {
        customerId: logs.properties.customerId
        sharedKey: logs.listKeys().primarySharedKey
      }
    }
  }
}

resource postgres 'Microsoft.DBforPostgreSQL/flexibleServers@2024-08-01' = {
  name: '${prefix}-pg-${uniqueString(resourceGroup().id)}'
  location: location
  sku: { name: 'Standard_B1ms', tier: 'Burstable' } // smallest tier: enough for the demo
  properties: {
    version: '17'
    administratorLogin: postgresUser
    administratorLoginPassword: postgresPassword
    storage: { storageSizeGB: 32 }
    backup: { backupRetentionDays: 7, geoRedundantBackup: 'Disabled' }
    highAvailability: { mode: 'Disabled' }
  }
}

resource database 'Microsoft.DBforPostgreSQL/flexibleServers/databases@2024-08-01' = {
  parent: postgres
  name: databaseName
}

// Lets Azure services (here, the Container Apps) reach the server. Connections are TLS-only.
resource allowAzure 'Microsoft.DBforPostgreSQL/flexibleServers/firewallRules@2024-08-01' = {
  parent: postgres
  name: 'allow-azure-services'
  properties: { startIpAddress: '0.0.0.0', endIpAddress: '0.0.0.0' }
}

var jdbcUrl = 'jdbc:postgresql://${postgres.properties.fullyQualifiedDomainName}:5432/${databaseName}?sslmode=require'
var registries = useRegistryCredentials ? [
  { server: split(registry, '/')[0], username: registryUsername, passwordSecretRef: 'registry-password' }
] : []
var registrySecrets = useRegistryCredentials ? [ { name: 'registry-password', value: registryPassword } ] : []
// The demo services and their ingestion keys are registered by the API at startup.
var demoKeySecret = deployDemo ? [
  { name: 'ingestion-keys', value: 'catalogue=${catalogueIngestionKey},commandes=${commandesIngestionKey}' }
] : []
var demoKeyEnv = deployDemo ? [ { name: 'BOOTSTRAP_INGESTION_KEYS', secretRef: 'ingestion-keys' } ] : []
var demoModeEnv = deployDemo && publicDemo ? [
  { name: 'DEMO_MODE', value: 'true' }
  { name: 'DEMO_CHAOS_URL', value: 'http://${prefix}-catalogue/admin/chaos' }
] : []
var aiSecret = empty(anthropicApiKey) ? [] : [ { name: 'anthropic-api-key', value: anthropicApiKey } ]
var aiEnv = empty(anthropicApiKey) ? [] : [ { name: 'ANTHROPIC_API_KEY', secretRef: 'anthropic-api-key' } ]
var databaseEnv = [
  { name: 'DATABASE_URL', value: jdbcUrl }
  { name: 'DATABASE_USER', value: postgresUser }
  { name: 'DATABASE_PASSWORD', secretRef: 'database-password' }
]

resource api 'Microsoft.App/containerApps@2024-03-01' = {
  name: '${prefix}-api'
  location: location
  properties: {
    managedEnvironmentId: environment.id
    configuration: {
      ingress: { external: false, targetPort: 8080, transport: 'http' }
      registries: registries
      secrets: concat(registrySecrets, [
        { name: 'database-password', value: postgresPassword }
        { name: 'jwt-secret', value: jwtSecret }
        { name: 'admin-password', value: adminPassword }
      ], demoKeySecret, aiSecret)
    }
    template: {
      containers: [
        {
          name: 'api'
          image: '${registry}/incidentradar-api:${imageTag}'
          resources: { cpu: json('0.5'), memory: '1Gi' }
          env: concat(databaseEnv, [
            { name: 'JWT_SECRET', secretRef: 'jwt-secret' }
            { name: 'BOOTSTRAP_ADMIN_EMAIL', value: adminEmail }
            { name: 'BOOTSTRAP_ADMIN_PASSWORD', secretRef: 'admin-password' }
            { name: 'COOKIE_SECURE', value: 'true' } // the UI is served over HTTPS
            // SSO callbacks: the frontend's address, known from the environment (the frontend depends on the API).
            { name: 'PUBLIC_URL', value: 'https://${prefix}-web.${environment.properties.defaultDomain}' }
          ], demoKeyEnv, demoModeEnv, aiEnv)
          probes: [
            { type: 'Readiness', httpGet: { path: '/actuator/health', port: 8080 }, initialDelaySeconds: 20 }
          ]
        }
      ]
      // Rate limits live in PostgreSQL, so the API can scale out.
      scale: { minReplicas: 1, maxReplicas: 3 }
    }
  }
  dependsOn: [ database, allowAzure ]
}

resource worker 'Microsoft.App/containerApps@2024-03-01' = {
  name: '${prefix}-worker'
  location: location
  properties: {
    managedEnvironmentId: environment.id
    configuration: {
      registries: registries
      secrets: concat(registrySecrets, [ { name: 'database-password', value: postgresPassword } ])
    }
    template: {
      containers: [
        {
          name: 'worker'
          image: '${registry}/incidentradar-worker:${imageTag}'
          resources: { cpu: json('0.25'), memory: '0.5Gi' }
          env: concat(databaseEnv, [
            { name: 'PUBLIC_URL', value: 'https://${frontend.properties.configuration.ingress.fqdn}' }
          ], empty(notifyWebhookUrl) ? [] : [ { name: 'NOTIFY_WEBHOOK_URL', value: notifyWebhookUrl } ])
        }
      ]
      scale: { minReplicas: 1, maxReplicas: 1 }
    }
  }
  // Created after the API (through the frontend reference above), which applies the migrations first.
}

resource frontend 'Microsoft.App/containerApps@2024-03-01' = {
  name: '${prefix}-web'
  location: location
  properties: {
    managedEnvironmentId: environment.id
    configuration: {
      ingress: { external: true, targetPort: 8080, transport: 'http', allowInsecure: false }
      registries: registries
      secrets: registrySecrets
    }
    template: {
      containers: [
        {
          name: 'frontend'
          image: '${registry}/incidentradar-frontend:${imageTag}'
          resources: { cpu: json('0.25'), memory: '0.5Gi' }
          env: [ { name: 'API_UPSTREAM', value: 'http://${api.name}' } ]
        }
      ]
      scale: { minReplicas: 1, maxReplicas: 2 }
    }
  }
}

resource catalogue 'Microsoft.App/containerApps@2024-03-01' = if (deployDemo) {
  name: '${prefix}-catalogue'
  location: location
  properties: {
    managedEnvironmentId: environment.id
    configuration: {
      ingress: { external: false, targetPort: 8081, transport: 'http' }
      registries: registries
      secrets: concat(registrySecrets, [ { name: 'ingestion-key', value: catalogueIngestionKey } ])
    }
    template: {
      containers: [
        {
          name: 'catalogue'
          image: '${registry}/incidentradar-catalogue:${imageTag}'
          resources: { cpu: json('0.25'), memory: '0.5Gi' }
          env: [
            { name: 'INCIDENTRADAR_URL', value: 'http://${api.name}' }
            { name: 'INCIDENTRADAR_KEY', secretRef: 'ingestion-key' }
            { name: 'APP_VERSION', value: imageTag }
          ]
        }
      ]
      scale: { minReplicas: 1, maxReplicas: 1 }
    }
  }
}

resource commandes 'Microsoft.App/containerApps@2024-03-01' = if (deployDemo) {
  name: '${prefix}-commandes'
  location: location
  properties: {
    managedEnvironmentId: environment.id
    configuration: {
      registries: registries
      secrets: concat(registrySecrets, [ { name: 'ingestion-key', value: commandesIngestionKey } ])
    }
    template: {
      containers: [
        {
          name: 'commandes'
          image: '${registry}/incidentradar-commandes:${imageTag}'
          resources: { cpu: json('0.25'), memory: '0.5Gi' }
          env: [
            { name: 'INCIDENTRADAR_URL', value: 'http://${api.name}' }
            { name: 'INCIDENTRADAR_KEY', secretRef: 'ingestion-key' }
            { name: 'APP_VERSION', value: imageTag }
            { name: 'CATALOGUE_URL', value: 'http://${prefix}-catalogue' }
            { name: 'DEMO_TRAFFIC', value: 'true' }
          ]
        }
      ]
      scale: { minReplicas: 1, maxReplicas: 1 }
    }
  }
}

@description('Public URL of the dashboard.')
output url string = 'https://${frontend.properties.configuration.ingress.fqdn}'

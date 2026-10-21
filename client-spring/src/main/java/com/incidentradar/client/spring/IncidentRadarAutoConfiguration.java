package com.incidentradar.client.spring;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import com.incidentradar.client.IncidentRadarClient;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Adding this module and setting {@code incidentradar.url} and {@code incidentradar.ingestion-key}
 * is enough: requests are measured, WARN/ERROR logs forwarded, heartbeats sent, and a deployment
 * event recorded at startup.
 */
@AutoConfiguration
// Off unless a URL is configured, so the application also runs without IncidentRadar.
@ConditionalOnExpression("!'${incidentradar.url:}'.isBlank()")
@EnableConfigurationProperties(IncidentRadarProperties.class)
public class IncidentRadarAutoConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    IncidentRadarClient incidentRadarClient(IncidentRadarProperties properties) {
        if (properties.ingestionKey() == null || properties.ingestionKey().isBlank()) {
            throw new IllegalStateException("incidentradar.ingestion-key must be set when incidentradar.url is");
        }
        return IncidentRadarClient.builder(properties.url(), properties.ingestionKey())
                .heartbeatInterval(properties.heartbeatInterval())
                .build();
    }

    /** Records the running version once the application is ready to serve. */
    @Bean
    ApplicationListener<ApplicationReadyEvent> incidentRadarDeploymentEvent(
            IncidentRadarClient client, IncidentRadarProperties properties) {
        return event -> client.deployment(
                properties.version(), "Started " + event.getApplicationContext().getId());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    static class WebConfiguration {

        @Bean
        FilterRegistrationBean<RequestMetricsFilter> incidentRadarRequestMetricsFilter(IncidentRadarClient client) {
            var registration = new FilterRegistrationBean<>(new RequestMetricsFilter(client));
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return registration;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(LoggerContext.class)
    static class LogbackConfiguration {

        @Bean
        ApplicationListener<ApplicationReadyEvent> incidentRadarLogbackAppender(IncidentRadarClient client) {
            return event -> {
                if (LoggerFactory.getILoggerFactory() instanceof LoggerContext context) {
                    var appender = new IncidentRadarLogbackAppender(client);
                    appender.setContext(context);
                    appender.start();
                    context.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(appender);
                }
            };
        }
    }
}

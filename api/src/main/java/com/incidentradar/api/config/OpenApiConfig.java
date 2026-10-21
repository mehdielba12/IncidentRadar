package com.incidentradar.api.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Description of the API shown by Swagger UI at /api/docs. */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    public static final String USER_TOKEN = "userToken";
    public static final String INGESTION_KEY = "ingestionKey";

    @Bean
    OpenAPI incidentRadarOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("IncidentRadar API")
                        .version("1.0")
                        .description("""
                                Monitoring and incident diagnosis platform.

                                **Users** log in with `POST /api/auth/login`, then send the returned token as
                                `Authorization: Bearer <token>` (the web UI uses an HttpOnly cookie instead).
                                **Applications** send events to `/api/ingest/batch` with their `X-Ingestion-Key`.
                                The two credentials are not interchangeable. Errors use `application/problem+json`.
                                """)
                        .license(new License().name("Portfolio project")))
                .components(new Components()
                        .addSecuritySchemes(
                                USER_TOKEN,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT"))
                        .addSecuritySchemes(
                                INGESTION_KEY,
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.APIKEY)
                                        .in(SecurityScheme.In.HEADER)
                                        .name("X-Ingestion-Key")))
                .addSecurityItem(new SecurityRequirement().addList(USER_TOKEN));
    }
}

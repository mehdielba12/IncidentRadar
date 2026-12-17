# syntax=docker/dockerfile:1
# Builds one Spring Boot module of the reactor, for example:
#   docker build --build-arg MODULE=api .
#   docker build --build-arg MODULE=demo/catalogue .

FROM maven:3.10.0-eclipse-temurin-27 AS build
ARG MODULE
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -pl ${MODULE} -am package -DskipTests \
    && cp ${MODULE}/target/$(basename ${MODULE}).jar /app.jar

FROM eclipse-temurin:21-jre
# Security updates of the base image packages. Pebble (a Go service manager shipped with the base
# image, unused here: the entrypoint is java) is removed, along with the Go vulnerabilities Trivy reports in it.
RUN apt-get update && apt-get upgrade -y --no-install-recommends && rm -rf /var/lib/apt/lists/* \
    && rm -f /usr/bin/pebble \
    && useradd --system --uid 10001 --create-home app
WORKDIR /app
COPY --from=build /app.jar app.jar
# Numeric user, so Kubernetes can enforce runAsNonRoot.
USER 10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]

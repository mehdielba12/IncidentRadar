FROM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build

# Unprivileged nginx: runs as a non-root user (101) and listens on 8080.
FROM nginxinc/nginx-unprivileged:1.29-alpine
# Security updates of the base image packages (the tag can lag behind Alpine fixes).
USER root
RUN apk upgrade --no-cache
USER 101
# Address of the API as seen from this container (Docker Compose service name by default).
ENV API_UPSTREAM=http://api:8080
COPY nginx.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /app/dist /usr/share/nginx/html

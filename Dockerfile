FROM eclipse-temurin:17-jre-alpine
LABEL maintainer="free-code"

ARG MODULE=free-system

WORKDIR /app

COPY ${MODULE}/target/${MODULE}-*.jar app.jar

EXPOSE 8080

# 基于 alpine（busybox wget），镜像里没有 curl；每个服务都暴露 GET /health
HEALTHCHECK --interval=15s --timeout=5s --start-period=30s --retries=5 \
    CMD wget -q -O /dev/null http://localhost:8080/health || exit 1

ENTRYPOINT ["java", "-jar", "-Xms256m", "-Xmx512m", "app.jar"]

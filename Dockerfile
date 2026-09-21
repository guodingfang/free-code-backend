FROM eclipse-temurin:17-jre-alpine
LABEL maintainer="free-code"

ARG MODULE=free-system

WORKDIR /app

COPY ${MODULE}/target/${MODULE}-*.jar app.jar

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "-Xms256m", "-Xmx512m", "app.jar"]

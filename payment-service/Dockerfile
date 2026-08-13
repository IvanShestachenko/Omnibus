FROM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /app

COPY .mvn/ .mvn
COPY mvnw ./
COPY payment-service/pom.xml ./pom.xml
RUN chmod 0755 mvnw

COPY payment-service/src/main ./src/main
RUN ./mvnw -B --no-transfer-progress clean package -Dmaven.test.skip=true

FROM eclipse-temurin:21-jre-jammy

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY --from=build --chown=10001:10001 /app/target/*.jar app.jar

ENV PORT=8080 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -Djava.io.tmpdir=/tmp"

USER 10001:10001
EXPOSE 8080

HEALTHCHECK --start-period=30s --interval=30s --timeout=3s --retries=3 \
    CMD ["curl", "--fail", "--silent", "--show-error", "http://127.0.0.1:8080/actuator/health/liveness"]

STOPSIGNAL SIGTERM
ENTRYPOINT ["java", "-jar", "app.jar"]

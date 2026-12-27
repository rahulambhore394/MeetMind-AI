# Multi-stage build so `docker compose build` works from a clean checkout
# (no pre-built target/*.jar required).
FROM maven:3.9-eclipse-temurin-21 AS builder
WORKDIR /app
COPY pom.xml .
RUN mvn -B -q -DskipTests dependency:go-offline || true
COPY src ./src
RUN mvn -B -DskipTests clean package

FROM eclipse-temurin:21-jre
# ffmpeg lets the recording pipeline normalise uploads to 16 kHz mono before transcription.
# Without it the service falls back to transcribing the original upload, so this is an
# optimisation rather than a hard dependency. curl exists so the compose healthcheck can probe
# /actuator/health instead of guessing from an open port.
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=builder /app/target/*.jar app.jar
EXPOSE 8080
# Shell form so ${SPRING_PROFILES_ACTIVE} is expanded at runtime.
ENTRYPOINT ["sh", "-c", "exec java -Dspring.profiles.active=${SPRING_PROFILES_ACTIVE:-prod} -jar app.jar"]

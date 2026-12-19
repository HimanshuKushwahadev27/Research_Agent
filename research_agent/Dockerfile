# ---------- Stage 1: build ----------
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace

# Copy pom first so the dependency layer is cached between builds
COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -DskipTests package \
    && cp target/research_agent-*.jar /workspace/app.jar

# ---------- Stage 2: runtime ----------
FROM eclipse-temurin:21-jre-jammy

# curl is only needed for the healthcheck
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

# Run as a non-root user
RUN useradd --system --uid 10001 --create-home app \
    && mkdir -p /app/data \
    && chown -R app:app /app

WORKDIR /app
COPY --from=build --chown=app:app /workspace/app.jar /app/app.jar

USER app
EXPOSE 8080

# Render/Cloud Run inject PORT; fall back to 8080 locally
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
    CMD curl --fail --silent "http://localhost:${PORT:-8080}/actuator/health" || exit 1

# Keep the JVM inside a 512 MB container
ENTRYPOINT ["java", \
    "-XX:MaxRAMPercentage=65", \
    "-XX:+UseSerialGC", \
    "-Xss512k", \
    "-jar", "/app/app.jar"]
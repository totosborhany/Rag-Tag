# syntax=docker/dockerfile:1

# ===================================================================
# Stage 1: Build the Spring Boot application with Gradle
# ===================================================================
FROM eclipse-temurin:21-jdk-jammy AS builder

WORKDIR /workspace

# Copy Gradle wrapper and build metadata first to maximize layer caching
COPY gradlew settings.gradle build.gradle ./
COPY gradle ./gradle

RUN sed -i 's/\r$//' gradlew && chmod +x gradlew

# Pre-download dependencies (cached unless build files change)
RUN ./gradlew dependencies --no-daemon

# Copy application source and build the executable JAR
COPY src ./src
RUN ./gradlew bootJar -x test --no-daemon \
    && cp "$(find build/libs -maxdepth 1 -type f -name '*.jar' ! -name '*-plain.jar' | head -n 1)" app.jar \
    && java -Djarmode=tools -jar app.jar extract --layers --destination extracted

# ===================================================================
# Stage 2: Minimal JRE runtime image
# ===================================================================
FROM eclipse-temurin:21-jre-jammy AS runtime

RUN groupadd --system spring && useradd --system --gid spring spring

WORKDIR /app

# Copy Spring Boot layers from least to most frequently changing
COPY --from=builder --chown=spring:spring /workspace/extracted/dependencies/ ./
COPY --from=builder --chown=spring:spring /workspace/extracted/spring-boot-loader/ ./
COPY --from=builder --chown=spring:spring /workspace/extracted/snapshot-dependencies/ ./
COPY --from=builder --chown=spring:spring /workspace/extracted/application/ ./

USER spring:spring

EXPOSE 8080

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -Djava.security.egd=file:/dev/./urandom"

HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
    CMD curl -fsS http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]

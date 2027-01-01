FROM eclipse-temurin:21-jdk-alpine AS builder

WORKDIR /workspace

# Copy Gradle wrapper and build configuration first to maximize layer caching
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle/ gradle/
RUN chmod +x gradlew \
    && ./gradlew dependencies --no-daemon || true

# Copy application source and assemble the executable Spring Boot JAR
COPY src/ src/
RUN ./gradlew bootJar -x test -x ktlintCheck -x detekt --no-daemon

FROM eclipse-temurin:21-jre-alpine AS runtime

RUN apk add --no-cache curl \
    && addgroup -g 1001 -S spiko \
    && adduser -u 1001 -S spiko -G spiko

WORKDIR /app

COPY --from=builder /workspace/build/libs/spiko-fin-*.jar /app/spiko-fin.jar
RUN chown root:spiko /app /app/spiko-fin.jar \
    && chmod 0750 /app \
    && chmod 0440 /app/spiko-fin.jar

USER spiko

EXPOSE 8080

HEALTHCHECK --interval=10s --timeout=5s --start-period=30s --retries=5 \
  CMD curl -sf http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/spiko-fin.jar"]

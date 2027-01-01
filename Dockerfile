FROM eclipse-temurin:21.0.13.1_2-jdk-alpine@sha256:c07bb82e004a166b5d3d63b84ad70e2e822f228505e2e0c0b8dfdc2890d22f13 AS builder

WORKDIR /workspace

# Copy Gradle wrapper and build configuration first to maximize layer caching
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle/ gradle/
RUN chmod +x gradlew \
    && ./gradlew dependencies --no-daemon

# Copy application source and assemble the executable Spring Boot JAR
COPY src/ src/
RUN ./gradlew bootJar -x test -x ktlintCheck -x detekt --no-daemon

FROM eclipse-temurin:21.0.13.1_2-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS runtime

RUN apk upgrade --no-cache \
    && apk add --no-cache curl \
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

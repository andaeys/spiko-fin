FROM eclipse-temurin:21-jre-alpine

RUN apk add --no-cache curl \
    && addgroup -g 1001 -S spiko \
    && adduser -u 1001 -S spiko -G spiko

WORKDIR /app

COPY build/libs/spiko-fin-*.jar /app/spiko-fin.jar
RUN chown -R spiko:spiko /app

USER spiko

EXPOSE 8080

HEALTHCHECK --interval=10s --timeout=5s --start-period=30s --retries=5 \
  CMD curl -sf http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/spiko-fin.jar"]

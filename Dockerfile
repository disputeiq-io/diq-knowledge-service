FROM eclipse-temurin:21-jre-alpine
RUN apk add --no-cache curl \
    && addgroup -S diq \
    && adduser -S diq -G diq
WORKDIR /app
COPY build/libs/*-0.1.0-SNAPSHOT.jar /app/app.jar
RUN chown diq:diq /app/app.jar
USER diq
EXPOSE 8084
ENTRYPOINT ["java", "--enable-preview", "-XX:+UseZGC", "-XX:+ZGenerational", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]

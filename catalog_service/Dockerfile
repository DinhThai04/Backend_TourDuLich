# --- Stage 1: Build with Maven ---
FROM maven:3.9-eclipse-temurin-21-alpine AS build
WORKDIR /app
COPY . .
RUN mvn clean package -Dmaven.test.skip=true

# --- Stage 2: Runtime ---
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar
RUN addgroup -S app && adduser -S -G app app \
    && mkdir -p /app/data && chown -R app:app /app
USER app

EXPOSE 8082
ENTRYPOINT ["sh", "-c", "exec java -Xms160m -Xmx${JAVA_XMX:-384m} -XX:+UseG1GC -XX:MaxMetaspaceSize=176m -XX:MaxDirectMemorySize=32m -Xss256k -XX:+ExitOnOutOfMemoryError -Dspring.jmx.enabled=false -Djava.security.egd=file:/dev/./urandom -jar app.jar"]

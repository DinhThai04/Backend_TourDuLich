# --- Giai đoạn 1: Build bằng Maven ---
FROM maven:3.9-eclipse-temurin-21-alpine AS build
WORKDIR /app
COPY . .
RUN mvn clean package -Dmaven.test.skip=true

# --- Giai đoạn 2: Chạy ứng dụng ---
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar
# Chạy bằng user không đặc quyền.
RUN addgroup -S app && adduser -S -G app app \
    && mkdir -p /app/data && chown -R app:app /app
USER app

EXPOSE 8091
# Heap mặc định 320m cho stack < 6 GB RAM; override bằng JAVA_XMX hoặc JAVA_OPTS trong docker-compose.yml.
ENTRYPOINT ["sh", "-c", "exec java -Xms96m -Xmx${JAVA_XMX:-320m} -XX:+UseG1GC -XX:MaxMetaspaceSize=144m -Xss256k -XX:+ExitOnOutOfMemoryError -Dspring.jmx.enabled=false -Djava.security.egd=file:/dev/./urandom ${JAVA_OPTS:-} -jar app.jar"]

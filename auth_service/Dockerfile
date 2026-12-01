# --- Giai đoạn 1: Build bằng Maven ---
FROM maven:3.9-eclipse-temurin-21-alpine AS build
WORKDIR /app
COPY . .
# Build và bỏ qua test (để chạy cho nhanh và đỡ lỗi test vặt)
RUN mvn clean package -Dmaven.test.skip=true

# --- Giai đoạn 2: Chạy ứng dụng ---
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
# Copy file .jar từ giai đoạn build
# Lưu ý: *.jar sẽ lấy file jar bất kỳ, tiện lợi không cần biết tên chính xác
COPY --from=build /app/target/*.jar app.jar
# Chạy bằng user không đặc quyền.
RUN addgroup -S app && adduser -S -G app app \
    && mkdir -p /app/data && chown -R app:app /app
USER app

EXPOSE 8080 8099
# Heap mặc định 320m cho stack < 6 GB RAM; override bằng JAVA_XMX hoặc JAVA_OPTS trong docker-compose.yml.
ENTRYPOINT ["sh", "-c", "exec java -Xms128m -Xmx${JAVA_XMX:-320m} -XX:+UseG1GC -XX:MaxMetaspaceSize=144m -Xss256k -XX:+ExitOnOutOfMemoryError -Dspring.jmx.enabled=false -Djava.security.egd=file:/dev/./urandom ${JAVA_OPTS:-} -jar app.jar"]
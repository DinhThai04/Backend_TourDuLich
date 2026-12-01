FROM maven:3.9-eclipse-temurin-21-alpine AS build
WORKDIR /src
COPY order_service/pom.xml order_service/pom.xml
COPY order_service/src/main order_service/src/main
RUN mvn -B -f order_service/pom.xml -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /src/order_service/target/order_service-0.0.1-SNAPSHOT.jar app.jar
RUN addgroup -S app && adduser -S -G app app
USER app
EXPOSE 8081
ENTRYPOINT ["sh", "-c", "exec java -Xms192m -Xmx${JAVA_XMX:-512m} -XX:+UseG1GC -XX:MaxMetaspaceSize=192m -Xss256k -XX:+ExitOnOutOfMemoryError -jar /app/app.jar"]

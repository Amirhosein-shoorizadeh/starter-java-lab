FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml ./
COPY src ./src
RUN mvn -B package -DskipTests
RUN curl -fsSL -o /tmp/opentelemetry-javaagent.jar \
    https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v2.34.0/opentelemetry-javaagent.jar

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /src/target/starter-service.jar ./app.jar
COPY --from=build --chmod=644 /tmp/opentelemetry-javaagent.jar /otel/agent.jar
RUN chmod 755 /otel
ENV SERVER_ADDRESS=0.0.0.0
ENV JAVA_TOOL_OPTIONS="-javaagent:/otel/agent.jar"
USER 10001:10001
EXPOSE 8085
ENTRYPOINT ["java", "-jar", "app.jar"]

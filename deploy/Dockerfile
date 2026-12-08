# One image recipe for every Spring Boot service. Build with --build-arg JAR=<path to boot jar>.
# The jar is split into layers so a code change only rebuilds the small application layer.

FROM eclipse-temurin:21-jre-alpine AS extract
WORKDIR /build
ARG JAR
COPY ${JAR} app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:21-jre-alpine
# libstdc++ is needed by RocksDB, the native state store under Kafka Streams.
RUN apk add --no-cache libstdc++ && addgroup -S -g 10001 app && adduser -S -u 10001 -G app app
WORKDIR /app
COPY --from=extract /build/extracted/dependencies/ ./
COPY --from=extract /build/extracted/spring-boot-loader/ ./
COPY --from=extract /build/extracted/snapshot-dependencies/ ./
COPY --from=extract /build/extracted/application/ ./
# Numeric uid so Kubernetes can verify runAsNonRoot.
USER 10001
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]

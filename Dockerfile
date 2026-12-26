# The image of stores-service: a jar that is already built, on a Java 17 runtime.
#   ./gradlew bootJar && docker build -t oms/stores-service:local .
# The jar is built outside, so no GitHub Packages token gets near an image and a local build uses ../oms-core (ADR 0005).
# No profile is active by default, but the jar carries local defaults (localhost addresses, postgres/postgres, test keys). A
# missing bucket or OMS_SECURITY_* stops the start; the others silently fall back to those defaults. A real environment must set SPRING_DATASOURCE_URL, SPRING_FLYWAY_URL, DB_USER, DB_PASSWORD, AWS_REGION,
# AWS_S3_STORE_PRODUCT_BUCKET, OMS_SECURITY_ISSUER_URI and OMS_SECURITY_JWK_SET_URI, and set AWS_ENDPOINT, AWS_ACCESS_KEY and
# AWS_SECRET_KEY to empty (then the AWS SDK finds the credentials itself). Pin a fuller tag than 17-jre there.

FROM eclipse-temurin:17-jre AS layers
WORKDIR /work
# Fails when more than one jar is there (an old version): run ./gradlew clean bootJar.
COPY build/libs/*.jar app.jar
RUN java -Djarmode=layertools -jar app.jar extract

FROM eclipse-temurin:17-jre
RUN useradd --system --uid 10001 --no-create-home app
WORKDIR /app
# From the layer that changes least to the one that changes with every build.
COPY --from=layers /work/dependencies/ ./
COPY --from=layers /work/spring-boot-loader/ ./
COPY --from=layers /work/snapshot-dependencies/ ./
COPY --from=layers /work/application/ ./
USER 10001
# The heap follows the container's memory limit; the rest is for threads, classes and buffers.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError"
# 8048 API; 9048 actuator, never on a public network.
EXPOSE 8048 9048
# Exec form: java gets the stop signal itself.
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]

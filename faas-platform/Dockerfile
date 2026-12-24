FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src src
RUN mvn -q -B -DskipTests package

# The API: no Docker client, no Docker socket, not root.
FROM eclipse-temurin:21-jre AS api
COPY --from=build /src/target/faas-0.0.1-SNAPSHOT.jar /app.jar
# docker compose exec api keys add <name>
RUN printf '#!/bin/sh\nexec java -XX:TieredStopAtLevel=1 -jar /app.jar keys "$@"\n' > /usr/local/bin/keys && chmod 755 /usr/local/bin/keys
USER 10001:10001
ENV FAAS_WORKER_ENABLED=false SERVER_ADDRESS=0.0.0.0
EXPOSE 8080
HEALTHCHECK --interval=5s --timeout=3s --start-period=60s --retries=5 \
  CMD ["curl", "-fsS", "http://localhost:8080/api/v1/health"]
ENTRYPOINT ["java", "-jar", "/app.jar"]

# The worker: opens no port. It stays root because access to the Docker socket is
# equal to root on the host anyway. See docs/decisions/0001-job-isolation.md.
FROM eclipse-temurin:21-jre AS worker
COPY --from=docker:29-cli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=build /src/target/faas-0.0.1-SNAPSHOT.jar /app.jar
ENV SPRING_MAIN_WEB_APPLICATION_TYPE=none
ENTRYPOINT ["java", "-jar", "/app.jar"]

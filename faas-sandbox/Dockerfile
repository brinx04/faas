# The image each job runs in. It holds a JDK and the runner below, nothing else.
FROM eclipse-temurin:21-jdk AS build
COPY Runner.java /src/
RUN javac -d /runner /src/Runner.java

FROM eclipse-temurin:21-jdk
COPY --from=build /runner /runner
COPY run.sh /runner/run.sh
USER 65534:65534
WORKDIR /tmp
ENTRYPOINT ["sh", "/runner/run.sh"]

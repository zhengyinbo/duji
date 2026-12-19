ARG JAVA_BASE=eclipse-temurin:17-jre-jammy
FROM ${JAVA_BASE}
WORKDIR /app
COPY --chown=10001:10001 WattLog.jar /app/WattLog.jar
USER 10001:10001
ENTRYPOINT ["java","-Xms48m","-Xmx224m","-XX:ActiveProcessorCount=2","-XX:+ExitOnOutOfMemoryError","-Duser.home=/tmp","-Duser.timezone=Asia/Shanghai","-jar","/app/WattLog.jar","--server.address=127.0.0.1","--server.port=18638"]

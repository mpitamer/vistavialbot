# Imagen para una futura ejecución en servidor (la versión actual se usa en local con run.bat / run.sh).
# docker build -t vistavialbot .
# docker run -d --name vistavialbot -e TELEGRAM_BOT_TOKEN=... -v vistavial-data:/app/data vistavialbot

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -B -ntp dependency:go-offline
COPY src ./src
RUN mvn -B -ntp package -DskipTests

FROM eclipse-temurin:21-jre
RUN useradd --system --create-home --home-dir /app vistavial
WORKDIR /app
COPY --from=build /src/target/vistavialbot.jar /app/vistavialbot.jar
RUN mkdir -p /app/data /app/logs && chown -R vistavial /app
USER vistavial
VOLUME ["/app/data"]
ENV TZ=Europe/Madrid
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/vistavialbot.jar"]

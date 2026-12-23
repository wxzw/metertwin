FROM node:20-alpine AS ui-builder
WORKDIR /app/web-ui
COPY web-ui/package*.json ./
RUN npm ci
COPY web-ui/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-17 AS core-builder
WORKDIR /app/core-engine
COPY core-engine/pom.xml ./
RUN mvn dependency:go-offline -B
COPY core-engine/src ./src
COPY --from=ui-builder /app/web-ui/dist ./src/main/resources/static
RUN mvn package -DskipTests -B

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
ENV SERVER_ADDRESS=0.0.0.0 SERVER_PORT=8090 METERTWIN_DATA_DIR=/app/data
COPY --from=core-builder /app/core-engine/target/metertwin-core.jar /app/metertwin-core.jar
EXPOSE 8090 4059 9060
VOLUME ["/app/data"]
ENTRYPOINT ["java", "-Xms128m", "-Xmx512m", "-jar", "/app/metertwin-core.jar"]

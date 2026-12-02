# Build from the backend repo root; the frontend lives in a separate repo and is cloned at build time.
#   docker build --build-arg FRONTEND_REF=main -t moneyup .
FROM node:24-alpine AS frontend
RUN apk add --no-cache git
ARG FRONTEND_REPO=https://github.com/Rubensaghian/MoneyUp.git
ARG FRONTEND_REF=main
# Changes whenever frontend main moves, so Docker never reuses a stale clone layer.
ADD https://api.github.com/repos/Rubensaghian/MoneyUp/git/refs/heads/main /tmp/frontend-ref
RUN git clone --depth 1 --branch "$FRONTEND_REF" "$FRONTEND_REPO" /app
WORKDIR /app
RUN npm ci && npm run build

FROM eclipse-temurin:26-jdk AS backend
WORKDIR /src
COPY . .
COPY --from=frontend /app/dist/ src/main/resources/static/
RUN ./gradlew --no-daemon bootJar -x test && cp build/libs/*-SNAPSHOT.jar /app.jar

FROM eclipse-temurin:26-jre
COPY --from=backend /app.jar /app.jar
EXPOSE 8080
# Render sets PORT; Spring reads it via server.port below
ENTRYPOINT ["sh", "-c", "exec java -Dserver.port=${PORT:-8080} -jar /app.jar"]

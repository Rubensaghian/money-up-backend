# Build from the backend repo root; the frontend lives in a separate repo and is fetched at build time.
#   docker build -t moneyup .
FROM node:25-alpine AS frontend
RUN apk add --no-cache git
ARG FRONTEND_REPO=https://github.com/Rubensaghian/MoneyUp.git
ARG FRONTEND_REF=main
# Changes whenever frontend main moves, so Docker never reuses a stale fetch layer.
ADD https://api.github.com/repos/Rubensaghian/MoneyUp/git/refs/heads/main /tmp/frontend-ref
# fetch, not clone --branch: clone cannot take a commit SHA
RUN git init -q /app && git -C /app fetch --depth 1 "$FRONTEND_REPO" "$FRONTEND_REF" && git -C /app checkout -q FETCH_HEAD
WORKDIR /app
RUN npm ci && npm run build

FROM eclipse-temurin:26-jdk AS backend
WORKDIR /src
COPY . .
COPY --from=frontend /app/dist/ src/main/resources/static/
# Tests are gated by CI before Render deploys, not repeated here.
RUN ./gradlew --no-daemon bootJar -x test && cp build/libs/*-SNAPSHOT.jar /app.jar

FROM eclipse-temurin:26-jre
COPY --from=backend /app.jar /app.jar
EXPOSE 8080
# Render sets PORT; Spring reads it via server.port below
ENTRYPOINT ["sh", "-c", "exec java -Dserver.port=${PORT:-8080} -jar /app.jar"]

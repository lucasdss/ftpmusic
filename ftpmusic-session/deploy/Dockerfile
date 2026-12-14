# Build SPA
FROM node:22-alpine AS web
WORKDIR /web
COPY web/party/package.json web/party/package-lock.json* ./
RUN npm ci
COPY web/party/ ./
RUN npm run build

FROM node:22-alpine AS library-web
WORKDIR /web
COPY web/library/package.json web/library/package-lock.json* ./
RUN npm ci
COPY web/library/ ./
RUN npm run build

# Build gateway
FROM golang:1.27.5-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY . .
COPY --from=web /web/dist ./web/party/dist
COPY --from=library-web /web/dist ./web/library/dist
# git is not in the build context (.dockerignore). Pass the stamp or logs say dev:
#   docker build --build-arg VERSION="$(git describe --tags --always --dirty)" ...
ARG VERSION=dev
RUN CGO_ENABLED=0 go build -ldflags "-X github.com/lucasdss/ftpmusic-oss/ftpmusic-session/internal/buildinfo.Version=${VERSION}" -o /out/gateway ./cmd/gateway

FROM alpine:3.21
RUN apk add --no-cache ca-certificates wget
WORKDIR /app
COPY --from=build /out/gateway /app/gateway
COPY --from=web /web/dist /app/web/party/dist
COPY --from=library-web /web/dist /app/web/library/dist
ENV STATIC_DIR=/app/web/party/dist
ENV LIBRARY_STATIC_DIR=/app/web/library/dist
ENV KV_PATH=/data/session.db
EXPOSE 8080
ENTRYPOINT ["/app/gateway"]

# Build SPA
FROM node:22-alpine AS web
WORKDIR /web
COPY web/party/package.json web/party/package-lock.json* ./
RUN npm ci || npm install
COPY web/party/ ./
RUN npm run build

# Build gateway
FROM golang:1.27-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY . .
COPY --from=web /web/dist ./web/party/dist
RUN CGO_ENABLED=0 go build -o /out/gateway ./cmd/gateway

FROM alpine:3.21
RUN apk add --no-cache ca-certificates wget
WORKDIR /app
COPY --from=build /out/gateway /app/gateway
COPY --from=web /web/dist /app/web/party/dist
ENV STATIC_DIR=/app/web/party/dist
ENV KV_PATH=/data/session.db
EXPOSE 8080
ENTRYPOINT ["/app/gateway"]

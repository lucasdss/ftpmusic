.PHONY: build test spa run tidy docker-up

build: spa
	go build -o bin/gateway ./cmd/gateway

spa:
	cd web/party && npm install && npm run build

test:
	go test ./...
	cd web/party && npm install && npm test -- --run

tidy:
	go mod tidy

run: build
	ND_BASE_URL=$${ND_BASE_URL:-http://127.0.0.1:4533} \
	STATIC_DIR=./web/party/dist \
	PUBLIC_BASE_URL=$${PUBLIC_BASE_URL:-http://127.0.0.1:8080} \
	./bin/gateway

docker-up:
	docker compose -f deploy/docker-compose.yml up --build

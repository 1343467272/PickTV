ARG IMAGE_REGISTRY=docker.io
FROM ${IMAGE_REGISTRY}/library/golang:1.25.1-alpine3.22 AS build

WORKDIR /src
COPY go.mod go.sum ./
ARG GOPROXY=https://proxy.golang.org,direct
RUN GOPROXY="${GOPROXY}" go mod download
COPY . .
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /out/watchparty ./cmd/watchparty

FROM ${IMAGE_REGISTRY}/library/alpine:3.22.1
RUN addgroup -S watchparty && adduser -S -G watchparty watchparty
COPY --from=build /out/watchparty /usr/local/bin/watchparty
RUN mkdir /data && chown watchparty:watchparty /data
USER watchparty
EXPOSE 8080
VOLUME ["/data"]
ENTRYPOINT ["/usr/local/bin/watchparty"]

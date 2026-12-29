# syntax=docker/dockerfile:1

# PickTV WebUI — Docker / 远程模式
# 服务端运行 Node（点播源、解析、弹幕匹配、签名流代理）并内置 ffmpeg/ffprobe：
# 浏览器播放时按需转码为 H.264/AAC HLS（优先 VAAPI 硬解硬编，失败回退 CPU），
# 手机的外置 mpv 播放仍直接拉取原始流。不安装 mpv。仅支持 .js.md5 Node 点播源。

FROM debian:bookworm-slim AS node-runtime
# 按构建目标架构下载并校验内置 Node.js 18（x64 / arm64）。
# 国内网络可用 --build-arg NODE_MIRROR=https://npmmirror.com/mirrors/node 切换镜像。
ARG NODE_MIRROR=https://nodejs.org/dist
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl xz-utils \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /build
COPY scripts/install-node.sh /build/scripts/install-node.sh
RUN NODE_MIRROR="$NODE_MIRROR" bash /build/scripts/install-node.sh --force

FROM debian:bookworm-slim
LABEL org.opencontainers.image.title="PickTV WebUI" \
      org.opencontainers.image.description="PickTV WebUI in browser-decode (Docker/remote) mode" \
      org.opencontainers.image.version="1.0.0"

# ffmpeg/ffprobe 用于服务端按需转码；Intel VAAPI 驱动（iHD + 旧版 i965）用于 N100 等核显硬解硬编。
# 容器需要映射 /dev/dri 并加入宿主机 render 组（compose 已配置）才能使用 VAAPI，否则自动回退 CPU。
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg intel-media-va-driver i965-va-driver ca-certificates \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 1000 picktv \
    && useradd --uid 1000 --gid 1000 --home-dir /data --shell /usr/sbin/nologin picktv \
    && mkdir -p /data /opt/picktv-webui \
    && chown -R picktv:picktv /data /opt/picktv-webui

WORKDIR /opt/picktv-webui
COPY --chown=picktv:picktv server.js start.sh package.json README.md ./
COPY --chown=picktv:picktv src ./src
COPY --chown=picktv:picktv public ./public
COPY --from=node-runtime --chown=picktv:picktv /build/runtime ./runtime
COPY --chown=picktv:picktv docker-entrypoint.sh /usr/local/bin/picktv-webui-entrypoint
RUN chmod 0755 /usr/local/bin/picktv-webui-entrypoint /opt/picktv-webui/start.sh \
    && chmod 0755 /opt/picktv-webui/runtime/node/bin/node

ENV PICKTV_WEBUI_HOST=0.0.0.0 \
    PICKTV_WEBUI_PORT=8095 \
    PICKTV_WEBUI_DATA=/data \
    PICKTV_WEBUI_PLAYBACK=browser \
    PICKTV_TRANSCODE_HWACCEL=auto \
    PICKTV_TRANSCODE_VAAPI_DEVICE=/dev/dri/renderD128 \
    NODE_ENV=production

VOLUME ["/data"]
EXPOSE 8095
USER picktv

HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
  CMD ["/opt/picktv-webui/runtime/node/bin/node", "-e", "require('http').get('http://127.0.0.1:' + (process.env.PICKTV_WEBUI_PORT || 8095) + '/api/health', (r) => process.exit(r.statusCode === 200 ? 0 : 1)).on('error', () => process.exit(1))"]

ENTRYPOINT ["/usr/local/bin/picktv-webui-entrypoint"]

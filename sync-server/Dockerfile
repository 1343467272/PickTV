FROM node:22-alpine

LABEL maintainer="PickTV"
LABEL description="PickTV 自建历史同步服务器"

WORKDIR /app

# 零依赖，无需 npm install；只拷贝服务本身
# COPY 会继承宿主机文件权限，server.js 属主是 root 且宿主机权限收紧时，
# node 用户读不到入口文件（EACCES），因此显式 chmod。
COPY server.js entrypoint.sh ./
RUN chmod 0644 server.js \
    && chmod 0755 entrypoint.sh \
    && mkdir -p /data \
    && chown node:node /data \
    && apk add --no-cache su-exec

ENV PORT=9979 \
    DATA_FILE=/data/history.json

EXPOSE 9979

HEALTHCHECK --interval=30s --timeout=3s --start-period=5s --retries=3 \
  CMD node -e "fetch('http://127.0.0.1:'+(process.env.PORT||9979)+'/').then(r=>process.exit(r.ok?0:1)).catch(()=>process.exit(1))"

# entrypoint：root 启动时修正 /data 属主后降权到 node，兼顾挂载目录权限与安全
ENTRYPOINT ["/app/entrypoint.sh"]

# 前端播放库（vendor）

浏览器本地解码模式（Docker/远程）按需加载以下零构建库；它们只负责解封装/解码调度，
视频仍在浏览器本地解码。原生 mpv 模式不会加载这些文件。

| 文件 | 项目 | 版本 | 许可 | SHA-256 |
| --- | --- | --- | --- | --- |
| `hls.min.js` | [hls.js](https://github.com/video-dev/hls.js) | 1.5.20 | Apache-2.0（见 `HLS-LICENSE.txt`） | `d016c1230496ee59f3f5b01c16cce4cc01b5a1d3d357adec200c908b131ebe49` |
| `mpegts.min.js` | [mpegts.js](https://github.com/xqq/mpegts.js) | 1.8.0 | Apache-2.0（见 `MPEGTS-LICENSE.txt`） | `72ac2e074f9e7cc2ce5d473ecd2d6caab5fb72791a2fd5fd3d2b086727f88d0d` |

来源：jsDelivr（`https://cdn.jsdelivr.net/npm/hls.js@1.5.20/dist/hls.min.js`、
`https://cdn.jsdelivr.net/npm/mpegts.js@1.8.0/dist/mpegts.min.js`）。升级时请同步更新本表与许可证文件。

# Host tools

一些由 dgupb 插件/宿主环境使用的辅助脚本，不属于 DSH Go 原生面板。

## start-services.sh

幂等启动 dgupb 依赖的本地服务：Tor SOCKS 代理（默认 9050）与 VtuberMonitorLink 服务（默认 43110）。

```bash
bash tools/start-services.sh
# 可选覆盖：
VML_DIR=/path/to/VtuberMonitorLink TORRC=/etc/tor/torrc bash tools/start-services.sh
```

## webgrab.mjs

用无头 Chromium 打开 URL，输出标题与正文，可选截图。依赖宿主的 `playwright-core`（Node 20+）。

```bash
node tools/webgrab.mjs https://example.com --shot page.png --text-chars 4000
node tools/webgrab.mjs https://example.com --tor          # 走 127.0.0.1:9050
```

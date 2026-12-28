# recorder — リーリア / Android screen recorder

一个使用 `devkit/` 工具链（aapt2 + d8 + apksigner，无 Gradle）构建的 Android 屏幕录制器，带悬浮控制条、通知控制和后台前台服务。可选打包 `devkit/ffbuild` 生成的 `libffmpegcli.so` 用于 H.264 软件编码。

## 构建

需要 Android SDK（`ANDROID_SDK_ROOT`，默认 `/opt/android-sdk`）、JDK 11+、`R8_JAR`（默认 `/opt/r8/r8.jar`）和可选的 `FFBUILD_DIR`（默认 `/opt/ffbuild`）。

```bash
cd dgupb/recorder
bash build.sh        # 输出 out/rec.apk
```

签名为本地调试密钥：若 `debug.keystore` 不存在会自动生成并从 `.gitignore` 排除。可用 `RECORDER_KEYSTORE` 覆盖路径。

## 权限与行为

- 使用 `MediaProjection` 录屏、`SYSTEM_ALERT_WINDOW` 悬浮控制条和 `POST_NOTIFICATIONS` 通知。
- 录像默认保存到 `Movies/DSH录屏`。
- `tools/pack.py` 是早期独立 APK 重排工具，保留作参考；`build.sh` 已内联同样的布局处理。

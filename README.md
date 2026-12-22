# TVBox（影视仓源码重建版）

基于 [takagen99/Box](https://github.com/takagen99/Box) 源码的影视仓重建版，目标：

- 补齐影视仓相对 Box 的新增功能（自动换源/线路/解析、多仓管理、线路缓存等）
- 增强与夏杰语音的语音助手对接（搜索广播、结果回传、自动播放）
- GitHub Actions 自动构建 APK（artifact：`TVBox-debug-armeabi`）

**接手开发 / 了解现状请先读 [HANDOFF.md](HANDOFF.md)**（包含已完成改动、待办清单、构建方法、测试命令、关键文件索引）。

## 快速构建

```bash
./gradlew app:assembleArmeabiGenericNormalDebug
# 产物: app/build/outputs/apk/armeabiGenericNormal/debug/TVBox_debug-armeabi-generic-java.apk
```

需要 JDK 17 + Android SDK 34（详见 HANDOFF.md）。也可以直接 push 到 `main`，由 GitHub Actions 自动构建并上传 artifact。

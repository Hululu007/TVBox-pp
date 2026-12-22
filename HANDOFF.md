# 交接说明（HANDOFF）

本仓库是「影视仓」的**源码重建版**：以开源项目 [takagen99/Box](https://github.com/takagen99/Box) 为基座（影视仓 APK 的上游就是它），目标是补齐影视仓相对 Box 的新增功能，并增强与「夏杰语音」的语音助手对接，同时用 GitHub Actions 按需构建 APK。

> 接手前先读本文件。所有改动都在 `main` 分支；**CI 不再随每次 push 构建**，只在主动触发时产出新 APK，见第 10 节。

---

## 1. 仓库与构建

- 仓库：`https://github.com/zjh12120/TVBox`（public，main）
- 基线：`takagen99/Box` 源码（已重置 git 历史，首个 commit `964db93` 为上游基线）
- 当前最新 commit：见 `git log -1`（早期 `f243157` 含 CI 修复；近期提交见第 9 节）
- 包名：`com.github.tvbox.osc.tk`（generic flavor；与盒子上的影视仓 `com.huawei.himovceie` 可共存，互不影响）
- 构建产物：`app/build/outputs/apk/armeabiGenericNormal/release/TVBox_release-armeabi-generic-java.apk`（R8 收缩后约 16MB，用本机 `~/.android/debug.keystore` 同别名签名，可直接覆盖安装不丢配置）

### GitHub Actions（已验证通过，2026-12-22）

`.github/workflows/build.yml`：

- **仅 `workflow_dispatch` 手动触发**（不为小改动自动构建，见第 10 节）
- `ubuntu-latest` + Temurin JDK 17 + **直接使用 runner 预装的 Android SDK**（`/usr/local/lib/android/sdk`，不要用 `android-actions/setup-android@v3`：runner 镜像里的 cmdline-tools 16.0 已无 `tools` 包，该 action 会失败）；脚本里动态查找 `sdkmanager`，并写入 `ANDROID_HOME`/`ANDROID_SDK_ROOT`
- 安装 `platforms;android-34`、`build-tools;34.0.0`、`build-tools;30.0.3`（`pyramid` 模块声明了 30.0.3）、`platform-tools`
- 构建前生成 `local.properties`（`sdk.dir=$ANDROID_HOME`），否则 `:pyramid` 配置阶段报 `local.properties (No such file or directory)`
- 执行 `./gradlew --no-daemon app:assembleArmeabiGenericNormalRelease`（约 4 分钟，开启 R8）
- 上传 artifact：`TVBox-release-armeabi`（解压后即 APK）
- CI 里会把 `gradle/wrapper/gradle-wrapper.properties` 临时改成官方 `services.gradle.org`；本地文件里是腾讯镜像（国内本地构建用）

### 本地构建（Windows 已验证）

```bash
# JDK 17（AGP 7.4.2 / Gradle 7.5 不支持 JDK 19）
export JAVA_HOME="C:/path/to/jdk-17"
# local.properties 写入 sdk.dir（不要提交）
echo 'sdk.dir=C\:/Users/10456/android-sdk' > local.properties
sh ./gradlew --no-daemon app:assembleArmeabiGenericNormalDebug
```

- 首次构建约 4 分钟（下载依赖），增量 2 分钟左右
- 不需要 NDK（quickjs、ijk、p2p 等原生库都是预编译 `.so`）
- `normal` flavor 不需要 Python；`python` flavor（`pyramid` 模块）需要本机 Python 3.8 + chaquopy 依赖，且 `pyramid/build.gradle` 里写死了 `D:/Programs/Python/Python38/python.exe`，要用需改路径（CI 目前只构建 normal）

### 推送/代理注意

- 环境访问 GitHub 需要走本机代理 `http://127.0.0.1:7897`：`git -c http.proxy=http://127.0.0.1:7897 push ...`
- token 由用户提供，**不要写进仓库、脚本或文档**；推 `.github/workflows` 需要 token 有 `Contents: write` + `Workflows: write`

---

## 2. 已完成的改动

### commit `545f709`：语音接口改造

1. **`receiver/SearchReceiver.java`**
   - 搜索广播改走 `FastSearchActivity`（聚搜页，5 线程聚合全部站点，显示 `搜索(N/M)`），与影视仓一致
   - 支持 action：`android.content.movie.search.Action`（旧）和 `com.github.tvbox.osc.action.SEARCH`（别名，已在 `AndroidManifest.xml` 的 receiver intent-filter 里注册）
   - extra：`title`（优先）或 `keyword`；`legacy=true` 时回退到旧 `SearchActivity`
   - 如果 `FastSearchActivity` 已在栈中：`backActivity` + `EventBus.post(ServerEvent.SERVER_SEARCH, title)`；否则 `startActivity` 带 `title`

2. **`ui/activity/FastSearchActivity.java`**
   - 聚搜全部完成后写文件并广播：
     - 文件：`Android/data/com.github.tvbox.osc.tk/files/xiri_search.json`（`getExternalFilesDir(null)/xiri_search.json`，UTF-8，先写 `.tmp` 再 rename）
     - 广播：`com.github.tvbox.osc.action.SEARCH_RESULT`，extra：`title`、`count`、`path`、`json`（json 超过 200KB 时只给 path）
     - JSON 数组每项：`sourceKey` / `sourceName` / `id` / `name` / `year` / `note` / `type` / `pic`
     - logcat 标记：`XiriBridge`
   - 搜索线程数可配置：`Hawk.get(HawkConfig.SEARCH_THREADS, 5)`，范围 1~16

3. **`util/HawkConfig.java`**
   - 新增 `SEARCH_THREADS = "search_threads"`、`AUTO_CHANGE_SOURCE = "auto_change_source"`（后者留给自动换源用）

### 已有的可复用接口（Box 原版自带，未改动）

- 打开详情：广播 `android.content.movie.detail.Action`，extra `id` + `sourceKey`（`receiver/DetailReceiver.java`，会先 finish 旧 DetailActivity 再打开）
- 网页推送：`android.content.movie.custom.web.Action`（`CustomWebReceiver`）
- 聚搜页入口：`FastSearchActivity`，intent extra `title`
- 详情页内嵌预览播放：`ui/fragment/PlayFragment.java`；独立播放页：`ui/activity/PlayActivity.java`
- 全局配置/源/解析：`api/ApiConfig.java`（`sourceBeanList`、`parseBeanList`、`vipParseFlags`、`superParse`、`JarLoader/JsLoader/PyLoader`）
- 播放失败自动重试（现有）：`PlayActivity.autoRetry()` / `PlayFragment.autoRetry()`（只会切播放器 + 重播一次，**不会换解析/换线路/换站点**）
- 搜索数据结构：`bean/Movie.java` 的 `Movie.Video`（`id/sourceKey/name/year/note/type/pic/...`）

### 自动换源 / 线路缓存 / 多仓 / 语音自动播放（本次提交）

1. **`util/AutoChangeManager.java`（新增）**：自动换源管理单例
   - 开关：`HawkConfig.AUTO_CHANGE_SOURCE`（默认 true）、`PLAY_URL_CACHE`（默认 true）
   - 失败三级回退：缓存失效重取 → 换解析器（`nextParse`，优先 type 1/4）→ 换线路（`nextFlag`）→ 换站点（`nextSite`，基于最近一次聚搜结果 `SearchResultStore`，打开 `DetailActivity` 带 `autoplay=true`）；记录已试集合防止死循环
   - 线路缓存：key = `play_url_cache_v2_<md5(sourceKey|id|playFlag|episode)>`，值 JSON `{u,t,h}`（URL/时间/headers），TTL 24h，最多记录 200 个 key；播放失败自动清除并重取
2. **`util/SearchResultStore.java`（新增）**：内存保存最近一次聚搜结果，进程被杀后回退读取 `xiri_search.json`
3. **`receiver/AutoPlayReceiver.java`（新增）**：广播 `com.github.tvbox.osc.action.AUTO_PLAY`（`sourceKey+id+可选 episode/playFlag` 或 `title+index` 从最近聚搜结果选片）与 `com.github.tvbox.osc.action.OPEN_AND_PLAY`（同 AUTO_PLAY），自动打开详情并全屏播放，回传 `com.github.tvbox.osc.action.AUTO_PLAY_RESULT`（`ok/message/title/sourceKey/id/episode`）
4. **`DetailActivity.java`**：解析 `autoplay/episode/playFlag/title` extras；`onNewIntent` 支持复用；加载完成后自动 `jumpToPlayFull()` 全屏播放；手动切换线路/选集时重置自动换源记录
5. **`PlayActivity.java` / `PlayFragment.java`**：`errorWithRetry` 前接入 `autoChange(err)`；起播先查缓存命中直接播放；`playUrl()` 成功时写入缓存
6. **设置页**：`fragment_model.xml` 与 `layout-v21/fragment_model.xml` 都新增“自动换源”“线路缓存”“仓库管理”入口（注意 v21 覆盖手机布局）；`ModelSettingFragment` 增加开关与仓库管理对话框
7. **多仓管理**：`bean/MoreSourceBean.java` + `util/MoreSourceManager.java`
   - Hawk key：`api_url_bean`（JSON 数组，含 `sourceName/sourceUrl/localLineUrls/isLocalPackage/isSelected/showDelete`）、`api_history_list`
   - 首次使用自动从 `api_url`/`api_history` 迁移；切换/删除仓库同步写回 `api_url` 与 `api_history`，删除当前仓库自动切到下一个；在源地址对话框提交/选择历史时自动登记仓库
   - 设置页“仓库管理”可点击切换（`HomeActivity.reHome` 重载）或删除
8. **构建优化**：`gradle.properties` 开启 `org.gradle.parallel=true`、`org.gradle.caching=true`、`org.gradle.configureondemand=true`、`-Dfile.encoding=UTF-8`；CI 增加 `actions/cache@v4` 缓存 `~/.gradle/caches` 与 `~/.gradle/wrapper`，构建加 `--stacktrace`

---

## 3. 待办（按优先级）

### P0：自动换源 / 换线路 / 换解析 + 线路缓存

影视仓的 `AutoChangeParseManager`（smali 混淆类）提供了三级回退：“解析切换到 / 切换线路至 / 站点切换至”，并有“已开启/关闭自动换源”开关、播放失败后“重新为你发起聚搜”。Box 原版没有，需要在源码里实现：

1. 开关：`Hawk.get(HawkConfig.AUTO_CHANGE_SOURCE, true)`，设置页加入口
2. 失败触发点：
   - `PlayFragment` / `PlayActivity` 的 `setTip(err=true)`（解析错误、嗅探失败）、播放器 `onError`（ijk/Exo 报错）
   - 解析失败（`initParse`/`doParse` 返回空 URL）时：先换解析器（`ApiConfig.get().getParseBeanList()` / `SuperParse`）→ 再换线路（`mVodInfo.seriesFlags`，切换 `playFlag` 后重新 `play`）→ 再换站点（用片名重新聚搜，取下一个结果打开 `DetailActivity` 并自动播放）
   - 每次切换加提示（如“正在切换解析/线路/站点…”），避免死循环（记录已尝试的 解析器/线路/站点 集合）
3. 线路缓存：解析成功的最终 URL + headers 按 `sourceKey + id + playFlag + episode` 缓存（可带有效期/永久），下次起播先命中缓存；与自动换源联动（失败则清除该缓存项）
4. 聚搜失败自动重搜：搜索结果为空/播放失败时用同片名重新触发 `FastSearchActivity` 或直接换下一个候选

### P1：多仓管理（影视仓的 `MoreSourceBean`）

- 数据模型：`sourceName` / `sourceUrl` / `localLineUrls` / `isLocalPackage` / `isSelected` / `showDelete`
- Hawk key：`api_url_bean`（当前多仓列表）、`api_history_list`（历史），参考影视仓 APK 的 Hawk2.xml
- 设置页/首页提供“仓库/线路列表”：添加、删除、切换、自定义配置地址；切换后重载首页（`HomeActivity.reHome`）
- 兼容 Box 现有的单源 `api_url` / `api_history`

### P1：语音助手协议（夏杰侧对接）

现状已支持：

```
# 搜索（两种 action 均可）
am broadcast -a android.content.movie.search.Action --es title '三体'
am broadcast -a com.github.tvbox.osc.action.SEARCH --es title '三体'

# 结果回调（夏杰动态注册接收；或 root 读文件）
# action: com.github.tvbox.osc.action.SEARCH_RESULT
# extras: title / count / path / json
# file:   /sdcard/Android/data/com.github.tvbox.osc.tk/files/xiri_search.json

# 打开详情
am broadcast -a android.content.movie.detail.Action --es id '<id>' --es sourceKey '<sourceKey>'
```

待加（供夏杰 LLM 选片后自动播放）：

- 新增广播（建议 action `com.github.tvbox.osc.action.AUTO_PLAY`）：参数 `title` + `index`（或 `sourceKey` + `id` + 可选 `episode`），逻辑：搜索结果回传后按索引打开详情并自动选中默认线路、开始播放
- 或新增广播 `com.github.tvbox.osc.action.OPEN_AND_PLAY`：直接按 `sourceKey` + `id` 打开详情并自动播放第 0 集
- 播放失败时把“失败原因/是否已换源”广播回夏杰（可选）

### P2：其它影视仓小功能

- 模糊搜索 / 精确匹配开关
- 历史记录合并开关（`HISTORY_MERGE`）
- 播放页点击剧集自动全屏
- 网盘自动保存
- 备份/恢复（影视仓 `BackUpActivity`：Hawk + DB 备份还原）
- 壁纸切换、首页“站点推荐”、`H5Activity`、`PushDetailActivity`、`CrashActivity`
- 扫码远程推送 / 单仓·多仓推送识别（影视仓文案）

### P2：引擎/实现替换建议（需先和用户确认再动）

1. **JS 爬虫引擎**：Box 自带 `util/js/SpiderJS`、`JsSpider`（旧）；影视仓用的是 FongMi 的 `SpiderFm`（`com.fongmi.quickjs` + `com.whl.quickjs`）。建议移植 `FongMi/TV` 的 JS 封装（drpy / cat.js 兼容更好，影视仓同款），替换 `JsLoader` 实现
2. **搜索体验**：给单个源加超时（如 8s），避免个别源卡住导致一直“搜索中”；结果去重/按相关度排序；线程数已可配
3. **播放器**：保留 ijk + Exo；建议把 `androidx.media3` 从 1.3.1 升到新版，并调整默认播放器策略（m3u8 / HEVC 优先 Exo），风险低
4. **解析缓存**：即 P0 的线路缓存
5. **暂不动**：OkHttp 3.12（jar 爬虫依赖 3.x API，升级风险高）；加固/混淆/统计/Bugly/Umeng 不需要复刻

---

## 4. 测试方法（盒子：192.168.5.170:5555，Android 9，S905L3A，root）

```bash
export MSYS_NO_PATHCONV=1
ADB="C:/Users/10456/platform-tools/adb.exe"
D="192.168.5.170:5555"
$ADB connect $D
$ADB -s $D install -r app/build/outputs/apk/armeabiGenericNormal/debug/TVBox_debug-armeabi-generic-java.apk
# 首次需在设置里配置源地址（影视仓的配置是标准 TVBox 配置，可直接用；多仓列表在影视仓 Hawk 里加密，需要另行导出）
$ADB -s $D shell "am start -n com.github.tvbox.osc.tk/com.github.tvbox.osc.ui.activity.HomeActivity"
$ADB -s $D shell "logcat -c; am broadcast -a android.content.movie.search.Action --es title '三体'"
sleep 8
$ADB -s $D shell "cat /sdcard/Android/data/com.github.tvbox.osc.tk/files/xiri_search.json | head -c 600"
$ADB -s $D shell "logcat -d -s XiriBridge:*"
```

- 盒子上的影视仓 `com.huawei.himovceie` 保持原样，不要卸载（测试版包名不同，可共存）
- 之前的分析产物：影视仓反编译在 `C:/Users/10456/AppData/Local/Temp/ysc/dec`，影视仓原始数据备份 `ysc/ysc_backup.tgz`；上游 Box 克隆在 `C:/Users/10456/AppData/Local/Temp/tvbox_eval/box`（即当前工作目录，JDK17 在 `tvbox_eval/jdk17`）

---

## 5. 关键文件索引

| 文件 | 说明 |
|---|---|
| `app/src/main/java/com/github/tvbox/osc/receiver/SearchReceiver.java` | 语音搜索入口（已改） |
| `app/src/main/java/com/github/tvbox/osc/ui/activity/FastSearchActivity.java` | 聚搜页 + 结果回传（已改） |
| `app/src/main/java/com/github/tvbox/osc/ui/activity/SearchActivity.java` | 旧搜索页（保留） |
| `app/src/main/java/com/github/tvbox/osc/ui/activity/DetailActivity.java` | 详情页（线路列表、选集、自动换源的主要落点） |
| `app/src/main/java/com/github/tvbox/osc/ui/activity/PlayActivity.java` | 独立播放页（`autoRetry()`、`play()`、`initParse`、`doParse`） |
| `app/src/main/java/com/github/tvbox/osc/ui/fragment/PlayFragment.java` | 详情页内嵌预览播放（同上） |
| `app/src/main/java/com/github/tvbox/osc/api/ApiConfig.java` | 源/解析/直播配置，`parseBeanList`、`superParse` |
| `app/src/main/java/com/github/tvbox/osc/util/HawkConfig.java` | 配置 key 定义（已加 `SEARCH_THREADS`、`AUTO_CHANGE_SOURCE`） |
| `app/src/main/java/com/github/tvbox/osc/receiver/DetailReceiver.java` | 打开详情广播（已有） |
| `app/src/main/java/com/github/tvbox/osc/bean/Movie.java` | 搜索结果 `Movie.Video` 模型 |
| `.github/workflows/build.yml` | GitHub Actions 构建 |

---

## 6. 影视仓首页 UI 移植与动态调试（2026-12-22）

- 首页布局/资源/逻辑直接按影视仓 APK（6.1.7，jadx 反编译）移植：`HomeActivity` / `UserFragment` / `HomeHotVodAdapter` / `HomeTabBean` / `HomeTabManager`，以及 `activity_home.xml`、`fragment_user.xml`、`activity_home_top_indicator.xml`、`home_tab_view.xml`、`item_home_sort.xml`、`item_grid.xml`、`item_user_hot_vod.xml` 与对应 drawable/colors/dimens/ids。
- 同配置源加载失败修复：`ApiConfig.parseJson` 对 `lives` 无 `type` 字段不再 NPE；`HomeActivity.onPause` 只移除时钟任务，不再清掉配置/Jar 加载回调（系统权限弹窗导致卡 loading）。
- 首页默认推荐模式对齐影视仓：`App.initParams()` 中 `HOME_REC` 默认 `0`（豆瓣热播）。老用户若已存 `home_rec=1`，可在设置中切换，或用 frida 调用 `Hawk.put("home_rec", Integer.valueOf(0))` 后重启首页。
- Frida 动态调试环境（沙箱外系统 Python）：`C:/Users/10456/AppData/Local/Programs/Python/Python313/Scripts/frida.exe`（17.32.1，frida-tools 14.13.2）以及 `C:/Users/10456/tools/frida/venv16/`（frida 16.1.0，Java 桥接在 Android 9 32 位正常）；盒子端 `/data/local/tmp/frida-server`（16.1.0 android-arm）。代理：`http://127.0.0.1:7897`。
- 冷启动配置加载优化：`ApiConfig.loadConfig` 在存在本地缓存时立即解析缓存并回调成功，同时后台异步拉取云端配置；归一化比对内容一致则跳过，有差异才写回缓存、重新解析并在 spider 变化时清 jar 缓存，通过 `ConfigRefreshListener` 通知 HomeActivity 无感刷新（仅 spider 变化时重载页面）。`HomeActivity` 默认 `useCache=true`，`loadJar` 缓存损坏时自动删除并重下。frida 实测：到 `getSort` 从 ~4.56s 降到 ~3.70s（配置阶段 1.88s→0.28s），后台差异更新实测可触发界面刷新且缓存回写。

---

## 7. 冷启动首屏提速：首页数据磁盘缓存 + 请求错峰（2026-12-22）

frida 全链路打点发现：配置缓存其实 9ms 就解析完了，真正拖慢首屏的是 `SourceViewModel.sortCache` 只在内存、冷启动必丢，导致 `getSort()` 每次都要等 `Douban.homeContent(true)` 请求 `frodo.douban.com/api/v2/movie/recommend`（约 2.2s+），`showSuccess()` 与 `UserFragment` 直到 ~7.7~8.0s 才触发；此外 `jarLoader.load` 在主线程阻塞约 0.6s，配置后台拉取与本地控制服务在首屏前启动争抢带宽。

- `SourceViewModel`：新增 `files/sort_cache/<MD5(apiUrl|sourceKey)>.json` 磁盘缓存（Gson 序列化 `AbsSortXml`，含分类列表与首页推荐视频）。`getSort()` 先查内存、再读磁盘，命中立即 `postValue` 出画面；随后后台 `fetchSort()` 联网比对，仅当序列化结果变化时才 `commitSort()` 写盘并通知界面，避免二次重建闪烁；网络失败且已有旧缓存时保留首屏不清空。配置/spider 变化时 `clearSortDiskCache()` 清盘，配置内容变化时 `clearSortMemoryCache()` 强制重拉。
- `ApiConfig.loadJar`：缓存 jar 的 dex 加载移到后台单线程 `jarLoadExecutor`，完成后回主线程回调；损坏缓存自动删除重下。
- `ApiConfig.refreshConfigInBackground`：云端配置比对延后 2.5s 发起，与首屏 spider 请求错峰；`HomeActivity` 本地控制服务（`ControlManager.startServer` / `App.startWebserver`）延后 1.5s 启动；`initViewPager()` 每次重建前清空 `fragments`。
- frida 实测（连续两次冷启动）：首次无磁盘缓存时 `showSuccess` 7.97s 并生成 18.7KB sort 缓存；第二次命中磁盘缓存后 `showSuccess` **3.40s**（提升约 4.6s）、`UserFragment.initHomeHotVod` 3.88s，后台 `getSort` 比对与配置比对均无变化、未触发界面二次刷新。剩余约 1.8~2.0s 为应用自身进程/Activity 启动，`frodo.douban.com`、`pc-api.uc.cn`、`drive-pc.quark.cn` 等请求全部在首屏之后后台进行。


---

## 8. 冷启动黑屏期排查与第一档优化（2026-12-22）

- **黑屏根因（frida + logcat 实测）**：
  1. `AppTheme.NoActionBar` 的 `android:windowBackground` 为 `@android:color/transparent`，系统启动预览窗口透出纯黑，进程/Activity 初始化期间无任何画面。
  2. 启动期主线程连续阻塞（Choreographer Skipped 113~184 帧）：`App.onCreate` 751ms（EpgUtil.init 340ms、OkGoHelper.initDnsOverHttps 127ms、initParams 126ms、PlayerHelper/cleanPlayerCache/QuickJS ~55ms）、`HomeActivity.onCreate` 1063ms（布局 inflate ~480ms、initData 329ms 含 ApiConfig.parseJson 237ms）、`getSort` 磁盘 Gson 反序列化 204ms、`commitSort` 写盘 119ms、`initViewPager` 741ms。
  3. **占比最大的一段是系统进程启动**：`Start proc → MultiDex` 实测 2.5~3.6s。APK 含 **20 个 dex（31.0MB，其中 3 个主 dex 各 9~10MB）** 与 **20 个 so（35.9MB）**，Android 9 ART 加载/校验 dex 是主要耗时；这部分需通过 R8 裁剪/减依赖/分包优化才能进一步压缩，属第二档。
- **第一档实施（已落地）**：
  - 启动窗口：`styles.xml` 启用 `@drawable/app_splash_bg`（深色底 + 居中 app_icon），`BaseActivity.onCreate` 在 `super.onCreate` 后替换为纯色 `@color/color_window_bg`，避免 Logo 残留。
  - `App.onCreate` 延后非首屏项：`EpgUtil.init`（后台预热 + `getEpgInfo` 兜底同步初始化、volatile + ConcurrentHashMap 线程安全）、`PlayerHelper.init`、`FileUtils.cleanPlayerCache`、`QuickJSLoader.init` 统一延后 2.5s。
  - `OkGoHelper`：DOH 关闭时不再构建独立 OkHttpClient/SSL；设置页切换走 `applyDoh(pos)` 按需创建；`Spider.safeDns()` / `OkHttp.dns()` / `RemoteServer` 空值兜底 `Dns.SYSTEM`。
  - `SourceViewModel`：sort 磁盘缓存读/写/清盘统一放到单线程 `SORT_DISK_EXECUTOR`，`sortCache` 改 `Collections.synchronizedMap`，主线程不再做 Gson 反序列化与写文件。
- **实测**：启动瞬间截屏确认显示启动图标（非黑屏）；`Displayed` 5.62s → **4.93~5.16s**；frida 剖面 `App.onCreate` 655→386ms、`VM.getSort` 主线程 204→20ms、`EpgUtil.init` 678ms 在后台线程首屏后执行。首帧后仍有约 1.5~1.8s 加载圈（布局 inflate + initData + initViewPager），属第二档优化范围。

---

## 9. 与影视仓原版启动速度对比 & 切 release 构建（2026-12-22）

- **实测对比（同盒子、同配置源、无 frida 干扰）**：
  | 指标 | 影视仓 6.1.7 (release) | TVBox debug（旧） | TVBox release（新） |
  |---|---|---|---|
  | `ActivityManager: Displayed` | +1s359ms | +4s934ms ~ +5s159ms | **+1s041ms / +1s133ms** |
  | `Start proc → MultiDex` | ~0.2s | 2.5~3.6s | **0.206s** |
  | `App.onCreate`（frida，含注入开销） | 188ms @ T+752ms | 434ms @ T+3499ms | — |
  | dex 数量 / 总计 | 4 / 19.70MB | **20 / 31.01MB** | **2 / 16.05MB** |
- **根因**：此前本地与 CI（`build.yml`）一直构建 `assembleArmeabiGenericNormalDebug`，`minifyEnabled false`，导致 20 个 dex / 31MB；影视仓是 R8 混淆压缩后的 release 包（4 个 dex / 19.7MB）。Android 9 ART 冷启动加载/校验 dex 的耗时差约 2.75s（进程到 `App.onCreate`）叠加首屏初始化差 ~0.8s，正是「改了半天仍比影视仓慢」的原因；第一档源码优化本身有效，但被 debug 包体积淹没。
- **改动**：`build.gradle` 为 release 配置本机 `~/.android/debug.keystore` 签名（与 debug 签名一致，可直接覆盖安装不丢配置），`build.yml` 改为构建/上传 release APK（CI 上生成同别名固定 debug keystore）。本地 release 实测 `Displayed` ~1.1s，已追平并略快于影视仓原版，首页截图与影视仓一致。
- **调试提示**：release 经 R8 混淆，frida 按原类名 hook 需改用 debug 包；日常使用/发布应以 release 为准。

## 10. 构建节奏约定（2026-12-22）

- **不要为小改动频繁触发 GitHub 构建**。`.github/workflows/build.yml` 已移除 `on: push`，只保留 `workflow_dispatch`，push 代码不会再自动跑 Actions。
- 由维护者（AI 助手）把握时机：先在本地验证/批量合并改动，确认无回归后再通过 Actions 手动触发或 dispatch API 构建一次 release APK 并上传 artifact。
- 手动触发方式：GitHub 仓库 Actions → `Build APK` → `Run workflow`；或用带 `Actions: write` 的 token POST `/repos/zjh12120/TVBox/actions/workflows/build.yml/dispatches` `{"ref":"main"}`。

## 11. 启动背景、配置弹窗与直播卡死修复（2026-12-22）

- **去掉启动画面中心图标**：`styles.xml` 的 `android:windowBackground` 直接设为 `@color/color_window_bg`（`#141417`，与首页底色一致），删除 `app_splash_bg.xml`；启动时不再出现居中 Logo，预览窗口与加载后界面无注意力割裂，也保留无黑屏效果。
- **配置弹窗去掉网址输入栏**：`dialog_api.xml` 移除 4 个 EditText（配置/直播/EPG/代理），改为「二维码 + 访问地址 + 配置历史 / 直播源历史 / EPG 历史 / 存储权限 / 关闭」按钮，电视端只用遥控从历史列表选择；`ApiDialog.java` 移除输入框字段及 `@Subscribe` 方法，同时清理 `ModelSettingFragment`、`UserFragment` 中对 ApiDialog 的 `EventBus.register/unregister`（否则 EventBus 3 因无 `@Subscribe` 方法抛异常崩溃）。
- **直播界面卡死根因与修复**：① EPG 服务（`epg.51zmt.top:8000`）不可用时，`getEpg` 的 `onFailure` 调 `showBottomEpg()`，而 `hsEpg` 未写入导致再次 `getEpg()`，形成主线程无限请求循环（实测累计 3118 次请求、CPU 133%）。在 `LivePlayActivity` 增加 `hsEpgLoading` 请求中集合与 `hsEpgFailTime` 失败退避（5 分钟，按完整 epgUrl 计），并保护 `getSelectedIndex() < 0` 的越界。② 播放失败 `STATE_ERROR` 原本用 `mHandler.post(mConnectTimeoutChangeSourceRun)` 以 0ms 延时立即换源/换台，源全不可用时形成高频紧密循环；改为按 `LIVE_CONNECT_TIMEOUT` 降速（`max(3s, timeout*2.5s)`，默认 5s）**持续重试、不熔断、不弹提示**（用户要求「一直失败就行，不要循环那么快」）。
- **顺带修复**：UI 移植时覆盖的 `item_grid.xml` 缺少 Box `HistoryAdapter` 依赖的 `delFrameLayout`，导致点「历史」崩溃；已补回默认 `gone` 的删除层。

## 12. 播放白圈修复 + 线路成功率排序 + 搜索片源预探测（2026-12-22）

> 本地构建注意：本工作区路径含中文，Gradle 需加 `-Pandroid.overridePathCheck=true`（否则 AGP 报 `Your project path contains non-ASCII characters`）。

- **播放界面白色圆圈修复**：根因是某些 spider jar 在运行时向 `activity_play` 根 `FrameLayout` 注入了 `ImageView`（tag `aw_danmu_search_button`，30×30 位图被 `imageMatrix` 放大约 36 倍成白色大圆环，全屏且可点击）。新增 `util/PlayOverlayGuard.java`：在 `PlayFragment.initView` / `PlayActivity.initView` 对播放根布局安装清理器，对 tag 以 `aw_danmu` 开头的视图或「无 id、全屏 MATCH_PARENT、小位图 BitmapDrawable 的 ImageView」立即 `GONE` 并取消点击/焦点，清除 tag 防止重复处理；同时监听子 View 添加（`OnHierarchyChangeListener`）并在 400ms/1.5s/4s 后补扫，覆盖延迟注入。实测盒子预览播放与全屏 `PlayActivity` 均无圆环，logcat 标记 `XiriBridge: overlay guard hid injected view ...`。
- **线路播放成功率统计 + 搜索按成功率排序**：
  - `util/PlayStatsManager.java`：Hawk key `play_stats_v1`，记录 `src:<sourceKey>`（站点/片源级，用于排序）与 `line:<sourceKey>|<playFlag>`（具体线路级）的成功/失败次数；成功率用平滑公式 `(s+1)/(s+f+2)`（未测过 = 0.5 中性，避免 1 次成功就压过大量稳定源）。`sortVideos(list)` 按成功率降序稳定排序（同分按总次数、再按原顺序）。
  - `util/PlayStatsTracker.java` + `PlayFragment` / `PlayActivity`：`play()` 开头 `begin(sourceKey, playFlag)`；`mVideoView.addOnStateChangeListener` 中 `STATE_PLAYING` 记成功、`STATE_ERROR` 记失败；`errorWithRetry()` 开头记失败（解析/嗅探/获取播放信息错误），同一次尝试同类结果只记一次。
  - `FastSearchActivity` / `SearchActivity`：搜索全部完成（`count<=0`）时调用 `sortBySuccessRate()` 重排主列表/过滤列表后刷新；`xiri_search.json` 广播也按排序后顺序输出（`SearchResultStore` 同样有序，自动换源选站点也会优先高成功率站点）。
- **搜索候选片源预探测 + 图片右上角状态点（灰=探测中，绿=可加载，红=失败）**：
  - `bean/Movie.java`：新增运行时字段 `transient int probeState`（0 未知隐藏 / 1 探测中灰 / 2 成功绿 / 3 失败红），`transient` 不被 Gson/XStream 序列化。
  - `util/SourceProbeManager.java`：不实际播放、不下载媒体体的轻量探测。
    - 取链：搜索结果的 `urlBean.infoList` 若已有播放链接则直接用每线路第一集 URL；本站多数 spider 搜索不返回 `vod_play_url`，则对**屏幕上停留的可见卡片**懒触发一次详情解析：`detailContent`（type 3，6s 超时）/ `ac=detail&ids=`（type 0/1/4）→ 解析 JSON/XML 得到线路与首集 URL；type 3 再调用该 spider 的 `playerContent(flag, url, vipFlags)` 拿最终媒体 URL（支持 header），type 4 调 `play=url&flag=` 接口，跳过 `parse/jx` 网页解析类无法直判的线路。结果按 `sourceKey|id` 缓存 10 分钟（0/2/3 都缓存，避免重复打 spider）。
    - 轻量校验：先 `HEAD` 看状态码 + `Content-Type` + `Content-Length`；若 2xx 且是 video/audio/mpegurl 等直接通过；若被拒（403/405/5xx）或类型可疑/`text/html` 则退回 `GET Range: bytes=0-2047` 嗅探首字节（`#EXTM3U`、MP4 `ftyp`、FLV、MKV/WebM、TS 同步字节 0x47、AVI、RM），并拒绝 HTML/JSON/图片/纯文本。多个线路任一成功即绿，全部失败红，无法探测（磁石/网盘/parse 页/无链接）保持隐藏。
    - 性能控制：3 线程并发、connect/read 3s + call 5s 超时、每次搜索最多 400 次探测、新搜索 `cancelAll()` 取消旧请求、断连/超时快速失败。`ProbeDotHelper.bindAndProbe` 对需要详情解析的卡片延迟 350ms 且要求仍附着窗口才探测，快速滚动不会刷请求。
  - `res/layout/item_search.xml`：内层海报 `FrameLayout` 右上角新增 `View id=vProbeDot`（`vs_14`）；`ProbeDotHelper` 按状态画圆点（绿 `#3DD68C` / 红 `#E5484D` / 灰 `#9AA0A6` + 白描边）。
  - `FastSearchActivity` / `SearchActivity`：注册 `SourceProbeManager.Listener`，状态变化 150ms 节流 `notifyDataSetChanged()`；`onDestroy` 解绑并取消探测。`FastSearchAdapter` / `SearchAdapter`（海报模式）在 `convert` 中绑定状态点并懒触发探测。
  - 实测：盒子搜索「三体」后可见卡片右上角出现绿点（河豚 `cy_hetunmanju`、麦田 `MaiTian` 等）；麦田 `202115` 探测为绿且实际 `OPEN_AND_PLAY` 播放成功，部分麦田/红果候选为红或隐藏；`logcat -s XiriBridge` 可见 `probe detail <key> -> 2/3/0` 与 `play stats OK/FAIL ... siteRate=...`。


## 13. 预探测第二版：消除误标红/漏点，改为局部刷新与搜索后探测（2026-12-23）

针对反馈「有些能播的片源被标红、大量片源没有指示点；后台测试拖累搜索页导致卡片闪烁、App 卡顿」：

- **不再全表刷新，零重绑**：`SourceProbeManager.Listener` 改为 `onProbeStatesChanged(List<Movie.Video> changed)`，状态变更进入 `changedBuffer`，60ms 节流后回调；`ProbeDotHelper.applyChanged(rv, data, changed)` 只遍历 RecyclerView 当前已附着的可见 child，命中 changed 的才 `bind`，且 `GradientDrawable` 复用仅 `setColor`，不调用 `notifyDataSetChanged()`、不重载图片，卡片不闪烁。
- **搜索期间暂停探测**：`FastSearchActivity` / `SearchActivity` 在 `search()` 时 `SourceProbeManager.setPaused(true)`，等 `allRunCount` 归零（结果排序完成）后 `setPaused(false)`，再由 `ProbeDotHelper.probeVisible()` 在下一帧布局后仅对当前可见卡片触发探测；滚动时才由 adapter 的 `bindAndProbe` 懒探测新露出的卡片。探测不再与 spider 搜索争抢线程与网络。
- **消除「能播却被标红」**：
  - type 3 / type 4 片源不再直接探测搜索列表里的原始链接（可能是网页地址/加密 token），统一先走详情 + `playerContent` / `play` 拿最终地址；
  - 线路取链改用通用 JSON 解析（`extractLinesFromJson`），支持缺少 `vod_play_from`、`data.list` 包装、裸数组以及 `222916@@@PAN1@@@1`、`hg-episode-v1:...`、`1$base64` 等非 http 的 spider 内部 token（type 3 放行，再交给 `playerContent` 解析）；
  - `header` 兼容对象与 JSON 字符串两种返回（如 `{"User-Agent":"null"}` 的 null 值字段直接丢弃），并参与探测请求与缓存 key；兼容 `{data:{url}}` / `{result:{url}}`、`playUrl` 前缀、`parse:`/`json:` 前缀；
  - 判定收敛：`parse/jx` 等网页解析线路、`playerUrl` 包装线路记 `potential`（不判红）；网络超时/连接重置/未知类型按 `unknown`；只有 `probed>0 && potential==0 && probed>=unknown` 才判红。HTML/JSON/图片仅在「URL 本身就是媒体扩展名」或「播放器会把它直接交给 ExoPlayer（`playerContent` 返回 parse=0/jx=0 且非网页解析）」时才判红；
  - `playerContent` / type 4 返回成功但无 http 地址（如红果短剧提示「没登录网盘」、麦田部分 `NBY-...` 无法播放 token）视为确定失败；真实播放成功（`STATE_PLAYING`）时 `PlayStatsTracker.begin(sourceKey, flag, videoId)` → `SourceProbeManager.markPlayed(sourceKey, videoId)` 把对应候选强制置绿并写入详情缓存。
- **实测（盒子 192.168.5.170）**：搜索「庆余年」282 条结果，主网格河豚/麦田/MiNO 等可见卡片全部稳定出现圆点（之前 MiNO、KanJuMe、红果、河豚部分无点，是因为 `vod_play_url` 解析被非 http 过滤或 AbsJson 缺 `vod_play_from` 导致解析为空）；麦田列表 6 绿 2 红（红点为 YOUKU 套壳 `NBY-...` token，`playerContent` `parse=0` 无有效 URL，App 播放必失败）；红果短剧因需网盘登录显示红点；点开绿色麦田卡片预览播放成功并输出 `play stats OK src=MaiTian ...` 与 `probe markPlayed MaiTian|292816`，界面无白圈。滚动/切换筛选时仅可见卡片被探测，无整表重绑日志。

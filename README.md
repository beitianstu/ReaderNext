# Reader Next

[下载最新版](https://github.com/beitianstu/ReaderNext/releases/latest)（Android 10 及以上）。本地阅读和 Zepp 传书只需安装主程序，番茄插件按需安装。

从书库「导入 → 导入本机书籍」选择 TXT、EPUB 或 PDF。EPUB 按书内阅读顺序提取文字，支持现有的目录、排版设置和续读；暂不保留插图和原始样式，不支持 DRM。PDF 显示原始页面，支持双指缩放、跳页和续读；暂不支持密码、OCR 或文字重排。Zepp 传书仍只接受 TXT。


基于 WatchReader 手机端独立整理的 Android 小说阅读器，界面使用 [feice11/mochi-compose](https://github.com/feice11/mochi-compose)。
保留原应用 ID 与签名身份，可覆盖升级已有手机版并保留书库；应用展示名称为 Reader Next。

## 功能

- 本地 TXT 与 EPUB 文字阅读、索引与字符级进度保存；支持字号、字体、行距、段距、背景与翻页动效。
- 从主页打开阅读报告，查看本机阅读时长、字数和书籍数。单页停留最多计时 2 分钟，PDF 不统计字数。
- 将本地 TXT 传到 [WatchReader 的 Zepp OS 版](https://github.com/beitianstu/WatchReader/tree/zepp-os)。手机与手表通过 Zepp App 保持连接。首次使用时在手表点「书库 → 接收 → 扫码配对」，手机打开「导入 → 传书到 Zepp」扫码或输入配对码。选书后保持传书页打开，在手表点「开始接收」。单本 UTF-8 正文上限为 4 MiB。
- 番茄分组书架、详情与可放大封面；长简介默认折叠。
- 搜索结果与详情可加入当前账号的本机书架，支持多选已有分组、新建分组及移除本机记录；记录独立持久化，刷新云书架不会覆盖。现有插件无云端加书/分组写入接口，因此这些添加不会修改番茄云书架。
- 根底栏在系统导航安全区之外保留悬浮间距；同步/下载状态以图标显示，保留阅读章节和进度数字，可点击状态图标查看说明。
- 设置可切换纯色与 LiquidGlass 界面风格，滚动边缘模糊独立开关，阅读背景配色独立保留；玻璃使用 Mochi 官方材质，Android 13 以下使用纯色。
- 阅读页按实际页眉高度和系统安全区为首行留白；图标采用45°倾斜的纯色番茄/镂空书页，提供自适应图标与 Android 13+ 主题图标单色层。
- 插件内官方网页登录获取 Cookie，使用 AndroidKeyStore 加密保存；不读取电脑或其它 App 的登录数据。
- 1–64 线程的有界下载窗口、章节顺序写入、暂停/续传；下载完成后保存离线封面、作者书名与阅读位置。
- 真实登录和服务端高并发可能受网络、站点策略限制；模拟器合成回归不能代替真实账号端到端验证。

## 工程与构建

独立 Gradle 根工程，不需要另行克隆 WatchReader。`app` 为主程序，`plugin` 为配套数据源，
`shared/engine` 和 `shared/fanqie` 为沿用的阅读/协议实现，`shared-ui` 为公共外观；
Mochi Compose、Mochi iOS 和 Mochi Icons 使用 Maven Central 的 0.3.0 版本，见 [版本目录](gradle/libs.versions.toml)。
0.2.0 版本的许可与设计文档位于 `third-party/mochi-0.2.0`；`third-party/mochi-compose` 为旧源码归档，不再参与构建。

要求 JDK 17、Android SDK 36。设置 Android SDK 环境变量或本地 `local.properties`。
现有安装包互相固定校验签名，仓库**不包含私密签名材料**，也不自动换密钥。
构建时通过本机 Gradle properties 指定 `readerNext.hostKeystore`、`readerNext.pluginKeystore`、
`readerNext.pluginPasswordFile`，或将原材料放入被忽略的 `signing/host.keystore`、
`signing/plugin.keystore`、`signing/plugin.password`。不要把这些文件提交到 Git。

```text
gradlew :app:assembleRelease :plugin:assembleRelease :app:testDebugUnitTest :plugin:testDebugUnitTest
```

当前版本：主程序 1.7.5（34），插件 0.5.7（19）。
`app/src/debug` 是不含真实账号的界面/性能夹具，不进入 release。
分页、64 线程有界窗口、离线封面/精确进度等原生回归位于 `app/src/androidTest`；
获取器的合成 Cookie 回归位于 `plugin/src/androidTest`，仅在无既有账号的一次性模拟器中运行。

首行遮挡/主题图标的定向回归使用 `TopInsetInstrumentation`，在 API33+ 模拟器运行。
构建测试 APK 时传 `-PreaderNext.testRunner=com.watchreader.TopInsetInstrumentation`；安装 debug 与 androidTest 两包后，
执行 `am instrument -w com.watchreader.test/com.watchreader.TopInsetInstrumentation`。
它只打开合成文本夹具，比较旧版与修复版首行实际像素、检查操作栏切换和章末恢复，并导出系统取色图标；不读取账号或真实书库。

LiquidGlass 的模拟器回归使用 `-PreaderNext.testRunner=com.watchreader.GlassThemeInstrumentation`，
运行 `am instrument -w com.watchreader.test/com.watchreader.GlassThemeInstrumentation`。
它操作真实设置页验证取消/启用、独立模糊、深浅色及合成原生阅读控件；只备份并恢复三个外观偏好，不读取账号或 Cookie。
本轮不将模拟器外观结果外推为真机耗电或帧率结论。

## 来源

- 原项目：[beitianstu/WatchReader](https://github.com/beitianstu/WatchReader)。
- [Mochi Compose](https://github.com/feice11/mochi-compose)，Apache-2.0。
- 包名中的 watchreader 是升级兼容标识，与应用显示名称不同。

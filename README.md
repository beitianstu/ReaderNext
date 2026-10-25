# Reader Next

基于 WatchReader 手机端独立整理的 Android 小说阅读器，界面使用 [feice11/mochi-compose](https://github.com/feice11/mochi-compose)。
保留原应用 ID 与签名身份，可覆盖升级已有手机版并保留书库；应用展示名称为 Reader Next。

## 功能

- 本地 TXT 阅读、索引与字符级进度保存；支持字号、字体、行距、段距、背景与翻页动效。
- 番茄分组书架、详情与可放大封面；长简介默认折叠。
- 插件内官方网页登录获取 Cookie，使用 AndroidKeyStore 加密保存；不读取电脑或其它 App 的登录数据。
- 1–64 线程的有界下载窗口、章节顺序写入、暂停/续传；下载完成后保存离线封面、作者书名与阅读位置。
- 真实登录和服务端高并发可能受网络、站点策略限制；模拟器合成回归不能代替真实账号端到端验证。

## 工程与构建

独立 Gradle 根工程，不需要另行克隆 WatchReader。`app` 为主程序，`plugin` 为配套数据源，
`shared/engine` 和 `shared/fanqie` 为沿用的阅读/协议实现，`shared-ui` 为公共外观；
`third-party/mochi-compose` 保留上游许可证与来源信息，快照固定于
`51d08cdd4285b54a562f474882178f6ecab62e53`。

要求 JDK 17、Android SDK 36。设置 Android SDK 环境变量或本地 `local.properties`。
现有安装包互相固定校验签名，仓库**不包含私密签名材料**，也不自动换密钥。
构建时通过本机 Gradle properties 指定 `readerNext.hostKeystore`、`readerNext.pluginKeystore`、
`readerNext.pluginPasswordFile`，或将原材料放入被忽略的 `signing/host.keystore`、
`signing/plugin.keystore`、`signing/plugin.password`。不要把这些文件提交到 Git。

```text
gradlew :app:assembleRelease :plugin:assembleRelease :app:testDebugUnitTest
```

已签名版本：主程序 1.4.0 / code9，插件 0.4.1 / code11。
`app/src/debug` 是不含真实账号的界面/性能夹具，不进入 release。
分页、64 线程有界窗口、离线封面/精确进度等原生回归位于 `app/src/androidTest`；
获取器的合成 Cookie 回归位于 `plugin/src/androidTest`，仅在无既有账号的一次性模拟器中运行。

## 来源

- 原项目：[beitianstu/WatchReader](https://github.com/beitianstu/WatchReader)。
- Mochi：Apache-2.0，许可证与第三方声明位于 `third-party/mochi-compose`。
- 包名中的 watchreader 是升级兼容标识，与应用显示名称不同。

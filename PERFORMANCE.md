# 手机书架性能与进度回归

## 已定位的代码问题

- `FanqieCoverImage` 每次重入可见区域都从空图开始，然后异步取图；封面 URL 回写还会重新触发同一加载 Effect。现在首帧直接查询内存，URL 回写不重启加载。
- 原 3 MiB 缩略图缓存只能容纳约 34 张 126×180 ARGB 封面，多分组往返会重新解码；现在最多 12 MiB，且不超过应用堆上限的 1/16。详情大图不进入该缓存。
- 原磁盘命中路径在并发限制之外，许多刚出现的单元格会同时解码；现在磁盘和网络加载共用两个并发槽。网络缩略图直接按小尺寸采样，而不是先解码详情大图再缩小；上传纹理前调用 `prepareToDraw`。
- 封面 URL 属于缓存元数据，原先每张加载完成都替换 Compose 的整张 Map；现在图片只更新自身单元格。根标签保留 Mochi 页面组合；2026-10-25 按用户要求恢复上游默认缩放/滑入动画，不能靠禁用转场作为性能优化。本机 TXT 默认排序使用扫描时取得的时间戳，不在 UI 排序比较器内反复访问文件系统。
- 原详情入口等待详情、目录、云进度全部完成才导航。现在立即进入详情，后台渐进加载；元数据请求统一排队，避免挤满插件的四个流请求槽。取消/换书/换账号后不回写旧结果。

## 功能回归

- 详情左侧固定封面尺寸，点击显示大图；原图暂不可用时保留已有缩略图。
- `/api/bookshelf/multidetail` 的 `item_show_title` 是本次请求章节的显示名，不再充当最新章。详情从完整目录的最后有效标题显示最新章。
- 分组读取本机进度后，后台批量拉取云进度（新版插件每批最多 20 本，旧版逐本兼容，120 秒有效期）。通过插件 hello 能力标识协商，保持旧协议兼容。
- 失败或尚未拉取的空进度显示“进度待同步”，成功查询确认无进度才显示“未读”。同步时使用时间戳和原子替换保护正在阅读的新位置。
- 同步文字显示已定位的章节；详情点击同步仍留在详情页。

## 可重复的性能测试

`ShelfBenchmarkActivity` 只存在于 debug/benchmark 构建，release 安装包不包含测试入口。120 本合成书、126×180 封面、真实生产书架/拼贴组件、无账号或网络。

1. `gradlew :app:assembleBenchmark`。benchmark 独立包名 `com.watchreader.benchmark`，使用与 release 一样的 R8 优化和签名；仅增加离线测试入口和测试反射保留规则。
2. 安装到明确指定的模拟器，使用 `adb -s <目标设备> install -r app/build/outputs/apk/benchmark/app-benchmark.apk`。
3. 如需排除 JIT 差异，对每个对照版本都执行 `adb -s <目标设备> shell cmd package compile -m speed -f com.watchreader.benchmark`。不得把使用不同编译状态的结果称为严格 A/B。
4. 启动：`adb -s <目标设备> shell am start -n com.watchreader.benchmark/com.watchreader.phone.ShelfBenchmarkActivity --es label warm1 --es mode release`。
5. 等待 `SHELF_BENCHMARK_DONE` 日志，然后拉取 `/sdcard/Android/data/com.watchreader.benchmark/files/shelf-benchmark-warm1.json`。

夹具先加载封面、逐行展示全部书籍，并预热分组，再采集 30 秒往返滚动以及 8 轮书架/分组切换。FrameMetrics 在专用线程采集，记录各阶段耗时、首次绘制标识、漏报数量与缓存统计。空闲时无帧不解释为 0 FPS。统计按“超过 50 ms”为大幅长帧，同时保留连续长帧簇；以完整稳定窗口不超过 2 个长帧为更严格验收口径。

模拟器性能不能代替真实手机验收。不要把不同 GPU 模式、debug/release、预热或编译状态混为一组对照，也不要删掉窗口内较慢的帧以宣称通过。

## 构建

正式分发使用 `:app:assembleRelease :plugin:assembleRelease`。主程序启用 R8 优化；AGP 8.13.2 与项目 Kotlin 2.3 配套（[Android 官方版本说明](https://developer.android.com/build/releases/agp-8-13-0-release-notes)）。保留原签名身份与 API29 存储兼容；只忽略针对 Google Play 提交的 `ExpiredTargetSdkVersion` 检查，其它 release vital 检查继续运行。

回归：`:app:testDebugUnitTest`、`ReaderPagingInstrumentation`（原生分页/章末恢复/缓存解码）、插件 `ShelfDataInstrumentation`（合成传输验证批量请求、缺失进度、章节映射；不读取真实账号）。

## 2026-10-25 测量结果与边界

同一 V1 夹具/同一 SwiftShader 模拟器下，缓存修复前后 debug 书架滚动 P95 从 123.04ms 降至 74.34ms，超过50ms的帧由258降至169；切组未全面改善，因此不据此宣称所有场景流畅。

最终 V2 夹具（逐行预热全部120本、R8 benchmark、host GPU、AOT speed）30秒滚动1244帧：P50 18.10ms、P95 43.20ms、P99 55.81ms，20帧超过50ms（9簇），最大76.95ms。8轮分组切换阶段424帧，P95 68.33ms、113帧超过50ms。均无采样漏报。**尚未达到稳定窗口最多2次大幅下降的要求。** V2 不与 V1 的数字作严格 A/B。

该次120张封面内存10,886,400字节（约10.38MiB），上限12MiB、淘汰0次；这是缩略图缓存占用，不是全进程内存。稳定滚动慢帧的layout/draw中位耗时约0.05/0.31ms，swap/GPU约15.43/22.68ms，提示剩余耗时涉及渲染/模拟器呈现；这些指标不能相加，也不能仅凭它们定性到具体代码函数或外推真机帧率。

详情离线样本验证：左侧封面保留图片自身比例，点击放大；右侧章节数/目录末章/当前进度三行，32dp外圆角、20dp封面圆角。目录末章与同步章节使用合成数据验证；真实账号云端端到端验证未执行。

完整原始数据、对照条件、截图及构建日志位于工作区 `.codex-watchreader-smooth/`。正式APK不包含性能/详情样本入口；未连接实体手机、未发布新包。

用户反馈后恢复了生产根标签默认Mochi动画，主程序升为1.3.1-phone/code7；前文帧数据来自恢复前版本，不能用于证明恢复后的导航性能。

控件封面回归：真实分组UI的60本离线样本，4次排序和4次筛选后原Bitmap对象全部保留，cache misses/evictions=0，无额外put；ImageBitmap包装也按Bitmap记忆复用。该结果不代表真实账号网络场景或GPU纹理上传已全面验收。

账号失败恢复（2026-10-25）：主程序1.3.2-phone/code8、插件0.3.1/code9将本地加密账号恢复与网络书架更新区分；失败重试复用会话及封面，Binder临时失效可重新获取连接。40 JVM测试和合成账号加密保存/超时/插件重建/恢复原生回归通过，不代表真实Cookie或远端接口已端到端验证。

2026-10-25 华为ANA-AN00/API31/约60Hz真机：120本预热30秒两轮滚动P95 34.28/34.45ms，>50ms帧0/11（第二轮3簇），未稳定满足最多两次明显下降。书架/分组切换P95 52.41/50.23ms；正式空账号根页9次转场HWUI约53ms P95。封面缓存10.38MiB/0淘汰，60本控件回归原图60/60、无新增载入，去掉逐步抓树后的控件交互P95约31ms、18～19帧>50ms。详见工作区 `.codex-watchreader-huawei-perf/results.md`。真实账号在线书架未验证。

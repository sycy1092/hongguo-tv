# TV 1.3.15 排行榜布局验收

2026-12-06。排行榜从单列大卡改为三列紧凑网格，标题/分类和榜单/状态各占一行。MuMu Android 15 的 2560×1440 窗口实际完整显示 12 部作品，长标题保留两行，季信息与推荐数没有纵向裁切。窗口变窄按可用宽度减少列数。

- 6 项排行榜设备回归通过，包含首屏 12 项可见、长标题文字高度、左右同排/上下同列、滚动到第 50 名、末排边界与返回筛选区；原切榜竞态、错误/空榜重试及首页返回焦点保持通过。
- 1 项实际榜单界面检查通过：请求和渲染均为 50 部，逐项比对同次官方响应顺序，首屏至少 12 项完整可见，点开第一部加载到可播放集列表，关闭详情恢复原卡片焦点。真实窗口截图位于 `_work/rank-grid.png`，测试结果为 `_work/rank-layout-final-device.txt`。
- 138 项 JVM 单测与 8 项发布工具测试通过，Debug、AndroidTest、正式 Release、R8 与完整 lintRelease 通过；lint 无 error，20 项既有 warning。
- 正式 1.3.15/code31 使用原包名与原签名，ARM64/ARM32 均包含。MuMu 覆盖安装前后 13 个应用数据文件与历史内容摘要一致，设备实际安装字节与构建一致。APK 3192712 字节，SHA-256 `00982c051b8e546ba096029d06b91ecfcff79b8ada4ea9f96c9632f585304dcf`。本轮没有实体电视验证。

# TV 1.3.14 切集预加载验收

2026-12-06。版本 1.3.14 / code 30，正式包名 `cn.hongguo.tv`、原签名不变，同时包含 ARM64 与 ARM32。APK 为 3191768 字节，SHA-256 `ee850c73429fc748ac9e6054fb80da16454f0fb5b64ef6e179c8bfa2b7c794fa`。

- 已复现旧行为：选择未缓存集时旧 decoder 立即变为 null；新增 Activity 断言先失败，修复后通过。切集改为保留并暂停旧 decoder，下载完成才交接，旧进度不归到新集。
- MuMu Android 15 的隔离用户 10 / `cn.hongguo.tv.qa` 上，预加载 7 项、季切换 6 项、生命周期 7 项、遥控控制 5 项，合计 25 项通过。预加载使用本地受控慢 HTTP、真实 H.264 解码与 PixelCopy，覆盖缓存复用、接管在途下载且只下载一次、原画面非黑且稳定、晚回调丢弃、换画质、自然完成、关闭连播和退出取消。版本递增后又跑过 7 项预加载回归，全部通过。
- 实际观察到自然完成时进度从 11013ms 回退到 100ms，时长仍为 12000ms，完成回调已触发；用最近运行采样校验 EOS 后恢复自动切集，关闭连播时仍正确保存总时长。新增 6 项 JVM 用例覆盖正常结束、EOS 回退、过早回调、仍播放、过期/不同媒体、seek 重置与倍速。
- 4 项真实片源测试通过：第 54/55/70 集真实播放、主源失败后官方备用地址解码、可播放轨道、下一集预加载复用。预加载后阻断重新取视频模型，54→55 集仍在约 238ms 内开始真实播放；该时间只代表本次模拟器条件。
- 另一个真实跨季用例通过了第一季第 79 集→第二季第 1 集和 Activity 重建，后续全部季菜单未完成；再次独立运行在播放开始前就读取失败。只读探针确认详情返回 code=0，搜索接口返回 code=101144 且没有 search_tabs。这一整项未计为通过，不把外部失败隐藏为成功。
- 全部 138 项 JVM 单测、8 项发布合同测试通过。Debug、AndroidTest、正式 Release、R8 与完整 lintRelease 构建通过；lint 无 error，20 项既有 warning。测试媒体不进入正式包。
- MuMu 正式包原签名覆盖安装成功，安装 APK 字节与正式构建完全一致；安装前后 13 个应用数据文件、1 条历史及空收藏/待上传队列摘要一致。主用户没有账号文件，本轮未导入或替换账号，保留用户 11 的扫码 QA 数据。没有连接华为或实体电视，不将模拟器结果当作实体电视验收。

本地证据位于 `_work/issue4-red-device.txt`、`_work/issue4-completion-evidence.txt`、`_work/issue4-regression.txt`、`_work/issue4-live.txt`、`_work/issue4-final-device.txt`、`_work/issue4-season-transport.txt`、`_work/issue4-package.json` 与 `_work/tv-upgrade/preservation.json`。

测试媒体可用 `ffmpeg -f lavfi -i testsrc2=s=160x90:r=20 -t 12 -c:v libx264 -preset ultrafast -crf 32 -pix_fmt yuv420p -an -movflags +faststart app/src/androidTest/assets/prefetch-fixture.mp4` 重建。隔离用户 10 是 managed profile，以 `am start-user -w 10` 启动，使用 `am instrument --user 10`；不要切换主用户或清理正式账号。

# TV 1.3.13 登录组件与遥控键盘验收

2026-12-02。版本 1.3.13 / code 29，正式包仍使用 `cn.hongguo.tv` 原签名，APK SHA-256 为 `b30715b7a7c0cfd44a4e28d96229280a7553829f36007df6949a9ff8367f4b57`。

- JVM 单测 132 项通过；正式 Debug、AndroidTest、Release、R8 与完整 `lintRelease` 通过，lint 无错误（保留 20 条 warning）。播放地址解码新增 Android 7 兼容路径，Base64 回归覆盖官方 envelope、空白、可选 padding、非法格式和 513 组随机二进制输入。
- 华为 Mate 40 Pro（NOH-AN00，Android 12）独立 QA 包分别以 ARM64 和 ARM32 进程验证。ARM32 实测 JNI 签名、第二次 ready 路径及匿名官方剧集接口 2/2 通过；ARM64 签名与匿名接口 2/2 通过。根因是双 ABI 设备误选 32 位校验值，以及 ARM32 初始化成功却没有备用句柄时的旧误判。
- 同一华为设备的 6 项遥控导航/数字输入/删除/完成/返回测试通过；数字盘外框、13 个数字/操作键、登录按钮和导入按钮在短屏窗口均完整可见。测试截图：`_work/huawei-remote-layout.png`。
- MuMu 用户 10 的空账号隔离回归 44 项通过，覆盖播放器生命周期、首页焦点、账号表单、历史、收藏、搜索、二维码界面、遥控数字键盘与 ARM64 签名。未清除正式账号或卸载应用；用户 11 的扫码 QA 账号也未触及。
- 华为正式包以原签名覆盖安装到 1.3.13/code 29，安装身份保持不变，设备实际 APK 字节与正式构建一致，应用可正常启动。MuMu 正式包覆盖安装前后 13 个应用文件、历史/收藏/移除/待上传数据摘要一致；正式账号数据未被替换。

本轮没有把华为手机测试扩展为所有实体电视通过；真实电视仍需用户按更新后的正式包自行扫码和遥控复测。

# TV 1.3.0 全部季验收

2026-11-10，版本 1.3.0/code 16。新增详情全部季、真实总集数、遥控切季及季末缓存自动续播。季关系来自官方详情；只有同关联 ID、连续季号与可播首集均确认时允许自动接续，标题匹配仅提供概览，重复季号不自动跳转。批量详情省略关系或集列表时，先筛选身份，仅对已匹配季或严格同标题家族的缺身份候选单剧补读，补读不放宽自动跳转条件。`is_multi_season` 省略时仍核对官方 album/index，显式关闭时拒绝官方多季关系。

- 最终 `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease` 全部通过；63 项 JVM 测试无失败，其中原合同 20 项、季接口与缓存 36 项、季播放协调 5 项、准备取消 2 项。四项发布合同测试通过；R8、资源压缩与关键 lint 通过。
- `tools/verify-seasons.py` 受控集成 5 项、真实详情 1 项、真实解码 1 项均通过。使用独立 `cn.hongguo.tv.qa`，媒体音量设为零。真实详情核对《家里家外》第一季 79 集与第二季 111 集、遥控焦点及正反切季；真实解码从第一季第 79 集自动进入第二季第 1 集，Activity.recreate 后仍播放第二季，旧第 79 集位置保持不变。
- 原生命周期、界面、账号、完整历史与收藏设备回归 24 项全部通过，29.348 秒；与季功能 7 项合计本轮 31 项设备测试。媒体场景全部静音，测试账号与数据位于隔离 QA 应用，未改写正式账号观看位置。
- 状态恢复与缓存取消已纳入本轮测试：切季更新 Intent，Bundle 保留当前季、index、位置和设置，恢复前核对账号 session；旧当前集与下一季准备可取消阻塞 socket 和解密，手动播放优先，`.part` 完整提交后才作为视频缓存。
- 正式 1.3.0/code 16 以原包名 `cn.hongguo.tv`、原签名覆盖安装成功。安装前后七份完整账号、设备、偏好与数据库文件的字节摘要均一致；1419 条历史、3 部收藏、移除记录 0、待上传 0 的全部内容一致，账号仍保持登录。
- 正式安装包 2598419 字节，SHA-256 `275abc99ab92cf0b3fa010911fcc8a7a2f62782bfb2c0938ced4f757d4305275`。设备实际安装 APK 字节与本次正式构建一致。

设备验收使用同一 MuMu，真实解码结果来自 TV 播放器。公开发行包的下载摘要和独立 TV 更新清单可通过 `python -B tools/verify-release.py` 复验；发布器同时核对原签名、已推送的源码提交与不可覆盖的版本标签。

# TV 1.1.0 验收记录

2026-11-07，MuMu Android 设备 `127.0.0.1:16384`。屏幕 2560×1440，应用大屏密度适配后为约 960×540dp。

- 原版本为 1.0.8/code 9，本轮 1.1.0/code 11 覆盖安装成功。正式包与原版本证书 SHA-256 均为 `7009c6ca8eedca64e259e16964e4112f6b181aaf7e47d9680a8d05b33af364e8`。设备身份文件摘要不变，APK 与设备实际安装字节完全一致。
- 真实界面显示上游片单、精选详情和海报，墨蓝暖金主题与新首屏布局截图检视。焦点从推荐按钮到剧集、左右同行移动、上键跨区回到主导航验证通过。修复了 ScrollView 拦截外部导航焦点的问题。
- 9 项设备测试通过：独立 SQLite 1500 条分页、账号隔离、真实时间回看合并、旧确认不能清掉新进度、云时间冲突和元数据、移除后旧云记录不回流、两份上报合同同一毫秒时间、遥控器与真实分类、全量历史检索及分页、实际视频暂停与精确续播。部分语义合并在同一设备测试方法内，不把每个断言另算一项。
- 真实《人前小保姆，人后是亲妈》视频实际解码播放超过 2 秒，暂停后保存第 1 集、对应 vid 和毫秒位置。短于 5 秒的位置保留，重开从保存处继续；遥控器上键打开含 6 项的播放设置。
- 合成历史检索在专用 `.qa` 应用中执行，不修改正式版账户与历史。正式版原先未登录、没有旧观看历史，因此没有声称本轮迁移过某个真实 TV 账号。
- 3 项发布测试通过：继承 PC 顶层版本、Windows 平台及迁移字段；只更新 TV 平台；公开版本拒绝覆盖资产；缺少 PC 清单时停止发布。
- 正式构建、R8 和资源压缩通过；包大小 2571495 字节，SHA-256 `84f31147539381e3ff016f1b4efb9bf0b10b593c3829388fd22a41cbc6fa6c36`。

没有进行 TV 真人短信登录/MFA，也没有在 TV 登录同一账号后逐条验证手机 UI 的历史与续播显示。两份同步协议基于本轮既有官方协议证据，并由设备合同测试确认字段与时间单位；不将合同测试写成真人跨端 UI 验收。

# TV 1.1.1 修复验收

2026-11-07。用户报告登录成功后数字键盘残留、追剧按钮显示“过几分钟再试”。

- 17 项设备回归通过：新增登录成功隐藏输入表单/键盘、关闭后不因输入框焦点重开、已追剧不重复写、读状态失败不写、写失败保持实际状态、失败后读回成功与压缩字节摘要测试。包括上一版本 9 项完整历史、实际解码和遥控器回归。
- 真实 TV 登录态下覆盖升级到 1.1.1/code 12，原账号文件逐字节不变；实际进入账号页可见输入框 0、数字键 0，完整历史入口保留。通过了用户当前账号界面的检查。
- 用户报告的《和离后我带女儿横扫魔域》曾返回 101144，而稍后查询真实书架已经包含该作品。新版读取真实状态后确认已追剧，验收没有再次写入（writes=0），同一账号列表包含 3 部追剧。不能把 101144 未经证实地解释为“过几分钟即可恢复”。
- 内容 POST 补齐 gzip 与压缩字节 MD5，摘要参与签名；这里只改内容请求，不改已有护照短信表单约定。遇到不明确失败只重读状态，不自动重放写请求。
- 原签名保持不变，正式安装包 2573159 字节，SHA-256 `864dece0aaad7feafbe366a684d5fca1edacbf237a783a63f9da628102ec0002`。

本轮没有代替用户发送短信或取消再恢复追剧，也没有将现有已追剧的幂等确认写成一部未追剧作品的真实新增验证。

# TV 1.1.2 闪退修复验收

2026-11-07，用户报告返回首页、历史或追剧时偶发闪退。正式应用日志保留了 11:59:41 的 `episode-load` / `CalledFromWrongThreadException`，系统退出记录同时确认为 `APP CRASH(EXCEPTION)`。模拟器的 `uiautomator` 原生退出异常属于另一个进程，不作为 TV 闪退依据。

- 原 1.1.1 代码在独立 `.qa` 包运行 `python -u -B tools/verify-player-lifecycle.py --install`，五项后台错误/返回场景全部失败，错误与正式日志一致。通过受控传输延迟固定 finish 与 onDestroy 之间的间隙，测试仍经过实际 `episode-load → Api → Http → catch → 状态更新` 调用链。额外复现了空集列表退出时 `cache-trim` 访问未初始化缓存的空指针异常。
- 回调统一交到主线程后检查请求世代、isFinishing 与 isDestroyed；状态与实际清晰度仅在主线程修改。播放器回调检查当前实例，释放时解绑监听、清空待播放文件、收起两种弹窗并取消本页面 Handler 任务。空集列表允许安全退出。
- 最终 `python -u -B tools/verify-player-lifecycle.py --install --full`：24 项设备测试通过，20.814 秒。包含上述错误与退出场景、空集退出、旧集结果隔离、九轮真实视频解码后返回三个入口并核对保存位置/播放器释放，以及原历史、登录表单、收藏合同、焦点与精确续播回归。等待实际页面销毁后核对资源释放，不把 finish 调用返回等同于已完成销毁。
- 三项发布合同测试通过，正式构建、R8、资源压缩与关键 lint 通过。包 2573415 字节，SHA-256 `d247817896e5b8cd2c45f16444ee6741f5a743879cc7cf506e070f387384df3b`，原证书保持不变。
- 1.1.2/code 13 正式覆盖安装成功。安装前后五份偏好文件逐字节相同；全部历史、追剧与移除记录按内容摘要一致，共 1382 条历史、3 部追剧、待同步 0。实际已安装 APK 字节与签名构建完全一致。
- 正式版本重开后首页显示真实片单与续播入口，进程正常运行；临时 `.qa` / `.qa.test` 已移除。正式包安装后的系统退出记录没有新增应用崩溃。

设备验证使用同一 MuMu；真实解码压力场景在独立未登录 `.qa` 中完成，没有反复改写用户正式账号的观看位置。保留原账号、历史与设置经过正式安装前后的核对；未声称覆盖所有电视厂商的硬件解码器或所有潜在闪退类型。

# TV 1.1.3 独立仓库迁移

2026-11-07。新仓库 `dddmiku/hongguo-tv` 从旧仓库的 TV 子目录提取三次源码提交，未带入旧 PC 代码和补丁。应用包名、正式证书、数据结构与上一版保持一致；仅应用更新仓库改为独立 TV 地址，版本为 1.1.3/code 14。

- 四项发布合同测试通过：新仓库与更新器一致、独立 TV 清单不依赖 PC、版本和安装名校验、公开资产不可覆盖。
- 新工程离线构建 Debug、AndroidTest 与 Release 成功，R8、资源压缩和关键 lint 通过。正式包 2573411 字节，SHA-256 `3bdf3a74409c6666dce57c8732e4eb2d55582171832e63855f2ad91a80339f94`；原证书 `7009c6ca8eedca64e259e16964e4112f6b181aaf7e47d9680a8d05b33af364e8` 不变。
- 独立发布器生成 `v1.1.3` / `hongguo-tv-1.1.3.APK`，清单顶层和 `platforms.android-tv` 均为 TV 自己的版本，不复制 PC 或旧桥版本。
- 此时 `adb devices` 没有在线设备；本轮没有把 1.1.2 的设备验收改写成 1.1.3 设备安装验证。1.1.3 的变更为更新来源迁移，既有播放、历史和闪退实现与上次已验收源码一致。

旧仓库停止维护说明与最终迁移清单用于旧安装第一次升级；后续 TV 更新不再写旧仓库，问题反馈在新仓库处理。

# TV 1.2.0 扫码登录发布准备

本文件的历史版本记录按时间保留，最新播放修复与验证见文末 TV 1.3.1。

2026-11-10，功能版本升为 1.2.0/code 15，正式包名与原签名配置保持不变。新增手机 App 扫码与验证码切换、有效期、刷新/取消、断网重试、临时账号三读验证及遥控焦点；旧在途扫码在返回或换号后不能提交账号。

版本升级后的 `:app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease` 全部通过，20 项 JVM 合同单测无失败，R8、资源压缩和关键 lint 通过。新增隔离真实扫码测试入口后，又串行编译 AndroidTest 成功。PC 同协议已真实扫码进入 confirmed，手机账号、历史与收藏均可读，隔离验证读到 1438 条历史和 3 部收藏。

正式包 `hongguo-tv-1.2.0.apk` 为 2583695 字节，SHA-256 `a755edd7f78d75ec198447e44ccc81e654b07617f406fd79439307b1fe52b4e1`；元数据为 `cn.hongguo.tv` / 1.2.0 / code 15，v2 签名有效，证书 SHA-256 仍为 `7009c6ca8eedca64e259e16964e4112f6b181aaf7e47d9680a8d05b33af364e8`。临时目录与固定构建日志在工程 `_work/qr-build`。

本轮 TV 独立设备验收已完成：4 项扫码模式、刷新、取消及遥控焦点测试通过。用户在 MuMu 中实际扫描 TV 二维码，真实扫码测试 OK(1 test)，随后手机账号、历史和收藏均可读，1439 条云历史、3 部收藏。该结果来自 TV 自身的验证，不以 PC 的协议验证替代。

扫码后退出原因已核对：测试 runner 完成记录为 USER REQUESTED / finished inst；随后测试收尾也主动 force-stop QA 包。QA 无自身 FATAL/ANR，已重新手动打开账号页确认登录状态。崩溃缓冲中两条 uiautomator 退出 SIGSEGV 属设备工具进程，不属于红果客户端。

正式 1.2.0 已覆盖安装，包名 cn.hongguo.tv、code15、原签名不变，设备已安装 APK 字节与签名构建相同。安装前后 7 份账号、设备、偏好及数据库文件摘要一致；1382 条完整本机历史、3 部追剧、移除记录与待上传队列内容一致，原正式账号保留。重开正式账号页与首页正常，进程持续存活；没有把 QA 扫码账号替换进原正式账号。源码与安装包发布在独立 TV 仓库。

# TV 1.3.1 国内手机播放修复

2026-11-12，版本 1.3.1 / code17。本轮现有 MuMu ARM64，用户确认没有实体测试机器；32位国内组件尚未完成适配，本次正式包仅 ARM64。

- 同一第54集旧接口返回空 HTTP 200，改用国内注册 JNI 的 feature-hash、gzip 实际字节签名与手机当前入口后返回5条轨道。
- 3项真实手机播放检查通过：原剧第54集模型可解码、TV 实际播放第54/55/70集、主源连接失败后官方备用地址完成下载与帧解码。截图位于 `_work/mobile-playback/episode54.png`。
- 24项生命周期、焦点、账号与完整历史设备测试，5项受控季播放器、1项真实季详情和1项真实自动续季全部通过。31项既有设备检查与3项新增检查串行运行，合计34项模拟器检查。
- 66项 JVM 单测、4项发布合同测试通过，Debug、AndroidTest、正式 Release、R8及关键 lint 均成功。
- 原签名覆盖安装到正式 cn.hongguo.tv，安装前后7份账号、设备、偏好与数据库文件摘要一致；1424条历史、3部追剧、待补传队列和已登录账号均保留。设备安装 APK 与正式构建字节一致。
- 已安装 R8 包使用 TV 自己的原登录态重新取第54集，code0且5条轨道，未上传测试观看进度。
- 正式 APK 2763507字节，SHA256 c17ad404c0a968dbd5f9588cd29f6452b92639f3bde789f27c3ac65120e94f0a。原证书7009c6ca8eedca64e259e16964e4112f6b181aaf7e47d9680a8d05b33af364e8保持一致。

发布使用独立 TV 仓库、v1.3.1、hongguo-tv-1.3.1.APK 和 platforms.android-tv；清单标明 supportedAbis=arm64-v8a。没有实体电视测试，也未验证 ARM32，不把模拟器通过扩展为所有电视厂商通过。详细证据见 [播放修复报告](2026-11-12-TV手机播放修复.md)。

# TV 1.3.16 Android 5.1 盒子验收

2026-12-10。用户电视盒子为荣耀 HiTV-M1（HUAWEI/HONOR，`ro.board.platform=bigfish`），
Android 5.1.1、API 22、`armeabi-v7a`（32 位固件）、1920×1080 / 320dpi，`adb connect`
可直连。此前版本 `minSdk 24`，安装直接被系统拒绝（实测 `INSTALL_FAILED_OLDER_SDK`）。

## 改了什么

`minSdk` 24 → 21，并把 lint `NewApi` 在 API 21 下报出的全部调用换成低版本可用实现：

- `Api`：`Map.getOrDefault`、`keySet().stream()/Collectors.joining`、`String.join` → 手写 StringBuilder 拼接。
- `LibraryRepository`：`registerDefaultNetworkCallback`（24）→ API 21 的 `registerNetworkCallback` + `NetworkRequest`；
  `Map.getOrDefault` → 显式判空；`java.util.function.Consumer` 回调 → 自定义 `FavoriteCallback`。
- `ApkInstaller`：`java.util.function.Predicate` → 自定义 `Permission` 接口。
- 新增 `cn.hongguo.tv.util.Abi`（`Process.is64Bit` 是 23，API 21/22 用 `os.arch` 判断进程位宽）、
  `cn.hongguo.tv.util.Io`（`Files.readAllBytes` 是 26）。
- `DeviceRegistration`：`java.util.Base64`（26）→ `android.util.Base64` + `NO_WRAP`。
- `CatalogRepository`：`Comparator.comparingLong`（24）→ 匿名 `Comparator`。
- 电视播放页 / 手机版：`PlaybackParams` 仅在 API 23+ 使用；Android 5 不显示倍速键、播放设置不列「倍速」。
- 手机版顺带修掉 `View.setOnScrollChangeListener`（23）、`ConcurrentHashMap.newKeySet`（24）。

`gradle :app:lintTvRelease :app:lintPhoneRelease` 在两个 flavour 上以 minSdk 21 通过，0 个 `NewApi` 错误。
`gradle :app:assembleTvRelease` 通过，`aapt2 dump badging` 显示 `sdkVersion:'21'`。

安装包 `hongguo-tv-1.3.16.apk`，3220311 字节，SHA-256
`bc45bf8806e60c69b2c8e76b53d0dc9e55adf7810adc26997305770697a0b13a`，包名 `cn.hongguo.tv`、
versionCode 34、沿用正式签名。

## 实机结果

`adb -s 192.168.3.54:5555 install -r` 结果为 `Success`；`dumpsys package cn.hongguo.tv` 记录
`versionName=1.3.16 / versionCode=34 / primaryCpuAbi=armeabi-v7a`，首次安装 2026-12-10 11:20:55。

- 首页：精选片单、热播海报、剧集元数据全部加载，无崩溃（进程持续存活，未出现 FATAL/ANR）。
- 详情弹窗：封面、剧名、79 集、题材标签、简介、继续/第一集/追剧按钮渲染正常。
- 播放：`I/HgPlayer: 第 1 集 选中 1080p/bytevc1 1080x1920 19983KB` → `已缓存` → 盒子
  `HiPlayer` 以 `HEVC 1080x1920 / 25fps` 打开 ES 流并进入 PLAY，进度正常推进；第 1 集播放结束后
  自动进入第 2 集（`第 2 集 下载中 … 解密中 90% → 就绪 → 播放中`），返回首页后「继续」记录为第 2 集。
- 扫码登录页：账号组件初始化成功，官方二维码正常生成并倒计时（32 位组件路径未被 Android 5 影响）。
- 排行榜页（误触进入）也能正常拉取 `bookmall/cell/change/v` 并渲染。

## 需要说明的边界

- 画面本身**没有**用截图证明：这台盒子的解码输出直接进硬件视频层（`HiPlayer` 日志
  `do not use graphic output for hiplayer`），`adb screencap` 只能抓到全黑帧（10 KB、纯黑），
  截图黑不代表黑屏。视频窗口确实按 1080×1920 竖屏比例设置（`updateVideoPosition(656,0,607,1080)`），
  但没有目视确认，所以验收结论只覆盖到「播放链路打通、进度推进、自动下一集」。
- `HiPlayer` 在起播瞬间有一条 `HI_MPI_VDEC_SetResolution … the channel did not create` 错误，
  随后没有再报错，进度与自动连播都正常；是否为该固件的固有噪声尚未定论。
- 每次 Activity 创建时 `HgV5Register` 都打一条 `NetworkOnMainThreadException`（SDK 在主线程同步注册）。
  这条与 minSdk 无关，Android 5 上后续仍成功拿到设备身份并生成二维码。
- 详情弹窗的「全部季」这次一直显示「季信息暂时未能加载」，当前剧集播放不受影响；没有验证是否与
  Android 5 相关，也没有拿其它机型做对照。
- 与本轮无关的既有问题：`app/src/tvDebug` 的 `PrefetchPlayerFixtureActivity` 覆盖的
  `PlayerActivity.episodeTrack(...)` 在 HEAD 上已不存在（合并时丢了），`:app:assembleTvDebug` 编不过；
  `SeasonSearchTest.searchStopsAtFourPagesAndFortyUniqueCandidates` 在 HEAD 上也失败（今天的季列表分页
  改动没同步更新测试）。两项都用 `git stash` 在干净 HEAD 上复现过。

# 2026-12-17 手机 0.1.34 / 电视 1.3.17

## 背景

用户反馈：电视版没有预取、切集黑屏；历史/预约卡片剧名一行看不全；历史/预约删不掉；
上键播放设置里没有倍速。手机端：22-24 点播剧出现 empty response；播完一集跳下一集停在
缓冲中；多季剧播完一季有时跳到第二季第一集（如《梦回囤物资，突击小队通关末世》第四季末）。

## 改了什么

电视（1.3.17）：

- PlayerActivity 从合并前远端（ece5cca）把 EpisodeLoad 预取加回来：当前集 onPrepared 后
  `preloadNextEpisode()`；`play()` 保留上一集 player 最后一帧（pause 而非 release），
  下一集文件就绪再 `startPlayback` 交接。被合并说明里推迟的「EpisodeLoad 预取重构」现在补上了。
  取流仍走本地 `pickLenient` + 兼容轨道重取。
- 恢复 `protected TrackPicker.Track episodeTrack(vid, cap)` 钩子（tvDebug 的
  PrefetchPlayerFixtureActivity 之前因缺这个钩子编不过）。
- LibraryActivity：卡片标题 `setMaxLines(2)`；header 右侧新增「删除」开关（`library-delete-toggle`），
  进入删除模式后每张卡片右上角出现 ✕，点卡片/✕ 弹确认后删除。历史走 `HistoryStore.remove`
  （带墓碑）；追剧走 `library.favorite(..., false, ...)` 取消云端收藏；预约为新增的
  `cancelReservation`，走 `AccountApi.setReservation(snapshot, id, false)`；预约页提示文案同步改掉。
- 播放设置（上键）：Android 6+ 仍列「倍速 · X×」；Android 5 盒子列「倍速 · 本机不支持」，
  点开提示「当前盒子（Android 5）不支持倍速，Android 6 及以上可用」。

手机（0.1.34）：

- V5Session 新增 `forget(context)`；V5Client.videoModel 失败时清掉 prefs 里的 token/ladon/saved_at
  再重试（原先只清内存 token，ensure() 会从 prefs 读回同一张失效 token），最多 3 次，间隔 500/1000ms。
- EpisodePrefetcher 用 generation 代替共享 cancelled 标志：旧线程在 start() 后不会再被复活
  继续跑；每集之间 300ms 间隔。EpisodePreparer 按 vid 串行化（ConcurrentHashMap 锁），
  预取与前台准备同一集时不再互相删 cipher/staged 文件。
- 这是对当天 33a58d3（季自动续播先装季列表再找下一季、自动连播失败重试/跳过、取流 30s 超时）
  与 c689cde/b3b861a（后台暂停、两行标题等）的补充；版本号/CHANGELOG 一并补上。

## 实测

- 手机 RMO-AN00（Android 13）安装 0.1.34：从「我的 · 观看历史」点
  《梦回囤物资，突击小队通关末世第四季》（看到第 142 集），本集（最后一集）播完后自动进入
  第五季（选集面板头部显示当前为第 5 季、161 集），未再跳第二季。
- 同一台手机《与君朝朝赴明月》第 2 集拖动进度条到片尾，自动进入第 3 集（标题栏确认）。
- 从手机导出的 net.log（05:52–09:56）分析：`multi_video_model/player/v1` 每次都是 200/0，
  正常走 `multi_video_model/v1`（约 24KB）；09:50 有一次三条旧路由全空后走 v5，
  v5 日志两次都是 `empty response`（同一设备身份、同一 vid）。v5 重试复用失效 token 的代码问题已修。
  22-24 点时段无法在当时复现，未做夜间实测。
- 编译通过：`:app:assembleTvRelease`、`:app:assemblePhoneRelease`。
- 单测：TV 138 项、手机 163 项，各剩 1 项失败 —— `SeasonSearchTest.searchStopsAtFourPagesAndFortyUniqueCandidates`
  是 12-09 季列表改动后就存在的失败（HEAD 上同样失败），本轮未动。
- 电视盒子 192.168.3.54:5555 本轮 adb 连不上（offline），TV 1.3.17 的预取/删除/倍速菜单没有设备实测；
  预取代码按 ece5cca 的实现移植，删除/倍速菜单只过了编译与 lint。

## 副作用

- 历史删除只删本机记录并写墓碑，手机与云端历史不动，重新观看会重新出现。
- 追剧/预约删除会真发云端取消请求（用户确认后）。
- 手机预取由「可能多个线程混跑」改为单轮次；预取速度略降（每集间隔 300ms）。

# 2026-12-17 TV 1.3.17 实机复测（HiTV-M1，Android 5.1.1）

盒子 `192.168.3.54:5555` 重启并重新打开 ADB 后连上，装 1.3.17 后逐项验收：

- 预取：第 1 集 `画面 1920x1080` 后 0.8s 日志出现 `第 2 集 选中 1080p/bytevc1 1920x1080`，
  2.2s 下载完、4.2s 解密完；第 1 集播完切第 2 集时 `播放中` 直接在 0.3s 内出现（未再下载）。
  后续第 2→3、3→4、4→5、5→6 集都提前 1~3 秒在后台选好下一集，交接都在 0.3s 左右。
- 剧名：观看历史/预约卡片 3 行能显示完整「梦回囤物资，突击小队通关末世第五季」；首页「继续」按钮
  两行显示完整标题。
- 删除：头图右侧「删除」可切换成「完成」，卡片右上角出现 ✕，点卡片弹「删除这条观看记录？」/
  「删除这条预约？」确认框，点取消后记录数不变（3881，未真的删用户数据）。取消后发现焦点没有回到
  卡片（需再按一次方向键），已加「取消后把焦点还给原卡片 / 删除后落到第一张卡片」的补丁，仅过编译。
- 倍速：上键设置里出现「倍速 · 本机不支持」，选中提示「当前盒子（Android 5）不支持倍速，Android 6
  及以上可用」。
- 顺带发现并修掉：切集瞬间 `getCurrentPosition()` 偶发 `Integer.MAX_VALUE`，时间显示成
  「35791:23 / 1:31」；已按片长收敛，复测显示「1:08 / 1:31」。Android 5 上时间栏不再显示未生效的
  「0.75×」（之前会显示上次记住的倍速值）。
- 盒子系统会不定时把应用任务「sw user request」清掉（测试中遇到一次），adb 也在盒子断电重启后需要
  重新开 ADB 调试才能连；不是应用自身崩溃。

## 2026-12-17 补充：历史列表滚动加载

HiTV-M1 实机（1.3.17）：观看历史去掉「上一页 / 下一页」，摘要显示「3881 部作品 · 已加载 24 / 3881」；
遥控连续按 ↓ 走到已加载的最后一行后，摘要依次变为 48 → 72 → 96 → 120（每批 24 部），新的一批直接
接在下面，焦点保持不动。追剧页共用同一套列表逻辑，同样生效。

## 2026-12-17 播放控制栏（HiTV-M1 实机）

- 播放中按确定：控制栏展开、焦点落在「暂停」上，播放没有停（截图时仍显示播放中）。
  再按确定才暂停（状态变「已暂停」、按钮变「播放」），再按恢复。
- 方向键在 上一集/暂停/下一集/清晰度/倍速/选集/全部季/追剧 间移动；对「清晰度」按确定
  弹出了 1080p/720p/540p/480p/360p 选择框（当前 720p 高亮）。
- 「倍速」在 Android 5 上显示「倍速 不支持」；进度条可聚焦并显示金色焦点框，
  焦点在上面时左右键被占用做快进退（不会移动焦点）。
- 返回键收起控制栏（画面回到纯视频，截图全黑），再按返回退出播放页。

## 2026-12-17 中午 Android 5 倍速与选集加季

- Android 5.1.1（API 22）盒子改用 ExoPlayer 2.18.1 播放：ExoPlayerImpl Init/Release 正常，
  HEVC 1080x1920 解码成功，截图能直接看到视频画面（ExoPlayer 用 SurfaceView，不再进硬件视频层）。
  倍速选 2× 后标题栏显示「2×」、播放位置按 2 倍推进，本集播完自动进下一集，按钮文字同步
  （之前倍速按钮文案不跟着变，已修）。
- 选集面板：多季剧集（梦回囤物资…第三季，共 149 集）显示 第1季~第9季（可横滑）,
  当前季「第3季」高亮；焦点移到季 tab 上点「第5季」，面板变成「选集 · 第 5 季 · 共 161 集」，
  焦点落在第 1 集；点第 1 集后切到「梦回囤物资…第五季 第 1 集」并正常播放。
- 注意：测试期间 TV 账号的取流/详情接口偶发「上游返回空响应（HTTP 200），多半是登录态和本机设备
  对不上」，日志里的原话建议去「我的」重新扫码登录；可能和用户反馈的手机端 22-24 点 empty response
  是同类现象，本轮没有重新登录，未做进一步验证。

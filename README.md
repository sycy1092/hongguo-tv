# 红果客厅 TV · 果果短剧

给 Android TV / 电视盒子的短剧播放器「红果客厅」，以及同一份源码构建的手机版「果果短剧」。
墨蓝与暖金界面，遥控器或手指都能挑剧、选集、切季和继续上次的故事。

| 客户端 | 包名 | 当前版本 | 说明 |
| --- | --- | --- | --- |
| 红果客厅 TV | `cn.hongguo.tv` | 1.3.25 | 遥控器操作，横屏大屏 |
| 果果短剧（手机） | `cn.hongguo.phone` | 0.1.39 | 竖屏触摸 |

**[下载 TV 安装包](https://github.com/sycy1092/hongguo-tv/releases/latest)** · [遥控器操作](#遥控器操作) · [问题反馈](https://github.com/sycy1092/hongguo-tv/issues)

当前 TV 安装包同时支持 **64 位 ARM 和 32 位 ARM** 设备，系统要求 **Android 5.1（API 22）及以上**。旧版用户请覆盖安装，保留账号、历史、追剧和设置。

## 手机版（果果短剧）

同一份源码也能打手机包：`gradle :app:assemblePhoneRelease`，包名 `cn.hongguo.phone`，和 TV 共用取流、签名、登录与缓存内核；界面是竖屏触摸版（发现 / 排行榜 / 我的 / 详情 / 播放 / 搜索 / 登录）。细节见 [docs/2026-12-03-手机版MVP.md](docs/2026-12-03-手机版MVP.md)。

- 首页是推荐页（上下滑动的短剧信息流，官方同款布局：标题/标签/简介/观看完整漫剧；单击暂停、播完自动进播放页续下一集），底部导航为 推荐 / 发现 / 排行榜 / 我的；顶部搜索框在每个页面都有（「我的」除外）
- 推荐页预取后 3 部推荐首集和当前剧下一集，推荐流数据也提前拉下一页；加载完后后台预热排行榜默认榜，排行页打开即显示
- 播放页上/下滑切换上一集 / 下一集；轻点画面弹出控制条
- 底部一排图标：上一集、播放/暂停、下一集、倍速（点一下循环 0.75×～3×，不弹面板）、清晰度（列表选择）、适应/铺满、选集
- 选集面板：季标签横向滑动；点季只切换查看该季的集数，**不自动播放**，点了具体一集才切季并播放；选集后列表留在原地高亮当前集
- 左侧太阳图标（透明底）：按住上下滑动调亮度，只改本播放窗口，退出恢复系统亮度
- 左上角常驻半透明角标「剧名 · 第 N 集」，控制条收起后也能看到正在看第几集
- 切后台 / 锁屏会暂停，切回来自动续播；回来仍在播放页
- 季列表读官方「系列剧」单元（`plan/v`），一次拿全季，不缺季；结果有内存 + 磁盘缓存
- 一集播完自动下一集，一季最后一集播完自动进下一季第 1 集
- 登录只有扫码与手机导入码（不再有短信验证码）；登录后历史、收藏在手机和 TV 之间同步
- 播放开始后台预缓存后面几集；本地缓存文件损坏导致卡「缓冲中」会自动删缓存重下
- 边下边解边播：拿到 moov 就开始播放，不再等整集下载+解密；未缓存集首帧约 0.5 秒
- 我的页卡片统一高度、封面圆角；观看历史每页 8 条、首屏 16 条，下滑自动追加下一页
- 视频缓存自动清理：上限 700MB、7 天过期，启动/播放/退出播放页时后台执行，整个 App 缓存控制在 1GB 内

## 界面预览

精选首页，大海报、大卡片，用遥控器左右挑一部想看的剧。

[![红果客厅 TV 精选首页](docs/screenshots/home.png)](docs/screenshots/home.png)

<table>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/playback.webp"><img src="docs/screenshots/playback.webp" alt="TV 播放页与遥控器操作提示" width="450"></a><br><strong>大屏播放，遥控器掌控</strong><br>暂停、快进退、画质与选集</td>
    <td width="50%" align="center"><a href="docs/screenshots/details.webp"><img src="docs/screenshots/details.webp" alt="剧集海报、剧情简介和选集入口" width="450"></a><br><strong>先看简介，再挑一集</strong><br>剧集详情、直接播放与追剧</td>
  </tr>
</table>

点击图片可查看原图。

## 安装与使用

- **TV**：下载安装包覆盖安装即可，保留账号、历史、追剧和设置，不需要先卸载。
- **手机**：安装 `cn.hongguo.phone`，用扫码或手机导入码登录后，历史和收藏会跟同一账号的 TV 端共用一份。

### TV 功能概览

- 首页按确定直接续看；遥控器搜索自动落焦，失败可重试，空结果可直接改词
- 新版采用墨蓝与暖金主题，首页、榜单、片库、历史、收藏、预约和搜索各有入口；遥控器左右在行内移动、上下跨行，返回时保留页面与焦点
- 剧集详情支持直接续播、从第一集看和任意选集；全季概览可看到同系列各季标题、总集数及当前季
- 播放中按上键打开设置：清晰度列表、倍速、比例、全部季、自动连播、追剧都可以用遥控器操作
- 倍速一键循环（0.75× / 1× / 1.25× / 1.5× / 2× / 3×），不弹面板
- 选集是 12 列数字宫格（123456… 直接按数字选），季切换用同一面板
- 自动连播：最后三集查询关联，最后一集提前缓存下一季首集，播完自动进入下一季第 1 集；自动续季要求官方同系列关联、连续季号与可播首集，仅标题相似或关联不明确时由用户手动选择
- 切季保留画质、倍速和画面模式，各季分别保存历史与追剧状态；暂停、快进退、返回和换号会取消旧续播请求
- 历史 / 收藏 / 预约用 5 列紧凑卡片展示，历史带进度条和右上角删除；支持搜索
- 预约：未上线的一季可以在详情里预约，预约列表在「我的」里同步展示
- 登录：手机红果 App 扫电视上的二维码即可（二维码有效期内切到别的页面也不会丢），也支持导入登录码；只有账号、历史和收藏都能读取后才保存登录态
- 更新：账号页「检查更新」读取本仓库 Releases 的 `latest.json`；手机「我的」页也有「检查更新」（有多个镜像地址；点「下载并安装」会应用内下载、校验 sha256 后交给系统安装器，也保留浏览器下载）

## 遥控器操作

确定暂停/继续，左右快进退，上键打开播放设置，下键选集。全部季、画质、倍速、比例、自动连播和追剧均能用遥控器操作。字幕式控制提示只在操作时显示；短于五秒的位置也精确保存，退出前立即保存。

## 构建

需要 JDK 11、Gradle 7.5、Android SDK 33（`compileSdk 33`，`minSdk 21`，`targetSdk 33`）。工程使用纯 Java 与系统 View，仅 JNA 是第三方 Java 运行依赖。`keystore.properties` 与签名 keystore 在本机保存，不进仓库（缺失时 release 构建会直接报错，不会静默用 debug 签名）。

```powershell
gradle :app:assembleTvRelease        # app/build/outputs/apk/tv/release/hongguo-tv-1.3.25.apk
gradle :app:assemblePhoneRelease     # app/build/outputs/apk/phone/release/hongguo-phone-0.1.39.apk
gradle :app:assembleTvDebug          # .qa 包，独立应用 ID 与数据，不碰正式版
gradle :app:assemblePhoneDebug
```

TV 正式包请覆盖安装，不要先卸载旧版。安装包、入口图标和 TV banner 必须是 PNG。LEANBACK_LAUNCHER 与 LAUNCHER 保持独立 intent-filter。签名上下文由 Application 统一初始化。

## 验证

```powershell
gradle :app:testTvDebugUnitTest
gradle :app:testPhoneDebugUnitTest
```

`.qa` 使用独立应用 ID 与数据，不操作已安装正式版的账号。设备测试在各自的 `androidTestTv` / `androidTestPhone` 源集中。验收记录见 [docs/verification.md](docs/verification.md)，架构说明见 [docs/architecture.md](docs/architecture.md)。

## 发布

更新地址指向本仓库 `sycy1092/hongguo-tv` 的 Releases：

- 更新清单：`https://github.com/sycy1092/hongguo-tv/releases/latest/download/latest.json`（TV 端另带多个 gh-proxy 镜像）
- 下载页：`https://github.com/sycy1092/hongguo-tv/releases/latest`

发布前确认正式包、设备验收和源码提交，再执行：

```powershell
python tools/publish.py --source-commit <已推送的40位源码提交>
```

TV Release 标签为 `v<版本号>`（当前 `v1.3.24`），安装资产使用 `hongguo-tv-<版本号>.APK`。发布器先上传草稿并核对资产大小和 SHA-256，再公开。已公开版本不替换资产；发现修复应递增版本号。更新清单只发布本仓库的 `platforms.android-tv` 与 TV 版本。手机版在「我的」页有「检查更新」，读同一个 `latest.json` 的 `platforms.android-phone`（可应用内「下载并安装」，也可用浏览器下载）。

更早的版本记录见 [docs/release-notes.md](docs/release-notes.md)。

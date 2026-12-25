# 夸克碎片清理 (QuarkVideoCleaner)

一款专为安卓手机设计的轻量化清理工具，重点解决**夸克浏览器分段下载视频时将一个视频拆分成成百上千个小碎片文件（`.ts` / `.m3u8` / `.m4s` / 无后缀分片等）难以手动清理**的痛点。

## 核心功能

1. **按视频分组聚合显示**
   - 自动识别并聚合同一视频对应的全部碎片文件，按“视频”展示总大小、碎片数量、路径与更新时间，而不是把几千个小文件平铺刷屏。
   - 支持 4 类常见模式：`M3U8 分段`、`TS/M4S 碎片`、`夸克分片缓存（无后缀数字/哈希分片）`、`未完成下载碎片`。
   - 点击任意卡片可展开详情抽屉，查看**后缀统计**与**部分文件名示例**，避免误删。

2. **公开存储 + SAF 自定义目录双模式扫描**
   - 授予“所有文件访问权限”后，自动扫描常见夸克下载目录（`/Quark/Download`、`/QuarkDownloads`、`/Download/Quark`、`/Movies/Quark`、`/UCDownloads` 等）。
   - 支持通过系统文件夹选择器（SAF）手动添加任意自定义扫描目录，并持久化保存权限。

3. **安全一键清理 & 空目录清理**
   - 支持多选/全选一键清理，实时展示已删文件数与释放空间进度。
   - 可配置同步清理上级目录中的同名 `.m3u8` 索引文件。
   - 自动扫描并一键清理残留空文件夹。
   - 内置防误删保护：自动避开以图片、音乐、文档、安装包为主的普通文件夹，不误删正常单个 `.mp4` 视频。

## 如何打包出 APK

### 方式一：使用 Android Studio 本地编译（推荐）
1. 安装 [Android Studio](https://developer.android.com/studio)。
2. 打开 `QuarkVideoCleaner` 文件夹，等待 Gradle 自动同步依赖。
3. 点击顶部菜单 **Build → Build Bundle(s) / APK(s) → Build APK(s)**，生成的安装包位于：
   `app/build/outputs/apk/debug/app-debug.apk`

### 方式二：无需本地装环境，使用 GitHub Actions 云端自动打包
本项目已内置 `.github/workflows/build-apk.yml`：
1. 在 GitHub 新建一个仓库（可设为 Private 私有仓库），将本项目推送上去。
2. 进入仓库的 **Actions → Build Debug APK → Run workflow**。
3. 等待约 2 分钟构建完成后，在页面底部的 **Artifacts** 中直接下载 `QuarkVideoCleaner-debug-apk` 即可安装到手机。

## 技术栈
- Kotlin + Jetpack Compose + Material 3（支持 Android 12+ 动态取色与深色模式）
- Kotlin Coroutines + ViewModel + StateFlow
- Android SAF (`DocumentFile` / `DocumentsContract`) + `MANAGE_EXTERNAL_STORAGE`
- Min SDK: 26 (Android 8.0) / Target SDK: 35 (Android 15)

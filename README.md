# 零度阅读（Freedidi Reader）

为 [freedidi.com](https://www.freedidi.com/)（零度博客）制作的非官方 Android 精简阅读器。

## 下载安装

到 [Releases 页面](https://github.com/fly024089-sketch/freedidi-reader/releases/latest) 下载最新版 `freedidi-reader-v*.apk`，允许未知来源后安装即可，支持 Android 8.0 以上。

## 功能

- 文章卡片列表：封面、分类、日期、标题、摘要
- 分类筛选、关键词搜索、分页加载
- 文章详情：去掉网站广告 / 评论 / 侧边栏，只保留标题、正文、图片、视频嵌入和链接
- 深色 / 浅色模式、字号 A- / A+、收藏、打开原文
- **下载全部到本地**：在手机上分页下载全部文章正文到应用私有目录，之后可离线搜索和阅读；可取消，已下载部分保留
- 双通道取数：先直连网站公开的 WordPress REST API，拿不到数据时自动切换到内置浏览器引擎（WebView + Cookie）取数，应对 Cloudflare 验证页；REST 不可用时首页还会尝试 RSS

## 说明

- APK 本体不预装整站内容。整站文章会持续更新且体积很大，预装进 APK 既容易过期，也会让安装包臃肿；因此改为首次使用时在用户手机本地下载。
- 图片默认在线加载并由系统缓存，不随“下载全部”批量占用空间。
- 内容版权归原站作者；应用内保留来源与原文入口，仅供个人阅读。本项目与 freedidi.com 无关，非官方应用。

## 构建

需要 JDK 17 与 Android SDK（build-tools 35、platform android-35）。构建脚本默认从 `~/workspace/tools` 找工具链，也可用环境变量覆盖：

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk17
./manual/build.sh
```

产物：`dist/freedidi-reader.apk`（调试签名，首次构建自动生成 `manual/debug.keystore`，该文件已被 `.gitignore` 排除，不要提交）。

支持 Android 8.0（API 26）以上。无第三方依赖，单 Activity 纯 Java 实现。

## 许可证

MIT，见 [LICENSE](LICENSE)。

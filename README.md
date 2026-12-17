# jmcomic-psp

JM 漫画阅读器的 **PICO Spatial（安卓 XR / PICO OS 6）空间版**。把原来的 2D 漫画 App 重做成 PICO 空间应用：多窗口 + 侧栏 Subwindow 的空间 UI，漫画页在空间里以 3D 面板渲染，并支持把普通 2D 漫画页实时转成立体（SBS）画面。

- 包名：`com.jmviewer`
- 版本：`2.1.12`（versionCode 1）
- 最低 / 目标 SDK：35 / 35
- PICO Spatial SDK：`com.pico.spatial:bom:6.3.4`
- **VibeLab 云端打包兼容**：Gradle 8.13 / AGP 8.13.x / 平台统一签名 / 依赖全部来自公开 Maven。

## 功能

- **空间多窗口**：主窗口（首页 / 搜索 / 书库 / 发现 / 设置）+ 独立阅读窗口容器（`WindowContainer`）。
- **三栏详情页**：中栏作品详情，左侧 Subwindow 放当前标签列表，右侧 Subwindow 放「相关推荐 / 评论」切换（面板倾角 10°）。
- **阅读器**：
  - 单页 / 双页（双页宽度按漫画实际宽高比自适应）。
  - 翻页模式（点左右翻页）与**滚动模式**（捏住画面连续下滑，加载上下相邻页带）。
  - 懒加载占位：未加载完成的页先占位，随滚动按需加载并预取。
  - 实时立体（默认关闭）：ZipDepth 深度模型推理 → 深度图 → 位移网格，强度 / 反向 / 亮度可调。深度模型已确认可用，立体效果还有优化空间。
  - 页码角标、缩略图跳转、工具栏不遮挡画面。
- **搜索**：分类 / 排序 / 时间筛选；详情页的作者、标签可直接点击发起搜索。
- **书库与下载**：本地书架、章节下载（前台服务）、下载队列。
- **图片解密**：按 JM 切片规则还原被切块的图片。

## 目录结构

```
app/src/main/
├── AndroidManifest.xml
├── assets/depth/zipdepth_256_int8dr.tflite   # 实时立体用的深度模型
├── java/com/jmviewer/
│   ├── Main.kt / JMApp.kt / AppBus.kt        # 入口、Application、跨窗口事件总线
│   ├── content/                              # ComicSession（页面/深度/滚动带）+ ReaderWindow
│   ├── stereo/                               # 立体渲染、深度估计、启发式深度、参数
│   ├── net/                                  # JM 接口客户端、加解密、解析、图片加载
│   ├── image/                                # 图片切片还原
│   ├── data/                                 # 数据模型、偏好、书库存储、下载服务
│   ├── vm/                                   # ViewModel
│   ├── ui/                                   # SpatialUI 界面（窗口容器、侧栏、各页面）
│   └── platform/                             # LaunchActivity / ReaderActivity
└── res/                                      # 图标（3D 分层 + SDF）、主题、xml 配置
```

## 构建

环境：JDK 21（云端用 JDK 17，工程 Java/Kotlin 目标为 11）、Android SDK 35、Gradle Wrapper 8.13（随仓库）。

```bash
# 调试包
./gradlew :app:assembleDebug

# 发行包（VibeLab 云端统一签名；本地构建不需要 keystore）
./gradlew assembleRelease
```

本地路径配置写在 `local.properties`（**不入库**）：

```properties
sdk.dir=<Android SDK 路径>
spatial.tools.dir=<PICO SDK 路径>
```

依赖说明：

- PICO Spatial SDK 通过 `com.pico.spatial:bom:6.3.4` 引入，仓库为公开 Maven `https://artifact.bytedance.com/repository/Volcengine`。
- UI 全部使用 SpatialUI（`com.pico.spatial.ui.*` + `PicoTheme`），不使用 Material3。SpatialUI 的 compose fork 仍占用 `androidx.compose.*` 包名，因此 `app/build.gradle.kts` 末尾保留 `resolutionStrategy.exclude(...)`。
- TensorFlow Lite 走公开 Maven 坐标 `org.tensorflow:tensorflow-lite(-api):2.16.1`，不从本地仓库或私有源拉取。
- ABI 限定 `arm64-v8a`（VibeLab 云端打包面向 PICO 真机）；工程不含 C/C++ 源码，只有预编译 native 依赖（公开 Maven AAR 内嵌 .so）。

## VibeLab 发布

平台按 GitHub 仓库地址 + 完整 40 位 commit id 拉取源码、云端打包并统一签名，不接受直接上传 APK：

1. 在仓库目录执行 `git rev-parse HEAD` 得到完整 commit id。
2. 到创作者平台 <https://developer-cn.picoxr.com/vibelab/myapp> 填仓库地址 + commit id。
3. 本仓库为私有仓库时，需在表单里复制平台的 Deploy Key（标题为 PICO Vibe Lab 的公钥），到 GitHub 仓库 Settings → Deploy keys → Add deploy key 粘贴保存，再回表单确认。
4. 每次更新提交新 commit 并重新审核。

仓库已按《Android Spatial 与 Unity 应用的提交要求》调整：`local.properties`、keystore / 签名密码、任何 token 均不入库；`gradle.properties` 不含 `org.gradle.java.home`；`gradle/` 目录（含 wrapper 三个文件）完整提交；单一 application module `app`；release 构建产出唯一 APK。

## 已知限制

- 实时立体的深度模型已确认可用，但**当前立体效果一般，还需要继续优化**（深度边缘、层次分离、面板内视差强度都还有提升空间）。
- 滚动模式下的页面带按需加载，弱网时会出现占位页，属预期行为。

## 免责声明

本项目仅为 PICO Spatial SDK 的技术示例工程，漫画内容与接口数据均来自第三方服务，与本项目作者无关。请勿用于任何商业用途或非法用途。

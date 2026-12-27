# jmviewer-psp

JM 阅览器的 **PICO Spatial（安卓 XR / PICO OS 6）空间版**。把原来的 2D 漫画 App 重做成 PICO 空间应用：多窗口 + 侧栏 Subwindow 的空间 UI，漫画页在空间里以 3D 面板渲染，支持实时立体、单页分镜与局部 3DGS 查看。

- 包名：`com.jmviewer`
- 版本：`2.1.13`（versionCode 2）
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
  - 实时立体（默认关闭）：ZipDepth ONNX 深度模型推理 → 深度图 → 位移网格，强度 / 亮度可调；PICO 真机优先使用 QNN HTP NPU，并带 CPU 回退。
  - 分镜：识别单页中的不规则分格，可将局部画面作为 3DGS 面板叠加查看；3DGS 查看器提供独立窗口，便于与漫画页分开摆放。
  - 页码角标、缩略图跳转、阅读进度与分镜计算进度反馈。
- **搜索**：分类 / 排序 / 时间筛选；详情页的作者、标签可直接点击发起搜索。
- **书库与下载**：本地书架、章节下载（前台服务）、下载队列。
- **检测更新**：设置页可查询 GitHub Releases 最新版本，与当前安装版本比较；有新版本时显示版本说明和 APK 下载入口。
- **图片解密**：按 JM 切片规则还原被切块的图片。

## 目录结构

```
app/src/main/
├── AndroidManifest.xml
├── assets/zipdepth.onnx                    # 实时立体用的 ZipDepth ONNX 模型
├── assets/iw3_light_inpaint_full.onnx      # 3DGS 局部补全模型
├── assets/qnn_skel/                        # QNN HTP 模型骨架
├── assets/zipdepth/                        # ZipDepth 固定输入形状
├── jniLibs/                                # 预编译 ONNX Runtime / QNN / 补全运行库
├── java/com/jmviewer/
│   ├── Main.kt / JMApp.kt / AppBus.kt        # 入口、Application、跨窗口事件总线
│   ├── content/                              # ComicSession（页面/深度/滚动带）+ ReaderWindow
│   ├── stereo/                               # 立体渲染、ZipDepth 推理、补全、参数
│   ├── panel/                                # 分镜切分、局部深度/3DGS 与面板会话
│   ├── net/                                  # JM 接口客户端、加解密、解析、图片加载
│   ├── image/                                # 图片切片还原
│   ├── data/                                 # 数据模型、偏好、书库存储、下载服务
│   ├── vm/                                   # ViewModel
│   ├── ui/                                   # SpatialUI 界面（窗口容器、侧栏、各页面）
│   └── platform/                             # LaunchActivity / ReaderActivity / SplatActivity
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
- 实时立体使用 ONNX Runtime / QNN 依赖，并随仓库附带 `app/libs/onnxruntime-zipdepth-1.30.0.aar`、`app/src/main/jniLibs/` 下的预编译运行库与 `app/src/main/assets/` 下的模型资源。
- ABI 包含 `arm64-v8a`（PICO 真机，QNN HTP NPU）与 `x86_64`（桌面模拟器 CPU 回退）。工程不含 C/C++ 源码，只有预编译 native 依赖；这些文件体积较大，首次克隆会下载约两百 MB 的资源。

## 已知限制

- 实时立体与局部 3DGS 的推理速度、画质和可支持的场景复杂度取决于设备与画面内容；NPU 路径主要面向 PICO 真机，其他设备走 CPU 回退。
- 滚动模式下的页面带按需加载，弱网时会出现占位页，属预期行为。

## 检测更新

设置页「更新」区域显示当前安装版本，点击「检测更新」会请求 GitHub Releases 的最新 Release，并把 tag 版本号与当前版本逐段比较。发现新版本时显示更新说明、APK 大小与 SHA-256，并可在浏览器打开 APK 下载地址或 Release 页面。

更新检测依赖 GitHub 仓库公开且已发布 Release（tag 例如 `v2.1.13`）。如果仓库尚未公开或还没有 Release，检测会提示未找到版本信息。

## 免责声明

本项目仅为 PICO Spatial SDK 的技术示例工程，漫画内容与接口数据均来自第三方服务，与本项目作者无关。请勿用于任何商业用途或非法用途。

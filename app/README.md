# app/ — 模块工程

MergeShade 唯一的 Gradle 子模块，LSPosed 模块本体（`com.android.application`）。

- `build.gradle`：包名 `com.yxtomasz.mergeshade`，minSdk 29 / compileSdk 36 / targetSdk 36，versionName 0.1.0；依赖只有编译期的 `io.github.libxposed:api:102.0.0` 与 `androidx.annotation`（运行时由宿主 SystemUI 提供）。
- `src/main/AndroidManifest.xml`：入口 Activity（`MainActivity`）和配置通道（`ConfigProvider`，authority `com.yxtomasz.mergeshade.config`）。
- 产物：`build/outputs/apk/debug/app-debug.apk`。

子目录：`src/main/java/`（源码）、`src/main/res/`（字符串资源）、`src/main/resources/META-INF/xposed/`（Xposed 元数据）。

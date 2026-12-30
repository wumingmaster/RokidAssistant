# 乐奇助手的 Rust 核心

手机把当前状态、时间和内存中的数据交给 Rust，同步取得结果。核心没有第三方 crate，不读文件、不开网络、不启动线程，也不保存令牌、健康数据或音视频。Swift 直接调用 C 接口，Android 通过 JNI 传入数组和视频平面。

## 功能边界

| 功能 | Rust 负责 | 手机端保留 |
| --- | --- | --- |
| 连接和设置 | 根据授权、蓝牙和配套状态判断下一步，Android 检查更新的冷却时间 | Rokid SDK 授权、打开配套、连接热点、安装和更新 |
| 取景与快门 | 预览包长度、快门状态和原片编号、并行分片边界 | 匹配请求编号、相机指令、加密传输、预览与写入相册 |
| 相册、截图、录屏 | 传输长度、Android 断点和进度、录屏峰值与增益 | 文件指纹、存储、续传会话、录屏混流 |
| 延时摄影 | 计划帧数、跳过错过的时间点、Android ARGB 到 YUV420 转换 | 单调时钟、拍摄回调、水印、编码和原片清理确认 |
| 全景、夜景、星轨、慢镜头 | 抽帧数量、Android 位移筛选和边缘融合权重、iOS 旋转投影相关性、选图数量、变速比 | OpenCV、Vision、Core Image、Media3、AVFoundation 和各自的合成流程 |
| 录音、对讲、练唱、蓝牙 | WAV 头、音量和反馈保护、音频包检查、iOS PCM 解码、Android 返听和混响、暂停回执 | 设备路由、麦克风和扬声器、歌词、房间连接 |
| 健康与 Apple Watch | HRV 的时间窗口与数值检查、Android 接收重试间隔 | 用户授权、HealthKit、健康连接、蓝牙配对、加密存储 |
| 便签、日程与家居 | 快照分片顺序、日程有效期、Android 家居无效值过滤 | 日历读写、小组件、家居网络请求与密钥保管 |

表中标注平台的部分只存在于相应实现。独立的 watchOS、眼镜配套和 Mac 录屏程序不链接此库。安卓随附的眼镜配套为 0.73 公开配置。手机或眼镜上安装的历史版本不会被源码更新自动替换。

## 构建

安装包含 Cargo 的稳定版 Rust 工具链（建议 1.88 或更新版本），在仓库根目录执行对应平台命令。工具链与目标标准库需提前安装，构建脚本随后使用锁定的离线依赖。

### Android

```sh
rustup target add aarch64-linux-android
gradle -p Android :app:assembleDebug :app:assembleRelease :app:lintDebug
```

Gradle 调用 Cargo 构建 arm64 静态库，NDK 将它链接进 `libleqi_core_jni.so`。还需仓库首页列出的 Android 工具链和 SDK 依赖。请确保启动 Gradle 的进程能访问 cargo。Release 产物需要另行使用发布证书签名。

### iOS

```sh
rustup target add aarch64-apple-ios
# 根据模拟器架构选择其一
rustup target add aarch64-apple-ios-sim
rustup target add x86_64-apple-ios
```

按仓库首页说明安装 Pods 并打开 workspace。主 App 的 Build Rust core 阶段根据平台和 ARCHS 构建静态库。输出位于 Xcode 派生目录，桥接头为 `include/leqi.h`。使用非默认工具链时，启动 Xcode 前配置 CARGO_HOME 和 RUSTUP_HOME。

## 验证

```sh
cd Shared/leqi-core
cargo fmt --check
cargo test --locked --offline
cargo clippy --locked --offline --all-targets -- -D warnings
cd ../..
# 先构建 Debug APK，配置 ANDROID_HOME 并指定测试手机
ANDROID_SERIAL=你的设备序列号 Android/tests/device-smoke.sh
```

真机脚本将 APK 和测试程序暂存到设备临时目录，通过独立进程加载 APK 内的类及原生库。用合成数据检查连接决策、回执、分片、音频、日程、健康校验、两种叠图、H.264 编码、AAC 混流、时间戳和解码颜色。结束后清理临时文件，不安装 APK，不读取相册或真实健康记录。

本次 Android 0.2.18 在 Xiaomi 18 Fold、Android 17 上通过了这套测试。80 项断言包括逐样本时间戳检查。未验证交互界面、真眼镜链路、真实权限流程、iOS 编译或运行。Rust JNI 按 16 KB 对齐，当前 OpenCV 4.10.0 的 libopencv_java4.so 仍为 4 KB 对齐。更换 OpenCV 需同时更新匹配的 stitching 静态库并重新测试。

## 修改接口时

- 同步维护 Rust 声明和 `include/leqi.h`，Android 同时更新 `LeqiCore.java` 与 `core_jni.cpp`。
- 调用期间缓冲区归原生端所有。缓冲区大小以元素计，PCM 字节接口和图像平面容量以字节计。YUV 平面可有行填充，U、V 可共享交错底层内存。
- 所有传输先在原生端匹配会话，再做分片和长度校验。校验通过后才推进进度，保存和删除仍需遵守原有的设备与文件校验。

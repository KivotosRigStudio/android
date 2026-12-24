<div align="center">

<img src="https://raw.githubusercontent.com/KivotosRigStudio/web/main/public/halo.svg" width="56" alt="">

# Kivotos Rig Studio · Android

在手机上预览《蔚蓝档案》的 3D 动作，替换 EX 演员，调整镜头并导出片段。

**Android 11+**　·　**ARM64 / x86_64 / 通用包**　·　**RC 早期测试版**

</div>

> [!WARNING]
> **账号风险与免责声明**　本应用通过 [Shizuku](https://github.com/RikkaApps/Shizuku) 读取本机国服或日服客户端已下载的模型、贴图、动作和演出数据。使用第三方工具可能导致账号限制甚至封号。请先了解所在服务器的规则。因使用本工具导致的封号、数据丢失及其他损失由使用者自行承担，作者概不负责。无法接受风险请勿使用。
>
> **非官方粉丝同人作品**　本项目与游戏开发商、发行商及各地区运营方无隶属或合作关系。原作角色、模型、美术、动画、音乐及商标等权利归各自权利人所有。公开源码及 APK 不附带游戏资源。分享作品前请确认相关使用规则。

> [!IMPORTANT]
> **AI Slop · 早期测试**　大量代码由 AI 生成，代码质量不高，仍有很多 Bug。换人可能出现掉手、穿模、配件错位或贴图丢失，部分设备会卡顿或导出失败。云端构建通过不代表已在你的设备上验证。

<div align="center">

**[下载最新测试版 APK](https://github.com/KivotosRigStudio/android/releases)**　·　[报告问题](https://github.com/KivotosRigStudio/android/issues)　·　[网页版](https://kivotosrigstudio.github.io/web/)

</div>

## 选择安装包

打开 [Releases](https://github.com/KivotosRigStudio/android/releases)，找到最新的预发布版本，展开 **Assets**，下载一个以 `.apk` 结尾的文件。三个包都包含 Unity EX 播放器。

| 文件后缀 | 适用设备 |
| --- | --- |
| `arm64-v8a.apk` | 主流 64 位 ARM 手机和平板 |
| `x86_64.apk` | 支持 x86_64 的安卓模拟器 |
| `universal.apk` | 同时包含以上两种架构，体积较大，适合不确定设备架构时使用 |

仅支持 32 位 ARM 或 x86 的设备无法安装。Actions 中标注 `debug-no-unity` 的调试包用于测试工作台，日常使用请选择 Release 附件。

> [!IMPORTANT]
> **从 RC.1 或 RC.2 升级**　自 0.5-rc.3 起改用独立发布签名，包名不变。请先将作品和希望保留的数据保存到应用目录之外，再卸载旧版 Studio，安装新版。卸载会清除应用本地数据。无需卸载游戏。此后同签名的更高版本可直接升级。

## 先选资源来源

| 想做什么 | 需要准备什么 |
| --- | --- |
| 播放本机游戏动作或 EX | 安装国服或日服客户端，下载相关资源，启动并授权 Shizuku |
| 查看自己的模型 | 导入本地 GLB 文件即可。仅查看 GLB 无需授权读取游戏目录 |
| 在浏览器体验换人 | [打开网页版](https://kivotosrigstudio.github.io/web/)，无需安装 APK |

## 从选角到第一段视频

1. **启动 Shizuku。** 从 [官方 Releases](https://github.com/RikkaApps/Shizuku/releases) 安装，按[中文使用指南](https://shizuku.rikka.app/zh-hans/guide/setup/)完成启动。确认服务显示正在运行。
2. **读取目录。** 在原生工作台打开「更多」→「资源与设置」，连接 Shizuku。核对授权请求来自本应用，允许后等待扫描完成。日服和国服各有内置索引，可在此联网检查 GitHub 上的索引更新。
3. **换演员。** 先试播一个普通动作。角色 A 决定谁出镜，动作 B 决定播放谁的动作。若要看 EX，在 EX 面板选择演出和一名出演角色。同一角色跨分镜沿用这次选择。
4. **检查画面。** 拖动时间轴，看看手部、光环和随身道具是否跟得上动作。普通动作可调整自由镜头，带原镜头的 EX 则跟随演出。乐队爱理的背包可在调整面板恢复。
5. **导出短片。** 先截取 3 秒，选 MP4、长边 720 和 30 FPS，确认宽高后导出。选“保存到本机下载”可在 `Download/KivotosStudio` 查找成品，也可以自行选择保存位置。

### 选哪种格式

| 目标 | 格式 | 提示 |
| --- | --- | --- |
| 在手机播放或分享 | MP4 | 选好背景，MP4 不保留透明通道 |
| 循环表情包 | GIF | 降低长边和帧率可以减小体积 |
| 逐帧处理、透明合成 | PNG 序列（ZIP） | 支持时可选择透明角色贴纸。长片段需要较多存储空间 |
| 用于支持 WebM 的播放器 | WebM | 可用宽高和帧率取决于设备编码器 |

**画幅**　原生工作台默认以 16∶9 导出 EX 和三维演出，普通竖屏角色默认以 9∶16 导出。手动选择比例后沿用你的选择。

## 常见问题

<details>
<summary>已经安装 Shizuku，为什么角色列表还是空的？</summary>

安装后仍需启动服务并授权本应用。手机重启后先确认服务状态。若只有部分角色缺失，检查服区，在对应客户端完成资源下载后重新扫描。

</details>

<details>
<summary>为什么 EX 的镜头、光照或特效与游戏不同？</summary>

播放器使用自己的渲染配置，部分游戏脚本和特效无法完整还原。少数旧时间轴缺少可用镜头，可以回到工作台预览动作。角色身材或骨骼差别较大时，也可能出现遮挡。

</details>

<details>
<summary>预览卡顿，或者视频导出失败怎么办？</summary>

先把片段缩到 3 秒、分辨率降到 720p、帧率调到 24。用相同时间段试导 PNG 序列。如果只有视频失败，请在反馈中注明格式、宽高和帧率。

</details>

## 反馈与贡献

欢迎[提交 Issue](https://github.com/KivotosRigStudio/android/issues/new) 或 [Pull Request](https://github.com/KivotosRigStudio/android/pulls)。请说明复现步骤和验证范围。截图与日志请遮盖账号、UID 和设备标识，请勿上传游戏资源包、密钥或凭据。

```text
应用版本、机型与 Android 版本
服区、游戏版本、Shizuku 状态
角色 A、动作 B、动作或 EX 名称
操作步骤与出错时间点
预期结果和实际结果
导出格式、宽高、帧率与片段范围（如适用）
```

## 从源码构建

### Unity 原生工作台

[竖屏工作台](unity-native/Android/src/main) · [Unity 渲染与换件](unity-native/Android/Unity) · [日服和国服索引](index)

本地构建使用独立包名 `io.github.kivotos.studio.nativeplayer`，可与 RC 版共存。准备 Unity 6000.3.27f2（含 Android Build Support、SDK、NDK 和 OpenJDK）、Android SDK 36 和 Gradle 8.14.3。在 PowerShell 7 中将以下变量设为本机 Unity.exe、Android SDK 目录和 gradle.bat 的路径，从仓库根目录执行。

```powershell
pwsh -NoProfile -File .\unity-native\tools\android.ps1 -Editor $EditorPath -Sdk $SdkPath -Gradle $GradlePath
```

ARM64 本地测试包生成在 `unity-native/builds/Android/`。加 `-Abi universal` 可同时构建 ARM64 和 x86_64。首次构建完成后，仅修改 Kotlin 或索引时可加 `-Step Host`。

### 旧版工作台（至 0.5-rc.3）

[Android 工作台](android/app/src/main) · [Unity 宿主](android/app/src/unity) · [Unity 播放器](unity-player/Assets) · [验收工具](android/tools)

调试工作台可以单独构建。完整 EX 播放器依赖本地 Unity 导出和渲染输入，无法只凭公开仓库复现完整 Release。

Android 依赖 JDK 17、Gradle 8.14.3、AGP 8.13.0、Kotlin 2.2.20、SDK 36 和 NDK 27.2.12479018，最低 API 30。仓库不附本机 Maven、Unity AAR、Gradle 二进制或 Unity 生成资源。原演出使用与本仓库源码配套的 Unity AAR。应用运行使用本机已存在且有权使用的游戏资源及已获授权的 Shizuku。

Unity 6000.3.27f2 需要 Android Build Support、SDK、NDK 与 OpenJDK。将原工程已有的 `jpExCutinDefaults.json`、`jpExFinalBloomPrograms.json`、`jpExRenderPipeline.json` 放入本机 `src/data/`。这三份渲染输入由 Unity 编辑器读取，不随仓库分发。使用 PowerShell 7 在仓库根目录执行以下命令。`$EditorPath` 指向已安装的 `Unity.exe`。

```powershell
./android/build-unity-player.ps1 -EditorPath $EditorPath
gradle -p android -PunityRepo=unity-export/host-maven -I qa/ch0069/validation.gradle :app:assembleDebug
```

`SOURCE-SHA256SUMS.txt` 按 Git 文件原始字节校验，不包括其自身。克隆时可关闭自动换行转换。

<details>
<summary>离线测试、Unity AAR 和独立测试包</summary>

- 调试工作台允许无 Unity。Release 必须提供本机 Maven 仓库和经确认的 Unity 0.5 AAR 校验值。不匹配、缺库或目标 ABI 不符时拒绝打包。核对实际构建版本时，不能用旧 AAR 代表修改后的 C#。
- 设置环境变量 STUDIO_SCOPED_CUT_FIXTURES 为含 fulljoin-outer 和 fulljoin-inner 的**合成**夹具目录，可运行两组受校验和约束的宿主测试。未设置时 JUnit 明确跳过；提供了错误的夹具则必须失败。真实游戏素材测试另行配置，不随仓库分发。
- 独立设备检查必须显式指定本地模拟器序列号：Cn069HostCheckKt --serial <本机实例>。下列例子仅进行宿主及包的静态验收，不调用设备。
- 用 Git 暂存本次应交付的源码后再执行清单更新；文件按 Git blob 原始字节计算，不包含清单本身。核对后再提交。

```powershell
python android/tools/test-acceptance-tools.py
gradle --offline -p android "-PunityRepo=$UnityRepo" "-PstudioUnitySha256=$UnitySha" -PstudioAbi=x86_64 :app:verifyReleaseUnity :app:testDebugUnitTest
python android/tools/check-standalone-apk.py $Apk --abi x86_64 --packaging compact --unity-aar $Aar --local-guide --validation-slot scopedr7 --qa-tag ScopedR7
python android/tools/source-manifest.py --write
git add SOURCE-SHA256SUMS.txt
python android/tools/source-manifest.py
```

如使用当前 qa/ch0069/validation.gradle 生成未附加版本后缀的 0.5 验收包，省略 --qa-tag ScopedR7。早期 C17 和默认槽位仍需按对应参数单独验证。静态检查不证明设备上的播放、画面或耗时。

### 独立修复验收（可选）

在仅供测试的独立 ANDROID_USER_HOME 下，用 `-I qa/ch0069/repair.gradle` 构建已混淆的 Release，签名只取该目录的测试签名，应用 ID 固定为 `io.github.kivotos.studio.repair1216.validation`，不会替换原先的 Studio。必须同时提供与当前 C# 源码匹配的本地 Unity 0.5 AAR 和 SHA-256。以 `--validation-slot repair1216 --qa-tag Repair1216` 运行独立包校验。不作为正式发布签名或发布目标。

组织通过 [Android RC](https://github.com/KivotosRigStudio/android/actions/workflows/release.yml) 发布原生工作台。推送 `v主版本.次版本-rc.序号` 标签触发三种架构的构建。三份 APK 全部通过签名、ABI、JNI、权限和内置索引检查后，工作流才会创建预发布。Unity 工程变更需要先更新匹配的播放器依赖。自行构建请使用自己的签名。

</details>

感谢 [RikkaApps / Shizuku](https://github.com/RikkaApps/Shizuku) 和每一位提供复现步骤、设备反馈与代码修复的贡献者。

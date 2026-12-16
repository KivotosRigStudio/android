# Kivotos Rig Studio Android

**0.5-rc.1 · Android ARM64 早期测试版**

[公开下载与源码](https://huggingface.co/spaces/8Cx4SQBvJJYvLt/Kivotos-Rig-Studio-Android) · Android 11 及以上。RC 沿用 Repair1216 测试签名，构建时在下方独立包参数中加 `-PstudioRc -PstudioAbi=arm64-v8a -PstudioPackaging=compact`，校验使用 `--validation-slot repair1216 --qa-tag rc.1`。

保留 C11 剧情时钟与布景。Android 和 Unity 源码配套使用，包含本机演出依赖读取、内层时间轴换角、咖啡厅粒子和贴纸采样。仓库使用占位图和可选相机目录。游戏资源、签名和设备记录保留在本机。

- 国服与日服 EX 从本机目录选择一个出演角色。动作取自原始 Timeline 或子导演的角色骨骼，同一角色在多个分镜中的实例共用选择。独立头发、服装蒙皮和光环按预制体路径读取，重播与拖动保留子导演实例。
- 两台 MuMu 分别跑通国服 73 的 260 段、日服 479435-r98-25 的 291 段带镜头 EX 换人播放，每段以一名替换角色播至末帧。两服的旧版 Reizyo_Original_EX1_CutIn 均为空镜头，工作台可播放动作。播放器使用工作室标准 URP，部分游戏脚本和特效依赖仍有差异。
- 工作台支持同一角色的 EX 特写接战斗动作。两端共用演员和时间轴。Android 17 ARM64 已验证两服换人播放及 GIF、PNG 序列、WebM、MP4 和透明贴纸导出。
- `qa/ch0069` 包含主机检查源码。Gradle 通过 `-I ../qa/ch0069/validation.gradle` 选择并行安装包名（在 android 目录执行），调试签名由本地环境提供。

- 按本机原始时间轴和所属资源确认布景；遇到同名候选、晚到或无法确认的资源，不让它替换正在播放的演员、镜头或场景。透明导出不会烘进恢复的布景。
- 切换剧情背景不当作重新播放。已经暂停的同一段演出保留播放时间；明确重新播放或切换到不同动作仍会重置。主机回归包括过期布景加载、混合动作以及同一 EX 片段接续战斗和单独切换技能的差别。
- 完整 C11 验收主包在国服 MuMu 的控制室前段实测：停在 **7.05 秒**，不拖时间轴，直接关闭又开启背景。时间始终是 7.05 秒；关闭只移除布景，角色、道具和镜头保持，重新开启后的画面与切换前一致。该暂停位置的验证仅覆盖控制室前段。

## 构建边界

Android 依赖 JDK 17、Gradle 8.14.3、AGP 8.13.0、Kotlin 2.2.20、SDK 36 和 NDK 27.2.12479018，最低 API 30。仓库不附本机 Maven、Unity AAR、Gradle 二进制或 Unity 生成资源。原演出使用与本仓库源码配套的 Unity AAR。应用运行使用本机已存在且有权使用的游戏资源及已获授权的 Shizuku。

Unity 6000.3.27f2 需要 Android Build Support、SDK、NDK 与 OpenJDK。将原工程已有的 `jpExCutinDefaults.json`、`jpExFinalBloomPrograms.json`、`jpExRenderPipeline.json` 放入本机 `src/data/`。这三份渲染输入由 Unity 编辑器读取，不随仓库分发。使用 PowerShell 7 在仓库根目录执行以下命令。`$EditorPath` 指向已安装的 `Unity.exe`。

```powershell
./android/build-unity-player.ps1 -EditorPath $EditorPath
gradle -p android -PunityRepo=unity-export/host-maven -I qa/ch0069/validation.gradle :app:assembleDebug
```

`SOURCE-SHA256SUMS.txt` 按 Git 文件原始字节校验，不包括其自身。克隆时可关闭自动换行转换。


## 修复分支的离线验收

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

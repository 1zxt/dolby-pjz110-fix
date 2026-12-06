# 杜比全景+解码器（PJZ110 / NoMount 版）

[![CI](https://github.com/Andrea-lyz/dolby-pjz110-fix/actions/workflows/ci.yml/badge.svg)](https://github.com/Andrea-lyz/dolby-pjz110-fix/actions/workflows/ci.yml)
[![Release](https://github.com/Andrea-lyz/dolby-pjz110-fix/actions/workflows/release.yml/badge.svg)](https://github.com/Andrea-lyz/dolby-pjz110-fix/actions/workflows/release.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

面向 **一加 13（PJZ110）· Android 17（ColorOS 17）· KernelSU + NoMount** 的杜比全景声模块修复、二进制补丁与构建源码。

当前版本：`1.2.0`（`versionCode 123`）。原模块作者：科比；修复与增强：Andrea-lyz。

> **免责声明与版权说明**：本仓库 Git 源码树仅包含原创的补丁代码、脚本、测试工具与文档，**不包含**签名私钥及 OEM 系统库；科比原模块底包另附于 [upstream-base Release](https://github.com/Andrea-lyz/dolby-pjz110-fix/releases/tag/upstream-base) 供本地复现构建使用，版权归原作者及杜比/OEM 厂商所有。

---

## 主要修改与技术亮点

1. **AC-4 真 7.1.4（12 声道）全景声对象实时渲染**（`patch/hook_ac4.c`）
   - 杜比移动端 AC-4 解码核心自带的声道混音最高只到 5.1，但对象输出模式（`max=0x2fff, endp=0x2f00`）可完整解出全部 20 个动态对象 + LFE 与每帧 OAMD 三维坐标元数据。
   - **不修改杜比解码核心本身**：仅在包装层 `.text` 末尾空白（`0x2e25c0..0x2e4000`，占用 6,132 / 6,720 字节，零重定位、零 `.data`/`.bss`）嵌入纯整数 Q14 OAMD 解析器 + Dolby 房间盒恒功率 7.1.4 渲染器（支持床声道、三维坐标与高度、5/7 点恒功率声场扩散、样本级渐变与软限幅），输出 7.1.4（`0x2d63f`）给手机空间音频做头部追踪。
   - 播放中切换耳机/扬声器自动在 7.1.4 与双声道间热切换；支持 `debug.mio.dolby.ac4mc` 动态控制（开机由 `config.conf` 的 `AC4_MC` 控制）。
2. **修复 AC-4 解码服务随机崩溃**（`build.py` / `AC4DEC_FIX`）
   - 修复 `libcodec2_soft_ac4dec_dolby.so` 误调 E-AC-3 同名符号 `initexecparams` / `displaybanner` 导致越界写坏内存的问题。
3. **配合系统空间音频与 AC-3 / E-AC-3 支持**（`patch/nuplayer.S`、`patch/hook_dms.c`、`patch/hook.c`、`module/player.sh`、`module/spat.sh`）
   - 耳机空间音频开启时，多声道 E-AC-3 以 12 声道输出给 Spatializer；空间音频正在处理时解码器自动停用自身虚拟环绕，避免双重环绕。
   - 蓝牙设备切换时同步通知杜比音效核心与解码器。
4. **NoMount 零新建目录与开机保护体系**（`module/`）
   - 早期分步校验 + 启动前切换 NoMount 规则，开机后无残留挂载；开机失败或系统更新自动停用。
   - 不新建 `/system_ext/lib64/dolbyaidl`、`/vendor/etc/dolby`、`/system_ext/priv-app/LunarisDolby` 等目录，避免上级目录链接数异常。
   - 崩溃自动存档（`crash.sh`、`codeclog.sh`）。
5. **杜比 App 修复与实时音频信息通知**（`app/src/`、`app/helper/audioinfo.c`）
   - 修复切场景与“按设备记忆音效”把未修改项覆盖为“关”、破坏场景出厂调音的问题。
   - 新增“通知显示音频信息”（蓝牙编码、解码器、声道、位深、采样率、空间音频/杜比状态）。
6. **头部追踪 3D 可视化页**（`app/src/org/lunaris/dolby/headtrack/`、`app/src/org/lunaris/dolby/info/SpatialBridge.java`）
   - 系统空间音频头部追踪开着时，底栏自动出现第 4 页「追踪」（高级页可设为始终显示）：3D 人头 + 双层斐波那契球面点阵 + 按当前声道格式摆放的声道胶囊，转头时对应方向的点阵实时高亮。
   - Root 原生桥（由 `audioinfo` 按需拉起）注册系统 `HeadToSoundStage` 姿态回调，60Hz 直读真实姿态；「归中校准」同步调用系统 `recenterHeadTracker()`。
   - 「同步驱动耳机听感」：手动拖拽、自动演示或点击声道胶囊锁定方位时，通过 `setSpatializerGlobalTransform` 实时转动耳机里的真实声场；离开页面、退后台或进程退出时自动清零复原。

完整技术演进与真机测试记录见 [CHANGELOG.md](CHANGELOG.md)。

---

## 目录结构

| 目录 / 文件 | 说明 |
|---|---|
| `patch/` | ARM64 独立 C/汇编补丁（`hook.c`、`hook_dms.c`、`hook_ac4.c`、`nuplayer.S`）、链接脚本、ELF 补丁器（`patch_libs.py`）、AArch64 指令级解释器（`a64sim.py`）及单测（`run_hook_*.py`、`test_hook*.c`） |
| `module/` | KernelSU / NoMount 模块脚本、开机保护、空间音频监控、日志存档与 `config.conf` |
| `app/` | 杜比 App 增量 Java 修复源码（`app/src`、`app/stubs`）与原生状态查询小程序（`app/helper/audioinfo.c`） |
| `tests/` | 完整模拟刷机/开机测试（`simulate.sh`）、Java 单测（`run_java.py`）、`audioinfo` 单测（`test_audioinfo.py`）、真机解码探测工具（`probe/`、`ac4core/`） |
| `build.py` / `build_app.py` | 模块与 App 增量打包脚本 |
| `.github/workflows/` | GitHub Actions 持续集成（`ci.yml`）与自动发布（`release.yml`） |

---

## 本地构建与测试

### 1. 仅编译与测试开源部分（无需闭源二进制）

```bash
# 编译 ARM64 补丁代码（需 Android NDK 29，可设置 NDK_BIN 或 ANDROID_NDK_HOME）
bash patch/build_hook.sh

# 运行 C 宿主单测与 audioinfo 单测
gcc -O2 -o /tmp/test_hook patch/test_hook.c && /tmp/test_hook
gcc -O2 -o /tmp/test_hook_dms patch/test_hook_dms.c && /tmp/test_hook_dms
python3 tests/test_audioinfo.py app/helper/audioinfo.c

# 运行 Java 单测（需 JDK 21、Android SDK、kotlin-stdlib）
python3 tests/run_java.py
```

### 2. 生成完整可刷入的 KernelSU 模块包

需自行准备以下外部文件并放在对应位置（`build.py` 会严格校验 SHA-256）：

| 路径 | 说明 | SHA-256 |
|---|---|---|
| `一加13官方c17103杜比全景+解码器_KSU_1.zip` | 科比原模块安装包（[Releases 下载](https://github.com/Andrea-lyz/dolby-pjz110-fix/releases/download/upstream-base/op13_c17103_dolby_ksu_orig.zip)） | `6a3af66bb7e6a013d1feb50f9495186587e403e641ee98c4b7daa06c6b6eb86d` |
| `stock/liboplusmediaplayerservice.so` | PJZ110 原系统 `/system_ext/lib64` 库（仅校验，不进包） | `a5ecaec1d3215f08ed62989806ba81c3562b504f6b359fb8d82ee31a0f67ac1c` |
| `stock/libmediaplayerservice.so` | PJZ110 原系统 `/system/lib64` 库（仅校验，不进包） | `d451f3702175cbc4ca218b00e54042cedbacaf7860437900fbc2ca7659d3bcc0` |

```bash
# 下载科比原模块底包到仓库根目录
curl -fL -o "一加13官方c17103杜比全景+解码器_KSU_1.zip" \
  https://github.com/Andrea-lyz/dolby-pjz110-fix/releases/download/upstream-base/op13_c17103_dolby_ksu_orig.zip

python3 build_app.py          # 生成 app/out/（首次会生成本地签名或使用 KEYSTORE_PATH）
python3 build.py              # 生成 dist/dolby_pjz110_fix-1.2.0.zip
python3 patch/run_hook_ac4.py # AC-4 补丁逐条指令仿真（1524 项，100% 指令覆盖）
bash tests/simulate.sh        # 全套模拟刷机与开机保护测试（183 项）
```

---

## 使用 GitHub Actions 自动发布 Release

推送 `v*` 标签（如 `git tag v1.2.0 && git push origin v1.2.0`）或在 Actions 页面手动触发 **Release** 即可自动创建 GitHub Release 并附带 `CHANGELOG.md` 对应章节和 `SHA256SUMS.txt`：

- **默认模式（不配 Secrets）**：自动验证全部开源补丁与单测，并发布 `dolby-pjz110-fix-patches-<tag>.tar.gz`；完整模块包可手动附到 Release 页面。
- **全自动打包模式（可选 Secrets）**：在仓库 `Settings → Secrets and variables → Actions` 配置私有底包访问凭证与签名后，Actions 会在构建环境里自动拉取、校验、跑完 1,524 + 183 项测试并发布完整 `dolby_pjz110_fix-<version>.zip`：
  - **推荐（私有资产仓库）**：
    - `ASSETS_TOKEN`：仅对私有资产仓（默认 `<owner>/<repo>-assets`、标签 `base-v1`）有 `Contents: Read-only` 权限的 Fine-grained PAT
    - `APK_KEYSTORE_B64`：`base64` 编码的 PKCS12 签名密钥库（可选配 `APK_KEYSTORE_PASS` / `APK_KEY_ALIAS`）
    - `ASSETS_REPO` / `ASSETS_TAG`（可选）：覆盖默认私有资产仓库名和 Release 标签
  - **备选（外部直链）**：也可改为提供 `ORIG_ZIP_URL`、`STOCK_PLAYER_URL`、`STOCK_NUPLAYER_URL`（及可选 `ASSETS_AUTH_HEADER` / `PATCHED_APK_URL`）

---

## 移植适配其他机型与系统版本

本工程把所有依赖特定机型/ROM 的校验值和偏移量集中在少数几个位置，移植难度按改动范围分为三档：

### 场景一：同一机型系统 OTA 小更新（PJZ110 / ColorOS 17）

若仅升级了系统小版本（指纹变化，杜比库本身不变）：

1. **检查 3 个原厂配置文件是否变动**：
   - `/system_ext/etc/vintf/manifest.xml`
   - `/vendor/etc/vintf/manifest/android.hardware.drm-service.clearkey.xml`
   - `/odm/etc/audio_effects_config.xml`
   - 若 SHA-256 变化，需基于新系统原文件重新合入杜比声明，并更新 `build.py` 的 `STOCK` 校验表。
2. **检查两个系统播放器库是否变动**：
   - 从新系统提取 `/system_ext/lib64/liboplusmediaplayerservice.so` 与 `/system/lib64/libmediaplayerservice.so` 放入 `stock/`。
   - 若 SHA-256 变化，用 `llvm-objdump` 重新定位 `build.py` 中的 `PLAYER_FIX`（2 处 `cbz` 跳转）以及 `NUPLAYER_AT`（同步 `patch/nuplayer.ld`）和 `NUPLAYER_CALL`（`ldrb w8, [x27, #0x241]`），更新 `PLAYER_SHA` / `NUPLAYER_SHA`。
   - 注：若暂未适配这两个库，模块安装与开机时会自动跳过系统播放器补丁，不影响杜比音效与 AC-4 7.1.4 解码。
3. **重编并重刷**：运行 `python3 build.py` 与 `bash tests/simulate.sh` 验证通过后重刷即可（`early.sh` 依赖 `customize.sh` 写入的 `WANT_FINGERPRINT`）。

### 场景二：移植到其他一加 / ColorOS 机型（复用同一套杜比库）

在场景一基础上，还需核对以下位置：

1. **机型与安卓版本白名单**：
   - `module/customize.sh`：修改 `ro.product.model`（当前 `PJZ110`）与 `ro.build.version.sdk`（当前 `37`）；`module/early/early.sh` 会自动读取安装时写入的 `build.conf`，无需硬编码。
   - `module/common.sh`：如目标系统使用不同的元模块或 `NoMount` 版本，按需调整 `NM_DIR` / `NM_MIN` 与 `BASE_DESC`。
2. **目录冲突与配置路径**：
   - 核对目标机型 `/system_ext/lib64/` 下是否存在与本模块同名的杜比/Codec2 库（`customize.sh` 检测到同名文件会拒绝安装）。
   - 核对 `/odm/etc/dolby/dax-default.xml` 是否存在，否则需调整 `build.py` 中 `TEXT_FIX` 的配置路径。
3. **空间音频与音频状态日志格式**：
   - `module/spat.sh` 通过监听 `audioserver` 的 Spatializer 日志维护 `debug.mio.dolby.spat`（`0/1/2/3`）；若目标系统的 Spatializer 日志格式不同，需同步调整 `spat.sh` 的匹配规则。
   - `app/helper/audioinfo.c` 与 `app/src/org/lunaris/dolby/info/` 解析 `dumpsys media.audio_flinger` / 蓝牙状态，不同 Android 大版本下如格式变动可跑 `python3 tests/test_audioinfo.py` 与 `python3 tests/run_java.py` 回归测试。

### 场景三：将 AC-4 7.1.4 / 音效补丁移植到其他版本的杜比闭源库

如果目标机型/ROM 使用**不同版本**的 `libcodec2_soft_ac4dec_dolby.so`、`libswdapaidl.so` 或 `libdmshal_dolby.so`，请按以下清单重新定位：

1. **先验证核心是否支持对象输出**：
   - 使用 `tests/ac4core/` 直接在目标机 `/data/local/tmp` 调用目标 `libcodec2_soft_ac4dec_dolby.so`，测试 `max=0x2fff, endp=0x2f00, q8=0` 是否能正常解出多路对象与每帧 OAMD（2360 字节左右）。
   - **关键约束**：杜比 AC-4 解码核心受自校验/签名保护，**切勿修改核心代码段或 `.rodata`**，所有补丁必须只落在非核心包装层（`ac4dec_wrapper_*`、`Ac4DecClient`、`C2SoftAc4Dec`）及 `.text` 末尾空闲区。
2. **重定位 `libcodec2_soft_ac4dec_dolby.so`（`patch/hook_ac4.*` & `build.py`）**：
   - 确认 `.text` 末尾有足够空闲字节（当前 `hook_ac4.bin` 占 6,132 字节），同步修改 `patch/hook_ac4.ld` 起始地址与 `build.py` 的 `AC4_HOOK_AT`。
   - 更新 `patch/hook_ac4.ld` 中的 10 个外部符号地址（`sys_prop_get`、`log_print`、`orig_query_mem`、`orig_decode`、`orig_get_oamd`、`orig_processac4output`、`client_open`、`client_close`、`memcpy`、`memset`）。
   - 更新 `build.py` 的 `AC4_MC`（8 处入口表跳转）、`AC4_ROOM`（64 KB 输出缓冲余量放大到 53,521 字节）、`AC4_CLIENT_FIX`（声道指针表扩容到 128 字节及 `processac4output` 栈帧偏移）以及 `AC4DEC_FIX`（如目标库也存在与 E-AC-3 同名符号冲突）。
   - 核对 `patch/hook_ac4.c` 顶部的结构体偏移宏（`C2_EXT`、`C2_CLIENT`、`C2_EXEC`、`EXEC_WRAP`、`BASE_FRAMER`、`BASE_ENDP`、`BASE_CH`、`EXT_CH`、`EXT_OUTCFG`、`EXT_STATE`、`CL_CHANGED`/`CL_SKIP`/`CL_FADE`）。
3. **重定位 `libswdapaidl.so` / `libdmshal_dolby.so`**：
   - 同步更新 `patch/hook.ld`、`patch/hook_dms.ld` 与 `patch/patch_libs.py` 中的代码段空白位置、虚表槽位和原函数地址。
4. **移植后必跑验证**：
   - `bash patch/build_hook.sh`：确认每个 `.elf` 满足 `R_AARCH64 == 0`、无 `.data`/`.bss`/`.got`、体积未越界。
   - `python3 patch/run_hook_ac4.py`：在电脑上逐条仿真执行新库的补丁机器码，确保 `失败 0` 且 `没跑到的 []`。
   - `bash tests/simulate.sh`：验证完整打包、校验表与开机保护逻辑。
   - 真机播放全景声 AC-4 后，检查 `dumpsys media.audio_flinger` 中 `SPATIALIZER` 线程的声道掩码为 `0002D63F`（7.1.4 12 声道）且 `Underruns = 0`，并在模块“操作”日志中确认服务稳定。

---

## 致谢

- 科比：原「一加13官方c17103杜比全景+解码器」KSU 模块
- [hardware_dolby_OP13](https://github.com/Andrea-lyz/hardware_dolby_OP13) / LunarisDolby 上游参考

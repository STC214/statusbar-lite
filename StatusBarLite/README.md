# 状态栏 Lite 0.1.2

独立 LSPosed 模块，包名 `local.statusbar.lite`。仅启用 `com.android.systemui` 作用域，不需要给模块应用授予 root，也不写系统设置。默认关闭所有功能。初版仅对 HyperOS 4 / Android 17 / SystemUI `202602260` 启用 Hook；开发设备是 `OS4.0.7.0.XPICNXM`、SystemUI `17.03.260226.r`。

## 三个上游的取舍

| 项目 | 对照结论 | 本模块 |
| --- | --- | --- |
| [米客 v26.10.31](https://github.com/MonwF/customiuizer/blob/v26.10.31/app/src/main/java/name/monwf/customiuizer/mods/SystemUI.java#L791-L932) | 包含整条双排的原生视图重排，区别于双卡信号；另含一套跨包资源高度替换 | 借鉴上下排布局，保留原有的时钟、右侧系统图标容器和通知视图；高度处理限于 SystemUI 窗口。 |
| [HyperChanger v1.2.3](https://github.com/ColdP/HyperChanger/blob/v1.2.3/app/src/main/java/btm/m/os4/systemuihook/StatusBarSecondsHook.kt) | 双排信号不是全栏双排；图标可移到左侧时钟后；原生时钟更新后可补秒 | 参考显秒思路，不取它的左移逻辑；只管理主屏状态栏时钟。 |
| [HyperExtend v0.2.2](https://github.com/YGHFv/Hyper-Extend/blob/v0.2.2/app/src/main/java/io/github/YGHFv/HyperExtend/hook/feature/statusbar/IconBlockListHooks.kt) | 通过原生图标组与实例名单放行特定槽位；先前已由用户验证右上角 VPN 生效 | 只过滤主屏图标组的拦截名单，保留图标真实状态，不接管控制中心与锁屏的 `IconManager`。 |

按功能重新实现，而非打包任何上游 APK 或引入它们的其他功能。模块源代码采用 AGPL-3.0-or-later；libxposed API / Service / Interface 依赖采用 Apache-2.0。相关许可证见 `LICENSE-AGPL.txt` 和 `LICENSE-LIBXPOSED.txt`。

## 测试顺序

1. 安装 `out/StatusBarLite-0.1.2.apk`，在支持 libxposed API 102 的 LSPosed / Vector 中启用模块，并勾选「系统界面」。
2. 保留已有 HyperExtend 安装及配置。测试本模块的图标功能时，先**关闭 HyperExtend 的「状态栏图标」功能**，避免两套名单规则混在一起。状态栏系统 UI 测试时也不要同时开启其他模块的同类功能。
3. 先只勾 VPN，保存并重启系统界面。保持桌面收起状态，断开 VPN 应消失，重连后应在右上角显示。过去真机曾出现重启 SystemUI 后槽位为空的现象；此候选不伪造或补建槽位，先用重连复测。
4. 再开启双排（初始 38 dp），保存并重启系统界面。竖屏首排保留时钟与系统图标，第二排为应用通知；横屏应回原生单排。另外检查抬手下拉、锁屏和返回桌面。
5. 最后启用时钟显秒，确认秒每秒更新、屏幕关闭后停止；再复查 VPN 连断与位置。

本版不是右侧数量解限器，不绘制虚假的连接图标，不提供第二排任意系统图标位置编辑。双排只主动重排主屏竖屏布局。真机未验收前，保留 HyperExtend 作为已知可用方案。

## 本地验证和回滚

成品统一放在仓库根目录的 `dist/`：构建生成 APK，`record.py` 同时生成源码包、补丁和验证记录。若从独立工作树发布到主工作区，请给构建或打包命令加 `--dist-dir <主工作区的 dist 路径>`。本地签名密钥仍放在本模块的 `out/`。

```powershell
python StatusBarLite/build.py --sdk F:/Android/Sdk
python StatusBarLite/probe_host.py a5e09092
pwsh -NoProfile -File StatusBarLite/rollback.ps1 -Serial a5e09092
```

`build.py` 用 JDK 17+、Build Tools 37.0.0、平台 `android-37.0` 和校验哈希后的三项 AAR 构建；每次运行纯 JVM 策略测试，并检查 APK 对齐、签名与 Xposed 元数据。`probe_host.py` 经 ADB 只读拉取 SystemUI APK 到本机临时目录，不安装或重启。

回滚：模块内「恢复原生」，或在 LSPosed 停用模块，随后重启系统界面。卸载可显式运行 `rollback.ps1 -Serial <设备序列号> -RemoveModule` 并确认；脚本默认只查询，不会卸载或重启。`out/local-test.p12` 是本地测试签名材料，不随源码包分发；保留原文件才能覆盖安装后续本机构建。

<div align="center">

<img src="https://cdn.jsdelivr.net/gh/Superse666/datagrip-ime-switcher@main/docs/assets/logo.webp" alt="IME Auto Switcher logo" width="116" height="116" />

<h1>IME Auto Switcher</h1>

<p><strong>DataGrip / JetBrains SQL 编辑器中英文输入法自动切换插件</strong></p>
<p><sub>Kotlin · IntelliJ Platform 262+ · JDK 25 Panama FFI · Edge-Triggered SQL Lexer</sub></p>

[![Build Plugin](https://img.shields.io/github/actions/workflow/status/Superse666/datagrip-ime-switcher/build.yml?style=flat-square&label=Build%20Plugin)](https://github.com/Superse666/datagrip-ime-switcher/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/Superse666/datagrip-ime-switcher?style=flat-square&color=0F766E&label=Release)](https://github.com/Superse666/datagrip-ime-switcher/releases/latest)
![Platform](https://img.shields.io/badge/DataGrip-2026.2%2B-111315?style=flat-square)
![OS](https://img.shields.io/badge/OS-Windows%2010%2F11-0EA5E9?style=flat-square)
[![License](https://img.shields.io/github/license/Superse666/datagrip-ime-switcher?style=flat-square&color=4A5058)](LICENSE)

<p>
  <a href="#工作效果示意">工作示意</a> ·
  <a href="#功能特性">功能特性</a> ·
  <a href="#安装">安装指南</a> ·
  <a href="#实现原理">实现原理</a> ·
  <a href="#english">English</a>
</p>

</div>

---

一个运行在 DataGrip（及其他 JetBrains IDE）上的输入法自动切换插件：写 SQL 时，光标进入字符串或注释自动切中文，移出自动切英文；停留在区域内或外部期间始终尊重手动切换。

> An IME auto-switching plugin for DataGrip / JetBrains IDEs. Moving the caret into a string literal or comment switches to Chinese (Microsoft Pinyin); leaving switches back to English while always respecting manual overrides. Windows only. [English](#english)

## 工作效果示意

<div align="center">
  <img src="https://cdn.jsdelivr.net/gh/Superse666/datagrip-ime-switcher@main/docs/assets/sql-demo.svg" alt="DataGrip SQL 词法状态机与输入法切换示意" width="94%">
</div>

## 功能特性

- **进入中文区自动切中文**：光标移入 `'...'` 单引号字符串、`--` 行注释、`/* */` 块注释内部时，自动切到微软拼音中文模式；可在设置中按需开启双引号字符串 `"..."` 与 MySQL `#` 行注释
- **严格边沿触发切英文**：仅在跨越「中文区 → 区外」边界时（带 120ms 防抖动复核）切回英文；区内或区外停留期间，手动按 `Shift` / `Ctrl+Space` 切换不会被插件覆盖
- **精准 SQL 词法状态机**：原生兼容标准 SQL 双写引号转义（`''`）、MySQL/ClickHouse 反斜杠转义（`\'` / `\\`）、跨行字符串，彻底免疫 `'/*'` 与 `-- /*` 造成的后续块注释误判，同时避免将 PostgreSQL `#>`/`#>>`/`#-` 与 Oracle `COL#` 误判为 `#` 注释
- **不改变 Windows 键盘布局**：全程保持「微软拼音」布局，仅切换其中/英模式；不阻塞 UI 主线程（后台有界工作线程异步执行按键模拟并合并最新意图）
- **打字不被打断**：拼音组词期间（`GCS_COMPSTR` 未上屏）静默不动作，内置拼音分音标（`xue's`）防误判守卫；自动忽略 `Ctrl+F` 搜索框等单行输入组件，默认仅在 SQL 文件与数据库控制台生效
- **可点击状态栏指示器**：右下角实时显示当前输入法状态（`中` / `英`，暂停时显示 `⏸中` / `⏸英`）；**左键点击**立即中英互切，**`Shift + 左键`**快速暂停/恢复自动切换
- **手动快捷键与切换键策略**：`Alt+Shift+I` 随时互切（可在 Keymap 中自定义）；支持「自动校准 / 强制 Ctrl+Space / 强制 Shift」三种切换键策略
- **设置页**：`Settings → Other Settings → IME Auto Switcher`，支持各语法区域开关、仅 SQL 生效开关、诊断日志开关及一键无阻塞测试按钮

## 环境要求

| 项目 | 要求 |
|------|------|
| 操作系统 | Windows 10 / 11 |
| IDE | DataGrip 2026.2+（`since-build=262`，兼容同平台 JetBrains IDE 后续小版本与升级） |
| 输入法 | 微软拼音（键盘布局保持在此输入法上） |
| 切换键 | 微软拼音的“中英文切换键”为 **Ctrl+Space** 或 **Shift**（支持自动校准或手动指定） |

- “英文状态” = 微软拼音内部的英文模式（或通过 `Ctrl+Space` 关闭输入法的英文直输），Windows 键盘布局始终不切换。
- 目前仅支持 Windows（非 Windows 平台安全降级为空操作）。欢迎 macOS / Linux 平台 PR。

## 安装

### 方式一：下载 Release

到 [Releases](../../releases) 页面下载最新的 `datagrip-ime-switcher-<version>.zip`（无需解压），然后：

1. 打开 IDE，`Ctrl+Alt+S` → **Plugins**
2. 右上角齿轮 ⚙ → **Install Plugin from Disk...**
3. 选中下载的 `.zip` 安装即可（支持动态加载）

### 方式二：自己构建

```bash
./gradlew test buildPlugin
# 产物: build/distributions/datagrip-ime-switcher-<version>.zip
```

构建依赖 JDK 25。本机装有 DataGrip 2026.2 时，在 `~/.gradle/gradle.properties` 中添加：
`idePath=D:/你的路径/DataGrip 2026.2.2`
即可直接基于本地 IDE 实例编译与测试（省去远程平台下载）；不配置则自动拉取 Maven 仓库中的 IntelliJ Platform 262 构建，产物同样兼容 DataGrip。

## 使用说明

| 交互 / 场景 | 行为 |
|------|------|
| 光标进入 `'...'` / `--` 注释 / `/* */` 注释 | 立即切中文（微软拼音“中”模式），直接输入汉字 |
| 在区域内停留或连续打字 | 插件不干预，手动 `Shift` / `Ctrl+Space` 随时自由切 |
| 光标移出中文区 | 延迟 120ms 复核后自动切回英文 |
| 点击状态栏 `中` / `英` | **左键**：立即中英互切；**`Shift + 左键`**：暂停 / 恢复自动切换 |

## 变更日志

- **v1.2.0**
  - 修复状态栏组件点击无效问题：新增左键点击中英互切、`Shift+左键` 暂停/恢复自动切换
  - 将 Win32 模拟按键移至后台有界单线程工作池并合并连续意图，彻底消除卡死 UI 主线程风险
  - 重写 `SqlZoneAnalyzer` 为有界前向词法状态机：支持反斜杠转义（`\'`、`\\`）、可选双引号字符串与 MySQL `#` 注释，修复字符串或行注释含 `/*` 导致全文件误判块注释的缺陷
  - 改为严格边沿触发，默认过滤非 SQL 文件与单行搜索框，增加可切换键策略与动态卸载支持
  - 新增 JUnit 单元测试、`pluginIcon.svg` 图标，移除 `untilBuild` 上限限制并配置 GitHub Tag 自动发布 Release

## 实现原理

- **词法区域分析**：直接在同步 `Document.charsSequence` 上运行有界前向词法状态机（`SqlZoneAnalyzer`，单次扫描上限 200,000 字符），不依赖异步语法高亮 Token，敲下开引号同帧即判定。
- **输入法通信**：基于 JDK 25 Panama FFI 调用 `user32.dll` / `imm32.dll`（`WinIme.kt`），零第三方原生依赖；通过 IMM32/WM_IME_CONTROL 真实回读状态，在后台线程模拟用户切换键实现 Win11 TSF 输入法模式控制。
- **防打扰与生命周期**：拼音组词中、多光标编辑、单行输入框以及非 SQL 文件默认跳过；全局监听绑定应用级 `Disposable` 服务（`ImeSwitchService`），支持动态卸载释放资源。

## 许可证

[MIT](LICENSE)

## English

**IME Auto Switcher** is a Windows plugin for DataGrip and IntelliJ-based IDEs (`since-build=262`) that automatically switches Microsoft Pinyin between Chinese and English while editing SQL: entering `'...'` string literals, `--` / `#` line comments, or `/* */` block comments switches to Chinese; leaving switches back to English. Switching is strictly edge-triggered and non-blocking via JDK 25 Panama FFI on a dedicated background worker, leaving your Windows keyboard layout untouched and respecting manual overrides at all times.

Highlights in **v1.2.0**: clickable status-bar indicator (Left-click toggles IME; `Shift+Click` pauses/resumes), non-blocking Win32 worker with intent coalescing, stateful SQL lexer handling backslash escapes (`\'`, `\\`) and immune to false `'/*'` block comments, SQL-only file filter, toggle-key mode selector (`Auto` / `Ctrl+Space` / `Shift`), JUnit test suite, and automated GitHub Releases.

License: [MIT](LICENSE)

# IME Auto Switcher (datagrip-ime-switcher)

[![Build Plugin](https://github.com/Superse666/datagrip-ime-switcher/actions/workflows/build.yml/badge.svg)](https://github.com/Superse666/datagrip-ime-switcher/actions/workflows/build.yml)

一个运行在 DataGrip(及其他 JetBrains IDE)上的输入法自动切换插件:写 SQL 时,光标进入字符串或注释自动切中文,移出自动切英文;区域内停留期间完全尊重手动切换。

> An IME auto-switching plugin for DataGrip / JetBrains IDEs. Cursor inside a string literal or comment → Chinese IME; cursor outside → English (US keyboard). Manual switching is always respected. Windows only. [English](#english)

## 功能特性

- **进入中文区自动切中文**:光标移入 `'...'` 字符串、`--` 行注释、`/* */` 块注释内部时,自动切到微软拼音
- **移出自动切英文**:光标移出上述区域时,自动切到美式键盘(英文),接着写的 SQL 关键字不会蹦出汉字
- **边沿触发,尊重手动切换**:只在进出区域的"瞬间"动作一次;停留在区域内期间,你随时手动切中/英,插件不再干预
- **状态栏指示器**:右下角实时显示当前输入法状态(中 / EN)
- **手动切换快捷键**:`Alt+Shift+I` 随时中英互切(可在 Keymap 中自定义)
- **设置页**:Settings → Other Settings → IME Auto Switcher,可独立开关各类区域

## 环境要求

| 项目 | 要求 |
|------|------|
| 操作系统 | Windows 10 / 11 |
| IDE | DataGrip 2026.2(262.\*),理论上兼容同版本的其他 JetBrains IDE |
| 输入法 | 微软拼音 + 英语(美式)键盘 |

- "英文状态"定义为**美式键盘**(而非微软拼音的内部英文模式),因此状态显示准确、彻底避免打字蹦字。
- 目前仅支持 Windows。macOS / Linux 支持欢迎 PR(需要替换 `WinIme.kt` 为对应平台实现)。

## 安装

### 方式一:下载 Release

到 [Releases](../../releases) 页面下载最新的 `datagrip-ime-switcher-x.x.x.zip`(不要解压),然后:

1. 打开 IDE,`Ctrl+Alt+S` → **Plugins**
2. 右上角齿轮 ⚙ → **Install Plugin from Disk...**
3. 选中下载的 zip,重启 IDE

### 方式二:自己构建

```bash
./gradlew buildPlugin
# 产物: build/distributions/datagrip-ime-switcher-<version>.zip
```

构建依赖 JDK 25。本机装有 DataGrip 2026.2 时,在 `~/.gradle/gradle.properties` 里加一行
`idePath=D:/你的路径/DataGrip 2026.2.2` 可以直接用本地实例编译(省去远程下载);
不加则自动回退为下载远程 IntelliJ IDEA Community 2026.2 作为编译平台,产物同样兼容 DataGrip。

## 使用说明

| 场景 | 行为 |
|------|------|
| 光标进入 `'...'` / `--` 注释 / `/* */` 注释 | 自动切中文,直接打汉字 |
| 在这些区域内停留、打字 | 插件不干预,手动 Ctrl+空格 / Alt+Shift+I 随便切 |
| 光标移出区域 | 自动切回英文(美式键盘) |

状态栏右下角的 **中 / EN** 指示器每秒刷新,点击即可切换。

## 实现原理

- **区域判断**:基于编辑器语法高亮 token(`SqlZoneAnalyzer`),不依赖具体 SQL 方言 PSI,任何语言文件里都生效
- **输入法切换**:JDK 25 内置 FFI(Panama)直接调用 `user32.dll` / `imm32.dll`(`WinIme.kt`),零第三方依赖——不引入 JNA,避开了插件类加载器下 JNA 本地库加载失败的经典坑
- **状态查询**:`GetKeyboardLayout` 判断当前键盘布局;对微软拼音再用 `WM_IME_CONTROL / IMC_GETCONVERSIONMODE` 查询内部中/英模式
- **切换时机**:光标事件边沿触发,只在跨越"中文区"边界时动作,避免抢占用户手动选择
- **安全降级**:FFI 初始化失败时所有操作静默变为空操作,不刷错误日志

## 已知限制

- 英文状态下 Ctrl+空格 切不回中文(英文=独立的美式键盘布局),请用 `Alt+Shift+I` 或 `Win+空格`
- 插件只在光标进出区域时动作,不会在"打字过程中"纠正输入法
- 兼容范围锁定 `since-build=262`,IDE 大版本升级后需调整 `build.gradle.kts` 重新构建

## 许可证

[MIT](LICENSE)

## English

**IME Auto Switcher** is a plugin for DataGrip (and other JetBrains IDEs on build 262.\*) that automatically switches the Windows input method while you type SQL: the cursor entering a string literal (`'...'`), line comment (`--`) or block comment (`/* */`) switches to Chinese (Microsoft Pinyin); leaving those zones switches to English (US keyboard). Switching is edge-triggered — inside a zone your manual IME choice is never overridden. A status-bar widget shows the current state, and `Alt+Shift+I` toggles manually anytime.

Requirements: Windows 10/11, Microsoft Pinyin + US keyboard. Built with JDK 25 Panama FFI (no JNA, no native dependencies). See the Chinese sections above for details; PRs for macOS/Linux support are welcome.

License: [MIT](LICENSE)

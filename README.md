# IME Auto Switcher (datagrip-ime-switcher)

[![Build Plugin](https://github.com/Superse666/datagrip-ime-switcher/actions/workflows/build.yml/badge.svg)](https://github.com/Superse666/datagrip-ime-switcher/actions/workflows/build.yml)

一个运行在 DataGrip(及其他 JetBrains IDE)上的输入法自动切换插件:写 SQL 时,光标进入字符串或注释自动切中文,移出自动切英文;区域内停留期间完全尊重手动切换。

> An IME auto-switching plugin for DataGrip / JetBrains IDEs. Cursor inside a string literal or comment → Chinese IME; cursor outside → English (US keyboard). Manual switching is always respected. Windows only. [English](#english)

## 功能特性

- **进入中文区自动切中文**:光标移入 `'...'` 字符串、`--` 行注释、`/* */` 块注释内部时,自动切到微软拼音的中文模式
- **移出自动切英文**:光标移出上述区域时,自动切回英文
- **不改变 Windows 键盘布局**:全程保持「微软拼音」布局,只切换其内部的中/英模式
- **区域内自由切换**:停留在区域内期间,你手动按 Shift / Ctrl+Space 切换,插件不干预
- **打字不被打断**:拼音组词期间(候选词未上屏)插件自动静默,分音标(`xue's`)不会污染判断
- **状态栏指示器**:右下角实时显示当前输入法状态(中 / 英)
- **手动切换快捷键**:`Alt+Shift+I` 随时中英互切(可在 Keymap 中自定义)
- **切换键自动校准**:自动探测本机有效的中英切换键(优先 Ctrl+Space,其次 Shift)
- **设置页**:Settings → Other Settings → IME Auto Switcher,可独立开关各类区域

## 环境要求

| 项目 | 要求 |
|------|------|
| 操作系统 | Windows 10 / 11 |
| IDE | DataGrip 2026.2(262.\*),理论上兼容同版本的其他 JetBrains IDE |
| 输入法 | 微软拼音(键盘布局保持在此输入法上)+ 英语(美式)键盘 |
| 切换键 | 微软拼音的"中英文切换键"为 **Ctrl+Space** 或 **Shift**(插件自动校准) |

- "英文状态" = 微软拼音内部的英文模式(或通过 Ctrl+Space 关闭输入法的英文直输),键盘布局始终不切换。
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
| 光标进入 `'...'` / `--` 注释 / `/* */` 注释 | 自动切中文(微软拼音"中"模式),直接打汉字 |
| 在这些区域内停留、打字 | 插件不干预,手动 Shift / Ctrl+Space 随便切 |
| 光标移出区域 | 自动切回英文 |

状态栏右下角的 **中 / 英** 指示器实时刷新,点击即可切换。

## 实现原理

- **区域判断**:直接读取编辑器文本文档做引号配对与注释扫描(`SqlZoneAnalyzer`),不依赖异步的语法高亮,光标进入区域的同一事件内即可判定;内置拼音分音标守卫(`xue's` 类组合串不会被误判为 SQL 引号)
- **输入法切换**:JDK 25 内置 FFI(Panama)调用 `user32.dll` / `imm32.dll`(`WinIme.kt`),零第三方依赖
- **切换机制**:Win11 的微软拼音为 TSF 输入法,旧式写入接口(IMM32 写入 / WM_IME_CONTROL 写入)对其无效,因此切换通过**模拟用户自己的中英切换键**(keybd_event,与手按物理等价)实现;切换键自动校准(Ctrl+Space → Shift),并以真实读取结果验证
- **防打扰**:拼音组词期间(IMM32 GCS_COMPSTR 检测)暂停一切切换;切英文前延迟复核,避免打字过程中的光标抖动误判;多光标编辑时暂停
- **安全降级**:FFI 初始化失败时所有操作静默变为空操作,不刷错误日志

## 已知限制

- 需要将键盘布局保持在「微软拼音」上;若切到其他布局(如美式键盘),插件不会动作
- 插件模拟的切换键与微软拼音设置中的"中英文切换键"需一致(默认自动校准覆盖 Shift 与 Ctrl+Space 两种配置)
- 兼容范围锁定 `since-build=262`,IDE 大版本升级后需调整 `build.gradle.kts` 重新构建

## 许可证

[MIT](LICENSE)

## English

**IME Auto Switcher** is a plugin for DataGrip (and other JetBrains IDEs on build 262.\*) that automatically switches the Windows input method while you type SQL: the cursor entering a string literal (`'...'`), line comment (`--`) or block comment (`/* */`) switches to Chinese (Microsoft Pinyin); leaving those zones switches to English (US keyboard). Switching is edge-triggered — inside a zone your manual IME choice is never overridden. A status-bar widget shows the current state, and `Alt+Shift+I` toggles manually anytime.

Requirements: Windows 10/11, Microsoft Pinyin + US keyboard. Built with JDK 25 Panama FFI (no JNA, no native dependencies). See the Chinese sections above for details; PRs for macOS/Linux support are welcome.

License: [MIT](LICENSE)

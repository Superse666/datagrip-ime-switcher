package com.zcode.imeswitcher

import com.intellij.openapi.diagnostic.Logger
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle

enum class ImeState { CHINESE, ENGLISH, UNKNOWN }

/**
 * 微软拼音"中/英"模式控制(最终架构)。
 *
 * 十轮实测得出的机制结论:
 * 1. **从不切换 Windows 键盘布局**;
 * 2. WM_IME_CONTROL/ImmSetConversionStatus 的**写入**在 Win11 微软拼音(TSF)上无效;
 * 3. WM_IME_CONTROL 的**读取是真实的**(能跟随用户手动切换与打字状态);
 * 4. **唯一可靠的切换方式 = 模拟用户自己的中英切换键**。不同机器可能配置为
 *    Shift 或 Ctrl+Space,插件自动校准:先试 Shift,无效再试 Ctrl+Space,
 *    记住本机有效的那个(内存中,每次启动重新校准);
 * 5. 拼音组合期间(GCS_COMPSTR 有内容)禁止一切动作,避免打断输入;
 * 6. 用户按着修饰键(选区/快捷键)时不插入模拟按键。
 */
object WinIme {

    private val LOG = Logger.getInstance("IME-SWITCHER")

    private const val WM_IME_CONTROL = 0x283
    private const val IMC_GETCONVERSIONMODE = 0x1
    private const val IME_CMODE_NATIVE = 0x1
    private const val SMTO_ABORTIFHUNG = 0x2
    private const val READ_TIMEOUT_MS = 200

    private const val VK_SHIFT = 0x10
    private const val VK_CONTROL = 0x11
    private const val VK_MENU = 0x12
    private const val VK_SPACE = 0x20
    private const val KEYEVENTF_KEYUP = 0x2

    private const val LANG_ZH_CN = 0x0804L

    private const val TOGGLE_ROUNDS = 2

    /** 自动校准出的本机有效切换键;"SHIFT" | "CTRL_SPACE",null=未校准 */
    @Volatile
    private var workingToggleKey: String? = null

    private class Natives {
        private val linker = Linker.nativeLinker()

        private fun lookupLib(lib: String): SymbolLookup =
            SymbolLookup.libraryLookup(lib, Arena.global())

        private fun bind(lib: String, name: String, desc: FunctionDescriptor): MethodHandle {
            val addr = lookupLib(lib).find(name).orElseThrow()
            return linker.downcallHandle(addr, desc)
        }

        private fun bindOrNull(lib: String, name: String, desc: FunctionDescriptor): MethodHandle? =
            try {
                linker.downcallHandle(lookupLib(lib).find(name).orElseThrow(), desc)
            } catch (t: Throwable) {
                LOG.info("FFI 绑定失败(该通道将不可用): $lib!$name")
                null
            }

        // ---- user32 ----
        val getForegroundWindow: MethodHandle =
            bind("user32", "GetForegroundWindow", FunctionDescriptor.of(ValueLayout.ADDRESS))

        val getWindowThreadProcessId: MethodHandle =
            bind(
                "user32", "GetWindowThreadProcessId",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )

        val getKeyboardLayout: MethodHandle =
            bind(
                "user32", "GetKeyboardLayout",
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT)
            )

        val sendMessageTimeout: MethodHandle =
            bind(
                "user32", "SendMessageTimeoutW",
                FunctionDescriptor.of(
                    ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG,
                    ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_INT, ValueLayout.ADDRESS
                )
            )

        val keybdEvent: MethodHandle =
            bind(
                "user32", "keybd_event",
                FunctionDescriptor.ofVoid(
                    ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_INT, ValueLayout.ADDRESS
                )
            )

        val getAsyncKeyState: MethodHandle =
            bind(
                "user32", "GetAsyncKeyState",
                FunctionDescriptor.of(ValueLayout.JAVA_SHORT, ValueLayout.JAVA_INT)
            )

        // ---- imm32(读取兜底) ----
        val immGetDefaultImeWnd: MethodHandle? =
            bindOrNull(
                "imm32", "ImmGetDefaultIMEWnd",
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )

        val immGetContext: MethodHandle? =
            bindOrNull(
                "imm32", "ImmGetContext",
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )

        val immReleaseContext: MethodHandle? =
            bindOrNull(
                "imm32", "ImmReleaseContext",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )

        val immGetConversionStatus: MethodHandle? =
            bindOrNull(
                "imm32", "ImmGetConversionStatus",
                FunctionDescriptor.of(
                    ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS
                )
            )

        /** 输入法开/关状态:用户用 Ctrl+Space 关闭输入法时为 0(此时=英文直输) */
        val immGetOpenStatus: MethodHandle? =
            bindOrNull(
                "imm32", "ImmGetOpenStatus",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
            )

        val immGetCompositionStringW: MethodHandle? =
            bindOrNull(
                "imm32", "ImmGetCompositionStringW",
                FunctionDescriptor.of(
                    ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS, ValueLayout.JAVA_INT
                )
            )

        // ---- kernel32 ----
        val getCurrentProcessId: MethodHandle =
            bind("kernel32", "GetCurrentProcessId", FunctionDescriptor.of(ValueLayout.JAVA_INT))
    }

    @Volatile
    private var natives: Natives? = null

    @Volatile
    private var initAttempted = false

    fun init() {
        if (initAttempted) return
        synchronized(this) {
            if (initAttempted) return
            initAttempted = true
            try {
                natives = Natives()
                LOG.info("WinIme 初始化完成(真实读取 + 自动校准切换键,不改键盘布局)")
            } catch (t: Throwable) {
                natives = null
                LOG.warn("WinIme 初始化失败,插件进入降级模式", t)
            }
        }
    }

    /** 当前输入法状态(真实读取) */
    fun queryState(): ImeState {
        init()
        val n = natives ?: return ImeState.UNKNOWN
        return try {
            Arena.ofConfined().use { arena ->
                val fg = foregroundIdeWindow(n, arena) ?: return ImeState.UNKNOWN
                when (layoutOf(n, arena, fg)) {
                    LANG_ZH_CN -> when (readNativeMode(n, arena, fg)) {
                        false -> ImeState.ENGLISH
                        else -> ImeState.CHINESE
                    }
                    else -> ImeState.UNKNOWN
                }
            }
        } catch (t: Throwable) {
            ImeState.UNKNOWN
        }
    }

    /** 切到中文 */
    fun ensureChinese() = setNativeMode(true)

    /** 切到英文 */
    fun ensureEnglish() = setNativeMode(false)

    fun toggle() {
        when (queryState()) {
            ImeState.CHINESE -> ensureEnglish()
            else -> ensureChinese()
        }
    }

    /**
     * 输入法是否正处于拼音组合状态(候选词未上屏)。
     * 组合期间禁止一切动作,否则会打断输入。
     */
    fun isComposing(): Boolean {
        init()
        val n = natives ?: return false
        return try {
            Arena.ofConfined().use { arena ->
                val fg = foregroundIdeWindow(n, arena) ?: return false
                isComposingInternal(n, arena, fg)
            }
        } catch (t: Throwable) {
            false
        }
    }

    // ---------- internals ----------

    private fun setNativeMode(native: Boolean) {
        init()
        val n = natives ?: return
        try {
            Arena.ofConfined().use { arena ->
                val fg = foregroundIdeWindow(n, arena) ?: run {
                    LOG.info("前台窗口不属于本 IDE,跳过")
                    return
                }
                if (layoutOf(n, arena, fg) != LANG_ZH_CN) {
                    LOG.info("当前键盘布局不是微软拼音,按设定不改布局,跳过")
                    return
                }
                if (isComposingInternal(n, arena, fg)) {
                    LOG.info("拼音组合进行中,跳过切换")
                    return
                }
                var read = readNativeMode(n, arena, fg)
                if (read == native) return

                val keys = orderedToggleKeys()
                for (round in 1..TOGGLE_ROUNDS) {
                    for (key in keys) {
                        if (modifiersConflict(n, arena, key)) {
                            LOG.info("检测到修饰键按住,本次不模拟按键,等下次事件重试")
                            return
                        }
                        pressToggle(n, key)
                        Thread.sleep(60)
                        read = readNativeMode(n, arena, fg)
                        LOG.info(
                            "setMode(${if (native) "中" else "英"}) 第${round}轮 [$key] 后读取: $read"
                        )
                        if (read == native) {
                            workingToggleKey = key
                            LOG.info("切换成功,本机有效切换键 = $key")
                            return
                        }
                    }
                }
                LOG.warn(
                    "模拟按键 ${TOGGLE_ROUNDS}轮(keys=$keys)后仍未达到目标模式(read=$read)。" +
                            "请检查微软拼音 设置→按键配置 中“中英文切换键”的设置"
                )
            }
        } catch (t: Throwable) {
            LOG.warn("setNativeMode 异常", t)
        }
    }

    /** 校准顺序:用户已声明用 Ctrl+Space 切换,优先试它;Shift 作为后备 */
    private fun orderedToggleKeys(): List<String> {
        val working = workingToggleKey
        return when {
            working != null -> listOf(working)
            else -> listOf("CTRL_SPACE", "SHIFT")
        }
    }

    private fun modifiersConflict(n: Natives, arena: Arena, key: String): Boolean {
        // 用户正按着任何修饰键时不插入模拟按键(选区/快捷键保护)
        val getAsync = n.getAsyncKeyState
        for (vk in intArrayOf(VK_SHIFT, VK_CONTROL, VK_MENU)) {
            val st = getAsync.invoke(vk) as Short
            if (st.toInt() and 0x8000 != 0) return true
        }
        return false
    }

    private fun pressToggle(n: Natives, key: String) {
        val press = { vk: Int -> n.keybdEvent.invoke(vk, 0, 0, MemorySegment.NULL) }
        val release = { vk: Int -> n.keybdEvent.invoke(vk, 0, KEYEVENTF_KEYUP, MemorySegment.NULL) }
        when (key) {
            "CTRL_SPACE" -> {
                press(VK_CONTROL); Thread.sleep(15)
                press(VK_SPACE); Thread.sleep(15)
                release(VK_SPACE); Thread.sleep(15)
                release(VK_CONTROL)
            }
            else -> {
                press(VK_SHIFT); Thread.sleep(15)
                release(VK_SHIFT)
            }
        }
    }

    private fun foregroundIdeWindow(n: Natives, arena: Arena): MemorySegment? {
        val fg = n.getForegroundWindow.invoke() as MemorySegment
        if (fg.address() == 0L) return null
        val pidBuf = arena.allocate(ValueLayout.JAVA_INT)
        if (n.getWindowThreadProcessId.invoke(fg, pidBuf) as Int == 0) return null
        if (pidBuf.get(ValueLayout.JAVA_INT, 0) != n.getCurrentProcessId.invoke() as Int) return null
        return fg
    }

    private fun layoutOf(n: Natives, arena: Arena, fg: MemorySegment): Long {
        val threadId = n.getWindowThreadProcessId.invoke(fg, MemorySegment.NULL) as Int
        if (threadId == 0) return 0L
        val hkl = n.getKeyboardLayout.invoke(threadId) as Long
        return hkl and 0xFFFFL
    }

    private fun isComposingInternal(n: Natives, arena: Arena, fg: MemorySegment): Boolean {
        val getCtx = n.immGetContext ?: return false
        val getComp = n.immGetCompositionStringW ?: return false
        val relCtx = n.immReleaseContext ?: return false
        return try {
            val himc = getCtx.invoke(fg) as MemorySegment
            if (himc.address() == 0L) return false
            try {
                // GCS_COMPSTR = 0x0008。注意:无组合时该调用也可能返回 0,
                // 因此只有 len > 0 才认定正在组词
                val len = getComp.invoke(himc, 0x0008, MemorySegment.NULL, 0) as Int
                len > 0
            } finally {
                relCtx.invoke(fg, himc)
            }
        } catch (t: Throwable) {
            false
        }
    }

    /** 读取微软拼音内部模式;读不到返回 null。主通道=消息,兜底=IMM32。
     *  前置:先查输入法开/关状态——用户按 Ctrl+Space 关闭输入法时,无论
     *  内部模式是什么,实际都是英文直输,必须先判这一层。 */
    private fun readNativeMode(n: Natives, arena: Arena, fg: MemorySegment): Boolean? {
        // 第 0 层:输入法开/关状态(IMM32)
        val getCtx0 = n.immGetContext
        val getOpen = n.immGetOpenStatus
        val relCtx0 = n.immReleaseContext
        if (getCtx0 != null && getOpen != null && relCtx0 != null) {
            try {
                val himc0 = getCtx0.invoke(fg) as MemorySegment
                if (himc0.address() != 0L) {
                    try {
                        val open = getOpen.invoke(himc0) as Int
                        if (open == 0) return false   // 输入法已关闭 → 英文直输
                    } finally {
                        relCtx0.invoke(fg, himc0)
                    }
                }
            } catch (t: Throwable) {
                LOG.info("IMM32 开关状态读取异常: ${t.message}")
            }
        }
        try {
            val imeWnd = n.immGetDefaultImeWnd?.invoke(fg) as? MemorySegment
            if (imeWnd != null && imeWnd.address() != 0L) {
                val result = arena.allocate(ValueLayout.JAVA_INT)
                val ok = n.sendMessageTimeout.invoke(
                    imeWnd, WM_IME_CONTROL.toLong(), IMC_GETCONVERSIONMODE.toLong(), 0L,
                    SMTO_ABORTIFHUNG, READ_TIMEOUT_MS, result
                ) as Long
                if (ok != 0L) {
                    return (result.get(ValueLayout.JAVA_INT, 0) and IME_CMODE_NATIVE) != 0
                }
            }
        } catch (t: Throwable) {
            LOG.info("消息通道读取异常,尝试 IMM32: ${t.message}")
        }
        val getCtx = n.immGetContext
        val getStatus = n.immGetConversionStatus
        val relCtx = n.immReleaseContext
        if (getCtx != null && getStatus != null && relCtx != null) {
            try {
                val himc = getCtx.invoke(fg) as MemorySegment
                if (himc.address() != 0L) {
                    try {
                        val conv = arena.allocate(ValueLayout.JAVA_INT)
                        val sent = arena.allocate(ValueLayout.JAVA_INT)
                        if (getStatus.invoke(himc, conv, sent) as Int != 0) {
                            return (conv.get(ValueLayout.JAVA_INT, 0) and IME_CMODE_NATIVE) != 0
                        }
                    } finally {
                        relCtx.invoke(fg, himc)
                    }
                }
            } catch (t: Throwable) {
                LOG.info("IMM32 读取异常: ${t.message}")
            }
        }
        return null
    }
}

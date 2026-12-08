package com.zcode.imeswitcher

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 输入法当前中英状态枚举。
 */
enum class ImeState {
    CHINESE,
    ENGLISH,
    UNKNOWN
}

/**
 * Windows 微软拼音（TSF / IMM32）“中/英”模式控制器。
 *
 * 核心设计原则：
 * 1. 从不切换 Windows 键盘布局，全程保持在微软拼音布局（0x0804）内部切换中/英模式；
 * 2. Win11 微软拼音（TSF）忽略旧式 IMM32/WM_IME_CONTROL 写入，但读取通道真实可靠，
 *    因此通过模拟用户配置的中英切换键（Ctrl+Space 或 Shift）并以真实回读结果校验校准；
 * 3. 所有含等待延迟的按键模拟均投递到有界单线程 `ThreadPoolExecutor` 后台执行，
 *    并用最新意图合并（Latest-Wins Coalescing）消除连续光标移动的排队抖动，绝不阻塞 Swing EDT；
 * 4. 拼音组词期间（`GCS_COMPSTR` 非空）或用户按住物理修饰键时严禁注入按键。
 */
object WinIme {

    private val LOG = Logger.getInstance("IME-SWITCHER")

    private const val WM_IME_CONTROL: Int = 0x283
    private const val IMC_GETCONVERSIONMODE: Int = 0x1
    private const val IME_CMODE_NATIVE: Int = 0x1
    private const val SMTO_ABORTIFHUNG: Int = 0x2
    private const val READ_TIMEOUT_MS: Int = 50
    private const val GCS_COMPSTR: Int = 0x0008

    private const val VK_SHIFT: Int = 0x10
    private const val VK_CONTROL: Int = 0x11
    private const val VK_MENU: Int = 0x12
    private const val VK_SPACE: Int = 0x20
    private const val KEYEVENTF_KEYUP: Int = 0x2
    private const val ASYNC_KEY_DOWN_MASK: Int = 0x8000

    private const val LANG_ZH_CN: Long = 0x0804L
    private const val LOW_WORD_MASK: Long = 0xFFFFL

    private const val TOGGLE_ROUNDS: Int = 2
    private const val KEY_STEP_SLEEP_MS: Long = 15L
    private const val VERIFY_READ_DELAY_MS: Long = 55L
    private const val WORKER_QUEUE_CAPACITY: Int = 4

    private const val INTENT_NONE: Int = 0
    private const val INTENT_CHINESE: Int = 1
    private const val INTENT_ENGLISH: Int = 2
    private const val INTENT_TOGGLE: Int = 3

    /** 自动校准出的本机有效切换键；"CTRL_SPACE" | "SHIFT"，null 表示尚未完成校准 */
    @Volatile
    private var workingToggleKey: String? = null

    private val pendingIntent = AtomicInteger(INTENT_NONE)
    private val stateListeners = CopyOnWriteArrayList<(ImeState) -> Unit>()

    @Volatile
    private var workerPool: ThreadPoolExecutor? = null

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
                LOG.info("FFI 绑定失败（该通道将降级停用）: $lib!$name (${t.message})")
                null
            }

        val getForegroundWindow: MethodHandle =
            bind("user32", "GetForegroundWindow", FunctionDescriptor.of(ValueLayout.ADDRESS))

        val getWindowThreadProcessId: MethodHandle =
            bind(
                "user32",
                "GetWindowThreadProcessId",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )

        val getKeyboardLayout: MethodHandle =
            bind(
                "user32",
                "GetKeyboardLayout",
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT)
            )

        val sendMessageTimeout: MethodHandle =
            bind(
                "user32",
                "SendMessageTimeoutW",
                FunctionDescriptor.of(
                    ValueLayout.JAVA_LONG,
                    ValueLayout.ADDRESS,
                    ValueLayout.JAVA_LONG,
                    ValueLayout.JAVA_LONG,
                    ValueLayout.JAVA_LONG,
                    ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS
                )
            )

        val keybdEvent: MethodHandle =
            bind(
                "user32",
                "keybd_event",
                FunctionDescriptor.ofVoid(
                    ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS
                )
            )

        val getAsyncKeyState: MethodHandle =
            bind(
                "user32",
                "GetAsyncKeyState",
                FunctionDescriptor.of(ValueLayout.JAVA_SHORT, ValueLayout.JAVA_INT)
            )

        val immGetDefaultImeWnd: MethodHandle? =
            bindOrNull(
                "imm32",
                "ImmGetDefaultIMEWnd",
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )

        val immGetContext: MethodHandle? =
            bindOrNull(
                "imm32",
                "ImmGetContext",
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )

        val immReleaseContext: MethodHandle? =
            bindOrNull(
                "imm32",
                "ImmReleaseContext",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )

        val immGetConversionStatus: MethodHandle? =
            bindOrNull(
                "imm32",
                "ImmGetConversionStatus",
                FunctionDescriptor.of(
                    ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS,
                    ValueLayout.ADDRESS,
                    ValueLayout.ADDRESS
                )
            )

        val immGetOpenStatus: MethodHandle? =
            bindOrNull(
                "imm32",
                "ImmGetOpenStatus",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
            )

        val immGetCompositionStringW: MethodHandle? =
            bindOrNull(
                "imm32",
                "ImmGetCompositionStringW",
                FunctionDescriptor.of(
                    ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT
                )
            )

        val getCurrentProcessId: MethodHandle =
            bind("kernel32", "GetCurrentProcessId", FunctionDescriptor.of(ValueLayout.JAVA_INT))
    }

    @Volatile
    private var natives: Natives? = null

    @Volatile
    private var initAttempted: Boolean = false

    /**
     * 初始化 Win32 FFI 句柄（非 Windows 环境自动安全降级）。
     */
    fun init() {
        if (initAttempted) {
            return
        }
        synchronized(this) {
            if (initAttempted) {
                return
            }
            initAttempted = true
            if (!isWindowsOs()) {
                natives = null
                LOG.info("当前非 Windows 系统，WinIme 自动进入空操作降级模式")
                return
            }
            try {
                natives = Natives()
                LOG.info("WinIme Panama FFI 初始化完成")
            } catch (t: Throwable) {
                natives = null
                LOG.warn("WinIme 初始化失败，插件进入降级模式", t)
            }
        }
    }

    /**
     * 注册状态变化回调（回调在 Swing EDT 上触发）。
     *
     * @param listener 状态监听器
     */
    fun addStateListener(listener: (ImeState) -> Unit) {
        stateListeners.addIfAbsent(listener)
    }

    /**
     * 移除状态变化回调。
     *
     * @param listener 状态监听器
     */
    fun removeStateListener(listener: (ImeState) -> Unit) {
        stateListeners.remove(listener)
    }

    /**
     * 主动通知所有状态栏指示器刷新显示。
     */
    fun notifyStateRefresh() {
        val executor = getOrCreateWorker()
        executor.execute {
            val current = queryState()
            dispatchStateToListeners(current)
        }
    }

    /**
     * 重置自动校准缓存（切换键策略变更或用户点击“重新校准”时调用）。
     */
    fun resetCalibration() {
        workingToggleKey = null
        logDiagnostic("已重置切换键自动校准缓存")
    }

    /**
     * 返回当前生效的切换键可读摘要，用于设置页诊断展示。
     *
     * @return 切换键摘要文本
     */
    fun activeToggleKeySummary(): String {
        val mode = currentToggleKeyMode()
        if (mode == ImeSettings.TOGGLE_MODE_CTRL_SPACE) {
            return "固定 Ctrl+Space"
        }
        if (mode == ImeSettings.TOGGLE_MODE_SHIFT) {
            return "固定 Shift"
        }
        val calibrated = workingToggleKey
        return if (calibrated != null) "自动校准 ($calibrated)" else "自动校准 (待触发)"
    }

    /**
     * 同步读取当前输入法状态（轻量无睡眠）。
     *
     * @return 当前 [ImeState]
     */
    fun queryState(): ImeState {
        init()
        val n = natives ?: return ImeState.UNKNOWN
        return try {
            Arena.ofConfined().use { arena ->
                val fg = foregroundIdeWindow(n, arena) ?: return ImeState.UNKNOWN
                if (layoutOf(n, fg) != LANG_ZH_CN) {
                    return ImeState.UNKNOWN
                }
                when (readNativeMode(n, arena, fg)) {
                    false -> ImeState.ENGLISH
                    true -> ImeState.CHINESE
                    null -> ImeState.UNKNOWN
                }
            }
        } catch (t: Throwable) {
            LOG.debug("queryState 异常", t)
            ImeState.UNKNOWN
        }
    }

    /**
     * 异步切换到中文模式（最新意图合并，不阻塞 EDT）。
     *
     * @param onComplete 可选的完成回调（在 EDT 执行）
     */
    fun ensureChineseAsync(onComplete: ((ImeState) -> Unit)? = null) {
        submitIntent(INTENT_CHINESE, onComplete)
    }

    /**
     * 异步切换到英文模式（最新意图合并，不阻塞 EDT）。
     *
     * @param onComplete 可选的完成回调（在 EDT 执行）
     */
    fun ensureEnglishAsync(onComplete: ((ImeState) -> Unit)? = null) {
        submitIntent(INTENT_ENGLISH, onComplete)
    }

    /**
     * 异步中英互切（不阻塞 EDT）。
     *
     * @param onComplete 可选的完成回调（在 EDT 执行）
     */
    fun toggleAsync(onComplete: ((ImeState) -> Unit)? = null) {
        submitIntent(INTENT_TOGGLE, onComplete)
    }

    /**
     * 检测输入法是否正在进行拼音组合（候选词未上屏）。
     *
     * @return 正在组词返回 `true`
     */
    fun isComposing(): Boolean {
        init()
        val n = natives ?: return false
        return try {
            Arena.ofConfined().use { arena ->
                val fg = foregroundIdeWindow(n, arena) ?: return false
                isComposingInternal(n, fg)
            }
        } catch (t: Throwable) {
            LOG.debug("isComposing 异常", t)
            false
        }
    }

    /**
     * 插件动态卸载或应用退出时关闭后台线程。
     */
    fun shutdown() {
        synchronized(this) {
            pendingIntent.set(INTENT_NONE)
            workerPool?.shutdownNow()
            workerPool = null
        }
    }

    private fun submitIntent(intent: Int, onComplete: ((ImeState) -> Unit)?) {
        pendingIntent.set(intent)
        val executor = getOrCreateWorker()
        executor.execute {
            val action = pendingIntent.getAndSet(INTENT_NONE)
            if (action != INTENT_NONE) {
                when (action) {
                    INTENT_CHINESE -> setNativeModeSync(true)
                    INTENT_ENGLISH -> setNativeModeSync(false)
                    INTENT_TOGGLE -> {
                        val targetChinese = queryState() != ImeState.CHINESE
                        setNativeModeSync(targetChinese)
                    }
                }
            }
            val finalState = queryState()
            dispatchStateToListeners(finalState)
            if (onComplete != null) {
                invokeOnEdt { onComplete(finalState) }
            }
        }
    }

    private fun getOrCreateWorker(): ThreadPoolExecutor {
        val existing = workerPool
        if (existing != null && !existing.isShutdown) {
            return existing
        }
        synchronized(this) {
            val secondCheck = workerPool
            if (secondCheck != null && !secondCheck.isShutdown) {
                return secondCheck
            }
            val factory = ThreadFactory { runnable ->
                Thread(runnable, "ImeSwitcher-Win32").apply {
                    isDaemon = true
                }
            }
            val created = ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                ArrayBlockingQueue(WORKER_QUEUE_CAPACITY),
                factory,
                ThreadPoolExecutor.DiscardOldestPolicy()
            )
            workerPool = created
            return created
        }
    }

    private fun dispatchStateToListeners(state: ImeState) {
        if (stateListeners.isEmpty()) {
            return
        }
        invokeOnEdt {
            for (listener in stateListeners) {
                listener(state)
            }
        }
    }

    private fun invokeOnEdt(task: () -> Unit) {
        val app = ApplicationManager.getApplication()
        if (app != null) {
            app.invokeLater(task)
        }
    }

    private fun setNativeModeSync(native: Boolean) {
        init()
        val n = natives ?: return
        try {
            Arena.ofConfined().use { arena ->
                val fg = foregroundIdeWindow(n, arena) ?: run {
                    logDiagnostic("前台窗口不属于当前 IDE 进程，跳过切换")
                    return
                }
                if (layoutOf(n, fg) != LANG_ZH_CN) {
                    logDiagnostic("当前键盘布局不是中文(0x0804)，按设定不切换布局")
                    return
                }
                if (isComposingInternal(n, fg)) {
                    logDiagnostic("拼音组合进行中，跳过本次切换")
                    return
                }
                var read = readNativeMode(n, arena, fg)
                if (read == native) {
                    return
                }

                val keys = orderedToggleKeys()
                for (round in 1..TOGGLE_ROUNDS) {
                    for (key in keys) {
                        // 若在重试间隙用户移动光标产生了相反的新意图，立即中止旧操作
                        val newerIntent = pendingIntent.get()
                        if ((native && newerIntent == INTENT_ENGLISH) || (!native && newerIntent == INTENT_CHINESE)) {
                            logDiagnostic("检测到更新的反向切换意图，中止旧切换循环")
                            return
                        }
                        if (modifiersConflict(n)) {
                            logDiagnostic("检测到物理修饰键按住，跳过模拟按键")
                            return
                        }
                        pressToggle(n, key)
                        Thread.sleep(VERIFY_READ_DELAY_MS)
                        read = readNativeMode(n, arena, fg)
                        logDiagnostic("setMode(${if (native) "中" else "英"}) 第${round}轮 [$key] -> read=$read")
                        if (read == native) {
                            if (currentToggleKeyMode() == ImeSettings.TOGGLE_MODE_AUTO) {
                                workingToggleKey = key
                            }
                            return
                        }
                    }
                }
                LOG.warn(
                    "模拟按键 ${TOGGLE_ROUNDS} 轮(keys=$keys)后仍未切换到目标模式(read=$read)。" +
                        "请检查微软拼音按键配置，或在插件设置中指定切换键。"
                )
            }
        } catch (ie: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (t: Throwable) {
            LOG.warn("setNativeModeSync 异常", t)
        }
    }

    private fun currentToggleKeyMode(): String {
        return try {
            ImeSettings.getInstance().toggleKeyMode
        } catch (t: Throwable) {
            ImeSettings.TOGGLE_MODE_AUTO
        }
    }

    private fun orderedToggleKeys(): List<String> {
        return when (currentToggleKeyMode()) {
            ImeSettings.TOGGLE_MODE_CTRL_SPACE -> listOf(ImeSettings.TOGGLE_MODE_CTRL_SPACE)
            ImeSettings.TOGGLE_MODE_SHIFT -> listOf(ImeSettings.TOGGLE_MODE_SHIFT)
            else -> {
                val calibrated = workingToggleKey
                if (calibrated != null) {
                    listOf(calibrated)
                } else {
                    listOf(ImeSettings.TOGGLE_MODE_CTRL_SPACE, ImeSettings.TOGGLE_MODE_SHIFT)
                }
            }
        }
    }

    private fun modifiersConflict(n: Natives): Boolean {
        val getAsync = n.getAsyncKeyState
        for (vk in intArrayOf(VK_SHIFT, VK_CONTROL, VK_MENU)) {
            val st = getAsync.invoke(vk) as Short
            if ((st.toInt() and ASYNC_KEY_DOWN_MASK) != 0) {
                return true
            }
        }
        return false
    }

    private fun pressToggle(n: Natives, key: String) {
        val press = { vk: Int -> n.keybdEvent.invoke(vk, 0, 0, MemorySegment.NULL) }
        val release = { vk: Int -> n.keybdEvent.invoke(vk, 0, KEYEVENTF_KEYUP, MemorySegment.NULL) }
        if (key == ImeSettings.TOGGLE_MODE_CTRL_SPACE) {
            press(VK_CONTROL)
            Thread.sleep(KEY_STEP_SLEEP_MS)
            press(VK_SPACE)
            Thread.sleep(KEY_STEP_SLEEP_MS)
            release(VK_SPACE)
            Thread.sleep(KEY_STEP_SLEEP_MS)
            release(VK_CONTROL)
        } else {
            press(VK_SHIFT)
            Thread.sleep(KEY_STEP_SLEEP_MS)
            release(VK_SHIFT)
        }
    }

    private fun foregroundIdeWindow(n: Natives, arena: Arena): MemorySegment? {
        val fg = n.getForegroundWindow.invoke() as MemorySegment
        if (fg.address() == 0L) {
            return null
        }
        val pidBuf = arena.allocate(ValueLayout.JAVA_INT)
        if ((n.getWindowThreadProcessId.invoke(fg, pidBuf) as Int) == 0) {
            return null
        }
        if (pidBuf.get(ValueLayout.JAVA_INT, 0) != (n.getCurrentProcessId.invoke() as Int)) {
            return null
        }
        return fg
    }

    private fun layoutOf(n: Natives, fg: MemorySegment): Long {
        val threadId = n.getWindowThreadProcessId.invoke(fg, MemorySegment.NULL) as Int
        if (threadId == 0) {
            return 0L
        }
        val hkl = n.getKeyboardLayout.invoke(threadId) as Long
        return hkl and LOW_WORD_MASK
    }

    private fun isComposingInternal(n: Natives, fg: MemorySegment): Boolean {
        val getCtx = n.immGetContext ?: return false
        val getComp = n.immGetCompositionStringW ?: return false
        val relCtx = n.immReleaseContext ?: return false
        return try {
            val himc = getCtx.invoke(fg) as MemorySegment
            if (himc.address() == 0L) {
                return false
            }
            try {
                val len = getComp.invoke(himc, GCS_COMPSTR, MemorySegment.NULL, 0) as Int
                len > 0
            } finally {
                relCtx.invoke(fg, himc)
            }
        } catch (t: Throwable) {
            false
        }
    }

    private fun readNativeMode(n: Natives, arena: Arena, fg: MemorySegment): Boolean? {
        val getCtx0 = n.immGetContext
        val getOpen = n.immGetOpenStatus
        val relCtx0 = n.immReleaseContext
        if (getCtx0 != null && getOpen != null && relCtx0 != null) {
            try {
                val himc0 = getCtx0.invoke(fg) as MemorySegment
                if (himc0.address() != 0L) {
                    try {
                        val open = getOpen.invoke(himc0) as Int
                        if (open == 0) {
                            return false
                        }
                    } finally {
                        relCtx0.invoke(fg, himc0)
                    }
                }
            } catch (t: Throwable) {
                LOG.debug("IMM32 开关状态读取异常", t)
            }
        }
        try {
            val imeWnd = n.immGetDefaultImeWnd?.invoke(fg) as? MemorySegment
            if (imeWnd != null && imeWnd.address() != 0L) {
                val result = arena.allocate(ValueLayout.JAVA_INT)
                val ok = n.sendMessageTimeout.invoke(
                    imeWnd,
                    WM_IME_CONTROL.toLong(),
                    IMC_GETCONVERSIONMODE.toLong(),
                    0L,
                    SMTO_ABORTIFHUNG,
                    READ_TIMEOUT_MS,
                    result
                ) as Long
                if (ok != 0L) {
                    return (result.get(ValueLayout.JAVA_INT, 0) and IME_CMODE_NATIVE) != 0
                }
            }
        } catch (t: Throwable) {
            LOG.debug("消息通道读取异常，回退 IMM32", t)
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
                        if ((getStatus.invoke(himc, conv, sent) as Int) != 0) {
                            return (conv.get(ValueLayout.JAVA_INT, 0) and IME_CMODE_NATIVE) != 0
                        }
                    } finally {
                        relCtx.invoke(fg, himc)
                    }
                }
            } catch (t: Throwable) {
                LOG.debug("IMM32 转换状态读取异常", t)
            }
        }
        return null
    }

    private fun isWindowsOs(): Boolean =
        System.getProperty("os.name", "").lowercase().contains("win")

    private fun logDiagnostic(message: String) {
        val verbose = try {
            ImeSettings.getInstance().verboseLogging
        } catch (t: Throwable) {
            false
        }
        if (verbose) {
            LOG.info(message)
        } else {
            LOG.debug(message)
        }
    }
}

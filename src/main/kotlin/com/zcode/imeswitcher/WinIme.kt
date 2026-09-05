package com.zcode.imeswitcher

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle

enum class ImeState { CHINESE, ENGLISH, UNKNOWN }

/**
 * Windows 输入法控制(JDK 25 Panama FFI 直调系统 API,无 JNA 依赖):
 * - 中文状态 = 微软拼音(布局 0x0804,内部"中文模式")
 * - 英文状态 = 美式键盘(布局 0x0409),或微软拼音内部"英文模式"
 *
 * 所有查询/切换都只针对"前台窗口属于本 IDE 进程"的情况,不影响其他应用。
 * FFI 初始化失败时进入降级状态:所有操作变为空操作,状态显示 UNKNOWN,不刷日志。
 */
object WinIme {

    private const val WM_IME_CONTROL = 0x283
    private const val IMC_GETCONVERSIONMODE = 0x1
    private const val IMC_SETCONVERSIONMODE = 0x2
    private const val IME_CMODE_NATIVE = 0x1
    private const val KLF_ACTIVATE = 0x8
    private const val SMTO_ABORTIFHUNG = 0x2
    private const val TIMEOUT_MS = 300

    private const val LANG_ZH_CN = 0x0804L
    private const val LANG_EN_US = 0x0409L

    /** 所有 FFI 绑定;初始化失败则为 null(降级模式) */
    private class Natives {
        val linker = Linker.nativeLinker()

        private fun bind(lib: String, name: String, desc: FunctionDescriptor): MethodHandle {
            val lookup = SymbolLookup.libraryLookup(lib, Arena.global())
            return linker.downcallHandle(lookup.find(name).orElseThrow(), desc)
        }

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

        val getKeyboardLayoutList: MethodHandle =
            bind(
                "user32", "GetKeyboardLayoutList",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
            )

        val loadKeyboardLayout: MethodHandle =
            bind(
                "user32", "LoadKeyboardLayoutW",
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)
            )

        val activateKeyboardLayout: MethodHandle =
            bind(
                "user32", "ActivateKeyboardLayout",
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT)
            )

        val sendMessageTimeout: MethodHandle =
            bind(
                "user32", "SendMessageTimeoutW",
                FunctionDescriptor.of(
                    ValueLayout.JAVA_LONG,          // LRESULT
                    ValueLayout.ADDRESS,            // HWND
                    ValueLayout.JAVA_LONG,          // UINT msg
                    ValueLayout.JAVA_LONG,          // WPARAM
                    ValueLayout.JAVA_LONG,          // LPARAM
                    ValueLayout.JAVA_INT,           // UINT fuFlags
                    ValueLayout.JAVA_INT,           // UINT uTimeout
                    ValueLayout.ADDRESS             // DWORD* lpdwResult
                )
            )

        val immGetDefaultImeWnd: MethodHandle =
            bind(
                "imm32", "ImmGetDefaultIMEWnd",
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )

        val getCurrentProcessId: MethodHandle =
            bind("kernel32", "GetCurrentProcessId", FunctionDescriptor.of(ValueLayout.JAVA_INT))
    }

    @Volatile
    private var natives: Natives? = null

    /** 启动时捕获的本机布局句柄:微软拼音 / 美式键盘 */
    @Volatile
    private var chineseHkl: Long = 0L

    @Volatile
    private var englishHkl: Long = 0L

    @Volatile
    private var initAttempted = false

    /** 初始化 FFI 绑定与本机键盘布局句柄;失败则保持 null(降级模式) */
    fun init() {
        if (initAttempted) return
        synchronized(this) {
            if (initAttempted) return
            initAttempted = true
            try {
                val n = Natives()
                Arena.ofConfined().use { arena ->
                    val count = n.getKeyboardLayoutList.invoke(0, MemorySegment.NULL) as Int
                    if (count > 0) {
                        val layouts = arena.allocate(8L * count, 8L)
                        n.getKeyboardLayoutList.invoke(count, layouts)
                        for (i in 0 until count) {
                            val hkl = layouts.get(ValueLayout.JAVA_LONG, i * 8L)
                            when (hkl and 0xFFFFL) {
                                LANG_ZH_CN -> chineseHkl = hkl
                                LANG_EN_US -> englishHkl = hkl
                            }
                        }
                    }
                    if (englishHkl == 0L) {
                        englishHkl =
                            n.loadKeyboardLayout.invoke(utf16(arena, "00000409"), KLF_ACTIVATE) as Long
                    }
                    if (chineseHkl == 0L) {
                        chineseHkl =
                            n.loadKeyboardLayout.invoke(utf16(arena, "00000804"), KLF_ACTIVATE) as Long
                    }
                }
                natives = n
            } catch (t: Throwable) {
                natives = null
            }
        }
    }

    /** 查询当前输入法状态(仅当前台窗口属于本 IDE 进程时有效) */
    fun queryState(): ImeState {
        init()
        val n = natives ?: return ImeState.UNKNOWN
        return try {
            Arena.ofConfined().use { arena ->
                val fg = foregroundIdeWindow(n, arena) ?: return ImeState.UNKNOWN
                stateOfForeground(n, arena, fg)
            }
        } catch (t: Throwable) {
            ImeState.UNKNOWN
        }
    }

    /** 切到中文(微软拼音 + 中文模式);已经是该状态则不做任何事 */
    fun ensureChinese() {
        init()
        val n = natives ?: return
        try {
            Arena.ofConfined().use { arena ->
                val fg = foregroundIdeWindow(n, arena) ?: return
                if (stateOfForeground(n, arena, fg) == ImeState.CHINESE) return
                // 布局不是微软拼音 → 先激活微软拼音
                val threadId = foregroundThreadId(n, arena, fg)
                if (threadId != 0) {
                    val hkl = n.getKeyboardLayout.invoke(threadId) as Long
                    if ((hkl and 0xFFFFL) != LANG_ZH_CN && chineseHkl != 0L) {
                        n.activateKeyboardLayout.invoke(chineseHkl, KLF_ACTIVATE)
                    }
                }
                // 布局已是微软拼音但仍处于内部英文模式 → 切回中文模式
                setConversionNative(n, arena, fg, true)
            }
        } catch (t: Throwable) {
            // ignore
        }
    }

    /** 切到英文(美式键盘);已经是英文状态则不做任何事 */
    fun ensureEnglish() {
        init()
        val n = natives ?: return
        try {
            Arena.ofConfined().use { arena ->
                val fg = foregroundIdeWindow(n, arena) ?: return
                if (stateOfForeground(n, arena, fg) == ImeState.ENGLISH) return
                if (englishHkl != 0L) {
                    n.activateKeyboardLayout.invoke(englishHkl, KLF_ACTIVATE)
                }
            }
        } catch (t: Throwable) {
            // ignore
        }
    }

    /** 中英互切 */
    fun toggle() {
        when (queryState()) {
            ImeState.CHINESE -> ensureEnglish()
            else -> ensureChinese()
        }
    }

    // ---------- internals ----------

    /** 前台窗口属于本 IDE 进程时返回其句柄,否则 null */
    private fun foregroundIdeWindow(n: Natives, arena: Arena): MemorySegment? {
        val fg = n.getForegroundWindow.invoke() as MemorySegment
        if (fg.address() == 0L) return null
        val pidBuf = arena.allocate(ValueLayout.JAVA_INT)
        val threadId = n.getWindowThreadProcessId.invoke(fg, pidBuf) as Int
        if (threadId == 0) return null
        val pid = pidBuf.get(ValueLayout.JAVA_INT, 0)
        val myPid = n.getCurrentProcessId.invoke() as Int
        if (pid != myPid) return null
        return fg
    }

    private fun foregroundThreadId(n: Natives, arena: Arena, fg: MemorySegment): Int =
        n.getWindowThreadProcessId.invoke(fg, MemorySegment.NULL) as Int

    private fun stateOfForeground(n: Natives, arena: Arena, fg: MemorySegment): ImeState {
        val threadId = foregroundThreadId(n, arena, fg)
        if (threadId == 0) return ImeState.UNKNOWN
        val hkl = n.getKeyboardLayout.invoke(threadId) as Long
        return when (hkl and 0xFFFFL) {
            LANG_EN_US -> ImeState.ENGLISH
            LANG_ZH_CN -> {
                // 微软拼音激活:再看内部中/英模式
                if (isNativeMode(n, arena, fg)) ImeState.CHINESE else ImeState.ENGLISH
            }
            else -> ImeState.UNKNOWN
        }
    }

    private fun isNativeMode(n: Natives, arena: Arena, fg: MemorySegment): Boolean {
        val imeWnd = n.immGetDefaultImeWnd.invoke(fg) as MemorySegment
        if (imeWnd.address() == 0L) return true
        val result = arena.allocate(ValueLayout.JAVA_INT)
        val ok = n.sendMessageTimeout.invoke(
            imeWnd, WM_IME_CONTROL.toLong(), IMC_GETCONVERSIONMODE.toLong(), 0L,
            SMTO_ABORTIFHUNG, TIMEOUT_MS, result
        ) as Long
        if (ok == 0L) return true // 查询失败时按中文处理(大多数场景下的默认)
        return (result.get(ValueLayout.JAVA_INT, 0) and IME_CMODE_NATIVE) != 0
    }

    private fun setConversionNative(n: Natives, arena: Arena, fg: MemorySegment, native: Boolean) {
        val imeWnd = n.immGetDefaultImeWnd.invoke(fg) as MemorySegment
        if (imeWnd.address() == 0L) return
        val result = arena.allocate(ValueLayout.JAVA_INT)
        val got = n.sendMessageTimeout.invoke(
            imeWnd, WM_IME_CONTROL.toLong(), IMC_GETCONVERSIONMODE.toLong(), 0L,
            SMTO_ABORTIFHUNG, TIMEOUT_MS, result
        ) as Long
        if (got == 0L) return
        val mode = result.get(ValueLayout.JAVA_INT, 0)
        val isNative = (mode and IME_CMODE_NATIVE) != 0
        if (isNative == native) return
        val newMode = if (native) mode or IME_CMODE_NATIVE else mode and IME_CMODE_NATIVE.inv()
        n.sendMessageTimeout.invoke(
            imeWnd, WM_IME_CONTROL.toLong(), IMC_SETCONVERSIONMODE.toLong(), newMode.toLong(),
            SMTO_ABORTIFHUNG, TIMEOUT_MS, result
        )
    }

    private fun utf16(arena: Arena, s: String): MemorySegment {
        val bytes = s.toByteArray(Charsets.UTF_16LE)
        val seg = arena.allocate((bytes.size + 2).toLong())
        MemorySegment.copy(bytes, 0, seg, ValueLayout.JAVA_BYTE, 0, bytes.size)
        return seg
    }
}

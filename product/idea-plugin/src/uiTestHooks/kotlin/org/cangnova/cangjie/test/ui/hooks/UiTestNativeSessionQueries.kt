package org.cangnova.cangjie.test.ui.hooks

import com.sun.jna.LastErrorException
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.Union
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT.HANDLE
import com.sun.jna.platform.win32.Wtsapi32
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import org.cangnova.cangjie.test.ui.common.DesktopDiagnosticSnapshot

/** 同一 Driver JVM 所在会话的只读状态；不解锁、不切换 desktop、不修改其他进程。 */
internal object UiTestNativeSessionQueries {
    private const val WTS_SESSION_INFO_EX = 25
    private const val WTS_SESSIONSTATE_UNLOCK = 1

    /** Unicode Windows SDK ABI；只查询本进程的实际 session，返回 buffer 由 WTSFreeMemory 释放。 */
    internal interface SessionApi : StdCallLibrary {
        fun WTSQuerySessionInformationW(server: HANDLE, sessionId: Int, infoClass: Int,
                                       buffer: PointerByReference, bytes: IntByReference): Boolean
        fun WTSFreeMemory(buffer: Pointer)
    }

    private val api: SessionApi by lazy {
        Native.load("Wtsapi32", SessionApi::class.java, W32APIOptions.UNICODE_OPTIONS)
    }

    private data class Observation(val sessionId: Int, val connectionState: Int, val flags: Int)

    fun capture(snapshot: DesktopDiagnosticSnapshot, prefix: String) {
        if (!isWindows()) return
        snapshot.observe(prefix + ".sample") {
            record(snapshot, prefix, query())
            true
        }
    }

    private fun record(snapshot: DesktopDiagnosticSnapshot, prefix: String, observation: Observation) {
        snapshot.put(prefix + ".sessionId", Integer.toUnsignedLong(observation.sessionId))
        snapshot.put(prefix + ".connectionState", observation.connectionState)
        snapshot.put(prefix + ".flags", Integer.toUnsignedLong(observation.flags))
        snapshot.put(prefix + ".unlocked", observation.flags == WTS_SESSIONSTATE_UNLOCK)
    }

    private fun query(): Observation {
        // IDEA261 的 Windows x64 基线；旧 Win7 的反转 lock flags 不能按新 ABI 解释为成功。
        check(checkNotNull(System.getProperty("os.version")).substringBefore('.').toInt() >= 10)
        check(Native.POINTER_SIZE == 8 && Native.WCHAR_SIZE == 2)
        val session = IntByReference()
        if (!Kernel32.INSTANCE.ProcessIdToSessionId(Kernel32.INSTANCE.GetCurrentProcessId(), session)) {
            throw LastErrorException(Native.getLastError())
        }
        check(session.value != 0) { "The Driver IDEA is not in an interactive session" }
        val pointer = PointerByReference()
        val bytes = IntByReference()
        if (!api.WTSQuerySessionInformationW(Wtsapi32.WTS_CURRENT_SERVER_HANDLE, session.value,
                WTS_SESSION_INFO_EX, pointer, bytes)) {
            throw LastErrorException(Native.getLastError())
        }
        val buffer = checkNotNull(pointer.value) { "WTSQuerySessionInformationW returned no buffer" }
        check(Pointer.nativeValue(buffer) != 0L)
        var primary: Throwable? = null
        try {
            check(bytes.value >= 4 && buffer.getInt(0) == 1) { "Unsupported WTS session information level" }
            check(bytes.value >= SessionInfo().size()) { "Truncated WTSINFOEXW buffer" }
            val info = SessionInfo(buffer)
            info.data.setType(SessionLevel1::class.java)
            info.read()
            val observation = info.data.level1
            check(observation.sessionId == session.value) { "WTS information belongs to another session" }
            return Observation(observation.sessionId, observation.connectionState, observation.flags)
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try {
                api.WTSFreeMemory(buffer)
            } catch (cleanup: Throwable) {
                if (primary == null) throw cleanup
                if (cleanup !== primary) primary.addSuppressed(cleanup)
            }
        }
    }

    private fun isWindows(): Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

    /** 完整 WTSINFOEX_LEVEL1_W 映射；用户名/域名只为 ABI 占位，不写入诊断。 */
    @Structure.FieldOrder("sessionId", "connectionState", "flags", "stationName", "userName", "domainName",
        "logonTime", "connectTime", "disconnectTime", "lastInputTime", "currentTime",
        "incomingBytes", "outgoingBytes", "incomingFrames", "outgoingFrames",
        "incomingCompressedBytes", "outgoingCompressedBytes")
    class SessionLevel1 : Structure() {
        @JvmField var sessionId: Int = 0
        @JvmField var connectionState: Int = 0
        @JvmField var flags: Int = 0
        @JvmField var stationName: CharArray = CharArray(33)
        @JvmField var userName: CharArray = CharArray(21)
        @JvmField var domainName: CharArray = CharArray(18)
        @JvmField var logonTime: Long = 0
        @JvmField var connectTime: Long = 0
        @JvmField var disconnectTime: Long = 0
        @JvmField var lastInputTime: Long = 0
        @JvmField var currentTime: Long = 0
        @JvmField var incomingBytes: Int = 0
        @JvmField var outgoingBytes: Int = 0
        @JvmField var incomingFrames: Int = 0
        @JvmField var outgoingFrames: Int = 0
        @JvmField var incomingCompressedBytes: Int = 0
        @JvmField var outgoingCompressedBytes: Int = 0
    }

    /** SDK union 保留 Level1 的真实对齐，不能按硬编码偏移猜 sessionFlags。 */
    class SessionData : Union() {
        @JvmField var level1: SessionLevel1 = SessionLevel1()
    }

    @Structure.FieldOrder("level", "data")
    class SessionInfo : Structure {
        constructor() : super()
        constructor(pointer: Pointer) : super(pointer)
        @JvmField var level: Int = 0
        @JvmField var data: SessionData = SessionData()
    }
}

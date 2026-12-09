package org.cangnova.cangjie.test.ui.hooks

import org.cangnova.cangjie.test.ui.common.DesktopDiagnosticSnapshot

/** 有界诊断传输缓存：返回的 id 必须精确对应同一采样，异常通过独立 RPC 原样重抛。 */
internal class UiTestDiagnosticStore {
    private val snapshots = linkedMapOf<String, DesktopDiagnosticSnapshot>()

    @Synchronized
    fun publish(snapshot: DesktopDiagnosticSnapshot): String {
        snapshots[snapshot.id] = snapshot
        while (snapshots.size > 16) snapshots.remove(snapshots.keys.first())
        return snapshot.encode()
    }

    @Synchronized
    fun rethrowFailure(id: String) {
        val snapshot = checkNotNull(snapshots.remove(id)) { "Unknown or expired UI diagnostic snapshot: $id" }
        snapshot.rethrowFailures()
    }
}

/** 只有测试 hooks 使用这些 Win32 查询；borrowed handle 不关闭，OpenInputDesktop 的 owned handle 必须关闭。 */
internal object UiTestNativeDesktopQueries {
    private const val UOI_NAME = 2
    private const val DESKTOP_READOBJECTS = 1
    private const val ERROR_INSUFFICIENT_BUFFER = 122

    internal interface DesktopUser32 : com.sun.jna.win32.StdCallLibrary {
        fun GetProcessWindowStation(): com.sun.jna.Pointer?
        fun GetThreadDesktop(threadId: Int): com.sun.jna.Pointer?
        fun OpenInputDesktop(flags: Int, inherit: Boolean, access: Int): com.sun.jna.Pointer?
        fun GetUserObjectInformationW(handle: com.sun.jna.Pointer, index: Int, buffer: com.sun.jna.Pointer?, length: Int, needed: com.sun.jna.ptr.IntByReference): Boolean
        fun CloseDesktop(handle: com.sun.jna.Pointer): Boolean
    }

    private val user32: DesktopUser32 by lazy {
        com.sun.jna.Native.load("user32", DesktopUser32::class.java, com.sun.jna.win32.W32APIOptions.DEFAULT_OPTIONS)
    }

    fun capture(snapshot: DesktopDiagnosticSnapshot, prefix: String) {
        val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        snapshot.put("$prefix.supported", windows)
        if (!windows) return
        snapshot.observe("$prefix.pid") { Integer.toUnsignedLong(com.sun.jna.platform.win32.Kernel32.INSTANCE.GetCurrentProcessId()) }
        snapshot.observe("$prefix.threadId") { Integer.toUnsignedLong(com.sun.jna.platform.win32.Kernel32.INSTANCE.GetCurrentThreadId()) }
        snapshot.observe("$prefix.sessionId") {
            val value = com.sun.jna.ptr.IntByReference()
            if (!com.sun.jna.platform.win32.Kernel32.INSTANCE.ProcessIdToSessionId(
                    com.sun.jna.platform.win32.Kernel32.INSTANCE.GetCurrentProcessId(), value,
                )
            ) throw com.sun.jna.LastErrorException(com.sun.jna.Native.getLastError())
            Integer.toUnsignedLong(value.value)
        }
        snapshot.observe("$prefix.windowStation") { objectName(checkedHandle(user32.GetProcessWindowStation())) }
        snapshot.observe("$prefix.threadDesktop") {
            objectName(checkedHandle(user32.GetThreadDesktop(com.sun.jna.platform.win32.Kernel32.INSTANCE.GetCurrentThreadId())))
        }
        snapshot.observe("$prefix.inputDesktop") {
            withInputDesktop(::objectName)
        }
    }

    private fun <T> withInputDesktop(action: (com.sun.jna.Pointer) -> T): T {
        val desktop = checkedHandle(user32.OpenInputDesktop(0, false, DESKTOP_READOBJECTS))
        var failure: Throwable? = null
        try {
            return action(desktop)
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            if (!user32.CloseDesktop(desktop)) {
                val closeFailure = com.sun.jna.LastErrorException(com.sun.jna.Native.getLastError())
                if (failure != null) failure.addSuppressed(closeFailure) else throw closeFailure
            }
        }
    }

    private fun checkedHandle(handle: com.sun.jna.Pointer?): com.sun.jna.Pointer {
        if (handle == null || com.sun.jna.Pointer.nativeValue(handle) == 0L) {
            throw com.sun.jna.LastErrorException(com.sun.jna.Native.getLastError())
        }
        return handle
    }

    private fun objectName(handle: com.sun.jna.Pointer): String {
        val needed = com.sun.jna.ptr.IntByReference()
        val available = user32.GetUserObjectInformationW(handle, UOI_NAME, null, 0, needed)
        val error = com.sun.jna.Native.getLastError()
        if (!available && error != ERROR_INSUFFICIENT_BUFFER) throw com.sun.jna.LastErrorException(error)
        check(needed.value in 1..65536) { "Invalid Win32 object name buffer length: ${needed.value}" }
        return com.sun.jna.Memory(needed.value.toLong()).use { buffer ->
            if (!user32.GetUserObjectInformationW(handle, UOI_NAME, buffer, needed.value, needed)) {
                throw com.sun.jna.LastErrorException(com.sun.jna.Native.getLastError())
            }
            buffer.getWideString(0)
        }
    }
}

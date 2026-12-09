package org.cangnova.cangjie.test.ui


/** Driver 的远程服务映射：测试者以自己的 `@Remote` 接口实现类型安全的插件服务访问。 */
class IdeTestHooks internal constructor(private val session: IdeTestSession) {
    /** 注册可还原的 Given 操作；原进程退出后不向新进程发送旧夹具的清理 RPC。 */
    fun prepare(id: String, payload: String, cleanupPayload: String = "restore"): String {
        val result = invoke(id, payload)
        val pid = checkNotNull(session.diagnosticLaunch).starterPid
        session.onMethodClose("hook-$pid-$id") {
            if (session.diagnosticLaunch?.starterPid == pid) invoke(id, cleanupPayload)
        }
        return result
    }

    fun invoke(id: String, payload: String = "{}"): String {
        require(id.isNotBlank())
        val requestId = java.util.UUID.randomUUID().toString()
        var primary: Throwable? = null
        try {
            return session.driver.service(RemoteUiTestHookService::class)
                .invokeWithProjectReadDiagnostics(id, payload, requestId)
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            session.diagnostics.captureProjectReadExit(requestId, primary)
        }
    }

    fun registeredIds(): List<String> =
        session.driver.service(RemoteUiTestHookService::class).registeredIds().toList()
}

package org.cangnova.cangjie.test.ui

/** PER_CLASS 会话中的单方法资源域：先还原设置、释放 UI，再删除项目夹具。 */
internal class MethodScope(private val session: IdeTestSession) : AutoCloseable {
    private val resources = mutableListOf<AutoCloseable>()
    private val restorations = linkedMapOf<String, () -> Unit>()
    fun own(resource: AutoCloseable) { resources += resource }
    fun restoreOnce(key: String, restore: () -> Unit) { restorations.putIfAbsent(key, restore) }
    override fun close() {
        var failure: Throwable? = null
        fun clean(action: () -> Unit) {
            try { action() } catch (error: Throwable) {
                if (failure == null) failure = error else failure?.addSuppressed(error)
            }
        }
        if (session.isDiagnosticConnectionAlive) restorations.values.toList().asReversed().forEach { clean(it) }
        clean(session::resetMethodUi)
        resources.asReversed().forEach { clean(it::close) }
        restorations.clear()
        resources.clear()
        failure?.let { throw it }
    }
}

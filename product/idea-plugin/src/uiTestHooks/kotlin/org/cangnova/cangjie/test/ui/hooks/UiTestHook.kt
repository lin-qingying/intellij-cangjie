package org.cangnova.cangjie.test.ui.hooks

/**
 * 仅在 `uiTestHooks` 测试插件中注册的 IDE 内部 hook。
 * 参数和返回值使用字符串，保证可通过 Driver/JMX 远程边界传输。
 */
interface UiTestHook {
    /** 测试者在 `session.hooks.invoke(id, payload)` 中使用的稳定标识。 */
    val id: String

    /** 执行测试专用操作并返回字符串结果；建议使用 JSON 作为载荷格式。 */
    fun invoke(payload: String): String
}

package org.cangnova.cangjie.test.ui

/** 合并类级与方法级配置；INHERIT 明确区分默认启用注解和显式 PER_TEST 覆盖。 */
internal fun mergeIdeUiTestConfiguration(classAnnotation: IdeUiTest?, methodAnnotation: IdeUiTest?): IdeUiTest {
    val declared = classAnnotation ?: IdeUiTest()
    val inherited = IdeUiTest(
        reuse = declared.reuse.takeUnless { it == IdeSessionReuse.INHERIT } ?: IdeSessionReuse.PER_TEST,
        startupTimeoutSeconds = declared.startupTimeoutSeconds,
        projectPath = declared.projectPath,
        projectPathEnvironmentVariable = declared.projectPathEnvironmentVariable,
    )
    val method = methodAnnotation ?: return inherited
    return IdeUiTest(
        reuse = method.reuse.takeUnless { it == IdeSessionReuse.INHERIT } ?: inherited.reuse,
        startupTimeoutSeconds = method.startupTimeoutSeconds.takeUnless { it == IdeUiTest().startupTimeoutSeconds }
            ?: inherited.startupTimeoutSeconds,
        projectPath = method.projectPath.ifBlank { inherited.projectPath },
        projectPathEnvironmentVariable = method.projectPathEnvironmentVariable.ifBlank { inherited.projectPathEnvironmentVariable },
    )
}

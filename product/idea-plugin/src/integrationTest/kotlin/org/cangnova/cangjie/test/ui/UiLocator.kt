package org.cangnova.cangjie.test.ui

/** IntelliJ 窗口控件定位器。 */
sealed interface UiLocator {
    fun toXPath(): String

    data class AccessibleName(val value: String) : UiLocator {
        override fun toXPath(): String = "//*[@accessiblename=${xpathLiteral(value)}]"
    }

    data class VisibleText(val value: String) : UiLocator {
        override fun toXPath(): String = "//*[@text=${xpathLiteral(value)} or @visible_text=${xpathLiteral(value)}]"
    }

    data class ComponentType(val qualifiedName: String) : UiLocator {
        override fun toXPath(): String = com.intellij.driver.sdk.ui.xQuery { byType(qualifiedName) }
    }

    data class XQuery(val expression: String) : UiLocator {
        override fun toXPath(): String = expression
    }
}

internal fun xpathLiteral(value: String): String {
    if ('\'' !in value) return "'$value'"
    if ('"' !in value) return "\"$value\""
    val fragments = value.split('\'').joinToString(separator = ", \"'\", ") { "'$it'" }
    return "concat($fragments)"
}

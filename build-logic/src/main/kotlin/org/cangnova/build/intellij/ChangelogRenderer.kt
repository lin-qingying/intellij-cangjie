package org.cangnova.build.intellij

/**
 * 将根目录 CHANGELOG.md 中对应版本的变更说明渲染为 IntelliJ plugin.xml 可用的 HTML。
 *
 * 采用零外部依赖实现，确保与 Gradle 9+ 及 Configuration Cache 完全兼容。
 */
object ChangelogRenderer {
    private const val FALLBACK_NOTES = "No changes available"
    private val inlineTokenRegex = Regex("""`([^`]+)`|\[([^\]]+)]\((https?://[^)\s]+)\)""")

    private data class Section(
        val version: String,
        val isUnreleased: Boolean,
        val lines: MutableList<String> = mutableListOf(),
    )

    fun renderHtml(markdown: String, pluginVersion: String): String {
        if (markdown.isBlank()) return FALLBACK_NOTES

        val sections = parseSections(markdown)
        if (sections.isEmpty()) return FALLBACK_NOTES

        val normalizedVersion = normalizeVersion(pluginVersion)
        val baseVersion = normalizedVersion.substringBefore('-')

        val candidates = buildList {
            sections.firstOrNull { !it.isUnreleased && it.version.equals(normalizedVersion, ignoreCase = true) }
                ?.let(::add)
            if (baseVersion != normalizedVersion) {
                sections.firstOrNull { !it.isUnreleased && it.version.equals(baseVersion, ignoreCase = true) }
                    ?.let(::add)
            }
            sections.filterNot { it.isUnreleased }.forEach(::add)
        }.distinct()

        for (section in candidates) {
            val rendered = renderSectionBody(section.lines)
            if (rendered.isNotBlank()) {
                return rendered
            }
        }
        return FALLBACK_NOTES
    }

    private fun parseSections(markdown: String): List<Section> {
        val sections = mutableListOf<Section>()
        var current: Section? = null

        for (rawLine in markdown.split(Regex("\r?\n"))) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("## ") && !trimmed.startsWith("###")) {
                val heading = trimmed.removePrefix("##").trim()
                val version = extractVersion(heading)
                current = Section(
                    version = version,
                    isUnreleased = version.equals("Unreleased", ignoreCase = true),
                )
                sections.add(current)
            } else {
                current?.lines?.add(rawLine)
            }
        }
        return sections
    }

    private fun extractVersion(heading: String): String {
        val token = if (heading.startsWith("[")) {
            heading.substringAfter("[").substringBefore("]").trim()
        } else {
            heading.substringBefore(" ").trim()
        }
        return normalizeVersion(token)
    }

    private fun normalizeVersion(version: String): String {
        val trimmed = version.trim()
        return if (trimmed.length > 1 && (trimmed[0] == 'v' || trimmed[0] == 'V') && trimmed[1].isDigit()) {
            trimmed.substring(1)
        } else {
            trimmed
        }
    }

    private fun renderSectionBody(lines: List<String>): String {
        val result = StringBuilder()
        var pendingHeading: String? = null
        var inList = false

        fun flushHeading() {
            pendingHeading?.let { heading ->
                result.append("<h3>").append(renderInline(heading)).append("</h3>\n")
                pendingHeading = null
            }
        }

        fun closeList() {
            if (inList) {
                result.append("</ul>\n")
                inList = false
            }
        }

        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) {
                closeList()
                continue
            }

            if (trimmed.startsWith("### ")) {
                closeList()
                pendingHeading = trimmed.removePrefix("###").trim()
                continue
            }

            if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                flushHeading()
                if (!inList) {
                    result.append("<ul>\n")
                    inList = true
                }
                val itemText = trimmed.substring(2).trim()
                result.append("  <li>").append(renderInline(itemText)).append("</li>\n")
                continue
            }

            closeList()
            flushHeading()
            result.append("<p>").append(renderInline(trimmed)).append("</p>\n")
        }

        closeList()
        return result.toString().trim()
    }

    private fun renderInline(text: String): String {
        val sb = StringBuilder()
        var lastIndex = 0
        for (match in inlineTokenRegex.findAll(text)) {
            if (match.range.first > lastIndex) {
                sb.append(escapeHtml(text.substring(lastIndex, match.range.first)))
            }
            val code = match.groups[1]?.value
            val linkText = match.groups[2]?.value
            val linkUrl = match.groups[3]?.value
            when {
                code != null -> {
                    sb.append("<code>").append(escapeHtml(code)).append("</code>")
                }
                linkText != null && linkUrl != null -> {
                    sb.append("<a href=\"")
                        .append(escapeHtmlAttr(linkUrl))
                        .append("\">")
                        .append(escapeHtml(linkText))
                        .append("</a>")
                }
            }
            lastIndex = match.range.last + 1
        }
        if (lastIndex < text.length) {
            sb.append(escapeHtml(text.substring(lastIndex)))
        }
        return sb.toString()
    }

    private fun escapeHtml(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                else -> append(ch)
            }
        }
    }

    private fun escapeHtmlAttr(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> append(ch)
            }
        }
    }
}

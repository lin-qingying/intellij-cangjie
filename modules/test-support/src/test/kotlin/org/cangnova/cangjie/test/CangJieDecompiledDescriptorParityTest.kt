package org.cangnova.cangjie.test

import org.junit.Test
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 锁定 `.cjo` 两份描述符的注册集合一致，防止 IDE 描述符随主仓演进漂移。
 *
 * 主仓 `:analysis:decompiled` 的 `META-INF/analysis-api/cangjie-analysis-decompiled.xml` 与 IDE 仓
 * `modules/ide/base` 的 `META-INF/cangjie-decompiled.xml` 在源码层各自注册整套 `.cjo` 扩展点、
 * stub builder、decompiler、view provider 工厂与 project services；运行期二者互斥（IDE 只加载自己的
 * `META-INF/plugin.xml`，include 链不含主仓描述符）。这里把“互斥”变成可执行约束：
 * 1. 测试类路径上没有任何 IDE 侧描述符通过 `xi:include` 引用主仓描述符；
 * 2. IDE 侧描述符里 `cjoFileDecompiler` 与 `BuiltinsVirtualFileProvider` 各只注册一次；
 * 3. 两份描述符的注册集合相同，只有 provider 实现与 IDE 独有的 `filetype.stubBuilder` /
 *    `stubElementTypeHolder` 允许不同。
 *
 * 描述符以类路径资源方式读取（IDE 侧是资源目录，主仓侧是复合构建替换进来的项目资源），不依赖 jar 解包。
 */
class CangJieDecompiledDescriptorParityTest {
    /**
     * IDE 侧描述符不得引用主仓 `.cjo` 描述符。
     *
     * 主仓描述符之间互引（`cangjie-analysis-api-cfir.xml` -> `cangjie-analysis-decompiled.xml`）是主仓自己的事；
     * 约束只在 IDE 侧描述符集合与其可达 include 图上成立。
     */
    @Test
    fun ideDescriptorsNeverIncludeMainDecompiledDescriptor() {
        val ideDescriptors = ideDescriptorResources()
        assertTrue(IDE_DESCRIPTOR in ideDescriptors, "`$IDE_DESCRIPTOR` must be on the test classpath, got $ideDescriptors")

        val reachableFromIde = includeClosure(ideDescriptors)
        assertTrue(MAIN_DESCRIPTOR !in reachableFromIde, "IDE descriptors must not reach `$MAIN_DESCRIPTOR`, reached=$reachableFromIde")

        val referencing = ideDescriptors.filter { descriptor ->
            includesOf(descriptor).any { include -> resolveHref(include.getAttribute("href")) == MAIN_DESCRIPTOR }
        }
        assertTrue(referencing.isEmpty(), "IDE descriptors must not include `$MAIN_DESCRIPTOR`, but found in $referencing")
    }

    /**
     * IDE 侧描述符中 `.cjo` decompiler 与 builtins provider 只有一个实现，避免双注册。
     */
    @Test
    fun cjoRegistrationsAppearExactlyOnceInIdeDescriptors() {
        val registrations = ideDescriptorResources().mapNotNull(::parse).flatMap { descriptor -> descriptor.registrations }

        val decompilers = registrations.filter { it.tag == "cjoFileDecompiler" }
        assertEquals(1, decompilers.size, "`cjoFileDecompiler` must be registered exactly once, got $decompilers")

        val providers = registrations.filter {
            it.tag == "applicationService" && it.attributes["serviceInterface"] == BUILTINS_PROVIDER_INTERFACE
        }
        assertEquals(
            1,
            providers.size,
            "`BuiltinsVirtualFileProvider` must be registered exactly once, got $providers",
        )
    }

    /**
     * 两份描述符的注册集合一致：IDE 去掉独有的 stubBuilder / stubElementTypeHolder 与 provider 实现差异后，
     * 与主仓描述符逐项相等。
     */
    @Test
    fun ideDescriptorMirrorsMainDescriptorRegistrations() {
        val main = assertNotNull(parse(MAIN_DESCRIPTOR), "`$MAIN_DESCRIPTOR` must be on the test classpath")
        val ide = assertNotNull(parse(IDE_DESCRIPTOR), "`$IDE_DESCRIPTOR` must be on the test classpath")

        assertEquals(main.extensionPoints, ide.extensionPoints, "extension point declarations must stay identical")

        val mainRegistrations = main.registrations.map(::normalize).toSet()
        val ideRegistrations = ide.registrations.filterNot { it.tag in IDE_ONLY_TAGS }.map(::normalize).toSet()
        assertEquals(
            mainRegistrations,
            ideRegistrations,
            "IDE descriptor registrations drifted from the main descriptor; onlyInMain=${mainRegistrations - ideRegistrations} onlyInIde=${ideRegistrations - mainRegistrations}",
        )
    }

    // ------------------------------------------------------------------ 模型

    /** 一条注册项：标签名加自身属性。 */
    private data class Registration(val tag: String, val attributes: Map<String, String>)

    /** 一份描述符的解析结果。 */
    private data class Descriptor(val extensionPoints: Set<Registration>, val registrations: List<Registration>)

    // ------------------------------------------------------------------ 类路径

    /**
     * IDE 侧描述符集合：测试宿主插件描述符 `META-INF/plugin.xml` 引用的生产描述符
     * （`xi:include` 的 href；`<module name="..."/>` 形态作为兼容回退），加上它们各自的 `xi:include` 闭包。
     *
     * 不能把类路径上所有 META-INF 目录下的 .xml 描述符都算作 IDE 侧：主仓分析层自己的描述符
     * （analysis-api 目录下的那些）与第三方 jar 的 maven 元数据也在类路径上，它们之间的互引与 IDE 无关。
     */
    private fun ideDescriptorResources(): Set<String> {
        val host = assertNotNull(
            parseDocument(TEST_HOST_DESCRIPTOR),
            "`$TEST_HOST_DESCRIPTOR` must be on the test classpath",
        )
        val included = includesOf(TEST_HOST_DESCRIPTOR)
            .map { include -> resolveHref(include.getAttribute("href")) }
            .filter { it.isNotEmpty() }
        val moduleNames = host.getElementsByTagName("module").asElements()
            .map { it.getAttribute("name").trim() }
            .filter { it.isNotEmpty() }
        assertTrue(
            included.isNotEmpty() || moduleNames.isNotEmpty(),
            "test-support plugin must reference production descriptors (xi:include hrefs or content modules)",
        )
        val roots = included.ifEmpty { moduleNames.map { "$it.xml" } }
        return includeClosure(roots)
    }

    // ------------------------------------------------------------------ 解析

    /** 解析单份描述符：`<extensionPoints>` 与 `<extensions>` 两块。 */
    private fun parse(path: String): Descriptor? {
        val document = parseDocument(path) ?: return null
        val extensionPoints = document.getElementsByTagName("extensionPoint").asElements().map { it.toRegistration() }.toSet()
        val registrations = document.getElementsByTagName("extensions").asElements().flatMap { extensions ->
            extensions.childElements().map { it.toRegistration() }
        }
        return Descriptor(extensionPoints, registrations)
    }

    /** 从给定描述符集合出发递归解析 `xi:include`，返回可达的类路径资源路径集合。 */
    private fun includeClosure(roots: Collection<String>): Set<String> {
        val reachable = linkedSetOf<String>()
        val queue = ArrayDeque(roots)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!reachable.add(current)) continue
            includesOf(current)
                .map { include -> resolveHref(include.getAttribute("href")) }
                .filter { it.isNotEmpty() }
                .forEach(queue::addLast)
        }
        return reachable
    }

    /** 取出某份描述符中的全部 `xi:include` 元素。 */
    private fun includesOf(path: String): List<Element> {
        val document = parseDocument(path) ?: return emptyList()
        return document.getElementsByTagName("include").asElements() +
            document.getElementsByTagNameNS(XINCLUDE_NAMESPACE, "include").asElements()
    }

    /**
     * 读取并解析类路径上的 XML 描述符。
     *
     * 类路径上 `META-INF/` 下的 XML 不全是插件描述符，解析失败的一律跳过，不让单个杂项文件毁掉整条约束。
     */
    private fun parseDocument(path: String): org.w3c.dom.Document? {
        val url = javaClass.classLoader.getResource(path) ?: return null
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        return try {
            url.openStream().use { stream -> factory.newDocumentBuilder().parse(stream) }
        } catch (_: org.xml.sax.SAXException) {
            null
        } catch (_: java.io.IOException) {
            null
        }
    }

    /** 把 include 的 `href` 解析为类路径资源路径。 */
    private fun resolveHref(href: String): String {
        val trimmed = href.trim()
        return if (trimmed.startsWith("/")) trimmed.removePrefix("/") else "META-INF/${trimmed.removePrefix("./")}"
    }

    /**
     * 归一化注册项：
     * - builtins provider 的实现类是宿主差异（CLI / IDE 各自实现），只保留接口；
     * - 属性顺序与“只写 serviceImplementation”的简写不影响注册语义，按 serviceInterface 归一。
     */
    private fun normalize(registration: Registration): Registration {
        if (registration.attributes["serviceInterface"] != BUILTINS_PROVIDER_INTERFACE) return registration
        return registration.copy(attributes = mapOf("serviceInterface" to BUILTINS_PROVIDER_INTERFACE))
    }

    /** 把 XML 元素折叠为“标签 + 自身属性”。 */
    private fun Element.toRegistration(): Registration {
        val result = linkedMapOf<String, String>()
        val nodeAttributes = attributes
        for (index in 0 until nodeAttributes.length) {
            val attribute = nodeAttributes.item(index)
            result[attribute.nodeName] = attribute.nodeValue.orEmpty()
        }
        return Registration(tagName, result)
    }

    /** 取出节点列表中的所有元素节点。 */
    private fun org.w3c.dom.NodeList.asElements(): List<Element> = (0 until length).mapNotNull { item(it) as? Element }

    /** 取出元素的所有元素子节点。 */
    private fun Element.childElements(): List<Element> {
        val result = mutableListOf<Element>()
        for (index in 0 until childNodes.length) {
            (childNodes.item(index) as? Element)?.let(result::add)
        }
        return result
    }

    // ------------------------------------------------------------------ 常量

    private companion object {
        /** XInclude 命名空间。 */
        const val XINCLUDE_NAMESPACE = "http://www.w3.org/2001/XInclude"

        /** 主仓 `.cjo` 描述符在类路径上的位置。 */
        const val MAIN_DESCRIPTOR = "META-INF/analysis-api/cangjie-analysis-decompiled.xml"

        /** IDE `.cjo` 描述符在类路径上的位置。 */
        const val IDE_DESCRIPTOR = "META-INF/cangjie-decompiled.xml"

        /** 测试宿主插件描述符；IDE 侧描述符集合从这里引用的生产描述符出发。 */
        const val TEST_HOST_DESCRIPTOR = "META-INF/plugin.xml"

        /** 只允许 IDE 侧多出的注册项。 */
        val IDE_ONLY_TAGS = setOf("stubElementTypeHolder")

        /** builtins provider 的服务接口。 */
        const val BUILTINS_PROVIDER_INTERFACE = "org.cangnova.cangjie.analysis.decompiled.psi.BuiltinsVirtualFileProvider"
    }
}

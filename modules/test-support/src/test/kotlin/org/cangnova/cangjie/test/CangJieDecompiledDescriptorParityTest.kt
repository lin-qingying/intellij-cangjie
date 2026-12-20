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
 *
 * 同类约束同样适用于 Analysis API 描述符对：主仓 `cangjie-analysis-api-cfir.xml` 与 IDE 仓
 * `cangjie-ide-analysis-api-cfir.xml` 也是一份手抄镜像，见 [ideAnalysisCfirDescriptorMirrorsMainDescriptor]。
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
        val ideRegistrations = ide.registrations
            .filterNot { it.tag in IDE_ONLY_TAGS }
            .filterNot { registration -> registrationKey(registration) in IDE_ONLY_DECOMPILED_REGISTRATIONS }
            .map(::normalize)
            .toSet()
        assertEquals(
            mainRegistrations,
            ideRegistrations,
            "IDE descriptor registrations drifted from the main descriptor; onlyInMain=${mainRegistrations - ideRegistrations} onlyInIde=${ideRegistrations - mainRegistrations}",
        )
    }

    // ------------------------------------------------------------------ Analysis API 描述符对

    /**
     * Analysis API 描述符对不得漂移：主仓注册的能力 IDE 侧必须逐项有对应项。
     *
     * 为什么需要这条约束：IDE 侧 `cangjie-ide-analysis-api-cfir.xml` 是主仓
     * `cangjie-analysis-api-cfir.xml` 的**手抄镜像**而非 `xi:include`（IDE 需要专属的
     * `CaIdePlatformSettings` / OpenTelemetry 后端，且不能透传 CLI 专用的 decompiled 服务）。
     * 手抄必然漂移，而漂移的表现是静默的：headless 的 analysis 测试加载主仓描述符，全绿；
     * IDE 沙箱加载 IDE 描述符，能力缺失。
     *
     * 真实事故：`CaCfirCDocReference$Provider` 曾只在主仓注册。`CDocName.getReferences()` 的唯一
     * 来源是按 `elementClass` 分发的 contributor，而 `CaCfirSimpleNameReference$Provider` 的
     * `elementClass` 是 `CjSimpleNameExpression`，不覆盖 `CDocName`，于是 IDE 里文档注释链接全部失效，
     * 但 `AnalysisApiCDocTest` 三条用例仍然通过。
     *
     * 反向不约束：IDE 可以多出 IDE 专属注册，但必须落在 [IDE_ONLY_ANALYSIS_CFIR_REGISTRATIONS] 里，
     * 避免“顺手多加一条”绕过本用例。
     */
    @Test
    fun ideAnalysisCfirDescriptorMirrorsMainDescriptor() {
        val main = assertNotNull(
            parse(MAIN_ANALYSIS_CFIR_DESCRIPTOR),
            "`$MAIN_ANALYSIS_CFIR_DESCRIPTOR` must be on the test classpath",
        )
        val ide = assertNotNull(
            parse(IDE_ANALYSIS_CFIR_DESCRIPTOR),
            "`$IDE_ANALYSIS_CFIR_DESCRIPTOR` must be on the test classpath",
        )

        val mainRegistrations = main.registrations.map(::registrationKey).toSet()
        val ideRegistrations = ide.registrations.map(::registrationKey).toSet()

        val normalizedIdeRegistrations = ideRegistrations.map { key ->
            IDE_ANALYSIS_CFIR_WRAPPER_EQUIVALENTS[key] ?: key
        }.toSet()

        val onlyInMain = mainRegistrations - normalizedIdeRegistrations
        assertTrue(
            onlyInMain.isEmpty(),
            "IDE Analysis API 描述符漏注册了主仓能力，沙箱会静默缺功能：" +
                onlyInMain.joinToString(separator = "\n  ", prefix = "\n  "),
        )

        val onlyInIde = normalizedIdeRegistrations - mainRegistrations
        val unexpectedIdeOnly = onlyInIde.filterNot { key -> key in IDE_ONLY_ANALYSIS_CFIR_REGISTRATIONS }
        assertTrue(
            unexpectedIdeOnly.isEmpty(),
            "IDE Analysis API 描述符出现了未经登记的 IDE 专属项；若确实需要，请加入 " +
                "IDE_ONLY_ANALYSIS_CFIR_REGISTRATIONS 并说明理由：" +
                unexpectedIdeOnly.joinToString(separator = "\n  ", prefix = "\n  "),
        )

        assertEquals(
            main.extensionPoints,
            ide.extensionPoints,
            "Analysis API 描述符的 extension point 声明必须逐项一致",
        )
    }

    /**
     * 注册项的去重标识：`实现类 / 服务接口 / 扩展点名`，忽略属性书写顺序。
     *
     * 与 [normalize] 的区别：这里不折叠 builtins provider，因为 Analysis API 描述符对必须逐项对齐，
     * 任何实现类差异都属于漂移。
     *
     * 不把标识再包成 `Registration` 再比较：那样会让 `"key"` 这个属性名本身参与相等性，
     * 所有条目退化成同一个值，漏注册就永远检不出来。
     *
     * `registryKey` 这类没有上述属性的条目退化为「标签 + 全部属性」：两侧逐字相同才算匹配，
     * 真实差异会以带属性的形式暴露出来，而不是被折叠成一个空 key。
     */
    private fun registrationKey(registration: Registration): String =
        registration.attributes["implementation"]
            ?: registration.attributes["implementationClass"]
            ?: registration.attributes["serviceInterface"]
            ?: registration.attributes["serviceImplementation"]
            ?: registration.attributes["qualifiedName"]
            ?: "${registration.tag}:${registration.attributes.toSortedMap()}"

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

        /** 主仓 Analysis API (CFIR) 描述符在类路径上的位置。 */
        const val MAIN_ANALYSIS_CFIR_DESCRIPTOR = "META-INF/analysis-api/cangjie-analysis-api-cfir.xml"

        /** IDE Analysis API (CFIR) 描述符在类路径上的位置。 */
        const val IDE_ANALYSIS_CFIR_DESCRIPTOR = "META-INF/cangjie-ide-analysis-api-cfir.xml"

        /**
         * Analysis API 描述符对里允许 IDE 侧独有的注册项。
         *
         * 键取 [registrationKey] 的口径（优先 `serviceInterface`，其次 `implementation`）。
         * 每一项都必须是“IDE 宿主确实需要、headless 主仓不需要”的，而不是把漂移登记成白名单：
         * - `CaPlatformSettings` → IDE 用 `CaIdePlatformSettings`（库声明走 STUBS）；主仓描述符不注册该服务，
         *   改由 standalone 装配与测试 configurator 各自提供；
         * - `CangJieOpenTelemetryProvider`（实现 `CangJieGlobalOpenTelemetryProvider`）→ IDE 复用平台已初始化的
         *   全局 OpenTelemetry 实例，headless 侧没有该实例；
         * - `CaIdeStatisticsStartupActivity` → 工程打开后启动统计收集，属于 IDE 生命周期。
         */
        val IDE_ONLY_ANALYSIS_CFIR_REGISTRATIONS = setOf(
            "org.cangnova.cangjie.analysis.api.platform.CaPlatformSettings",
            "org.cangnova.cangjie.analysis.api.platform.statistics.CangJieOpenTelemetryProvider",
            "org.cangnova.cangjie.ide.base.analysisApiPlatform.CaIdeStatisticsStartupActivity",
        )

        /**
         * IDE 侧按语义引擎开关（CFIR / LSP）包装主仓 reference provider 的等价映射：
         * 包装实现在 CFIR 引擎开启时直接委托主仓 provider，语义等价于主仓对应注册项。
         */
        val IDE_ANALYSIS_CFIR_WRAPPER_EQUIVALENTS = mapOf(
            "org.cangnova.cangjie.ide.base.analysisApiPlatform.CangJieEngineAwareCfirSimpleNameReferenceProvider" to
                "org.cangnova.cangjie.analysis.api.cfir.references.CaCfirSimpleNameReference\$Provider",
            "org.cangnova.cangjie.ide.base.analysisApiPlatform.CangJieEngineAwareCfirCDocReferenceProvider" to
                "org.cangnova.cangjie.analysis.api.cfir.references.CaCfirCDocReference\$Provider",
        )

        /**
         * IDE 宿主在 `cangjie-decompiled.xml` 中额外承载的 Stub 索引写入/查询服务：
         * 属于 IDE 符号索引子系统，headless 主仓 decompiled 描述符不注册这些服务。
         */
        val IDE_ONLY_DECOMPILED_REGISTRATIONS = setOf(
            "org.cangnova.cangjie.psi.stubs.elements.StubIndexService",
            "org.cangnova.cangjie.analysis.api.platform.index.CaSymbolIndexQueryService",
        )

        /** 测试宿主插件描述符；IDE 侧描述符集合从这里引用的生产描述符出发。 */
        const val TEST_HOST_DESCRIPTOR = "META-INF/plugin.xml"

        /** 只允许 IDE 侧多出的注册项。 */
        val IDE_ONLY_TAGS = setOf("stubElementTypeHolder", "stubIndex")

        /** builtins provider 的服务接口。 */
        const val BUILTINS_PROVIDER_INTERFACE = "org.cangnova.cangjie.analysis.decompiled.psi.BuiltinsVirtualFileProvider"
    }
}

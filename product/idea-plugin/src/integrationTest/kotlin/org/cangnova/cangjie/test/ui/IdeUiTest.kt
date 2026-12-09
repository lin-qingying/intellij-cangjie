package org.cangnova.cangjie.test.ui

import com.intellij.ide.starter.driver.engine.BackgroundRun
import com.intellij.ide.starter.driver.engine.runIdeWithDriver
import com.intellij.ide.starter.ide.IdeProductProvider
import com.intellij.ide.starter.ide.installer.ExistingIdeInstaller
import com.intellij.ide.starter.models.TestCase
import com.intellij.ide.starter.plugins.PluginConfigurator
import com.intellij.ide.starter.project.LocalProjectInfo
import com.intellij.ide.starter.project.NoProject
import com.intellij.ide.starter.runner.Starter
import org.junit.jupiter.api.extension.AfterAllCallback
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import org.junit.jupiter.api.extension.ParameterContext
import org.junit.jupiter.api.extension.ParameterResolutionException
import org.junit.jupiter.api.extension.ParameterResolver
import java.io.File
import java.nio.file.Path
import java.nio.file.Files
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.Properties
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** UI 会话生命周期。每个测试方法默认启动独立 IDEA；PER_CLASS 只在显式配置时复用。 */
enum class IdeSessionReuse {
    INHERIT,
    PER_TEST,
    PER_CLASS,
}

/**
 * 为测试类或测试方法启用真实 IDEA UI 测试，并由 JUnit 注入 [IdeTestSession]。
 * IDEA 版本和插件包由 `testIdeUi` Gradle 任务提供，测试者只需编排要调用的 API。
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@ExtendWith(IdeUiTestExtension::class)
@Execution(ExecutionMode.SAME_THREAD)
annotation class IdeUiTest(
    val reuse: IdeSessionReuse = IdeSessionReuse.INHERIT,
    val startupTimeoutSeconds: Long = 240,
    val projectPath: String = "",
    val projectPathEnvironmentVariable: String = "",
)

/** 为 JUnit 5 测试方法启动和清理真实 IDEA，并通过参数注入会话 API。 */
class IdeUiTestExtension : BeforeEachCallback, AfterEachCallback, AfterAllCallback, ParameterResolver {

    override fun beforeEach(context: ExtensionContext) {
        val configuration = configuration(context)
        val invocation = invocation(context)
        context.getStore(NAMESPACE).put(INVOCATION_KEY, invocation)
        if (configuration.reuse == IdeSessionReuse.PER_CLASS) {
            val classStore = classStore(context)
            val classSessionResource = classStore.get(CLASS_SESSION_KEY, ClassSessionResource::class.java)
            if (classSessionResource == null) {
                classStore.put(CLASS_SESSION_KEY, ClassSessionResource(startSession(configuration, invocation)))
            } else {
                classSessionResource.session.updateArtifactRoot(invocation.artifactRoot)
            }
        } else {
            context.getStore(NAMESPACE).put(METHOD_SESSION_KEY, startSession(configuration, invocation))
        }
        checkNotNull(session(context)).beginMethod()
    }

    override fun afterEach(context: ExtensionContext) {
        val failure = context.executionException.orElse(null)
        val activeSession = session(context)
        val configuration = configuration(context)
        val invocation = context.getStore(NAMESPACE).get(INVOCATION_KEY, UiTestInvocation::class.java)
        var lifecycleFailure: Throwable? = null
        try {
            if (failure != null && activeSession != null) {
                try {
                    activeSession.diagnostics.captureFailure(failure, invocation?.testName ?: activeSession.testName)
                } catch (diagnosticFailure: Throwable) {
                    failure.addSuppressed(diagnosticFailure)
                }
            }
        } finally {
            try {
                activeSession?.endMethod()
            } catch (scopeFailure: Throwable) {
                if (failure != null) failure.addSuppressed(scopeFailure) else lifecycleFailure = scopeFailure
            }
            if (configuration.reuse == IdeSessionReuse.PER_TEST) {
                try {
                    context.getStore(NAMESPACE).remove(METHOD_SESSION_KEY, IdeTestSession::class.java)?.close()
                } catch (closeFailure: Throwable) {
                    if (failure != null) failure.addSuppressed(closeFailure)
                    else if (lifecycleFailure == null) lifecycleFailure = closeFailure
                    else lifecycleFailure?.addSuppressed(closeFailure)
                }
            }
            context.getStore(NAMESPACE).remove(INVOCATION_KEY)
        }
        lifecycleFailure?.let { throw it }
    }

    override fun afterAll(context: ExtensionContext) {
        val classStore = classStore(context)
        classStore.remove(CLASS_SESSION_KEY, ClassSessionResource::class.java)?.session?.close()
    }

    override fun supportsParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Boolean =
        parameterContext.parameter.type == IdeTestSession::class.java

    override fun resolveParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Any =
        session(extensionContext)
            ?: throw ParameterResolutionException("IdeTestSession has not been started for this test")

    private fun session(context: ExtensionContext): IdeTestSession? {
        val configuration = configuration(context)
        return if (configuration.reuse == IdeSessionReuse.PER_CLASS) {
            classStore(context)
                .get(CLASS_SESSION_KEY, ClassSessionResource::class.java)
                ?.session
        } else {
            context.getStore(NAMESPACE).get(METHOD_SESSION_KEY, IdeTestSession::class.java)
        }
    }

    private fun configuration(context: ExtensionContext): IdeUiTest = mergeIdeUiTestConfiguration(
        context.testClass.orElseThrow().getAnnotation(IdeUiTest::class.java),
        context.testMethod.orElse(null)?.getAnnotation(IdeUiTest::class.java),
    )

    private fun classStore(context: ExtensionContext): ExtensionContext.Store {
        val testClass = context.testClass.orElseThrow()
        val classContext = generateSequence(context) { extensionContext ->
            extensionContext.parent.orElse(null)
        }.firstOrNull { extensionContext -> extensionContext.element.orElse(null) == testClass }
            ?: error("JUnit did not expose a class-level context for ${testClass.name}")
        return classContext.getStore(NAMESPACE)
    }

    private fun startSession(
        configuration: IdeUiTest,
        invocation: UiTestInvocation,
    ): IdeTestSession {
        require(configuration.startupTimeoutSeconds > 0) { "startupTimeoutSeconds must be positive" }
        val testName = invocation.testName
        val version = requiredProperty("cangjie.ui.test.ide.version")
        val installedIde = Path.of(requiredProperty("cangjie.ui.test.ide.path"))
        val hostPlugin = Path.of(requiredProperty("path.to.build.plugin"))
        val pluginDependencies = requiredProperty("cangjie.ui.test.plugin.dependencies")
            .split(File.pathSeparator)
            .filter(String::isNotBlank)
            .map(Path::of)
        val hooksPlugin = Path.of(requiredProperty("cangjie.ui.test.hooks.plugin"))
        val allowedSandboxRoot = Path.of(requiredProperty("cangjie.ui.test.sandbox.root"))
            .toAbsolutePath()
            .normalize()
        val artifactRoot = invocation.artifactRoot
        val sandboxDirectories = CopyOnWriteArrayList<IdeTestSandbox>()
        var launchNumber = 0

        fun launch(projectPath: Path?): BackgroundRun {
            IdeTestDiagnostics.requireStarterScreenshotPolicy()
            launchNumber++
            val projectInfo = projectPath?.let(::LocalProjectInfo) ?: NoProject
            val ideInfo = IdeProductProvider.IU.copy(
                buildNumber = version,
                version = version,
                getInstaller = { ExistingIdeInstaller(installedIde) },
            )
            val testCase = TestCase(ideInfo, projectInfo)
            // 原生库从 system/tmp 加载；保留独立 UUID 身份，同时控制 Windows 原生路径长度。
            val starterName = "cj-ui-${invocation.runId.toString().take(8)}-$launchNumber"
            val ideContext = Starter.newContext(testName = starterName, testCase = testCase)
            val paths = ideContext.paths
            val sandbox = IdeTestSandbox(
                root = paths.testHome.toAbsolutePath().normalize(),
                configDirectory = paths.configDir.toAbsolutePath().normalize(),
                systemDirectory = paths.systemDir.toAbsolutePath().normalize(),
                pluginsDirectory = paths.pluginsDir.toAbsolutePath().normalize(),
            )
            require(sandbox.root.startsWith(allowedSandboxRoot) && sandbox.root != allowedSandboxRoot) {
                "Starter sandbox must be a child of $allowedSandboxRoot, but was ${sandbox.root}"
            }
            require(
                listOf(sandbox.configDirectory, sandbox.systemDirectory, sandbox.pluginsDirectory)
                    .all { it.startsWith(sandbox.root) },
            ) {
                "Starter config, system, and plugin directories must stay under ${sandbox.root}"
            }
            sandboxDirectories += sandbox
            val pluginConfigurator = PluginConfigurator(ideContext)
            pluginDependencies.forEach(pluginConfigurator::installPluginFromPath)
            pluginConfigurator.installPluginFromPath(hostPlugin)
            pluginConfigurator.installPluginFromPath(hooksPlugin)
            return ideContext.runIdeWithDriver {
                if (!IdeTestDiagnostics.screenshotsEnabled) {
                    addVMOptionsPatch { clearSystemProperty("ide.performance.screenshot") }
                }
                sandbox.diagnosticLogDirectory = logsDir.toAbsolutePath().normalize()
            }.also { run ->
                Files.writeString(sandbox.root.resolve("owner.pid"), run.process.id.toString(), UTF_8)
            }
        }

        val initialProject = configuration.projectPathEnvironmentVariable
            .takeIf(String::isNotBlank)
            ?.let(System::getenv)
            ?.takeIf(String::isNotBlank)
            ?.let(::resolveProjectPath)
            ?: configuration.projectPath.takeIf(String::isNotBlank)?.let(::resolveProjectPath)
        val session = IdeTestSession(
            testName,
            version,
            artifactRoot,
            configuration.startupTimeoutSeconds,
            ::launch,
            sandboxDirectories,
        )
        try {
            session.start(initialProject)
        } catch (failure: Throwable) {
            try {
                session.diagnostics.captureFailure(failure, testName)
            } catch (diagnosticFailure: Throwable) {
                if (failure.suppressed.none { it === diagnosticFailure }) failure.addSuppressed(diagnosticFailure)
            }
            runCatching(session::close).onFailure(failure::addSuppressed)
            throw failure
        }
        return session
    }

    private fun invocation(context: ExtensionContext): UiTestInvocation {
        val className = context.testClass.orElseThrow().name
        val methodName = context.testMethod.map { it.name }.orElse("class")
        val runId = UUID.randomUUID()
        val testName = "$className#$methodName"
        val hash = MessageDigest.getInstance("SHA-256").digest(testName.toByteArray(UTF_8))
            .take(4).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val artifactRoot = Path.of(requiredProperty("cangjie.ui.test.artifact.dir"))
            .resolve("ui-$hash-${runId.toString().take(8)}")
            .toAbsolutePath()
            .normalize()
        Files.createDirectories(artifactRoot)
        Files.newBufferedWriter(artifactRoot.resolve("invocation.properties"), UTF_8).use { writer ->
            Properties().apply {
                setProperty("test.class", className)
                setProperty("test.method", methodName)
                setProperty("test.runId", runId.toString())
            }.store(writer, "UI test invocation")
        }
        return UiTestInvocation(testName, artifactRoot, runId)
    }

    private fun resolveProjectPath(path: String): Path {
        val configured = Path.of(path)
        val resolved = if (configured.isAbsolute) configured else Path.of(System.getProperty("user.dir")).resolve(configured)
        require(resolved.toFile().isDirectory) { "UI test project directory does not exist: $resolved" }
        return resolved.toAbsolutePath().normalize()
    }

    private fun requiredProperty(name: String): String =
        System.getProperty(name)?.takeIf(String::isNotBlank)
            ?: error("Missing Gradle UI test system property: $name")

    private companion object {
        val NAMESPACE: ExtensionContext.Namespace = ExtensionContext.Namespace.create(IdeUiTestExtension::class.java)
        const val METHOD_SESSION_KEY = "method-session"
        const val CLASS_SESSION_KEY = "class-session"
        const val INVOCATION_KEY = "test-invocation"
    }

    private data class UiTestInvocation(
        val testName: String,
        val artifactRoot: Path,
        val runId: UUID,
    )

    /** 让类级 Store 在类上下文关闭时回收会话，包括扩展仅注册在测试方法上的场景。 */
    private class ClassSessionResource(
        val session: IdeTestSession,
    ) : ExtensionContext.Store.CloseableResource {
        override fun close() = session.close()
    }
}

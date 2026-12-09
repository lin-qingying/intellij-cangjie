package org.cangnova.cangjie.test.ui

import java.nio.file.Files
import java.nio.file.Path

/** 供测试者构造的临时 IDEA 项目目录。 */
class IdeProjectFixture private constructor(private val session: IdeTestSession, val root: Path) : AutoCloseable {
    private var sdkHome: Path? = null

    internal fun initializeCangJie(name: String) {
        require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")))
        writeFile("cjpm.toml", """
            [package]
            name = "$name"
            version = "0.1.0"
            src-dir = "src"
            target-dir = "target"
            output-type = "executable"
        """.trimIndent() + "\n")
        writeFile("src/main.cj", "package $name\n\nfunc uiValue(): Int64 { return 42 }\n\nmain(): Int64 { return uiValue() }\n")
        val stdlib = Path.of(checkNotNull(System.getProperty("cangjie.ui.test.stdlib.dir")))
        check(Files.isRegularFile(stdlib.resolve("std.cjo"))) { "Missing bundled CJO stdlib: $stdlib" }
        val platform = when {
            System.getProperty("os.name").startsWith("Windows") -> "windows"
            System.getProperty("os.name").contains("Mac") -> "darwin"
            else -> "linux"
        }
        val arch = if (System.getProperty("os.arch") in listOf("aarch64", "arm64")) "aarch64" else "x86_64"
        val home = createDirectory(".ui-sdk")
        val modules = Files.createDirectories(home.resolve("modules/${platform}_${arch}_llvm"))
        Files.walk(stdlib).use { files ->
            files.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".cjo") }.forEach { source ->
                val target = modules.resolve(stdlib.relativize(source))
                Files.createDirectories(target.parent)
                Files.copy(source, target)
            }
        }
        sdkHome = home
    }

    /** 打开工程并通过独立 Given Hook 装配本夹具的标准库 SDK。 */
    fun open(installedSdkHome: Path? = System.getenv("CANGJIE_HOME")?.takeIf(String::isNotBlank)?.let(Path::of)) {
        session.project.open(root)
        sdkHome?.let { home ->
            if (installedSdkHome == null) {
                session.hooks.prepare("configure-cangjie-stdlib-fixture-sdk", home.toString())
            } else {
                session.hooks.prepare("configure-cangjie-sdk", installedSdkHome.toAbsolutePath().normalize().toString())
            }
        }
    }
    fun writeFile(relativePath: String, content: String): Path {
        val target = root.resolve(relativePath).normalize()
        require(target.startsWith(root)) { "Project fixture file must stay under its root: $relativePath" }
        Files.createDirectories(target.parent)
        return Files.writeString(target, content)
    }

    fun createDirectory(relativePath: String): Path {
        val target = root.resolve(relativePath).normalize()
        require(target.startsWith(root)) { "Project fixture directory must stay under its root: $relativePath" }
        return Files.createDirectories(target)
    }

    override fun close() {
        if (!Files.exists(root)) return
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
        }
    }

    companion object {
        internal fun create(session: IdeTestSession, name: String): IdeProjectFixture =
            IdeProjectFixture(session, session.createFixtureDirectory(name))
    }
}

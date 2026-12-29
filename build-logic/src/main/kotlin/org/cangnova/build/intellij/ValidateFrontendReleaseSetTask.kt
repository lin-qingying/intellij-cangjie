package org.cangnova.build.intellij

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.*
import java.io.File
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile

/** 宿主与主仓库的版本边界：只通过 Maven 完整发布集契约接受前端二进制。 */
object FrontendReleaseSet {
    val productionArtifacts: Set<String> = setOf(
        "cangjie-frontend-common-for-ide", "cangjie-frontend-psi-for-ide",
        "cangjie-frontend-code-insight-for-ide", "cangjie-frontend-cfir-for-ide",
        "cangjie-frontend-analysis-api-for-ide", "cangjie-frontend-analysis-api-cfir-for-ide",
        "cangjie-frontend-analysis-api-standalone-for-ide", "cangjie-frontend-macro-for-ide",
    )
    val artifacts: Set<String> = productionArtifacts + setOf(
        "cangjie-frontend-test-infrastructure", "cangjie-frontend-analysis-test-framework",
    )
    private const val metadataRoot = "META-INF/cangjie/intellij-platform"

    fun read(reader: java.io.Reader): Map<String, String> {
        val properties = Properties().apply { load(reader) }
        return properties.stringPropertyNames().associateWith { properties.getProperty(it) }
    }

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    /** 本地 IDE 也是编译 SDK，必须精确匹配 profile，不能用较新补丁编译却声明较早兼容下限。 */
    fun validateLocalIde(directory: File, sdk: String) {
        val buildFile = if (directory.resolve("Contents").isDirectory) directory.resolve("Contents/Resources/build.txt")
            else directory.resolve("build.txt")
        require(buildFile.isFile) { "本地 IDE 缺少 build.txt：$directory" }
        val build = buildFile.readText(Charsets.UTF_8).trim().substringAfter('-')
        require(build == sdk) { "本地 IDE build=$build 与 profile 编译 SDK=$sdk 不一致" }
    }

    /** 完整集、平台、来源、版本和摘要必须同时一致；旧工件缺少契约时直接拒绝。 */
    fun validate(contract: Map<String, String>, jars: Map<String, File>, expected: Map<String, String>) {
        require(contract["schemaVersion"] == "1") { "不支持的前端发布集契约：${contract["schemaVersion"]}" }
        expected.forEach { (key, value) ->
            require(contract[key] == value) { "前端发布集 $key=${contract[key]}，宿主要求 $value" }
        }
        require(contract["sourceRevision"]?.matches(Regex("[a-f0-9]{40}")) == true) { "发布集缺少完整来源 commit" }
        require(!contract["buildId"].isNullOrBlank()) { "发布集缺少构建身份" }
        require(contract["artifacts"]?.split(',')?.toSet() == artifacts && jars.keys == artifacts) {
            "前端发布集不完整：缺少 ${artifacts - jars.keys}，多出 ${jars.keys - artifacts}"
        }
        val identity = contract.filterKeys { it != "artifacts" && !it.startsWith("artifact.") }
        val classes = mutableMapOf<String, Pair<String, String>>()
        jars.toSortedMap().forEach { (id, file) ->
            require(sha256(file.readBytes()) == contract["artifact.$id.sha256"]) { "$id 的 JAR SHA-256 与完成契约不符" }
            ZipFile(file).use { zip ->
                val metadataPath = "$metadataRoot/$id.properties"
                val metadataPaths = zip.entries().asSequence().filter { it.name.startsWith("$metadataRoot/") && !it.isDirectory }
                    .map { it.name }.toSet()
                require(metadataPaths == setOf(metadataPath)) { "$id 混入其他工件的平台身份：$metadataPaths" }
                val entry = requireNotNull(zip.getEntry(metadataPath)) { "$id 缺少平台身份元数据" }
                val metadata = zip.getInputStream(entry).reader(Charsets.UTF_8).use { read(it) }
                (identity + ("artifactId" to id)).forEach { (key, value) ->
                    require(metadata[key] == value) { "$id 混用前端发布集：$key=${metadata[key]}，要求 $value" }
                }
                zip.entries().asSequence().filter { it.name.endsWith(".class") && it.name != "module-info.class" }
                    .forEach { classEntry ->
                        val hash = zip.getInputStream(classEntry).use { sha256(it.readBytes()) }
                        val previous = classes.putIfAbsent(classEntry.name, id to hash)
                        require(previous == null || previous.second == hash) {
                            "前端重复类内容冲突：${classEntry.name}，${previous?.first} / $id"
                        }
                    }
            }
        }
    }
}

/** 在编译、测试及打包前解析专用的完整 Maven 工件集，避免与宿主模块产物形成任务环。 */
abstract class ValidateFrontendReleaseSetTask : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val contractFiles: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val frontendJars: ConfigurableFileCollection
    @get:Input abstract val expected: MapProperty<String, String>

    @TaskAction fun validate() {
        require(contractFiles.files.size == 1) { "必须解析唯一的 Maven 完整发布集契约" }
        val version = expected.get().getValue("version")
        val jars = frontendJars.files.associateBy {
            require(it.name.endsWith("-$version.jar")) { "前端 JAR 版本不匹配：${it.name}" }
            it.name.removeSuffix("-$version.jar")
        }
        require(jars.size == frontendJars.files.size) { "前端发布集出现重复 JAR" }
        val contract = contractFiles.singleFile.reader(Charsets.UTF_8).use { FrontendReleaseSet.read(it) }
        FrontendReleaseSet.validate(contract, jars, expected.get())
        logger.lifecycle("前端完整发布集验收通过：{}，SDK={}，commit={}，build={}",
            version, contract["sdk"], contract["sourceRevision"], contract["buildId"])
    }
}

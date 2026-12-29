/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
import org.gradle.api.GradleException
import org.gradle.authentication.http.BasicAuthentication
import org.jetbrains.intellij.platform.gradle.extensions.intellijPlatform

import java.util.Properties

pluginManagement {
    includeBuild("build-logic")


    repositories {

        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("org.jetbrains.intellij.platform.settings") version "2.19.0"
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.5.0"
}
rootProject.name = "intellij-cangjie"

// 宿主只读取自身发布指针；完整工件集由 Maven 提供，不读取相邻主仓库源码。
val selectedPlatform = providers.gradleProperty("platformVersion").get()
require(selectedPlatform in setOf("261", "262", "263")) { "未声明的 IntelliJ 平台：$selectedPlatform" }
val selectedProfile = Properties().apply {
    file("gradle-$selectedPlatform.properties").reader(Charsets.UTF_8).use { load(it) }
}
val selectedFrontendVersion = providers.gradleProperty("cangjieFrontendVersion")
    .orElse(requireNotNull(selectedProfile.getProperty("cangjieFrontendVersion"))).get()
require(selectedFrontendVersion.endsWith("-ij$selectedPlatform")) {
    "前端版本 $selectedFrontendVersion 与平台 $selectedPlatform 不匹配"
}
require(selectedProfile.getProperty("sinceBuild") == selectedProfile.getProperty("ideRunVersion")) {
    "sinceBuild 必须使用所编译 SDK 的完整最低 build"
}
require(selectedProfile.getProperty("untilBuild") == "$selectedPlatform.*") { "兼容上限必须限定当前分支" }
dependencyResolutionManagement {
    versionCatalogs.create("libs") {
        version("cangjie", selectedFrontendVersion)
        version("kotlin", requireNotNull(selectedProfile.getProperty("kotlinRuntime")))
        version("kotlinx-coroutines", requireNotNull(selectedProfile.getProperty("coroutinesTestVersion")))
    }
}

buildCache {
    local {
        isEnabled = System.getenv("CI") == null
        directory = File(rootDir, "build/intellij/$selectedPlatform/build-cache")
    }
}

val githubPackagesRepoUrl = "https://maven.pkg.github.com/lin-qingying/cangjie"
val githubPackagesUsername = providers.gradleProperty("GITHUB_PACKAGES_USERNAME")
    .orElse(providers.environmentVariable("GITHUB_PACKAGES_USERNAME"))
val githubPackagesToken = providers.gradleProperty("GITHUB_PACKAGES_TOKEN")
    .orElse(providers.environmentVariable("GITHUB_PACKAGES_TOKEN"))
// 本地验收仍消费完整 Maven 工件，不把相邻主仓源码接入宿主构建。
val cangjieLocalRepository = providers.gradleProperty("cangjieLocalRepository").orNull

fun requireGitHubPackagesCredential(name: String, value: String?): String {
    val normalized = value?.trim().orEmpty()
    if (normalized.isEmpty()) {
        throw GradleException(
            "Missing credential `$name`. Please set it in ~/.gradle/gradle.properties or environment variables."
        )
    }
    return normalized
}

val resolvedGitHubPackagesUsername = requireGitHubPackagesCredential(
    name = "GITHUB_PACKAGES_USERNAME",
    value = githubPackagesUsername.orNull,
)
val resolvedGitHubPackagesToken = requireGitHubPackagesCredential(
    name = "GITHUB_PACKAGES_TOKEN",
    value = githubPackagesToken.orNull,
)

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS

    repositories {
        cangjieLocalRepository?.let { repositoryPath ->
            maven {
                name = "CangJieLocalAcceptance"
                url = uri(repositoryPath)
                content { includeGroup("org.cangnova.cangjie") }
            }
        }
        mavenCentral()
        // 开发工具插件由 JetBrains Marketplace 发布，使用其 Maven 接口解析插件元数据和分发包。
        maven {
            url = uri("https://plugins.jetbrains.com/maven")
            content {
                includeGroup("com.jetbrains.plugins")
            }
        }
        // Kotlin 专用依赖走官方 redirector，并限制坐标组，避免 Marketplace 插件误命中此仓库。
        maven {
            url = uri("https://redirector.kotlinlang.org/maven/kotlin-dependencies")
            content {
                includeGroup("org.jetbrains.kotlin")
                includeGroup("org.jetbrains.kotlinx")
                includeGroup("org.jetbrains.kotlinx.benchmark")
                includeGroup("org.spdx")
            }
        }
        maven {
            url = uri("https://packages.jetbrains.team/maven/p/ij/intellij-dependencies")
            content {
                includeGroup("org.jetbrains.jediterm")
            }
        }
        maven {
            url = uri("https://repo.huaweicloud.com/repository/maven/")
            content {
                // 复合构建下，根工程源码桥接模块会解析 IntelliJ Platform 的 Maven 工件。
                // 这些坐标如果先命中通用镜像仓库，Gradle 会把后续工件下载也粘在该仓库上，
                // 一旦镜像同步滞后，就会把 not-found 结果缓存下来并直接导致 IDEA 同步失败。
                // 因此这里显式禁止华为云仓库接管 JetBrains 平台相关 group，
                // 统一交给下面的 intellijPlatform/defaultRepositories 体系解析。
                excludeGroup("com.jetbrains.intellij.platform")
                excludeGroup("com.jetbrains.intellij")
                excludeGroup("com.jetbrains.intellij.remoteDev")
                excludeGroup("org.jetbrains.intellij")
                excludeGroup("org.jetbrains.intellij.plugins")
                excludeGroup("com.intellij.platform")
            }
        }
        maven { url = uri("https://jitpack.io") }
        maven {
            name = "CangJieGitHubPackages"
            url = uri(githubPackagesRepoUrl)
            content {
                includeGroup("org.cangnova.cangjie")
            }
            credentials {
                username = resolvedGitHubPackagesUsername
                password = resolvedGitHubPackagesToken
            }
            authentication {
                create<BasicAuthentication>("basic")
            }
        }
        gradlePluginPortal()
        intellijPlatform {
            defaultRepositories()
            intellijDependencies()
            localPlatformArtifacts()
            marketplace()
        }
    }
}

include(":modules:foundation")
include(":modules:domain:toolchain")
include(":modules:domain:project-model")
include(":modules:domain:package-manager")
include(":modules:domain:telemetry")
include(":modules:ide:base")
include(":modules:ide:project")
include(":modules:ide:run")
include(":modules:ide:lsp")
include(":modules:ide:debugger-api")
include(":modules:ide:debugger-dap")
include(":modules:ide:debugger-proto")
include(":modules:ide:macro")
include(":modules:ide:ux")
include(":modules:test-support")

// 在每个项目应用插件之前注册快照缓存策略，确保每次构建都检查最新 dev-SNAPSHOT。
gradle.lifecycle.beforeProject {
    // isolated lifecycle action 只从当前 Project 取值，不捕获 Settings 脚本对象。
    val platform = providers.gradleProperty("platformVersion").get()
    val profile = Properties().apply {
        rootDir.resolve("gradle-$platform.properties").reader(Charsets.UTF_8).use { load(it) }
    }
    val frontendVersion = providers.gradleProperty("cangjieFrontendVersion")
        .orElse(requireNotNull(profile.getProperty("cangjieFrontendVersion"))).get()
    val frontendArtifacts = setOf(
        "cangjie-frontend-common-for-ide", "cangjie-frontend-psi-for-ide",
        "cangjie-frontend-code-insight-for-ide", "cangjie-frontend-cfir-for-ide",
        "cangjie-frontend-analysis-api-for-ide", "cangjie-frontend-analysis-api-cfir-for-ide",
        "cangjie-frontend-analysis-api-standalone-for-ide", "cangjie-frontend-macro-for-ide",
        "cangjie-frontend-test-infrastructure", "cangjie-frontend-analysis-test-framework",
        "cangjie-frontend-ide-release",
    )
    val localFrontendAcceptance = providers.gradleProperty("cangjieLocalRepository").isPresent
    layout.buildDirectory.set(layout.projectDirectory.dir("build/intellij/$platform"))
    configurations.configureEach {
        resolutionStrategy.cacheChangingModulesFor(0, "seconds")
        if (localFrontendAcceptance) {
            // 本地 Maven 验收允许重新生成同一坐标，必须重新读文件；远端发布仍使用不可变工件。
            withDependencies {
                filterIsInstance<org.gradle.api.artifacts.ExternalModuleDependency>().forEach { dependency ->
                    if (dependency.group == "org.cangnova.cangjie" && dependency.name in frontendArtifacts) {
                        dependency.isChanging = true
                    }
                }
            }
        }
        resolutionStrategy.eachDependency {
            if (requested.group == "org.cangnova.cangjie" && requested.name.startsWith("cangjie-frontend-")) {
                require(requested.name in frontendArtifacts) { "宿主不能消费未列入 IDE 发布集的主仓库工件：$requested" }
                useVersion(frontendVersion)
                because("平台 $platform 的完整前端发布集必须使用同一版本")
            }
            if (requested.group == "org.jetbrains.kotlin" &&
                (requested.name.startsWith("kotlin-stdlib") || requested.name.startsWith("kotlin-test") || requested.name == "kotlin-reflect")
            ) useVersion(profile.getProperty("kotlinRuntime"))
            if (requested.group == "org.jetbrains.kotlinx" && requested.name in setOf("kotlinx-coroutines-core", "kotlinx-coroutines-core-jvm")) {
                useTarget("org.jetbrains.intellij.deps.kotlinx:kotlinx-coroutines-core-jvm:${profile.getProperty("coroutinesVersion")}")
                because("协程核心必须与当前 IDE 提供的 fork 保持一致")
            } else if (requested.group == "org.jetbrains.kotlinx" && requested.name.startsWith("kotlinx-coroutines-")) {
                useVersion(profile.getProperty("coroutinesTestVersion"))
            }
        }
        // Gradle project dependency 与 Maven 依赖可能具有相同 group，必须按真实组件身份划清仓库边界。
        incoming.afterResolve {
            resolutionResult.allComponents.forEach { component ->
                val module = component.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier
                if (module?.group == "org.cangnova.cangjie") {
                    require(module.module in frontendArtifacts && module.version == frontendVersion) {
                        "Maven classpath 混入非当前完整发布集的主仓库工件：$module，目标 $frontendVersion"
                    }
                }
            }
        }
    }
}

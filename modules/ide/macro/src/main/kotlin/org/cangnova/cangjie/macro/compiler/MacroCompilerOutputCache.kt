/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.cangnova.cangjie.macro.compiler

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Comparator
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex

/**
 * 管理 IDE 宏编译的不可变产物目录。
 *
 * 每个目录由宏源码、cjc、SDK 环境和编译参数共同确定；源文件或工具链变化时会切换到新目录，
 * 不会尝试覆盖已被 IDE 或 LSPMacroServer 加载的动态库。
 */
internal object MacroCompilerOutputCache {
    private const val SUCCESS_MARKER = ".macro-compile-success"

    private val outputDirectoryLocks = ConcurrentHashMap<Path, Mutex>()

    fun fingerprint(
        sourceRoot: Path,
        compilerExecutable: Path,
        toolchainIdentity: String,
        compilerEnvironment: Map<String, String>,
        compilerArguments: List<String>,
        forcedBuildId: String? = null,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")

        fun update(value: String) {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
            digest.update(bytes)
        }

        fun updateFile(path: Path, relativePath: String) {
            update(relativePath)
            val contents = Files.readAllBytes(path)
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(contents.size).array())
            digest.update(contents)
        }

        val normalizedSourceRoot = sourceRoot.toAbsolutePath().normalize()
        update("ide-macro-compile-cache-v1")
        update(normalizedSourceRoot.toString())
        update(compilerExecutable.toAbsolutePath().normalize().toString())
        if (Files.exists(compilerExecutable)) {
            val attributes = Files.readAttributes(
                compilerExecutable,
                java.nio.file.attribute.BasicFileAttributes::class.java,
            )
            update("${attributes.size()}:${attributes.lastModifiedTime().toMillis()}")
        } else {
            update("<missing-compiler>")
        }
        update(toolchainIdentity)
        compilerEnvironment.toSortedMap().forEach { (name, value) ->
            update(name)
            update(value)
        }
        compilerArguments.forEach(::update)
        forcedBuildId?.let {
            update("forced-build")
            update(it)
        }

        if (Files.exists(normalizedSourceRoot)) {
            Files.walk(normalizedSourceRoot).use { paths ->
                paths.filter(Files::isRegularFile)
                    .filter { it.fileName.toString().substringAfterLast('.', "").equals("cj", ignoreCase = true) }
                    .sorted()
                    .forEach { source ->
                        val relativePath = normalizedSourceRoot.relativize(source).toString().replace('\\', '/')
                        updateFile(source, relativePath)
                    }
            }
        } else {
            update("<missing-source-root>")
        }

        return digest.digest().joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    fun outputDirectory(baseDirectory: Path, sourceRoot: Path, fingerprint: String): Path {
        val normalizedSourceRoot = sourceRoot.toAbsolutePath().normalize()
        val packageName = normalizedSourceRoot.fileName?.toString()
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            ?.takeIf(String::isNotBlank)
            ?: "macro-package"
        val packageIdentity = sha256(normalizedSourceRoot.toString()).take(16)
        return baseDirectory.resolve(".macro-packages")
            .resolve("$packageName-$packageIdentity")
            .resolve(fingerprint)
    }

    /** 暂存事务使用独立短名称；正式缓存仍由完整指纹定位，避免 CJC 工作目录超过 Windows 路径限制。 */
    fun stagingDirectory(outputDirectory: Path): Path =
        outputDirectory.resolveSibling(".compile-${java.util.UUID.randomUUID()}")

    fun lockFor(outputDirectory: Path): Mutex =
        outputDirectoryLocks.computeIfAbsent(outputDirectory.toAbsolutePath().normalize()) { Mutex() }

    fun isSuccessful(outputDirectory: Path, fingerprint: String): Boolean =
        runCatching { Files.readString(outputDirectory.resolve(SUCCESS_MARKER), StandardCharsets.UTF_8) }
            .getOrNull() == fingerprint && MacroCompilerArtifacts.hasCompleteMacroArtifacts(outputDirectory)

    fun markSuccessful(outputDirectory: Path, fingerprint: String) {
        Files.writeString(outputDirectory.resolve(SUCCESS_MARKER), fingerprint, StandardCharsets.UTF_8)
    }

    fun publish(stagingDirectory: Path, outputDirectory: Path, fingerprint: String) {
        require(MacroCompilerArtifacts.hasCompleteMacroArtifacts(stagingDirectory)) {
            "Cannot publish incomplete macro compiler output from $stagingDirectory."
        }
        deleteTree(outputDirectory)
        Files.move(stagingDirectory, outputDirectory, StandardCopyOption.ATOMIC_MOVE)
        markSuccessful(outputDirectory, fingerprint)
    }

    fun deleteTree(directory: Path) {
        if (!Files.exists(directory)) return
        Files.walk(directory).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

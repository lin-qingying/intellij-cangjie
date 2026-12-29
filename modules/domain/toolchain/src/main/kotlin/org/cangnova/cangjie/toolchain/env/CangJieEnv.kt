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
 *
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.toolchain.env

import com.intellij.openapi.util.SystemInfo
import java.nio.file.Files
import java.nio.file.Path

/**
 * 仓颉运行环境
 */
sealed class CangJieEnv(val cangjieHome: Path) {
    val ENV = mutableMapOf<String, String>().apply {
        put("CANGJIE_HOME", cangjieHome.toString())
    }

    //        架构名称
    val archName = getArchName()

    val userHome = System.getProperty("user.home")

    abstract fun getEnvVars(): Map<String, String>

    companion object {
        fun getInstance(cangjieHome: Path): CangJieEnv {
            return when {
                SystemInfo.isWindows -> WindowsCangJieEnv(cangjieHome)
                SystemInfo.isMac -> MacCangJieEnv(cangjieHome)
                SystemInfo.isUnix -> UnixCangJieEnv(cangjieHome)

                else -> error("不支持的操作系统")
            }
        }


    }

    /**
     * windows环境
     */
    class WindowsCangJieEnv(cangjieHome: Path) : CangJieEnv(cangjieHome) {
        override fun getEnvVars(): Map<String, String> {
            ENV["PATH"] = (existingRuntimeVariants(cangjieHome, "windows") + listOfNotNull(
                "${cangjieHome}\\bin",
                "${cangjieHome}\\tools\\bin",
                "${cangjieHome}\\tools\\lib",
                "$userHome\\.cjpm\\bin",
                System.getenv("PATH"),
            )).joinToString(";") { it }
            return ENV
        }
    }

    class UnixCangJieEnv(cangjieHome: Path) : CangJieEnv(cangjieHome) {
        override fun getEnvVars(): Map<String, String> {
            ENV["PATH"] = listOfNotNull(
                "$cangjieHome/bin",
                "$cangjieHome/tools/bin",
                "$userHome/.cjpm/bin",
                System.getenv("PATH")
            ).joinToString(":") { it }

            // 未设置继承变量表示没有额外库路径；SDK 自身的库目录仍完整加入。
            ENV["LD_LIBRARY_PATH"] = (existingRuntimeVariants(cangjieHome, "linux") + listOfNotNull(
                "${cangjieHome}/tools/lib",
                System.getenv("LD_LIBRARY_PATH")
            )).joinToString(":") { it }

            return ENV
        }
    }

    class MacCangJieEnv(cangjieHome: Path) : CangJieEnv(cangjieHome) {
        override fun getEnvVars(): Map<String, String> {
            ENV["PATH"] = listOfNotNull(
                "$cangjieHome/bin",
                "$cangjieHome/tools/bin",
                "$userHome/.cjpm/bin",
                System.getenv("PATH")
            ).joinToString(":") { it }

            ENV["DYLD_LIBRARY_PATH"] = (existingRuntimeVariants(cangjieHome, "darwin") + listOfNotNull(
                "${cangjieHome}/tools/lib",
                System.getenv("DYLD_LIBRARY_PATH")
            )).joinToString(":") { it }

            return ENV
        }
    }
}

/**
 * 收集 runtime 下实际存在的库目录变体（llvm / cjnative 均支持）。
 *
 * 不同 SDK 发行版的 runtime 目录命名不同：
 * - 部分版本为 `<os>_<arch>_llvm`
 * - 1.1.x 起出现 `<os>_<arch>_cjnative`
 *
 * 两种变体只要目录存在就全部加入查找路径，避免 SDK 实际是 cjnative
 * 而代码硬编码 llvm 导致子进程沿继承 PATH 找到错误版本的 runtime DLL
 * （典型症状：`0xC0000139 ENTRYPOINT_NOT_FOUND`）。
 */
private fun existingRuntimeVariants(cangjieHome: Path, os: String): List<String> {
    val arch = getArchName()
    return listOf("llvm", "cjnative")
        .map { variant ->
            cangjieHome.resolve("runtime").resolve("lib").resolve("${os}_${arch}_$variant").toString()
        }
        .filter { Files.isDirectory(Path.of(it)) }
}

/**
 * 获取架构对应的名称
 */
fun getArchName(): String {
    val arch = SystemInfo.OS_ARCH
//    如果是amd64则返回x86_64
//    如果是arm64则返回aarch64

    if (arch == "amd64" || arch == "x86_64") {
        return "x86_64"
    }
    if (arch == "arm64" || arch == "aarch64") {
        return "aarch64"
    }


    throw UnsupportedOperationException("不支持的架构")
}

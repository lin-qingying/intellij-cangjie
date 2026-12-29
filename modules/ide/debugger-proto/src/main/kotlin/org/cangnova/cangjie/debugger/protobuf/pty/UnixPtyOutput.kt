/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.cangnova.cangjie.debugger.protobuf.pty

import com.pty4j.unix.Pty
import java.io.Closeable
import java.io.InputStream
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** 为调试进程的标准输出或标准错误提供可重定向的 Unix PTY。 */
internal class UnixPtyOutput private constructor(
    private val pty: Pty,
    private val slave: SeekableByteChannel,
) : Closeable {
    val slaveName: String get() = pty.slaveName
    val inputStream: InputStream get() = pty.inputStream

    override fun close() {
        slave.use { pty.close() }
    }

    companion object {
        fun open(): UnixPtyOutput {
            val pty = Pty()
            return try {
                // 读线程先于调试进程打开从端启动。持有写端可避免这段时间内主端提前读到 EOF。
                val slave = Files.newByteChannel(Path.of(pty.slaveName), StandardOpenOption.WRITE)
                UnixPtyOutput(pty, slave)
            } catch (failure: Throwable) {
                runCatching { pty.close() }.onFailure(failure::addSuppressed)
                throw failure
            }
        }
    }
}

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

package org.cangnova.cangjie.cjpm.config.lock

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * cjpm.lock 解析结果缓存（P3 依赖解析缓存指纹）。
 *
 * 依赖图解析会针对每个依赖反复查询 lock 文件；这里按
 * `(lastModifiedMillis, sizeBytes)` 指纹缓存解析结果，文件变更自动失效，
 * 避免 `cjpm update` 之后的旧锁定信息残留。
 */
object CjpmLockFileCache {

    private data class CachedLock(
        val stampMillis: Long,
        val sizeBytes: Long,
        val lock: CjpmLockFile?,
    )

    private val cache = ConcurrentHashMap<Path, CachedLock>()

    /**
     * 读取并缓存 lock 文件解析结果。
     *
     * @param path cjpm.lock 的磁盘路径
     * @return 解析结果；文件不存在或解析失败返回 null（失败结果同样缓存，避免反复重试坏文件）
     */
    fun getLockFile(path: Path): CjpmLockFile? {
        if (!Files.isRegularFile(path)) {
            cache.remove(path)
            return null
        }

        val stampMillis = Files.getLastModifiedTime(path).toMillis()
        val sizeBytes = Files.size(path)

        val cached = cache[path]
        if (cached != null && cached.stampMillis == stampMillis && cached.sizeBytes == sizeBytes) {
            return cached.lock
        }

        val parsed = CjpmLockParser.parse(path)
        cache[path] = CachedLock(stampMillis, sizeBytes, parsed)
        return parsed
    }

    /** 立即失效指定路径的缓存条目。 */
    fun invalidate(path: Path) {
        cache.remove(path)
    }

    /** 清空全部缓存（测试与项目关闭场景使用）。 */
    fun clear() {
        cache.clear()
    }
}

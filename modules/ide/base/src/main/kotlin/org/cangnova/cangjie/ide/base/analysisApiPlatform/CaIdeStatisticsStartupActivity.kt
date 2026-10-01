@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.ide.base.analysisApiPlatform

import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import org.cangnova.cangjie.analysis.api.platform.statistics.CaStatisticsService

/**
 * 工程打开后自动启动 Analysis API 统计收集（对齐 Kotlin `IdeKotlinStatisticsStartupActivity`）。
 *
 * 统计默认关闭：由 registry key `cangjie.analysis.statistics` 控制。
 * 关闭时 [CaStatisticsService.getInstance] 返回 `null`，本活动为空操作。
 */
internal class CaIdeStatisticsStartupActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        CaStatisticsService.getInstance(project)?.start()
    }
}

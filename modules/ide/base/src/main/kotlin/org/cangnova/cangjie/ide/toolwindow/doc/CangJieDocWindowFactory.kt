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

package org.cangnova.cangjie.ide.toolwindow.doc

import org.cangnova.cangjie.messages.CangJieBundle
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefBrowser
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

class CangJieDocWindowFactory : ToolWindowFactory, DumbAware {
    companion object {
        private val LOG = logger<CangJieDocWindowFactory>()
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 5_000
    }

    /**
     * 在后台线程池下载文档索引并回到 EDT 初始化 UI。
     */
    private fun downloadIndex(onLoaded: (JsonObject?) -> Unit) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val loadedUrls = try {
                val connection = URL(DOC_INDEX_URL).openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = CONNECT_TIMEOUT_MS
                    connection.readTimeout = READ_TIMEOUT_MS
                    val indexJson = connection.inputStream.bufferedReader().use { it.readText() }
                    JsonParser.parseString(indexJson).asJsonObject
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                LOG.warn("Failed to download CangJie documentation index", e)
                null
            }

            ApplicationManager.getApplication().invokeLater {
                onLoaded(loadedUrls)
            }
        }
    }

    /**
     * 为单个 ToolWindow 实例构建隔离的 UI 面板，避免跨项目共享可变浏览器实例。
     */
    private fun createPanel(toolWindow: ToolWindow, urls: JsonObject?): DialogPanel {
        val versions = urls?.keySet()?.toMutableSet() ?: mutableSetOf()
        val initialVersion = versions.firstOrNull().orEmpty()
        val versionRef = AtomicReference(initialVersion)
        val browser = JBCefBrowser(getDocUrl(urls, initialVersion))
        Disposer.register(toolWindow.disposable, browser)

        return panel {
            row(CangJieBundle.message("cangjie.doc.version")) {
                val comboBox = comboBox(versions)
                    .bindItem(
                        { versionRef.get() },
                        {
                            if (it != null && it != versionRef.get()) {
                                versionRef.set(it)
                                browser.loadURL(getDocUrl(urls, it))
                            }
                        }
                    ).component

                if (urls != null) {
                    comboBox.removeAllItems()
                    urls.keySet().forEach { comboBox.addItem(it) }
                    comboBox.selectedItem = versionRef.get()
                }
            }
            row {
                cell(browser.component)
            }
        }
    }

    /**
     * 获取文档 URL
     */
    private fun getDocUrl(urls: JsonObject?, version: String): String {
        return urls?.get(version)?.asString ?: ""
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        if (!JBCefApp.isSupported()) {
            return
        }

        downloadIndex { urls ->
            if (project.isDisposed || toolWindow.isDisposed) {
                return@downloadIndex
            }
            val panel = createPanel(toolWindow, urls)
            val content = ContentFactory.getInstance().createContent(panel, "Web View", false)
            toolWindow.contentManager.addContent(content)
        }
    }
}


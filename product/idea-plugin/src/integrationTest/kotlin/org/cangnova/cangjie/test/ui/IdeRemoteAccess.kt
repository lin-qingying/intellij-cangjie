package org.cangnova.cangjie.test.ui

import com.intellij.driver.client.Driver
import com.intellij.driver.client.ProjectRef

/** 使用测试者声明的 `@Remote` 接口调用 IDE 服务和静态 utility。 */
class IdeRemoteAccess internal constructor(@PublishedApi internal val driver: Driver) {
    fun <T : Any> service(type: kotlin.reflect.KClass<T>): T = driver.service(type)

    fun <T : Any> service(type: kotlin.reflect.KClass<T>, project: ProjectRef): T = driver.service(type, project)

    fun <T : Any> utility(type: kotlin.reflect.KClass<T>): T = driver.utility(type)
}

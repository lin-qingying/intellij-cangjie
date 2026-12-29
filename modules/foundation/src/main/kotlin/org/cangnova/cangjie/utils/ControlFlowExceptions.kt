package org.cangnova.cangjie.utils

import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.util.ExceptionUtilRt
import java.util.concurrent.CancellationException

/**
 * 按平台公共异常协议传播取消和控制流异常，保留原始异常身份及重新抛出位置。
 *
 * 261 的 LoggerKt 工具属于内部 API；这里使用公开的 ControlFlowException 标记、JDK 取消异常
 * 和 ExceptionUtilRt 栈记录协议，使三个平台采用相同的异常处理语义。
 */
fun rethrowControlFlowException(error: Throwable?) {
    if (error is CancellationException || error is ControlFlowException) {
        throw ExceptionUtilRt.addRethrownStackAsSuppressed(error)
    }
}

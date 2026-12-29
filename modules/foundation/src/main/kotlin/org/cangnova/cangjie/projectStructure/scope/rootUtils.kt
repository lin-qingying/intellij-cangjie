package org.cangnova.cangjie.projectStructure.scope

import it.unimi.dsi.fastutil.objects.Object2IntMap
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap

/**
 * 把有序 roots 集合转换成 roots 到 classpath 序号的映射。
 */
internal fun <T : Any> LinkedHashSet<T>.toObject2IndexMap(): Object2IntMap<T> {
    var index = 1
    val map = Object2IntOpenHashMap<T>(size)
    for (element in this) {
        map.put(element, index++)
    }
    return map
}

package org.cangnova.cangjie.ide.documentation

import org.cangnova.cangjie.icon.CangJieBaseResourcesIcons
import javax.swing.Icon

/** Quick Documentation 的反射图标入口必须位于插件命名空间，供 IntelliJ 插件类加载器定位。 */
internal object CangJieQuickDocumentationIcons {
    private const val ICON_CLASS_NAME = "org.cangnova.cangjie.ide.documentation.CangJieQuickDocumentationIcons"

    @JvmField
    val ClassCangJie: Icon = CangJieBaseResourcesIcons.ClassCangJie

    @JvmField
    val CangJie_file: Icon = CangJieBaseResourcesIcons.CangJie_file

    /** 先初始化本对象，再让 IntelliJ 文档 HTML 通过类名反射读取静态图标字段。 */
    fun classIconSource(): String = "$ICON_CLASS_NAME.ClassCangJie"

    fun fileIconSource(): String = "$ICON_CLASS_NAME.CangJie_file"
}

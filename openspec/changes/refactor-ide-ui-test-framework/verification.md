# 实施验证

## 基线

- IntelliJ IDEA：261.27258.48。
- 构建入口：`gradlew-queue.bat`，使用主仓库全局 Gradle 队列。
- 2026-11-25 完整 `testIdeUi` 回归：14 项，11 项通过，1 项失败，2 项跳过。
- 通过项：Java 文档 4 项、原生输入 1 项、框架契约 4 项、PER_CLASS 冒烟 2 项。
- 当次唯一失败：hover 的 `JTreeTextFixture` 远程弱引用过期；已将完整 UI 操作纳入 `Driver.withContext`。
- 两项宏测试缺少 `CANGJIE_HOME` 和 `CANGJIE_MACRO_IDE_SMOKE_PROJECT`，未执行真实宏展开回归。
- 已修复 Gradle 配置缓存中的脚本对象捕获；完整回归没有再次报告该问题。

## 修复后定向回归

- 第一次范围：`IdeHoverEventDeliveryUiTest`、`IdeJavaDocumentationInvocationUiTest`；Java 文档 4 项通过，hover 暴露项目内容根尚未加载的问题。
- 随后修复了内容根加载等待、导航前窗口激活，并将尚无所选文本编辑器表示为可空探针状态。
- 最后执行 `testIdeUi --tests *IdeHoverEventDeliveryUiTest --console=plain`：1 项通过，0 项失败、0 项跳过；Gradle 返回 `BUILD SUCCESSFUL`，退出码 0。
- 最后回归时间：2026-11-25 18:11（Asia/Shanghai）。
- 最后构建完成了受影响源集编译与 Hook 插件打包，配置缓存成功保存。
- 最后修复后未重复执行完整套件；其余用例的通过记录来自上述完整及 Java 文档定向回归。
- 真实宏回归仍需要配置官方 SDK 和宏工程；本次没有该项实测证据。

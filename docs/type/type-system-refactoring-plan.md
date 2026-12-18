# 类型系统设计边界

`intellij-ide` 不承载本地类型系统实现或重构。解析、类型模型、约束求解和 Analysis API 由主仓库实现并通过 GitHub Packages Maven 工件提供给本项目。

涉及类型语义的改动应在主仓库对应边界完成：

- `:cfir:cfir-cones`：CFIR 类型模型；
- `:resolution.common`：类型推断与约束基础设施；
- `:cfir:resolve`：普通语义解析；
- `:analysis:*`：面向 IDE 的分析 API。

Host-plugin 代码只能消费稳定 API 并将结果接入 IntelliJ 扩展点。不要恢复已迁出的 `descriptors/`、本地 PSI 或本地类型检查实现。

## 相关文档

- [类型系统参考](README.md)
- [主仓库编译阶段](https://github.com/lin-qingying/cangjie/blob/main/docs/guide/cjfir-compiler-stages.md)
- [主仓库模块目录](https://github.com/lin-qingying/cangjie/blob/main/docs/architecture/module-catalog.md)

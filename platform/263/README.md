# IntelliJ 263

主仓库前端使用 263.9005.84 SDK 重编全部生产与测试门面。宿主通过 gradle-263.properties 消费完整 `ij263` Maven 发布集。平台差异由编译期 source set 选择，不使用运行期 API 探测。

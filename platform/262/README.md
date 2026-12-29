# IntelliJ 262

主仓库前端使用 262.13339.17 SDK 重编全部生产与测试门面。宿主通过 gradle-262.properties 消费完整 `ij262` Maven 发布集。平台差异由编译期 source set 选择，不使用运行期 API 探测。

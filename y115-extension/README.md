# Y115 模块化源码（rewrite）

上游基准：`zerorooot/nap511` main @ `5a87a378636a71c5b06c52eb5557099b9837152c`。
迁移基线：`ec666af022badd496a12fd6a3622b5671442207b`。
`upstream` 分支保存上游原始提交，`main` 保留稳定版本。

## 目录结构

| 目录 | 编译归属 | 职责 |
| --- | --- | --- |
| app | Android Application | 原生客户端、上游仓储/数据模型、原生界面和集成点、最终 APK |
| y115-api | 独立 Android Library | 磁力身份、目录边界、任务和定位数据契约 |
| y115-extension/src | 独立 Android Library | 纯策略、备份编解码、上传校验、跨应用令牌、独立 Android 工具和 UI 辅件 |
| y115-extension/host | app 的额外 Kotlin、资源与测试 sourceSet | 依赖上游仓储、Hilt、原生界面、R 或播放器的扩展功能与适配 |

独立库依赖：app -> y115-extension -> y115-api；app 也显式依赖 y115-api。
host 不建立反向 Gradle 依赖，不是可单独编译的库。继续通过小型仓储、媒体和账号接口把业务从 host 移入 extension，而不是直接让 extension 依赖 app。
所有原 `app/src/main/java/.../y115/` 新功能及自定义测试均已迁移；另有八个新增原生包下的 Kotlin 文件、十个新增资源迁移到 host。被修改的上游文件仍保留在 app，作为待收敛的集成点。
包名、应用ID、数据库、Worker/Activity/Provider 类名与原有资源 ID 名称不变。没有数据迁移或删除。原有上游版权和许可证保持不变。

## 构建

```shell
./gradlew :y115-api:testDebugUnitTest :y115-extension:testDebugUnitTest :app:assembleDebug -PABI_FILTERS=arm64-v8a
./gradlew -p tools/filter-tests test
python3 tools/check-module-layout.py
```

## 维护约定
新增独立业务逻辑放 extension；跨模块稳定契约放 api；需要宿主实现的代码放 host。同步上游时更新 upstream，再比较 app 中的上游集成点。不要把扩展功能重新堆回 app，也不要建立反向依赖。

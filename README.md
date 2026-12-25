## 界面预览
| 首页 | 答题页 | 背题页 |
| :---: | :---: | :---: |
| ![首页：章节练习与背题记忆入口](docs/screenshots/home.jpg) | ![答题页：带图题干与选项作答](docs/screenshots/quiz.jpg) | ![背题页：答案高亮与解析展示](docs/screenshots/review.jpg) |

## 题库 ZIP 包

题库 `.zip` 是标准 ZIP 归档，文件位置由约定固定，只允许以下条目，出现额外条目会整包拒绝（不要打包 `.DS_Store`、`__MACOSX` 等额外文件）：

```text
questions.json 题目文件，必填，位于包根目录，UTF-8 明文题目 JSON 数组
images/ 原始图片目录，可选（可省略或为空），每个图片文件名必须与题目 `id` 一致
manifest.json  # 必填：明文清单，位于包根目录
```

`manifest.json` 示例：

```json
{
  "manifest_version": 1,
  "name": "题库名称",
  "version": "1.0.0",
  "description": "题库描述",
  "uuid": "3f8a1c2e-6b4d-4f7a-9e21-7c5d0a9b3e64"
}
```

- `manifest_version` 必须为 `1`；`name`、`uuid` 必填，
- `uuid` 必须是 RFC 9562 标准 UUIDv4 文本：36 位 `xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx`（大小写均可，导入后统一转为小写存储），可用 `java.util.UUID.randomUUID()` 或任意 UUIDv4 生成器一次性生成并长期保持不变；非 UUIDv4 的包会被拒绝导入
- `uuid` 是题库的稳定标识：相同 `uuid` 再次导入会按合并处理（只追加新题，保留已有进度）；换 `uuid` 会被视为新题库。
- `version`、`description` 仅作说明用途；题目文件固定为 `questions.json`，图片目录固定为 `images/`，不再支持 `path` / `images` 字段

`questions.json` 题目文件为 UTF-8 明文 JSON 数组，每个元素代表一道题：

```json
[
  {
    "id": "6tLX4p1L",
    "question": "单选题",
    "options": ["选项1", "选项2", "选项3", "选项4"],
    "answer": "A",
    "category": "标签1",
    "chapter": "章节1",
    "explain": "解析文本"
  },
  {
    "id": "F5Cd3GQq",
    "question": "多选题",
    "options": ["选项1", "选项2", "选项3", "选项4"],
    "answer": ["A", "C"],
    "category": "标签1",
    "chapter": "章节1",
    "explain": "解析文本"
  },
  {
    "id": "Lszsg57y",
    "question": "判断题",
    "answer": true,
    "category": "标签1",
    "chapter": "章节1",
    "explain": "解析文本"
  }
]
```

字段说明：

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 题目固定标识，8 位字母数字 |
| `question` | 是 | 题干，空白条目会被跳过 |
| `options` | 否 | 选项数组；前导的 `A.`、`B、` 等序号前缀会被自动去除 |
| `answer` | 是 | 布尔值 → 判断题；数组 → 多选题（如 `["A","C"]`）；字符串 → 单选题（如 `"A"`） |
| `category` | 否 | 分类标签，用于答题页与背题页展示 |
| `chapter` | 否 | 章节名，用于首页分组；为空时归入「默认章节」 |
| `explain` | 否 | 解析 / 说明文本，支持行内 Markdown；不参与内容哈希 |

题干图片按题目 `id` 自动配对：若 `images/` 下存在 `<题目id>.<ext>` 文件即作为该题图片，支持小写 `jpg` / `png` / `webp` / `gif`；

仓库内置示例题库 [samples/network-demo-bank.zip](./samples/network-demo-bank.zip)（11 道带图题），可直接导入体验。

## 进度备份

- 进度按题库导出为单个 UTF-8 明文 JSON 文件，仅包含已作答题目的进度；**不含加密与防篡改保护**，请自行妥善保管。
- 恢复时优先按题库 `uuid` 匹配（未命中回退题库 ID），仅支持当前备份版本；换机时请先导入题库，再导入进度。
- 系统云备份只包含偏好设置，不包含题库、图片与进度数据库。

## 技术栈

Java 17 / Kotlin、AndroidX + Material 3、Room 3（SQLite + FTS5）、Hilt、Gson、Lottie、Markwon、LiteRT 端侧推理；构建使用 AGP 9.5.3 + Gradle 9.9.3。

## 构建与安装

```powershell
# JVM 单元测试
.\gradlew.bat testDebugUnitTest

# Debug
.\gradlew.bat assembleDebug

# Release（R8 混淆 + 资源收缩 + 签名）
.\gradlew.bat assembleRelease
```
## 许可证

本项目基于 [MIT](./LICENSE) 协议开源，作者 **CHI**，由 Trae AI 以 vibe coding 模式生成。

项目源代码采用 MIT License；构建、运行与测试所使用的第三方构建插件和依赖库不适用本项目的 MIT License，其版权与许可条款归各自项目所有，具体以各项目官方发布内容为准。

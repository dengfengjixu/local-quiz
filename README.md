# 关于答题
一款 Android 刷题 / 背题应用。支持多题库管理、带图题干的 ZIP 题库包导入、按章节练习、顺序 / 权重 / 错题三种答题模式。使用FSRS 算法。
> 支持 **Android 11（API 30）及以上**。应用完全离线运行，未声明网络权限。

## 题库 ZIP 包
题库 `.zip` 是标准 ZIP 归档，包含以下三类条目，多一个或少一个都会整包拒绝：
```text
questions.json 题目文件，必填，UTF-8 明文题目 JSON 数组
images 原始图片目录，每个图片文件名必须与题目 `id` 一致
manifest.json  # 必填：明文清单
```
`manifest.json` 示例：

```json
{
  "manifest_version": 1,
  "name": "题库名称",
  "version": "1.0.0",
  "description": "题库描述",
  "path": "./questions.json",
  "images": "images/question_id.png",
  "uuid": ""
}
```
`questions.json` 题目文件为 UTF-8 明文 JSON 数组，每个元素代表一道题：

```json
[
  {
    "id": "question_id_0001",
    "question": "单选题",
    "options": ["选项1", "选项2", "选项3", "选项4"],
    "answer": "A",
    "category": "标签1",
    "chapter": "章节1",
    "explain": "解析文本",
    "image": "images/android-0001.png"
  },
  {
    "id": "question_id_0002",
    "question": "多选题",
    "options": ["选项1", "选项2", "选项3", "选项4"],
    "answer": ["A", "C"],
    "category": "标签1",
    "chapter": "章节1",
    "explain": "解析文本",
    "image": "images/android-0002.png"
  },
  {
    "id": "question_id_0003",
    "question": "判断题",
    "answer": true,
    "category": "标签1",
    "chapter": "章节1",
    "explain": "解析文本",
    "image": "images/android-0003.png"
  }
]
```
字段说明：
| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 题目固定标识，固定 12 位，英文字母与数字混合（至少各 1 位）；制作工具生成时使用 58 字符表（不含 `0` `O` `I` `l`）|
| `question` | 是 | 题干，空白条目会被跳过 |
| `options` | 否 | 选项数组；前导的 `A.`、`B、` 等序号前缀会被自动去除 |
| `answer` | 是 | 布尔值 → 判断题；数组 → 多选题（如 `["A","C"]`）；字符串 → 单选题（如 `"A"`） |
| `category` | 否 | 分类标签，用于答题页与背题页展示 |
| `chapter` | 否 | 章节名，用于首页分组；为空时归入「默认章节」 |
| `explain` | 否 | 解析 / 说明文本，支持行内 Markdown；不参与内容哈希 |
| `image` | 否 | 题干图片引用，支持 `<题目id>.<ext>`（相对 `images` 声明的目录）或 `<图片目录>/<题目id>.<ext>` 两种写法；省略时若图片目录存在 `<题目id>.<ext>` 文件则按题目 `id` 自动配对；支持小写 `jpg` / `png` / `webp` / `gif` |

### 构建插件（Gradle Plugins）

| 插件 | 版本 | 许可 |
| --- | --- | --- |
| Android Gradle Plugin (`com.android.application`) | 9.5.3 | Apache License 2.0 |
| Hilt Android Gradle Plugin (`com.google.dagger.hilt.android`) | 2.61 | Apache License 2.0 |
| Kotlin Symbol Processing (`com.google.devtools.ksp`) | 2.3.15 | Apache License 2.0 |

### 运行时依赖库

| 组件 | 版本 | 许可 |
| --- | --- | --- |
| AndroidX AppCompat | 1.7.0 | Apache License 2.0 |
| AndroidX CoordinatorLayout | 1.2.0 | Apache License 2.0 |
| AndroidX Fragment | 1.8.4 | Apache License 2.0 |
| AndroidX RecyclerView | 1.3.2 | Apache License 2.0 |
| AndroidX Lifecycle (ViewModel / LiveData / Runtime) | 2.8.7 | Apache License 2.0 |
| AndroidX Navigation Fragment | 2.8.5 | Apache License 2.0 |
| AndroidX Core SplashScreen | 1.0.1 | Apache License 2.0 |
| AndroidX Room 3 (Runtime / Compiler) | 3.0.3 | Apache License 2.0 |
| AndroidX SQLite Bundled | 2.7.1 | Apache License 2.0（内置 SQLite 为 Public Domain） |
| Material Components for Android | 1.12.0 | Apache License 2.0 |
| Dagger Hilt | 2.61 | Apache License 2.0 |
| Gson | 2.11.0 | Apache License 2.0 |
| Lottie for Android | 6.7.1 | Apache License 2.0 |
| Markwon | 4.6.2 | Apache License 2.0 |
| LiteRT (TensorFlow Lite Runtime) | 1.4.2 | Apache License 2.0 |

### 测试依赖库

| 组件 | 版本 | 许可 |
| --- | --- | --- |
| JUnit 4 | 4.13.2 | Eclipse Public License 1.0 |
| AndroidX Test Core | 1.6.1 | Apache License 2.0 |
| AndroidX Test Runner | 1.6.1 | Apache License 2.0 |
| AndroidX Test Ext JUnit | 1.2.1 | Apache License 2.0 |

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








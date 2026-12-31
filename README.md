<div align="center">

# 乐信 · lexin

**微信界面美化和本地功能增强的 Xposed 模块**

![version](https://img.shields.io/badge/version-1.7.32-4A6CF7?style=flat-square)
![platform](https://img.shields.io/badge/Android-9%2B-3DDC84?style=flat-square&logo=android&logoColor=white)
![wechat](https://img.shields.io/badge/微信-8.0.72%20~%208.0.81-07C160?style=flat-square&logo=wechat&logoColor=white)
![size](https://img.shields.io/badge/APK-1.9%20MB-8A8F9A?style=flat-square)
![license](https://img.shields.io/badge/license-MIT-blue?style=flat-square)

包名 `io.github.lex0m.lexin` · 作者 lex · 纯 Java · 无 Gradle

[下载版本](https://github.com/lex0m/lexin/releases) · [免 root 新手教程](免root新手指南.md) · [免 root 使用指南](免root使用指南.md) · [版本记录](VERSIONS.md)

</div>

---

## 关于

乐信是一个运行在微信进程里的 LSPosed / Xposed 模块，主要做两件事：调整微信界面，以及补一些本地使用上的小功能。

功能都在本机执行，不上传数据，也不修改微信发出的网络请求。apk 约 1.9 MB，没有 Gradle 工程和第三方依赖，全部用 Android SDK 和 Xposed API 直接编译。

## 功能

### 界面

- 全屏背景：聊天、主页背景图，透明度、缩放方式可调
- 列表卡片化：圆角、间距、卡片高度
- 聊天输入栏、主页底栏改成悬浮卡片
- 毛玻璃（Android 12+，低版本自动降级）
- 状态栏和聊天标题栏跟随背景或系统深浅模式
- 全屏透明（整窗半透明，桌面会透出来）
- 面板首屏每日一言

### 聊天与朋友圈

- 消息防撤回：对方或自己撤回的消息保留在本地，气泡压暗并加标记
- 撤回标记、撤回动效
- 朋友圈保留：删除的评论和动态在本机留一份
- 去广告：开屏、小程序开屏位、朋友圈信息流
- 自动查看原图
- 放宽本地限制：表情包数量、多选、状态字数上限
- 拍一拍防误触
- 骰子 / 猜拳结果自选

### 转发与导出

- 长按菜单增加「转发（乐信）」入口
- 受限消息导出到 `Download/乐信/`
- 微信语音转 MP3
- 朋友圈内容转发，支持多选

### 小工具

- 运动步数修改（直接增加 / 定时增加 / 倍率）
- 相册选图、长按图片识别二维码按相机场景处理
- 自动语音转文字（调用微信自带能力）
- 批量给好友加标签（走官方接口）
- 独立设置页、诊断导出

## 安装

有 root 的情况：

1. 安装 [Releases](https://github.com/lex0m/lexin/releases) 里的 APK
2. 在 LSPosed / Vector 中启用「乐信」，作用域只勾微信
3. 强行停止微信后重新打开

没有 root 时可以用 LSPatch 或 NPatch 把模块嵌进微信，代价是要重装微信（签名会变）：

- [LSPatch（JingMatrix fork）](https://github.com/JingMatrix/LSPatch/releases)
- [NPatch（7723mod fork）](https://github.com/7723mod/NPatch/releases)

第一次使用建议看 [免 root 新手指南](免root新手指南.md)，遇到问题再看 [免 root 使用指南](免root使用指南.md)。

## 打开设置面板

方式一：打开桌面的「乐信」图标，或 LSPosed 里点模块右下角的启动按钮，进入独立设置页。

方式二：在微信里进入「我 → 设置 → 更多 → 关怀模式」，长按「开启」进入悬浮面板。

> 步数、批量标签这类功能必须在微信进程内运行，所以只能在微信里的面板中操作。

## 兼容性

### 框架

| 框架 | 说明 |
| --- | --- |
| LSPosed / Vector（root） | 完整支持，模块独立安装、独立进程 |
| LSPatch / NPatch（免 root） | 已适配；没有独立模块进程，语音转 MP3、独立设置页、开机自启不可用 |
| 双开 / 虚拟机 | 不建议使用 |

### Android

| 版本 | 状态 |
| --- | --- |
| Android 15 / 16 | 主要测试环境 |
| Android 12 ~ 14 | 支持 |
| Android 9 ~ 11 | 理论可用（minSdk 28）；音频转码库只有 arm64 |
| Android 17 | 已做系统栏 / 窗口 insets 适配，真机覆盖还在补充 |

### 微信

| 版本 | 状态 |
| --- | --- |
| 8.0.80 / 8.0.81 | 主要适配版本，锚点表已覆盖 |
| 8.0.72 ~ 8.0.79 | 锚点表覆盖，部分版本按实际类名修正 |

版本表里没有的微信版本仍会尝试自动适配：模块会在本机扫描微信 dex，按类名、方法内字符串和方法签名找入口，并把结果缓存到本机。没有找到的功能会跳过，不影响微信本身。

注意微信会通过 Tinker 热修补丁加载新代码，所以面板里的功能状态分三档：未适配 / 已挂载未命中 / 已命中 N 次。只有命中次数在增长，才说明功能真的在工作。

## 构建

构建脚本是 `build.sh`，需要以下环境：

- JDK 21
- Android SDK（build-tools 里的 `aapt2`，以及 `android-35.jar` / `android-34.jar` 资源表）
- Xposed API 82 的 jar（可在 LSPosed 仓库获取）
- `libs/` 下的 dexkit、flatbuffers、kotlin-stdlib 等编译依赖
- 自己的签名 keystore

```sh
cd lexin
WXMOD_DIR=/path/to/wxmod \
AAPT2=/usr/bin/aapt2 \
AAPT2_ANDROID_JAR=/path/to/android-34/android.jar \
APKSIGNER_JAR=/path/to/apksigner.jar \
LEXIN_KS_PASS=你的签名库口令 \
LEXIN_KEY_PASS=你的密钥口令 \
sh build.sh
```

构建产物在 `dist/`，同时会生成 R8 的 mapping 文件。脚本还会运行 `verify_apk.py` 检查 APK 结构与关键签名。

测试：

```sh
python3 -m unittest discover -s tests
```

## 目录

```text
src/            模块源码
assets/         锚点表、图标、主题素材
res/            Android 资源
lib/            arm64 原生库（dexkit、silk 解码）
tools/          锚点生成、APK 打包与校验脚本
tests/          单元测试与兼容性测试
dist/           构建产物（lexin.apk）
```

## 说明

- 本模块只供个人学习、技术研究和自用，与腾讯、微信官方无关。
- 使用模块产生的后果由使用者自己承担。
- 项目以 MIT 协议开源，详见 [LICENSE](LICENSE)。

更新记录见 [更新说明-v1.7.32.md](更新说明-v1.7.32.md)，历史版本见 [VERSIONS.md](VERSIONS.md)。

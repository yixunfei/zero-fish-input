# ZeroInput 11 月 26 日审计修复记录

2026-11-27 更新。按[原报告](2026-11-26-code-audit.md)的编号记录当前改动与后续事项。

| 编号 | 处理结果 |
| --- | --- |
| ZI-2611-01 | 清除工作线程独立删除加密数据并推进代次。主线程撤销旧代次粘贴授权，单个 UI 监听器失败不会中止通知或清除。 |
| ZI-2611-02 | 可选语法读取失败时继续使用经验证的原生核心词表。取消和线程中断继续向上传递。 |
| ZI-2611-03 | 上一代词典恢复后，新配置保持待应用。同一失败 revision 的重试间隔至少十秒，下一次空闲准备重试。 |
| ZI-2611-04 | 编辑器动作区分接受、明确拒绝和结果未知。只有原连接明确拒绝时才补发 Enter。 |
| ZI-2611-05 | AI 运行时先撤销并清除任务和授权，再向当前前台页面交付通用停止或写入结果不确定状态。 |
| ZI-2611-06 | 发布脚本和工作流的主机、资产与清单检查在 Python 优化模式下也执行。 |
| ZI-2611-07 | 暂缓显示的悬浮事件保留原截止时间，状态变更和离开设置页均不重新计满。 |
| ZI-2611-08 | 外部编辑器返回的截断窗口无法确认旗帜序列起点时，单次退格最多删除一个区域指示符。完整窗口仍按字素边界删除。 |
| ZI-2611-09 | 隐写密钥导出区分未写入、写入成功和已发出写入但结果不确定。超时先撤销写入再判定。 |
| ZI-2611-10 | 待采样。替换同步退格读取需要验证宿主兼容性、连续按键顺序及撤销边界。 |
| ZI-2611-11 | AI 另存接收文档 URI，在同一非截断描述符上确认零长度和零偏移后写入。无法报告文件大小的提供方会被拒绝。 |
| ZI-2611-12 | 词库查找按分页上界只保留排序最靠前的候选，保持精确匹配、频率、时间及 ID 排序。宽前缀仍需后台扫描命中区间。 |
| ZI-2611-13 | 加密文件读入前检查实际长度，拒绝超限和读取期间变长的文件。共享上限包含 12 MiB 现有最大载荷及信封开销。 |
| ZI-2611-14 | 待定存储方案。传统剪贴板逐条加密需要明确旧数据迁移和失败恢复策略。 |
| ZI-2611-15 | 待定恢复策略。整个公开词典注册表损坏时的恢复需要先确定残留数据保留、重建和默认启停规则。 |
| ZI-2611-16 | 待配置 Android PR 环境与门禁，仓库现有本地验证入口可用。 |
| ZI-2611-17 | 待按功能域逐步整理 IME 服务和面板的生命周期职责。 |
| ZI-2611-18 | 待在 Gradle 与 AGP 联合升级时跟踪弃用项，当前 Wrapper 版本继续使用。 |

## 验证命令

```powershell
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest testDebugUnitTest `
  :ai-api:test :engine-api:test :engine-english:test :engine-dictionary:test `
  privacyCheck :app:lintDebug :app:processReleaseMainManifest `
  -PrequireRime=true "-Pandroid.injected.build.abi=x86_64"
python tools/resources/verify-apk.py full app/build/intermediates/apk/debug/app-x86_64-debug.apk --abis x86_64
python -m unittest discover -s tools/resources -p 'test_*.py'
python -m unittest discover -s tools/dictionaries -p 'test_*.py'
python -m unittest discover -s tools/rime-prebuilt -p 'test_*.py'
```

真实 Rime 的 x86_64 Debug APK 和仪器测试 APK 构建通过。完整 APK 的资源和
原生库校验通过。单元测试 1,255 项通过，2 项需要真实服务凭据的测试跳过。
Python 工具测试 37 项通过，另核对了优化模式下的发布工作流清单匹配与拒绝路径。
`privacyCheck`、Debug Lint 和 Debug/Release 合并主清单检查通过。

API 37 隔离模拟器两轮去重后 107 项通过，4 项按条件跳过。跳过项需要真实系统
认证或显式提供发布资源 ZIP。首轮发现旧密钥丢失用例沿用已变更的异常类型，
已更新为仓库现在对外报告的 I/O 失败，最终测试包通过全部 45 项复验。
ARM 真机、完整 Release 构建和真实服务调用仍待验证。

[构建日志](../../.tmp-evidence/audit-fixes-2026-11-27-build.log) ·
[最终测试包日志](../../.tmp-evidence/audit-fixes-2026-11-27-test-apk.log) ·
[首轮仪器测试](../../.tmp-evidence/audit-fixes-2026-11-27-instrumentation.log) ·
[最终仪器测试](../../.tmp-evidence/audit-fixes-2026-11-27-final-instrumentation.log)

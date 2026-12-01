# P2 跨进程提交的学习验收

修复后，公开编辑器拒绝候选时词频保持 0，同一会话下一次接受候选后词频变为 1。改前及已回退的节拍试验均为 1、2。两次调用的宿主应用结果由独立进程记录。该修复作为独立批次落地，承接已通过配对的部署版本。[改前验收](2026-11-30-emulator-p2-input.md#编辑器行为及本机证据) · [用户确认的学习边界](../adr/0038-conversion-personalization-permission.md#remote-editor-confirmation-2026-11-30)

Android 10 代理在请求发出后即返回成功。应用沿用这一结果驱动输入和显示，词频写入须再收到当前编辑连接的选区回执。回执链独立记录 Android 实际报告的前后选区和组合范围。复现过程中发现，已有的预测光标为了保护快速输入，有时会忽略真实宿主重置后的回复。独立回执链可以在随后真实预编辑恢复时重新建立锚点。[Android 10 代理源码](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android10-release/core/java/com/android/internal/view/InputConnectionWrapper.java) · [选区状态](../../app/src/main/kotlin/dev/zeroinput/ime/input/EditorSelectionState.kt)

学习最多保留一项两秒内可确认的操作。要求连接、会话及写入代次仍有效，实际前一选区能说明替换位置，实际提交后的光标与预期相同。迟到、重叠、缺失、用户继续编辑、切窗、锁屏或隐私变化时丢弃待确认操作。若多个单向提交重叠，须先观察新的预编辑再恢复学习。队列在发送提交前捕获删除代次，回执在清除之后到达也无法重建词频。操作复用选区元信息和现有加密写队列。[适配器](../../app/src/main/kotlin/dev/zeroinput/ime/input/AndroidEditorConnection.kt) · [队列](../../app/src/main/kotlin/dev/zeroinput/ime/personalization/QueuedPersonalizationStore.kt)

## 复测与证据

- 真正的跨进程快慢宿主共用公开夹具。学习专项等宿主应用预编辑、Android 送达选区回执后才进行需要确认的试次。共用最终夹具对照部署批次 APK 和学习修复 APK，`paired-before.log` 记录 `1,2`，`paired-after.log` 记录 `0,1`，改后通过。
- 29 项输入平台回归通过。覆盖晚到的重叠回执、同步回复与显式拒绝、超时、换连接、取消、字素与选区删除、候选窗口连续性、翻页及首键预热交接。独立真实长按失焦用例通过。8 项真实 Rime 部署平台回归通过，包括同长度篡改、缓存损坏、断点恢复和最后一个引擎租约释放。
- Debug 全量单测结果为 1,261 项，其中 2 项跳过，零失败与错误。`privacyCheck`、Debug Lint、Debug/Release 清单检查及 x86_64 真实 Rime Debug 构建通过。平台运行的两个 APK 均核对了设备上实际文件的 SHA-256。最终快慢公开输入各重新跑两次候选提交和长按，确认夹具可用及语义通过。

证据位于 `.tmp-evidence/p2-20261130/learning/`。归档保留发现阶段、期间失败构建、公开诊断的选区数值、最终 Gradle 日志及原始过程。正向学习需宿主提供有据可核的回执，宿主未提供时词频保持原值。此次平台结果覆盖 API 29 模拟器。

| 归档产物 | SHA-256 |
| --- | --- |
| `actual-selection.apk` | `17ff88c3dcd68e97b8f8f06b5b57b62465326563b507fbe6d9a4321467ddcd6f` |
| `settled-fixture.apk` | `17a65b845fc04a0f519c39a47c0412dfc7c98b2747fee8442f6f2704a2197306` |

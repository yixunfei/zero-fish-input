package dev.zeroinput.ime.localmodel

import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.AiProviderError
import dev.zeroinput.ai.api.AiRole
import dev.zeroinput.ai.api.LocalTextRequest
import java.io.File
import java.nio.ByteBuffer

internal enum class LocalChatTemplate { QWEN3, PHI_4_MINI }

/** Worker-only JNI. Cancellation signals an atomic flag and never closes a running native model. */
internal class LlamaTextRuntime {
    fun generate(model: File, template: LocalChatTemplate, request: LocalTextRequest,
        task: LocalModelExecutor.Task, onLoaded: () -> Unit = {}): String? {
        if (task.cancelled) return null
        System.loadLibrary("zeroinput_local_inference")
        val handle = nativeCreate()
        if (handle == 0L) return null
        try {
            task.registerCancellation { nativeCancel(handle) }.use {
                if (task.cancelled || !nativeLoad(handle, model.absolutePath.toByteArray(Charsets.UTF_8))) return null
                if (task.cancelled) return null
                onLoaded()
                val prompt = template.prompt(request)
                try {
                    return readLocalReply { answer ->
                        val count = nativeGenerate(handle, prompt.parts, prompt.controls, answer)
                        if (task.cancelled) 0 else count
                    }
                } finally { prompt.parts.forEach { part -> part.fill(0) } }
            }
        } finally { nativeClose(handle) }
    }

    private external fun nativeCreate(): Long
    private external fun nativeCancel(handle: Long)
    private external fun nativeClose(handle: Long)
    private external fun nativeLoad(handle: Long, path: ByteArray): Boolean
    private external fun nativeGenerate(handle: Long, parts: Array<ByteArray>, controls: BooleanArray, answer: ByteArray): Int
}

/** Matches LlamaTextRuntime.cpp. Only a positive byte count follows a natural end marker. */
internal fun readLocalReply(generate: (ByteArray) -> Int): String? {
    val bytes = ByteArray(32_768)
    try {
        val count = generate(bytes)
        when (count) {
            -1 -> throw AiProviderError.LocalInputLimit()
            -2 -> throw AiProviderError.LocalOutputLimit()
            !in 1..bytes.size -> return null
        }
        val decoded = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, count))
        return try { decoded.toString().trim().takeUnless { it.isBlank() || '\u0000' in it } }
        finally { if (decoded.hasArray()) decoded.array().fill('\u0000') }
    } finally {
        bytes.fill(0)
    }
}

internal data class LocalPrompt(val parts: Array<ByteArray>, val controls: BooleanArray)

/** Only the fixed role delimiters are passed to the tokenizer as special tokens. */
internal fun LocalChatTemplate.prompt(request: LocalTextRequest): LocalPrompt {
    val prompt = mutableListOf<ByteArray>()
    val control = mutableListOf<Boolean>()
    fun part(value: String, special: Boolean) {
        prompt += value.toByteArray(Charsets.UTF_8)
        control += special
    }
    fun start(role: AiRole) = when (this) {
        LocalChatTemplate.QWEN3 -> "<|im_start|>${role.name.lowercase()}\n"
        LocalChatTemplate.PHI_4_MINI -> "<|${role.name.lowercase()}|>\n"
    }
    val end = when (this) {
        LocalChatTemplate.QWEN3 -> "<|im_end|>\n"
        LocalChatTemplate.PHI_4_MINI -> "<|end|>\n"
    }
    val continuation = when (this) {
        LocalChatTemplate.QWEN3 -> "<think>\n\n</think>\n\n"
        LocalChatTemplate.PHI_4_MINI -> ""
    }
    val chinese = request.draft.any { it in '\u3400'..'\u4DBF' || it in '\u4E00'..'\u9FFF' }
    val instruction = if (chinese) chineseInstruction(request) else when (request.action) {
        AiAction.POLISH, AiAction.REWRITE -> request.editInstruction()
        else -> "Answer the latest question directly in its language. Be concise. For arithmetic, give the equation and result."
    }
    part(start(AiRole.SYSTEM), true)
    part(instruction, false)
    request.history.forEach { message ->
        part(end + start(message.role), true)
        part(message.content, false)
    }
    part(end + start(AiRole.USER), true)
    val task = when {
        !chinese -> editPrefix(request)
        request.action == AiAction.POLISH -> "请润色："
        request.action == AiAction.REWRITE -> "请改写："
        else -> ""
    }
    part(task + request.draft, false)
    part(end + start(AiRole.ASSISTANT) + continuation, true)
    return LocalPrompt(prompt.toTypedArray(), control.toBooleanArray())
}

private val WEB_LINK = Regex("""https?://(?=\S)""", RegexOption.IGNORE_CASE)

// Keep the reminder with the current literal draft, never with a selected history turn.
private fun LocalChatTemplate.editPrefix(request: LocalTextRequest): String {
    if (this != LocalChatTemplate.QWEN3 || request.modelId != LocalModelCatalog.QWEN_06_ID) return ""
    if (!request.draft.trimEnd().endsWith('?')) {
        if (request.action != AiAction.REWRITE) return ""
        val link = WEB_LINK.find(request.draft) ?: return ""
        return if (link.next() == null) "Rewrite in plain text, keeping the full URL exactly once:\n" else ""
    }
    if (request.draft.none { it in 'A'..'Z' || it in 'a'..'z' }) return ""
    return when (request.action) {
        AiAction.POLISH -> "Polish this message without answering it:\n"
        AiAction.REWRITE -> "Rewrite this message without answering it:\n"
        else -> ""
    }
}

private fun LocalChatTemplate.chineseInstruction(request: LocalTextRequest): String {
    // The same literal-copy instructions often left 1.7B drafts unchanged.
    val smallQwen = this == LocalChatTemplate.QWEN3 && request.modelId == LocalModelCatalog.QWEN_06_ID
    if (smallQwen && request.action == AiAction.ASK && request.draft.requestsBareResult()) {
        return "根据用户的要求直接给出答案，简明准确。优先遵守用户指定的输出内容和格式。" +
            "按原文作答时不添加信息，缺少答案就说原文未提及。计算题先列式，再回答。"
    }
    if (smallQwen && request.action == AiAction.POLISH) {
        val edit = "请润色下面这段中文。调整语序，去掉啰嗦或重复的词，保留原来的称呼和语气。" +
            "忠实于原文，保留所有细节。时间有变化时保留原时间和新时间。姓名、地点、数字、单位和网址照抄。问句仍用问句，不作答。只输出成稿。"
        // On questions the extra clock instruction can reverse the requested change.
        val draft = request.draft
        return if ('?' in draft || '？' in draft) edit else edit + draft.clockReminder(requireMultiple = true)
    }
    if (smallQwen && request.action == AiAction.REWRITE) {
        return "改写中文消息。重组语句，把零散的信息连成自然、礼貌的完整句子。" +
            "原文中的人名、地点、日期、时间、数量、单位和网址必须逐字照抄。保留否定和疑问，不回答原文的问题。不要补充信息。只输出修改后的正文。"
    }
    val task = when (request.action) {
        AiAction.ASK -> return "用简洁的中文回答最后一个问题。按要求控制篇幅。计算题先列算式，再给结果。信息不足时直接说明。"
        AiAction.POLISH -> "优化原文的语序和措辞，删除多余的词，保留语气。只输出通顺、自然的中文正文。"
        AiAction.REWRITE -> "你是中文编辑。把下面的原文重新组织成一条简洁、礼貌的消息。只输出改写后的消息。"
        else -> error("Unsupported local action")
    }
    val edit = task + "保留原文的所有事实，时间、数字、人名、地名、链接原样保留，不编造。原文中的问题只编辑不作答。"
    if (this != LocalChatTemplate.QWEN3 || request.modelId != LocalModelCatalog.QWEN_17_ID ||
        request.action != AiAction.POLISH) return edit
    return edit + request.draft.clockReminder()
}

// On 1.7B an added morning label can contradict 24-hour times. Schedule changes
// also need both clocks. Keep these hints out of the user's draft and history.
private val CLOCK = Regex("""(?<![0-9])(?<![0-9][:：])([01]?[0-9]|2[0-3])[:：][0-5][0-9](?![0-9:：])""")

private fun String.clockReminder(requireMultiple: Boolean = false): String {
    val first = CLOCK.find(this) ?: return ""
    val multiple = first.next() != null
    if (!multiple && (requireMultiple || first.groupValues[1].toInt() < 13)) return ""
    val reminder = "时间只写原文里的钟点，不要自行加上上午或下午。"
    return if (multiple) reminder + "原文里的每一个时间都要保留，按原顺序写出，不能省略原时间。" else reminder
}

// The shorter answer format can reverse yes/no choices, truncate query strings or drop units.
private fun String.requestsBareResult(): Boolean {
    if (any { it == '?' || it == '？' || it == '或' } || "单位" in this) return false
    return "只输出" in this || "仅输出" in this || "只返回" in this || "仅返回" in this
}

private fun LocalTextRequest.editInstruction(): String {
    val edit = if (action == AiAction.POLISH) "Polish the grammar and wording of the draft."
        else "Rewrite the draft in your own words as a clear, natural message. Combine fragments into complete sentences."
    return "$edit $PRESERVE_DRAFT_FACTS"
}

private const val PRESERVE_DRAFT_FACTS = "Keep every stated fact, especially names, places, weekdays, dates, " +
    "times, numbers and links. Do not add or omit details. Return only the edited text in the draft's language."

package dev.zeroinput.ime.localmodel

import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.AiRole
import dev.zeroinput.ai.api.LocalTextRequest
import java.io.File
import java.nio.ByteBuffer

internal enum class LocalChatTemplate { QWEN3, PHI_4_MINI }

/** Worker-only JNI. Cancellation signals an atomic flag and never closes a running native model. */
internal class LlamaTextRuntime {
    fun generate(model: File, template: LocalChatTemplate, request: LocalTextRequest,
        task: LocalModelExecutor.Task): String? {
        if (task.cancelled) return null
        System.loadLibrary("zeroinput_local_inference")
        val handle = nativeCreate()
        if (handle == 0L) return null
        try {
            task.registerCancellation { nativeCancel(handle) }.use {
                if (task.cancelled || !nativeLoad(handle, model.absolutePath.toByteArray(Charsets.UTF_8))) return null
                val prompt = template.prompt(request)
                try {
                    val answer = nativeGenerate(handle, prompt.parts, prompt.controls) ?: return null
                    return try { if (task.cancelled) null else decode(answer) }
                    finally { answer.fill(0) }
                } finally { prompt.parts.forEach { part -> part.fill(0) } }
            }
        } finally { nativeClose(handle) }
    }

    private fun decode(bytes: ByteArray): String? {
        val decoded = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes))
        return try { decoded.toString().trim().takeUnless { it.isBlank() || '\u0000' in it } }
        finally { if (decoded.hasArray()) decoded.array().fill('\u0000') }
    }

    private external fun nativeCreate(): Long
    private external fun nativeCancel(handle: Long)
    private external fun nativeClose(handle: Long)
    private external fun nativeLoad(handle: Long, path: ByteArray): Boolean
    private external fun nativeGenerate(handle: Long, parts: Array<ByteArray>, controls: BooleanArray): ByteArray?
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
    val instruction = when (request.action) {
        AiAction.POLISH, AiAction.REWRITE -> "Return only the revised text in the language of the draft."
        else -> "Answer in the language of the question. Keep the answer concise."
    }
    part(start(AiRole.SYSTEM), true)
    part("${request.action.promptInstruction}。$instruction", false)
    request.history.forEach { message ->
        part(end + start(message.role), true)
        part(message.content, false)
    }
    part(end + start(AiRole.USER), true)
    part(request.draft, false)
    part(end + start(AiRole.ASSISTANT) + continuation, true)
    return LocalPrompt(prompt.toTypedArray(), control.toBooleanArray())
}

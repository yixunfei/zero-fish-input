package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.AiLimits
import dev.zeroinput.ai.api.AiProviderError
import org.json.JSONArray
import org.json.JSONObject
import java.io.Reader
import java.math.BigDecimal

/** Bounded JSON responses for servers returning non-streaming completions and model catalogs. */
internal object AiResponseReader {
    fun models(reader: Reader, cancelled: () -> Boolean): List<String> = parse(reader, cancelled, 512 * 1024) { root ->
        val data = root.getJSONArray("data")
        require(data.length() <= 2048)
        val ids = LinkedHashSet<String>()
        repeat(data.length()) { index ->
            val id = data.getJSONObject(index).get("id") as? String ?: throw IllegalArgumentException()
            require(id.isNotBlank() && id.length <= 128 && id.none(Char::isISOControl) && id == id.trim())
            ids += id
        }
        ids.toList().sorted()
    }

    fun chat(reader: Reader, cancelled: () -> Boolean, thinking: (String) -> Unit = {}): String = parse(reader, cancelled, AiLimits.MAX_STREAM_CHARS) { root ->
        val choice = singleChoice(root.getJSONArray("choices"))
        if (choice.optString("finish_reason") == "length") throw AiProtocolResponse.outputLimit()
        require(choice.get("finish_reason") == "stop")
        val message = choice.getJSONObject("message")
        requireTextOnly(message)
        val detail = reasoning(message)
        val content = if (message.isNull("content") && detail.isNotEmpty()) ""
            else AiProtocolResponse.string(message, "content")
        val answer = AiProtocolResponse.complete(content)
        if (detail.isNotEmpty()) thinking(detail)
        answer
    }

    internal fun singleChoice(choices: JSONArray): JSONObject {
        require(choices.length() == 1)
        val choice = choices.getJSONObject(0)
        // AiToolJson preserves numbers as BigDecimal. Scale-sensitive equality excludes 0.0.
        if (choice.has("index")) {
            val index = choice.get("index")
            require(index == 0 || index == 0L || index == BigDecimal.ZERO)
        }
        return choice
    }

    internal fun reasoning(message: JSONObject): String {
        val key = if (!message.isNull("reasoning_content")) "reasoning_content" else "reasoning"
        if (message.isNull(key)) return ""
        val value = message.get(key) as? String ?: throw IllegalArgumentException()
        require(value.length <= AiLimits.MAX_OUTPUT_CHARS)
        return value
    }

    internal fun requireTextOnly(message: JSONObject) {
        require(!message.has("role") || message.get("role") == "assistant")
        require(message.isNull("function_call"))
        require(message.isNull("tool_calls") || message.optJSONArray("tool_calls")?.length() == 0)
    }

    internal fun <T> parse(reader: Reader, cancelled: () -> Boolean, limit: Int, decode: (JSONObject) -> T): T {
        val text = StringBuilder()
        val buffer = CharArray(2048)
        try {
            while (true) {
                if (cancelled()) throw InterruptedException()
                val count = reader.read(buffer)
                if (count < 0) break
                if (text.length + count > limit) throw AiProviderError.Response("AI response is too large")
                text.append(buffer, 0, count)
            }
            if (cancelled()) throw InterruptedException()
            return try {
                decode(AiJsonResponse.objectValue(text.toString()))
            } catch (error: AiProviderError) { throw error
            } catch (_: Exception) { throw AiProviderError.Response("AI response is invalid") }
        } finally { buffer.fill('\u0000'); text.setLength(0) }
    }
}

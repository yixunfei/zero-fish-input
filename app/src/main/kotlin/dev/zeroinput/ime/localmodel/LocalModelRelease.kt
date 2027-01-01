package dev.zeroinput.ime.localmodel

import java.security.MessageDigest

internal enum class LocalModelFormat { GGUF_Q4_K_M, SENSE_VOICE_INT8, SHERPA_NCNN, TINY_ASR, VOX_MNN }

internal data class LocalModelFile(val name: String, val bytes: Long, val sha256: String) {
    init {
        require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")))
        require(bytes in 1 until (2L shl 30) && sha256.matches(ModelSha256))
    }
}

/** A compiled, reviewed release contract. Archive bytes and installed bytes are distinct. */
internal class LocalModelRelease(
    val id: String,
    val format: LocalModelFormat,
    val downloadBytes: Long,
    val inferenceContractSha256: String,
    files: List<LocalModelFile>,
) {
    val files = files.toList()
    val installedBytes = this.files.sumOf(LocalModelFile::bytes)
    val fingerprint: String

    init {
        require(id.matches(ModelId) && inferenceContractSha256.matches(ModelSha256))
        require(this.files.size in 1..7 && downloadBytes in 1..MODEL_MAX_BYTES)
        require(installedBytes in 1..MODEL_MAX_BYTES)
        when (format) {
            LocalModelFormat.SENSE_VOICE_INT8 -> require(this.files.map { it.name } == listOf("model.int8.onnx", "tokens.txt"))
            LocalModelFormat.TINY_ASR -> require(id == SpeechModels.TINY &&
                downloadBytes == installedBytes && this.files == SpeechModels.tinyFiles)
            LocalModelFormat.VOX_MNN -> require(id == SpeechModels.VOX &&
                downloadBytes == installedBytes && this.files == SpeechModels.voxFiles)
            LocalModelFormat.SHERPA_NCNN -> {
                require(downloadBytes == installedBytes && this.files.map { it.name } == NcnnModels.names)
            }
            LocalModelFormat.GGUF_Q4_K_M -> {
                require(this.files.size <= 4 && downloadBytes == installedBytes)
                require(orderedGgufNames(this.files.map { it.name }))
            }
        }
        val canonical = buildString {
            append("zeroinput-local-model-v1\n$id\n${format.name}\n$inferenceContractSha256\n")
            this@LocalModelRelease.files.forEach { append("${it.name}\t${it.bytes}\t${it.sha256}\n") }
        }
        fingerprint = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.US_ASCII)).modelHex()
    }

    private fun orderedGgufNames(names: List<String>): Boolean {
        if (names.size == 1) return names.single().endsWith("-Q4_K_M.gguf")
        val prefix = names.first().substringBeforeLast("-00001-of-")
        val count = names.size.toString().padStart(5, '0')
        return prefix.endsWith("-Q4_K_M") && names.withIndex().all { (index, name) ->
            val shard = (index + 1).toString().padStart(5, '0')
            name == "$prefix-$shard-of-$count.gguf"
        }
    }
}

internal val ModelId = Regex("[a-z0-9][a-z0-9-]{0,47}")
internal val ModelSha256 = Regex("[a-f0-9]{64}")
private const val MODEL_MAX_BYTES = 4L shl 30

internal fun ByteArray.modelHex(): String = joinToString("") { "%02x".format(it) }

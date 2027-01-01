package dev.zeroinput.ime.localmodel

import dev.zeroinput.ime.BuildConfig
import java.security.MessageDigest

internal object SpeechModels {
    const val TINY = "tinyasr-zh"
    const val TINY_REVISION = "c2e03f26442ab2e4b9e14c3919a85eede2f86d84"
    const val VOX = "voxnexus-zipformer-zh"
    const val ONNX = "sherpa-onnx-sensevoice"

    // The stored choice identifies a reader. Both SenseVoice readers lease the original installation.
    fun installation(selection: String) =
        if (selection == ONNX) LocalModelCatalog.DICTATION_ID else selection

    val tinyFiles = listOf(
        LocalModelFile("zh.tzf.gz", 37_248_441, "5c381dab6ed388ac485c957835e3fe0d67edaebf00c98163b0666dabab478eea"),
        LocalModelFile("silero_vad.onnx.gz", 1_936_861, "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13"),
    )
    val voxFiles = listOf(
        LocalModelFile("encoder.mnn", 16_672_636, "dbbe86e8f90a94cc4cd2f54f4f6bab27dca70c72894c8d0cb3ca2032441c8184"),
        LocalModelFile("decoder.mnn", 7_264_604, "930e4b2d7130c2dcc5bec06c408e7883925834bd70501e716c0a60e196660415"),
        LocalModelFile("joiner.mnn", 2_018_496, "39a75e90007f5119bf0f9c5b6fad6896f9547c678f9cd3c09b27603c55927dec"),
        LocalModelFile("tokens.txt", 48_697, "8b294db9045d6e5f94647f4c1eec1af4da143a75053c399611444b378ff966ac"),
    )

    fun entries() = buildList {
        add(LocalModelEntry(
            "tinyasr", release(TINY, LocalModelFormat.TINY_ASR, tinyFiles, "tinyasr/$TINY_REVISION/zh/16000/beam4"),
            null, LocalModelSource(TINY_REVISION, LocalModelLicense.TINY), true, null,
            "https://github.com/dkaraush/tinyasr/tree/$TINY_REVISION", null,
            LocalModelWeightOrigin("dkaraush/tinyasr", TINY_REVISION),
        ))
        if (BuildConfig.VERIFY_VOX) {
            add(LocalModelEntry(
                "VoxNexus · Zipformer 14M", release(VOX, LocalModelFormat.VOX_MNN, voxFiles,
                    "VoxNexus-sherpa-mnn/0.1.1/zipformer/16000/greedy/tail-320ms"),
                null, null, false, null, "https://github.com/VoxNexusAI/VoxNexus-sherpa-mnn/tree/v0.1.1", null,
                LocalModelWeightOrigin("csukuangfj/sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23",
                    "204ad334e2e683fd295359930cc16fc0432a23ac"),
            ))
        }
    }

    private fun release(id: String, format: LocalModelFormat, files: List<LocalModelFile>, contract: String) =
        LocalModelRelease(id, format, files.sumOf { it.bytes },
            MessageDigest.getInstance("SHA-256").digest(contract.toByteArray(Charsets.US_ASCII)).modelHex(), files)
}

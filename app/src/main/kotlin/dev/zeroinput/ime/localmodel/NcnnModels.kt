package dev.zeroinput.ime.localmodel

import java.security.MessageDigest

/** CPU graphs and tokens only. The upstream tarballs also contain scripts and alternate exports. */
internal object NcnnModels {
    const val ZH = "zipformer-zh-14m"
    const val BILINGUAL = "zipformer-zh-en"
    val names = listOf("encoder", "decoder", "joiner").flatMap { part ->
        listOf("param", "bin").map { ext -> "${part}_jit_trace-pnnx.ncnn.$ext" }
    } + "tokens.txt"

    class Profile(
        val id: String,
        private val label: String,
        val origin: LocalModelWeightOrigin,
        val files: List<LocalModelFile>,
    ) {
        fun entry(): LocalModelEntry {
            val contract = "sherpa-ncnn-2.1.15/$id/16000/80/greedy/endpoint-off/tail-320ms"
            val digest = MessageDigest.getInstance("SHA-256").digest(contract.toByteArray(Charsets.US_ASCII)).modelHex()
            val release = LocalModelRelease(id, LocalModelFormat.SHERPA_NCNN, files.sumOf { it.bytes }, digest, files)
            return LocalModelEntry(label, release, null, LocalModelSource(LocalModelSource.ZIPFORMER, LocalModelLicense.APACHE_2, id),
                openForDownloads = true, parameterCount = null, modelCard = "https://huggingface.co/${origin.repository}",
                recommendedRamGb = null, upstreamWeights = origin)
        }
    }

    val profiles = listOf(
        Profile(ZH, "Zipformer ZH 14M",
            LocalModelWeightOrigin("marcoyang/sherpa-ncnn-streaming-zipformer-zh-14M-2023-02-23",
                "caf018c3b4ab7fabb313cbf89066283d38324682"),
            listOf(
                LocalModelFile(names[0], 131_638, "461946e4d609c50ad56e05997e8b0574b85c5a054c97078f9774ba2f288d1515"),
                LocalModelFile(names[1], 17_353_204, "ab6627f0bad28738e3a4a7ea0c6dbb7c231f18e1f16c7454465dae22557eb6ce"),
                LocalModelFile(names[2], 438, "2e72cd5dfd2299150b3e7389c5a97ecd8dee6f937e77162294646ae3d91c0b17"),
                LocalModelFile(names[3], 3_548_808, "efe0670c3303ddb5988885b9004c0dc7df1a7c77dad0aad4ee2bc00b904fe4fd"),
                LocalModelFile(names[4], 489, "8f01409278f72e8ab5c5fe3c94ffe1c7c533ceaa25965887cb56bb9314b2b8ea"),
                LocalModelFile(names[5], 3_875_600, "837f13b40a01ff8af10bbe33d32fb0273d46f7470ac9fc6e242980c80d8d86dc"),
                LocalModelFile(names[6], 48_697, "8b294db9045d6e5f94647f4c1eec1af4da143a75053c399611444b378ff966ac"),
            ),
        ),
        Profile(BILINGUAL, "Zipformer ZH-EN",
            LocalModelWeightOrigin("csukuangfj/sherpa-ncnn-streaming-zipformer-small-bilingual-zh-en-2023-02-16",
                "5fb2fb06fe78a776dbda78226c42d435359064f7"),
            listOf(
                LocalModelFile(names[0], 111_810, "8025162b7d5042a4b06f3794fcd6bda7533eec65ce50533df7d8b0d91ff70887"),
                LocalModelFile(names[1], 39_222_748, "0d3678d99dbb821d127511552c5c8451319a24469c5e5fbd9da1f7084254240f"),
                LocalModelFile(names[2], 439, "cb88f5894978fd3e85369d2f8ea55621809fceb2b5158243fb0cd025eb4f1aaf"),
                LocalModelFile(names[3], 6_412_296, "4d1bb6ff7176907da2d19f451ba5ac13d72b56c675c8c41abd6e2f35e99bd435"),
                LocalModelFile(names[4], 490, "75f733e68e479904181fdcf48a6a717b2b0fecbd364413e73bd44f25828922ce"),
                LocalModelFile(names[5], 7_219_652, "2ee60ac939e61494ef3cacf2768e0d786ed7461e636664f078dd6829877b6377"),
                LocalModelFile(names[6], 56_317, "a8e0e4ec53810e433789b54a5c0134a7eaa2ffca595a6334d54c00da858841d3"),
            ),
        ),
    )
}

package dev.zeroinput.security.message

import dev.zeroinput.security.message.XianyuCipher.AES_GCM
import dev.zeroinput.security.message.XianyuCipher.CAMELLIA_GCM
import dev.zeroinput.security.message.XianyuCipher.KUZNYECHIK_GCM
import dev.zeroinput.security.message.XianyuCipher.SERPENT_GCM
import dev.zeroinput.security.message.XianyuCipher.SM4_GCM
import dev.zeroinput.security.message.XianyuCipher.TWOFISH_GCM
import dev.zeroinput.security.message.XianyuCipher.XCHACHA20_POLY1305

internal enum class XianyuCipher(val display: String, val primitive: MessageCipher?) {
    AES_GCM("AES", MessageCipher.AES),
    XCHACHA20_POLY1305("XChaCha20", MessageCipher.XCHACHA20),
    CAMELLIA_GCM("Camellia", MessageCipher.CAMELLIA),
    TWOFISH_GCM("Twofish", MessageCipher.TWOFISH),
    SERPENT_GCM("Serpent", null),
    KUZNYECHIK_GCM("Kuznyechik", MessageCipher.KUZNYECHIK),
    SM4_GCM("SM4", MessageCipher.SM4);

    val id = name.lowercase()
    val keyBytes get() = if (this == SM4_GCM) 16 else 32
    val nonceBytes get() = primitive?.nonceBytes ?: 12
}

/** CVTENC01 text presets, in encryption order. Each layer has its own key and nonce. */
enum class XianyuSuite(val id: String, vararg layers: XianyuCipher) {
    AES("aes_gcm", AES_GCM),
    XCHACHA20("xchacha20_poly1305", XCHACHA20_POLY1305),
    CAMELLIA("camellia_gcm", CAMELLIA_GCM),
    TWOFISH("twofish_gcm", TWOFISH_GCM),
    SERPENT("serpent_gcm", SERPENT_GCM),
    KUZNYECHIK("kuznyechik_gcm", KUZNYECHIK_GCM),
    AES_XCHACHA20("aes_xchacha20_poly1305", AES_GCM, XCHACHA20_POLY1305),
    AES_TWOFISH("aes_twofish_gcm", AES_GCM, TWOFISH_GCM),
    AES_CAMELLIA("aes_camellia_gcm", AES_GCM, CAMELLIA_GCM),
    AES_TWOFISH_CAMELLIA("aes_twofish_camellia_gcm", AES_GCM, TWOFISH_GCM, CAMELLIA_GCM),
    AES_SERPENT_KUZNYECHIK("aes_serpent_kuznyechik_gcm", AES_GCM, SERPENT_GCM, KUZNYECHIK_GCM),
    FIVE("aes_twofish_camellia_serpent_kuznyechik_gcm",
        AES_GCM, TWOFISH_GCM, CAMELLIA_GCM, SERPENT_GCM, KUZNYECHIK_GCM),
    SM4("sm4_gcm", SM4_GCM),
    AES_SM4("aes_sm4_gcm", AES_GCM, SM4_GCM),
    SM4_SERPENT_KUZNYECHIK("sm4_serpent_kuznyechik_gcm", SM4_GCM, SERPENT_GCM, KUZNYECHIK_GCM),
    SIX("aes_twofish_camellia_serpent_kuznyechik_sm4_gcm",
        AES_GCM, TWOFISH_GCM, CAMELLIA_GCM, SERPENT_GCM, KUZNYECHIK_GCM, SM4_GCM),
    SEVEN("aes_xchacha20_twofish_camellia_serpent_kuznyechik_sm4_gcm",
        AES_GCM, XCHACHA20_POLY1305, TWOFISH_GCM, CAMELLIA_GCM, SERPENT_GCM, KUZNYECHIK_GCM, SM4_GCM);

    internal val ciphers = layers.toList()
    val label: String = when {
        ciphers.size > 1 -> ciphers.joinToString(" + ") { it.display }
        ciphers.single() == XCHACHA20_POLY1305 -> "XChaCha20-Poly1305"
        else -> ciphers.single().display + "-GCM"
    }
}

internal enum class XianyuProfile(val kdf: MessageKdf, val lanes: Int) {
    STANDARD(MessageKdf.STANDARD, 1),
    STRONG(MessageKdf.INCREASED, 2),
    EXTREME(MessageKdf.HIGH_MEMORY, 4);

    val id = name.lowercase()

    companion object {
        fun from(kdf: MessageKdf) = entries.singleOrNull { it.kdf == kdf } ?: throw MessageFailure()
    }
}

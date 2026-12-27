package dev.zeroinput.ime.testing

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal fun languagePackArchive(version: String, displayName: String, value: String): ByteArray =
    languagePackArchive(version, displayName, "nihao\t$value\n".toByteArray())

internal fun languagePackArchive(version: String, displayName: String, dictionary: ByteArray, languageTag: String = "zh"): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256").digest(dictionary).joinToString("") { "%02x".format(it) }
    val manifest = """{"formatVersion":1,"id":"product-ux-fixture","displayName":"$displayName",
        "languageTag":"$languageTag","version":"$version","engineId":"fixture",
        "files":[{"path":"dictionary.txt","sha256":"$digest","size":${dictionary.size}}]}"""
    val output = ByteArrayOutputStream()
    ZipOutputStream(output).use { zip ->
        zip.putNextEntry(ZipEntry("manifest.json"))
        zip.write(manifest.toByteArray())
        zip.closeEntry()
        zip.putNextEntry(ZipEntry("dictionary.txt"))
        zip.write(dictionary)
        zip.closeEntry()
    }
    return output.toByteArray()
}

package dev.zeroinput.ime.benchmark

import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.PublicDictionaryFile
import dev.zeroinput.engine.api.PublicDictionarySnapshot
import dev.zeroinput.engine.api.PublicDictionarySource
import dev.zeroinput.engine.api.PublicResourceLease
import dev.zeroinput.engine.api.PublicResourceSource
import dev.zeroinput.engine.rime.RimeEngineFactory
import dev.zeroinput.ime.ZeroInputApplication
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class PublicRimeDeploymentBenchmarkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val base = instrumentation.targetContext

    @Test fun isolatedPublicGenerations() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("publicDeploymentBenchmark") == "true")
        val rounds = args.getString("publicDeploymentRounds")?.toInt() ?: 1
        val traceReuse = args.getString("publicDeploymentTrace") == "true"
        check(rounds in 1..5 && (!traceReuse || rounds == 1))
        val graph = (base.applicationContext as ZeroInputApplication).graph
        graph.engineExecutor.submit {
            graph.rime.close()
            repeat(rounds) { sampleGenerations(graph.engineExecutor, it + 1, traceReuse) }
        }.get(20, TimeUnit.MINUTES)
    }

    private fun sampleGenerations(worker: ExecutorService, round: Int, traceReuse: Boolean) {
        val fixture = Files.createTempDirectory(base.cacheDir.toPath(), "p2-public-rime-").toFile()
        val storage = fixture.resolve("rime")
        val source = FixtureSource()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = fixture
        }
        val resources = object : PublicResourceSource {
            override val revision = 0L
            override fun acquire(id: String): PublicResourceLease? = null
        }
        fun factory() = RimeEngineFactory(context, worker, source, resources)
        try {
            factory().use { fresh ->
                measure("fresh", round, storage) { ready(fresh) }
                verifyPublicConversion(fresh)
            }
            val marker = storage.resolve("verified-generation")
            val original = marker.readText()
            factory().use { reused ->
                val profile = base.filesDir.resolve("p2-deployment-reuse.trace")
                if (traceReuse) Debug.startMethodTracing(profile.absolutePath, 32 * 1024 * 1024)
                try { measure("reuse", round, storage) { ready(reused) } }
                finally { if (traceReuse) Debug.stopMethodTracing() }
                check(marker.readText() == original)
                verifyPublicConversion(reused)
                if (traceReuse) return
                requireNotNull(reused.createNativeOrNull()).use {
                    source.snapshot = PublicDictionarySnapshot(emptyList(), disabledBuiltInTables = setOf("shici"))
                    reused.runtime.dictionariesChanged()
                    reused.runtime.prepareDictionariesIfIdle()
                    check(marker.readText() == original && storage.resolve("shared-$original").isDirectory)
                    verifyPublicConversion(reused)
                }
                measure("switch", round, storage) {
                    reused.runtime.prepareDictionariesIfIdle()
                    check(reused.runtime.isReady)
                }
                check(marker.readText() != original && !storage.resolve("shared-$original").exists())
                verifyPublicConversion(reused)
            }
            check(!storage.listFiles().orEmpty().any { it.resolve("dicts/shici.dict.yaml").exists() })
            val lastGood = marker.readText()
            val badTable = fixture.resolve("public-tampered.dict.yaml").apply { writeText("public invalid table\n") }
            source.snapshot = source.snapshot.copy(extraFiles = listOf(
                PublicDictionaryFile("public_fixture", badTable.absolutePath, "0".repeat(64)),
            ))
            storage.resolve("prepare-public-interruption/fixture").apply {
                check(parentFile?.mkdirs() == true)
                writeText("public unfinished output\n")
            }
            factory().use { recovering ->
                measure("failed_switch", round, storage) { ready(recovering) }
                check(marker.readText() == lastGood)
                check(storage.listFiles().orEmpty().count { it.name.startsWith("shared-") } == 1)
                check(storage.listFiles().orEmpty().none { it.name.startsWith("prepare-") })
                check(!storage.resolve("shared-$lastGood/extra_public_fixture.dict.yaml").exists())
                verifyPublicConversion(recovering)
            }
        } finally {
            check(fixture.deleteRecursively()) { "Could not remove isolated public deployment" }
        }
    }

    private fun ready(factory: RimeEngineFactory) {
        check(factory.warmUp() && factory.runtime.isReady) { "Public native initialization failed" }
    }

    private fun verifyPublicConversion(factory: RimeEngineFactory) {
        requireNotNull(factory.createNativeOrNull()).use { engine ->
            engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
            "nihao".forEach { engine.handle(EngineKey.Character(it.toString())) }
            check(engine.snapshot.candidates.any { it.text == "你好" })
        }
    }

    private fun measure(name: String, round: Int, storage: File, operation: () -> Unit) {
        val before = usage(storage)
        val sampler = DeploymentSampler(storage, before)
        val io = readIo()
        val start = SystemClock.elapsedRealtimeNanos()
        val elapsed: Long
        val delta: Io
        try {
            operation()
            elapsed = SystemClock.elapsedRealtimeNanos() - start
            delta = readIo() - io
        } finally { sampler.stop() }
        val after = usage(storage)
        val result = listOf(round.toLong(), elapsed, before.total, after.total,
            maxOf(sampler.totalPeak, after.total), maxOf(sampler.stagingPeak, after.staging),
            sampler.snapshots, delta.logicalRead, delta.storageRead, delta.storageWritten)
        instrumentation.sendStatus(0, Bundle().apply { putString("p2_deploy_$name", result.joinToString(",")) })
    }

    private fun readIo(): Io {
        val values = File("/proc/self/io").readLines().associate { it.substringBefore(':') to it.substringAfter(':').trim().toLong() }
        return Io(checkNotNull(values["rchar"]), checkNotNull(values["read_bytes"]), checkNotNull(values["write_bytes"]))
    }

    private data class Io(val logicalRead: Long, val storageRead: Long, val storageWritten: Long) {
        operator fun minus(other: Io) = Io(logicalRead - other.logicalRead, storageRead - other.storageRead,
            storageWritten - other.storageWritten)
    }

    private class FixtureSource : PublicDictionarySource {
        var snapshot = PublicDictionarySnapshot(emptyList())
        override fun enabledFiles() = snapshot.extraFiles
        override fun <T> withSnapshot(consume: (PublicDictionarySnapshot) -> T) = consume(snapshot)
    }
}

private data class Allocated(val total: Long, val staging: Long)

private fun usage(root: File): Allocated {
    var total = 0L
    var staging = 0L
    val seen = HashSet<Pair<Long, Long>>()
    fun visit(path: File, temporary: Boolean) {
        val stat = try { Os.lstat(path.absolutePath) } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return
            throw error
        }
        if (!seen.add(stat.st_dev to stat.st_ino)) return
        val bytes = stat.st_blocks * 512
        total += bytes
        if (temporary) staging += bytes
        if (OsConstants.S_ISDIR(stat.st_mode)) path.listFiles().orEmpty().forEach { child ->
            val staged = path == root && (child.name.startsWith("prepare-") || child.name.startsWith("base-prepare-"))
            visit(child, temporary || staged)
        }
    }
    visit(root, false)
    return Allocated(total, staging)
}

private class DeploymentSampler(root: File, before: Allocated) {
    private val sampling = AtomicBoolean(true)
    var totalPeak = before.total
        private set
    var stagingPeak = before.staging
        private set
    var snapshots = 0L
        private set
    private var failure: Throwable? = null
    private val worker = Thread({
        try {
            while (sampling.get()) {
                val value = usage(root)
                totalPeak = maxOf(totalPeak, value.total)
                stagingPeak = maxOf(stagingPeak, value.staging)
                snapshots++
                SystemClock.sleep(25)
            }
        } catch (error: Exception) { failure = error }
    }, "public-deployment-sampler").apply { start() }

    fun stop() {
        sampling.set(false)
        worker.join(3_000)
        check(!worker.isAlive && snapshots > 0) { "Deployment samples were unavailable" }
        failure?.let { throw it }
    }
}

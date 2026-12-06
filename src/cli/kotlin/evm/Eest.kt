package evm

import java.io.File
import java.math.BigInteger
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.system.exitProcess

private data class Options(
    var directory: String? = System.getenv("EEST_DIR"),
    var filter: String = "",
    var fork: String? = null,
    var tiers: IntArray = intArrayOf(-1),
    var threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4),
    var maxErrors: Int = 20,
    var expected: Int? = null,
    var shard: Int = 1,
    var shardCount: Int = 1
)

private fun options(args: Array<String>): Options {
    val o = Options()
    var i = 0
    fun value(): String = args.getOrNull(i++) ?: error("missing argument")
    while (i < args.size) when (val flag = value()) {
        "--dir" -> o.directory = value()
        "--filter" -> o.filter = value()
        "--fork" -> o.fork = value()
        "--threads" -> o.threads = value().toInt().also { require(it > 0) }
        "--shard" -> {
            val pair = value().split('/')
            require(pair.size == 2) { "shard must be INDEX/COUNT (1 based)" }
            o.shard = pair[0].toInt()
            o.shardCount = pair[1].toInt()
            require(o.shard in 1..o.shardCount) { "shard index out of range" }
        }
        "--max-failures" -> o.maxErrors = value().toInt().also { require(it >= 0) }
        "--expect-count" -> o.expected = value().toInt().also { require(it > 0) }
        "--tier0" -> o.tiers = intArrayOf(0)
        "--tier1" -> o.tiers = intArrayOf(1)
        "--all-tiers" -> o.tiers = intArrayOf(-1, 0, 1)
        "--tier" -> o.tiers = when (value()) {
            "adaptive" -> intArrayOf(-1)
            "0" -> intArrayOf(0)
            "1" -> intArrayOf(1)
            else -> error("tier must be adaptive, 0, or 1")
        }
        else -> error("unknown argument $flag")
    }
    return o
}

private class Results(private val maxErrors: Int) {
    val passed = Array(3) { AtomicInteger() }
    val failed = Array(3) { AtomicInteger() }
    val badFiles = AtomicInteger()
    private val reports = AtomicInteger()
    fun report(text: String) {
        if (reports.getAndIncrement() < maxErrors) System.err.println(text)
    }
}

/** A bounded first discrepancy helps locate gas, storage, creation and rollback failures. */
internal fun stateDiff(world: World, state: Any?): String {
    if (state !is Map<*, *>) return ""
    val expectedAccounts = HashSet<BigInteger>()
    for ((address, value) in state) {
        val id = quantity(address)
        expectedAccounts.add(id)
        val entry = value.obj()
        val a = world.accounts.firstOrNull { it.exists && it.address == id }
            ?: return "missing account $address"
        val expectedBalance = entry.q("balance")
        if (a.balance != expectedBalance) return "$address balance delta=${a.balance - expectedBalance}"
        if (a.nonce != entry.q("nonce")) return "$address nonce=${a.nonce} expected=${entry["nonce"]}"
        if (!a.code.contentEquals(raw(entry["code"]))) return "$address code differs length=${a.code.size}"
        val storage = entry["storage"].obj()
        val expectedSlots = HashMap<BigInteger, BigInteger>()
        for ((k, v) in storage) {
            val valueAtSlot = quantity(v)
            if (valueAtSlot.signum() != 0) expectedSlots[quantity(k)] = valueAtSlot
        }
        val word = LongArray(4)
        for (i in 0 until world.store.size) {
            if (world.store.account(i) != a.id) continue
            for (j in 0..3) word[j] = world.store.key(i, j)
            val key = word.num(0)
            for (j in 0..3) word[j] = world.store.current(i, j)
            val actual = word.num(0)
            val expected = expectedSlots.remove(key) ?: ZERO
            if (actual != expected) return "$address slot=${key.toString(16)} got=${actual.toString(16)} expected=${expected.toString(16)}"
        }
        if (expectedSlots.isNotEmpty()) return "$address missing slot=${expectedSlots.keys.first().toString(16)}"
    }
    val extra = world.accounts.firstOrNull { it.exists && it.address !in expectedAccounts }
    return if (extra == null) "" else "unexpected account=${extra.address.toString(16)}"
}

private fun runFile(file: File, o: Options, result: Results) {
    val document = file.bufferedReader().use { Json(it).document().obj() }
    for ((name, fixture) in document) {
        if (o.filter !in file.path && o.filter !in name) continue
        val test = fixture.obj()
        val post = test["post"].obj()
        for ((fork, cases) in post) {
            if (fork == "Amsterdam" || (o.fork != null && fork != o.fork)) continue
            require(cases is List<*>) { "post.$fork must be an array" }
            for ((index, item) in cases.withIndex()) {
                val case = item.obj()
                for (tier in o.tiers) {
                    val problem = try {
                        eestCase(test, fork, case, tier)
                    } catch (e: Exception) {
                        "${e.javaClass.simpleName}: ${e.message} at ${e.stackTrace.firstOrNull()}"
                    }
                    if (problem == null) result.passed[tier + 1].incrementAndGet()
                    else {
                        result.failed[tier + 1].incrementAndGet()
                        result.report("${file.path} $name post.$fork[$index] tier=$tier $problem")
                    }
                }
            }
        }
    }
}

private fun suite(o: Options): Boolean {
    val dir = File(requireNotNull(o.directory) { "supply --dir <state_tests> or EEST_DIR" })
    require(dir.exists()) { "fixture path does not exist: $dir" }
    val allFiles = if (dir.isFile) listOf(dir) else dir.walkTopDown()
        .onEnter { it != File(dir, "for_amsterdam") || dir.name != "state_tests" }
        .onFail { _, e -> throw e }
        .filter { it.isFile && it.extension == "json" }.toList().sortedBy { it.path }
    val files = if (o.shardCount == 1) allFiles
        else allFiles.filterIndexed { index, _ -> index % o.shardCount == o.shard - 1 }
    require(files.isNotEmpty()) { "no fixture files in $dir" }
    val expected = o.expected ?: if (dir.isDirectory && dir.name == "state_tests" && o.filter.isEmpty() && o.fork == null && o.shardCount == 1) 66652 else null
    val result = Results(o.maxErrors)
    val next = AtomicInteger()
    val workers = minOf(o.threads, files.size)
    val executor = Executors.newFixedThreadPool(workers)
    val completedFiles = AtomicInteger()
    val active = AtomicReferenceArray<String?>(workers)
    val progress = Executors.newSingleThreadScheduledExecutor()
    var lastFinished = -1
    progress.scheduleAtFixedRate({
        val count = completedFiles.get()
        val t = o.tiers[0] + 1
        val stalled = if (count == lastFinished) (0 until workers).mapNotNull { active[it] }.joinToString(" ") else ""
        System.err.println("EEST files=$count/${files.size} passed=${result.passed[t]} failed=${result.failed[t]} $stalled".trimEnd())
        lastFinished = count
    }, 30, 30, TimeUnit.SECONDS)
    System.err.println("EEST files=${files.size} workers=$workers shard=${o.shard}/${o.shardCount}")
    try {
        val tasks = List(workers) { worker ->
            executor.submit {
                while (true) {
                    val index = next.getAndIncrement()
                    if (index >= files.size) break
                    val file = files[index]
                    active.set(worker, file.name)
                    try {
                        runFile(file, o, result)
                    } catch (e: Exception) {
                        result.badFiles.incrementAndGet()
                        result.report("${file.path} invalid fixture: ${e.message}")
                    }
                    completedFiles.incrementAndGet()
                }
                active.set(worker, null)
            }
        }
        for (task in tasks) task.get()
    } finally {
        progress.shutdownNow()
        executor.shutdownNow()
    }
    var ok = result.badFiles.get() == 0
    for (tier in o.tiers) {
        val passed = result.passed[tier + 1].get()
        val failed = result.failed[tier + 1].get()
        val total = passed + failed
        val label = if (tier == -1) "adaptive" else tier.toString()
        println("EEST SUMMARY tier=$label passed=$passed failed=$failed total=$total fixture_errors=${result.badFiles}")
        if (passed == 0 || failed != 0) ok = false
        if (expected != null && total != expected) {
            System.err.println("tier=$label expected $expected post cases, counted $total")
            ok = false
        }
    }
    return ok
}

fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("--help"))) {
        println("guillotine-kotlin-eest --dir PATH [--filter SUBSTRING] [--fork NAME] [--threads N] " +
            "[--tier0 | --tier1 | --all-tiers] [--max-failures N] [--expect-count N] [--shard INDEX/COUNT]")
        return
    }
    try {
        if (!suite(options(args))) exitProcess(1)
    } catch (e: Exception) {
        System.err.println("EEST: ${e.cause ?: e}")
        exitProcess(2)
    }
}

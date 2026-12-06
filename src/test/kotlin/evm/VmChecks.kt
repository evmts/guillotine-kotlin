package evm

import java.util.Random

object VmChecks {
    private fun bytes(vararg ops: Int) = ByteArray(ops.size) { ops[it].toByte() }

    fun run() {
        checkDeepCalls()
        val vm = Vm()
        val sum = bytes(0x60, 0xa, 0x60, 0x20, 0x01, 0x5f, 0x52, 0x60, 32, 0x5f, 0xf3)
        for (tier in -1..1) {
            repeat(5) {
                check(vm.run(sum, 100, tier = tier))
                check(vm.output.size == 32 && vm.output.take(31).all { it.toInt() == 0 } && vm.output.last().toInt() == 42)
                check(vm.gasLeft == 78L)
            }
            check(vm.run(bytes(0x60, 0x5b, 0x60, 0x00, 0x57), 100, tier = tier).not())
            check(vm.error == "invalid jump")
            check(vm.run(bytes(0x5f, 0x60, 0xff, 0x57), 15, tier = tier))
            check(vm.run(bytes(0x60, 4, 0x56, 0xfe, 0x5b), 12, tier = tier))
            check(!vm.run(bytes(0x60, 1, 0x56), 100, tier = tier))
            check(!vm.run(bytes(0x5f), 100, fork = Fork.PARIS, tier = tier))
            check(!vm.run(bytes(0x1e), 100, fork = Fork.PRAGUE, tier = tier))
            check(!vm.run(bytes(0x01), 100, tier = tier))
            check(!vm.run(ByteArray(1025) { 0x5f }, 3000, tier = tier))
            check(vm.gasLeft == 0L)
            val slice = bytes(0x5f, 0x35, 0x5f, 0x52, 0x60, 32, 0x5f, 0xf3)
            check(vm.run(slice, 100, bytes(0x11, 0x22), tier = tier))
            check(vm.output[0].toInt() == 0x11 && vm.output[1].toInt() == 0x22 && vm.output.drop(2).all { it.toInt() == 0 })
            val zeroRange = bytes(0x5f, 0x60, 1, 0x60, 255, 0x1b, 0xf3)
            check(vm.run(zeroRange, 100, tier = tier) && vm.output.isEmpty() && vm.memSize == 0)
        }
        val pcs = mutableListOf<Int>()
        val observer = object : VmTrace() {
            override fun step(vm: Vm, pc: Int, op: Int, cost: Int, stack: LongArray, words: Int, tier: Int) {
                pcs.add(pc)
                if (op == 1) check(words == 2 && stack[vm.stackBase] == 10L && stack[vm.stackBase + 4] == 32L && vm.gasLeft == 94L)
            }
        }
        check(vm.runTraced(sum, 100, Vm.EMPTY, Fork.OSAKA, 1, observer))
        check(pcs == listOf(0, 2, 4, 5, 6, 7, 9, 10))

        // Observe each original stack while Tier 1 substitutes the reported fusion.
        val sequences = listOf(
            bytes(0x60, 6, 0x60, 7, 0x80, 0x91, 0x02) to T1.DUPSWAPMUL,
            bytes(0x60, 6, 0x60, 7, 0x80, 0x91, 0x01) to T1.DUPSWAPADD,
            bytes(0x60, 6, 0x60, 7, 0x90, 0x50) to T1.SWAPPOP,
            bytes(0x60, 6, 0x60, 7, 0x60, 8, 0x91, 0x50) to T1.SWAPPOP,
            bytes(0x60, 5, 0x60, 1, 0x60, 1, 0x60, 0xa0, 0x1b, 0x03, 0x16) to T1.FOLDAND,
            bytes(0x63, 0x4e, 0x48, 0x7b, 0x71, 0x60, 0xe0, 0x1b) to T1.FOLD,
            bytes(0x60, 9, 0x60, 3, 0x81, 0x10, 0x15, 0x60, 12, 0x57, 0xfe, 0x00, 0x5b) to T1.DLTJ,
            bytes(0x60, 9, 0x80, 0x60, 9, 0x14, 0x60, 10, 0x57, 0xfe, 0x5b) to T1.EQKJ,
            bytes(0x60, 9, 0x7f) + ByteArray(32) { 0x11 } + bytes(0x82 - 1, 0x14, 0x60, 42, 0x57, 0x5f, 0x5f, 0x5b) to T1.EQKJ,
            bytes(0x60, 8, 0x60, 77, 0x90, 0x56, 0xfe, 0xfe, 0x5b) to T1.SWAPJ,
            bytes(0x60, 77, 0x60, 9, 0x5f, 0x5f, 0x50, 0x50, 0x56, 0x5b) to T1.POPNJ,
            bytes(0x60, 0x42, 0x60, 32, 0x52, 0x60, 16, 0x60, 16, 0x81, 0x01, 0x51) to T1.DUPADDMLOAD,
            bytes(0x60, 0xfe, 0x5f, 0x53, 0x5f, 0x80, 0x51, 0x60, 192, 0x1d) to T1.MLOADSAR,
            bytes(0x7f) + ByteArray(32) { 0xf1.toByte() } + bytes(0x60, 68, 0x1d) to T1.SAR1,
            bytes(0x7f) + ByteArray(32) { 0xf1.toByte() } + bytes(0x60, 131, 0x1c, 0x60, 77, 0x1b) to T1.SHL1,
            bytes(0x60, 9, 0x60, 200, 0x90, 0x03, 0x60, 5, 0x90, 0x04, 0x60, 7, 0x02) to T1.SUBK,
            bytes(0x60, 9, 0x60, 3, 0x10, 0x60, 9, 0x57, 0xfe, 0x5b, 0x5f) to T1.LTJ
        )
        for ((prefix, handler) in sequences) {
            val program = prefix + bytes(0x5f, 0x52, 0x60, 32, 0x5f, 0xf3)
            check(vm.run(program, 1000, tier = 0))
            val expected = vm.output
            val left = vm.gasLeft
            var observed = 0
            val counts = object : VmTrace() {
                override fun dispatch(vm: Vm, pc: Int, op: Int, tier: Int) {
                    if (op == 256 + handler) observed++
                }
            }
            for (tier in intArrayOf(1, -1)) repeat(Schedule.HOT + 2) {
                check(vm.run(program, 1000, tier = tier) && vm.output.contentEquals(expected) && vm.gasLeft == left) {
                    "handler $handler tier $tier"
                }
            }
            check(vm.runTraced(program, 1000, Vm.EMPTY, Fork.OSAKA, 1, counts))
            check(vm.output.contentEquals(expected) && vm.gasLeft == left && observed == 1) { "handler $handler" }
        }
        differentialChecks()

        // Cross-check fused/defused control flow including an untaken branch whose
        // destination is outside code, and every boundary around the block gas cost.
        val end = bytes(0x5f, 0x52, 0x60, 32, 0x5f, 0xf3)
        val guard = bytes(0x60, 9, 0x60, 7, 0x81, 0x81, 0x10, 0x60, 11, 0x57, 0xfe, 0x5b, 0x01) + end
        val noJump = bytes(0x60, 1, 0x15, 0x60, 255, 0x57, 0x60, 8) + end
        val branches = listOf(guard, noJump,
            bytes(0x60, 1, 0x15, 0x60, 6, 0x57, 0x5b, 0x60, 2) + end,
            bytes(0x60, 42, 0x60, 6, 0x90, 4) + end,
            bytes(0x60, 42, 0x60, 1, 0x60, 2, 0x50, 0x50) + end,
            bytes(0x60, 0, 0x51) + end,
            bytes(0x60, 19, 0x60, 4, 0x52, 0x60, 4, 0x51) + end)
        val defused = Vm(fusionEnabled = false)
        for (program in branches) for (gas in 0L..65L) {
            val good = defused.run(program, gas, tier = 1)
            check(vm.run(program, gas, tier = 1) == good)
            check(vm.output.contentEquals(defused.output) && vm.gasLeft == defused.gasLeft && vm.error == defused.error)
        }
        check(vm.run(guard, 100, tier = 1) && vm.output[31].toInt() == 16)
        var fusedCount = 0
        val census = object : VmTrace() {
            override fun dispatch(vm: Vm, pc: Int, op: Int, tier: Int) {
                if (op >= 256) fusedCount++
            }
        }
        check(defused.runTraced(guard, 100, Vm.EMPTY, Fork.OSAKA, 1, census) && fusedCount == 0)
        check(vm.runTraced(guard, 100, Vm.EMPTY, Fork.OSAKA, 1, census) && fusedCount > 0)

        val save = bytes(0x60, 77, 0x5f, 0x55, 0x5f, 0x5f, 0xfd)
        check(!vm.run(save, 50000) && vm.error == "revert")
        val slot = vm.slots.slot(vm.account, 0, 0, 0, 0)
        check(vm.slots.current(slot, 0) == 0L && !vm.slots.warm(slot))

        // Compare the local boundary proof with a linear decoder, including PUSH data
        // containing 0x5b and long chains of apparent PUSH instructions.
        val rng = Random(0x5b)
        repeat(128) {
            val code = ByteArray(600)
            for (i in code.indices) code[i] = when (rng.nextInt(4)) {
                0 -> 0x5b
                1 -> rng.nextInt(256).toByte()
                else -> (0x60 + rng.nextInt(32)).toByte()
            }
            val boundaries = BooleanArray(code.size)
            var pc = 0
            while (pc < code.size) {
                val op = code[pc].toInt() and 255
                boundaries[pc] = op == 0x5b
                pc += if (op in 0x60..0x7f) op - 0x5e else 1
            }
            val schedule = Schedule(code, Fork.OSAKA)
            for (i in code.lastIndex downTo 0) if (code[i].toInt() == 0x5b) {
                check(schedule.prove(i) == boundaries[i]) { "jump proof at $i" }
            }
        }
    }
}

/**
 * Random straight-line and looping programs must agree on success, gas, output and
 * memory size in Tier 0, unfused Tier 1, fused Tier 1 and adaptive dispatch.
 */
internal fun differentialChecks() {
    val rng = Random(0x71e4)
    val pool = intArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0a, 0x0b, 0x10, 0x11, 0x12, 0x13,
        0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x1b, 0x1c, 0x1d, 0x1e, 0x20, 0x35, 0x36, 0x38, 0x50, 0x51, 0x52,
        0x53, 0x54, 0x55, 0x58, 0x59, 0x5a, 0x5c, 0x5d, 0x5e, 0x5f, 0x80, 0x81, 0x82, 0x83, 0x90, 0x91, 0x92, 0x50,
        0x50, 0x80, 0x90, 0x91, 0x01, 0x51, 0x15)
    val engines = listOf(Vm() to 0, Vm(fusionEnabled = false) to 1, Vm() to 1, Vm() to -1)
    val input = ByteArray(70) { (it * 37 + 5).toByte() }
    repeat(6000) { round ->
        val out = java.io.ByteArrayOutputStream()
        fun push(value: Long, width: Int) {
            out.write(0x5f + width)
            for (i in width - 1 downTo 0) out.write((value ushr (8 * i)).toInt())
        }
        // Seed operands, then a counted loop whose body mixes fusable shapes.
        repeat(4 + rng.nextInt(6)) {
            when (rng.nextInt(5)) {
                0 -> push(rng.nextLong(), 8)
                1 -> { out.write(0x7f); repeat(32) { out.write(rng.nextInt(256)) } }
                2 -> push(rng.nextInt(300).toLong(), 2)
                else -> push(rng.nextInt(64).toLong(), 1)
            }
        }
        push((1 + rng.nextInt(5)).toLong(), 1)
        val head = out.size()
        out.write(0x5b)
        repeat(rng.nextInt(40)) {
            when (rng.nextInt(16)) {
                0 -> push(rng.nextInt(260).toLong(), 1 + rng.nextInt(2))
                1 -> { push(rng.nextInt(200).toLong(), 1); out.write(intArrayOf(0x51, 0x52, 0x01, 0x02, 0x16, 0x1b, 0x1c, 0x1d)[rng.nextInt(8)]) }
                2 -> { push((1 + rng.nextInt(9)).toLong(), 1); out.write(0x90); out.write(if (rng.nextBoolean()) 0x03 else 0x04) }
                3 -> { out.write(0x80 + rng.nextInt(4)); out.write(0x01); out.write(0x51) }
                4 -> { out.write(0x80); out.write(0x91); out.write(1 + rng.nextInt(2)) }
                5 -> { out.write(0x51); push((192 + rng.nextInt(64)).toLong(), 1); out.write(0x1d) }
                6 -> { out.write(0x90 + rng.nextInt(4)); out.write(0x50) }
                7 -> { push(rng.nextInt(3).toLong(), 1); push(rng.nextInt(300).toLong(), 1 + rng.nextInt(2)); push(rng.nextInt(260).toLong(), 2); out.write(0x1b); if (rng.nextBoolean()) out.write(0x03); if (rng.nextBoolean()) out.write(0x16) }
                8 -> { push(rng.nextLong(), 1 + rng.nextInt(8)); out.write(intArrayOf(0x02, 0x04, 0x06, 0x05, 0x07, 0x0b, 0x1a)[rng.nextInt(7)]) }
                else -> out.write(pool[rng.nextInt(pool.size)])
            }
        }
        // Counter sits under whatever the body left. Normalize by storing the top and reloading the counter.
        out.write(0x5f); out.write(0x52)
        val exit = rng.nextInt(7)
        when (exit) {
            0 -> { out.write(0x80 + rng.nextInt(3)); out.write(0x80 + rng.nextInt(3)); out.write(0x10 + rng.nextInt(5)); push(head.toLong(), 2); out.write(0x57) }
            1 -> { out.write(0x15); push(head.toLong(), 1 + rng.nextInt(2)); out.write(0x57) }
            2 -> { out.write(0x10 + rng.nextInt(5)); if (rng.nextBoolean()) out.write(0x15); push(head.toLong(), 2); out.write(0x57) }
            4 -> { out.write(0x81 + rng.nextInt(3)); out.write(0x10 + rng.nextInt(5)); if (rng.nextBoolean()) out.write(0x15); push(head.toLong(), 2); out.write(0x57) }
            5 -> { out.write(0x80 + rng.nextInt(3)); push(rng.nextInt(3).toLong(), 1 + rng.nextInt(32)); out.write(0x14); push(head.toLong(), 2); out.write(0x57) }
            6 -> { push(rng.nextInt(3).toLong(), 1 + rng.nextInt(32)); out.write(0x81 + rng.nextInt(3)); out.write(0x14); push(head.toLong(), 2); out.write(0x57) }
            else -> { push(head.toLong(), 2); out.write(0x57) }
        }
        out.write(0x59); out.write(0x5f); out.write(0xf3)
        val program = out.toByteArray()
        val gas = if (rng.nextInt(4) == 0) rng.nextInt(400).toLong() else 30_000L + rng.nextInt(3000)
        val reference = engines[0].first
        reference.slots.clear()
        val expected = reference.run(program, gas, input, Fork.OSAKA, 0)
        for ((vm, tier) in engines.drop(1)) repeat(if (tier == -1) Schedule.HOT + 2 else 1) {
            vm.slots.clear()
            val ok = vm.run(program, gas, input, Fork.OSAKA, tier)
            check(ok == expected && vm.gasLeft == reference.gasLeft && (vm.error == "revert") == (reference.error == "revert") &&
                (!ok || (vm.output.contentEquals(reference.output) && vm.memSize == reference.memSize))) {
                "round $round tier $tier fused=${vm.fusionEnabled} ok=$ok/$expected gas=${vm.gasLeft}/${reference.gasLeft} " +
                    "error=${vm.error}/${reference.error} code=${program.hex()} limit=$gas"
            }
        }
    }
}

internal fun checkDeepCalls() {
    // Before EIP-150, each child can receive almost the parent's entire budget.
    // The bytecode reserves 100 gas at each level, calls itself, and returns STOP.
    val code = byteArrayOf(0x60,0,0x60,0,0x60,0,0x60,0,0x60,0,0x30,0x60,100,0x5a,0x03,0xf1.toByte(),0)
    val block = Block(ZERO, ZERO, ZERO, ZERO, ZERO, java.math.BigInteger.valueOf(10000000), ONE)
    var error: Throwable? = null
    val worker = Thread(null, Runnable {
        try {
            for (tier in -1..1) {
                val w = World(Fork.FRONTIER, block, tier)
                val a = w.account(java.math.BigInteger.valueOf(0x1000))
                a.code = code
                a.exists = true
                var deepest = 0
                var callOps = 0
                w.observer = object : VmTrace() {
                    override fun step(vm: Vm, pc: Int, op: Int, cost: Int, stack: LongArray, words: Int, tier: Int) {
                        deepest = maxOf(deepest, vm.depth)
                        if (op == 0xf1) callOps++
                    }
                }
                val r = w.message(1, a, a, ZERO, ZERO, 1_000_000L, NO_BYTES, 0xf1, false)
                check(r.ok && deepest == 1025 && callOps == 1025) { "depth=$deepest calls=$callOps result=$r" }
            }
        } catch (t: Throwable) {
            error = t
        }
    }, "evm-depth-check", 256 * 1024L)
    worker.start()
    worker.join()
    error?.let { throw it }
}

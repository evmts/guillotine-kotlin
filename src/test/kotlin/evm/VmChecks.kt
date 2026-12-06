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
                if (op == 1) check(words == 2 && stack[0] == 10L && stack[4] == 32L && vm.gasLeft == 94L)
            }
        }
        check(vm.runTraced(sum, 100, Vm.EMPTY, Fork.OSAKA, 1, observer))
        check(pcs == listOf(0, 2, 4, 5, 6, 7, 9, 10))

        // Observe each original stack while Tier 1 substitutes the reported fusion.
        val sequences = listOf(
            bytes(0x60, 6, 0x60, 7, 0x80, 0x91, 0x02),
            bytes(0x60, 6, 0x60, 7, 0x80, 0x91, 0x01),
            bytes(0x60, 6, 0x60, 7, 0x90, 0x50),
            bytes(0x60, 0x42, 0x60, 32, 0x52, 0x60, 16, 0x80, 0x01, 0x51),
            bytes(0x60, 0xfe, 0x5f, 0x53, 0x5f, 0x51, 0x60, 192, 0x1d)
        )
        for (prefix in sequences) {
            val program = prefix + bytes(0x5f, 0x52, 0x60, 32, 0x5f, 0xf3)
            check(vm.run(program, 1000, tier = 0))
            val expected = vm.output
            val left = vm.gasLeft
            var observed = 0
            val counts = object : VmTrace() {
                override fun dispatch(vm: Vm, pc: Int, op: Int, tier: Int) {
                    if (op >= 512) observed++
                }
            }
            check(vm.run(program, 1000, tier = 1) && vm.output.contentEquals(expected) && vm.gasLeft == left)
            check(vm.runTraced(program, 1000, Vm.EMPTY, Fork.OSAKA, 1, counts))
            check(vm.output.contentEquals(expected) && vm.gasLeft == left && observed == 1)
        }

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

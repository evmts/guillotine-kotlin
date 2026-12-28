package evm

import java.math.BigInteger
import java.util.Random

/** Independent byte snapshots for the three padded/overlap copy paths and
 * real parent/child transactions for RETURNDATACOPY. */
object CopyChecks {
    private fun push(value: Int) = byteArrayOf(0x61, (value ushr 8).toByte(), value.toByte())

    fun run() {
        val random = Random(0x5656211)
        for (tier in -1..1) {
            // Deliberately reuse the VM after successful and failed frames.
            val vm = Vm()
            fun checkCopy(op: Int, dst: Int, src: Int, length: Int) {
                val data = ByteArray(64).also { random.nextBytes(it) }
                val code = unhex("60405f5f37") + push(length) + push(src) + push(dst) +
                    byteArrayOf(op.toByte(), 0x59, 0x5f, 0xf3.toByte())
                val source = if (op == 0x39) code else data
                var words = 2
                if (length > 0) {
                    while (32 * words < dst + length || (op == 0x5e && 32 * words < src + length)) words++
                }
                val expected = data.copyOf(words * 32)
                for (i in 0 until length) expected[dst + i] = source.getOrElse(src + i) { 0 }
                // 16 for CALLDATACOPY of the input (including its two words),
                // 12 for the operands and copy base, 4 for MSIZE/PUSH0/RETURN.
                val gas = 32L + 3 * words + words * words / 512 +
                    3 * (length / 32 + if (length % 32 == 0) 0 else 1)
                val label = "tier=$tier op=$op dst=$dst src=$src length=$length"
                check(vm.run(code, gas, data, tier = tier)) { "$label: ${vm.error}" }
                check(vm.memSize == expected.size && vm.output.contentEquals(expected) && vm.gasLeft == 0L) { label }
                check(!vm.run(code, gas - 1, data, tier = tier)) { label }
                check(vm.output.isEmpty() && vm.gasLeft == 0L) { label }
            }
            for (op in listOf(0x37, 0x39, 0x5e)) {
                for (n in listOf(0, 1, 31, 32, 33, 63, 64, 65, 704, 705, 1025)) {
                    for (offset in listOf(0, 1, 31, 63, 64, 255, 4095)) {
                        checkCopy(op, 0, offset, n)
                        checkCopy(op, offset, 0, n)
                    }
                }
                repeat(256) { checkCopy(op, random.nextInt(128), random.nextInt(128), random.nextInt(129)) }
            }
            val huge = "7f" + "ff".repeat(32)
            check(vm.run(unhex("5f" + huge + huge + "5e00"), 11, tier = tier))
            check(vm.memSize == 0 && vm.gasLeft == 0L)
            for (args in listOf(huge + "5f5f", "6001" + huge + "5f", "60015f" + huge)) {
                check(!vm.run(unhex(args + "5e00"), 100000, tier = tier))
                check(vm.gasLeft == 0L && vm.output.isEmpty())
            }
            check(!vm.run(unhex("5f5f5f5e00"), 100, fork = Fork.SHANGHAI, tier = tier))
            returnData(tier)
        }
        println("Copy snapshots, gas, frame reuse and child return data passed")
    }

    private fun returnData(tier: Int) {
        val block = Block(ONE, ZERO, ZERO, ZERO, ZERO, BigInteger.valueOf(30000000), ONE)
        val payer = BigInteger.valueOf(299)
        val parent = BigInteger.valueOf(300)
        val child = BigInteger.valueOf(301)
        // STATICCALL discards the status but retains return data on both exits.
        for (exit in listOf("f3", "fd")) {
            for ((start, length) in listOf(0 to 3, 1 to 2, 2 to 2, 3 to 0, 4 to 0)) {
                val chain = Evm(Fork.CANCUN, block, tier)
                val code = unhex("5f5f5f5f61012d5afa50") + push(length) + push(start) +
                    unhex("5f3e") + push(length) + unhex("5ff3")
                chain.genesisAccount(payer, ZERO, ONE, NO_BYTES)
                chain.genesisAccount(parent, ONE, ZERO, code)
                chain.genesisAccount(child, ONE, ZERO, unhex("62abcdef5f526003601d" + exit))
                val result = chain.transact(Tx(payer, parent, ZERO, NO_BYTES, BigInteger.valueOf(100000), ZERO, ZERO))
                if (start + length <= 3) {
                    val expected = unhex("abcdef").copyOfRange(start, start + length)
                    check(result.ok && result.out.contentEquals(expected))
                } else {
                    check(!result.ok && result.out.isEmpty() && result.gas == 100000L)
                }
            }
        }
    }
}

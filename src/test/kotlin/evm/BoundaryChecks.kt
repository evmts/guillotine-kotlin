package evm

import java.math.BigInteger
import java.util.Random

object BoundaryChecks {
    fun run() {
        words()
        decodedTransactions()
        jumpdestinations()
        println("Encoding, public API bounds and cached jump destination checks passed")
    }

    private fun invalid(block: () -> Unit) {
        check(runCatching(block).exceptionOrNull() is IllegalArgumentException)
    }

    private fun words() {
        check(quantity(null) == ZERO && quantity("") == ZERO && quantity("0x") == ZERO)
        check(quantity("0XfF") == quantity(255))
        invalid { quantity("1g") }
        invalid { unhex("0x7g") }
        check(unhex("0xabc").hex() == "0x0abc")
        val raw = ByteArray(256) { it.toByte() }
        check(unhex(raw.hex()).contentEquals(raw))
        val words = LongArray(6) { -1L }
        for (bit in 0..255) {
            for (x in listOf(ONE.shiftLeft(bit), ONE.shiftLeft(bit) - ONE)) {
                val bytes = x.fixed(32)
                check(BigInteger(1, bytes) == x)
                check(quantity(bytes.hex()) == x && quantity(x.toString()) == x)
                words.putNum(1, x)
                check(words.num(1) == x && words.wordBytes(1).contentEquals(bytes))
                check(words[0] == -1L && words[5] == -1L)
            }
        }
        invalid { ONE.shiftLeft(256).fixed(32) }
        for ((length, header) in listOf(0 to "80", 55 to "b7", 56 to "b838",
            255 to "b8ff", 256 to "b90100", 65535 to "b9ffff", 65536 to "ba010000")) {
            val payload = ByteArray(length) { 0x55 }
            check(Rlp.bytes(payload).contentEquals(unhex(header) + payload))
        }
    }

    private fun decodedTransactions() {
        val block = Block(ONE, ONE, ZERO, ZERO, ZERO, BigInteger.valueOf(30_000_000), ONE)
        val high = ONE.shiftLeft(256)
        val address = ONE.shiftLeft(160)
        val nonce = ONE.shiftLeft(64)
        val bad = -ONE
        for (fork in listOf(-1, Fork.OSAKA + 1)) invalid { Evm(fork, block) }
        for (tier in listOf(-2, 2)) invalid { Evm(Fork.OSAKA, block, tier) }
        val chain = Evm(Fork.OSAKA, block)
        val payer = BigInteger.valueOf(1000)
        val target = address - ONE
        val max = high - ONE
        val tx = Tx(payer, target, ZERO, NO_BYTES, BigInteger.valueOf(100_000), ZERO, ZERO)
        val before = chain.stateRoot()
        for (a in listOf(bad, address)) {
            invalid { chain.genesisAccount(a, ZERO, ONE, NO_BYTES) }
            invalid { chain.genesisSlot(a, ZERO, ONE) }
            invalid { chain.transact(tx.copy(sender = a)) }
            invalid { chain.transact(tx.copy(to = a)) }
        }
        for (n in listOf(bad, nonce)) invalid { chain.genesisAccount(target, n, ZERO, NO_BYTES) }
        for (v in listOf(bad, high)) {
            invalid { chain.genesisAccount(target, ZERO, v, NO_BYTES) }
            invalid { chain.genesisSlot(target, v, ZERO) }
            invalid { chain.genesisSlot(target, ZERO, v) }
            invalid { chain.transact(tx.copy(value = v)) }
        }
        for (type in listOf(-1, 5)) invalid { chain.transact(tx.copy(type = type)) }
        invalid { chain.transact(tx.copy(limit = bad)) }
        invalid { chain.transact(tx.copy(nonce = bad)) }
        invalid { chain.transact(tx.copy(price = bad)) }
        invalid { chain.transact(tx.copy(priority = bad)) }
        invalid { chain.genesisSlot(target, ZERO, ONE) }
        check(before.contentEquals(chain.stateRoot()))

        // Rejected API arguments leave genesis open. The bytecode buffer is
        // owned by the caller and can be reused after genesisAccount returns.
        val code = unhex("7f" + "ff".repeat(32) + "545f5260205ff3")
        chain.genesisAccount(payer, ZERO, max, NO_BYTES)
        chain.genesisAccount(target, nonce - ONE, ZERO, code)
        code.fill(0)
        invalid { chain.genesisAccount(target, ZERO, ZERO, NO_BYTES) }
        chain.genesisSlot(target, max, max)
        val result = chain.transact(tx)
        check(result.ok && result.out.contentEquals(max.fixed(32)))
        check(runCatching { chain.genesisSlot(target, ZERO, ONE) }.exceptionOrNull() is IllegalStateException)
        check(runCatching { chain.genesisAccount(ZERO, ZERO, ZERO, NO_BYTES) }.exceptionOrNull() is IllegalStateException)
    }

    private fun jumpdestinations() {
        fun compare(bytes: ByteArray) {
            val schedule = Schedule(bytes, Fork.OSAKA)
            val starts = BooleanArray(bytes.size)
            var skip = 0
            for (pc in bytes.indices) {
                val byte = bytes[pc].toInt() and 255
                starts[pc] = skip == 0 && byte == 0x5b
                if (skip != 0) skip-- else if (byte in 0x60..0x7f) skip = byte - 95
            }
            for (indices in listOf(bytes.indices.reversed(), bytes.indices)) {
                for (pc in indices) if (bytes[pc].toInt() == 0x5b) {
                    check(schedule.valid(pc) == starts[pc]) { "pc=$pc size=${bytes.size}" }
                    check(schedule.known(pc) == starts[pc])
                }
            }
        }
        // Long runs of PUSH1 exceed the backward scan limit. Only every
        // other position is a boundary. The tail also forces table growth.
        for (n in listOf(767, 768, 769, 770, 2047, 2048))
            compare(ByteArray(n) { 0x60 } + ByteArray(128) { 0x5b })
        val random = Random(0x5B60)
        repeat(128) {
            compare(ByteArray(512) {
                when (random.nextInt(3)) {
                    0 -> 0x5b
                    1 -> (0x60 + random.nextInt(32)).toByte()
                    else -> random.nextInt(256).toByte()
                }
            })
        }
        check(Vm.fusionName(255) == null && Vm.fusionName(256) == "BEGIN")
        check(Vm.fusionName(256 + T1.FOLDAND) == "CONST_FOLD_AND")
        check(Vm.fusionName(Int.MAX_VALUE) == null)
    }
}

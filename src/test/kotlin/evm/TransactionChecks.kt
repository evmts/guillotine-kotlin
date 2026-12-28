package evm

import java.math.BigInteger

object TransactionChecks {
    private fun num(n: Long) = BigInteger.valueOf(n)
    private val payer = num(4096)
    private val target = num(8192)
    private val block = Block(ONE, ONE, num(500), ZERO, ZERO, num(10_000_000), ONE, maxBlobs = 9)
    private val tx = Tx(payer, target, ZERO, NO_BYTES, num(100_000), ZERO, ZERO)

    fun run() {
        wireOpcodes()
        admission()
        creations()
        println("Fork/opcode transactions, admission, gas and deployment checks passed")
    }

    private fun wireOpcodes() {
        val active = mutableSetOf(0x20, 0xff)
        for (range in listOf(0x00..0x0b, 0x10..0x1a, 0x30..0x3c, 0x40..0x45,
            0x50..0x5b, 0x60..0xa4, 0xf0..0xf3)) active.addAll(range)
        for (fork in Fork.FRONTIER..Fork.OSAKA) {
            when (fork) {
                Fork.HOMESTEAD -> active.add(0xf4)
                Fork.BYZANTIUM -> active.addAll(listOf(0x3d, 0x3e, 0xfa, 0xfd))
                Fork.CONSTANTINOPLE -> active.addAll(listOf(0x1b, 0x1c, 0x1d, 0x3f, 0xf5))
                Fork.ISTANBUL -> active.addAll(listOf(0x46, 0x47))
                Fork.LONDON -> active.add(0x48)
                Fork.SHANGHAI -> active.add(0x5f)
                Fork.CANCUN -> active.addAll(listOf(0x49, 0x4a, 0x5c, 0x5d, 0x5e))
                Fork.OSAKA -> active.add(0x1e)
            }
            val charges = LongArray(256)
            for (tier in -1..1) {
                val chain = Evm(fork, block, tier)
                chain.genesisAccount(payer, ZERO, ONE, NO_BYTES)
                for (op in 0..255) {
                    // SWAP16 needs 17 stack words. JUMP targets the next
                    // marker and JUMPI falls through with a zero condition.
                    val code = ByteArray(37)
                    repeat(17) { code[2 * it] = 0x60 }
                    if (op == 0x56) code[33] = 35
                    code[34] = op.toByte()
                    code[35] = 0x5b
                    chain.genesisAccount(num(8192L + op), ONE, ZERO, code)
                }
                for (op in 0..255) {
                    val r = chain.transact(tx.copy(to = num(8192L + op), nonce = num(op.toLong())))
                    val label = "fork=$fork tier=$tier op=$op result=$r"
                    check(r.reason == null && r.out.isEmpty()) { label }
                    check(r.ok == (op in active && op != 0xfd)) { label }
                    check((r.gas == 100_000L) == (op !in active)) { label }
                    if (tier == -1) charges[op] = r.gas else check(charges[op] == r.gas) { label }
                }
            }
        }
    }

    private fun admission() {
        for (type in 1..4) {
            val chain = Evm(Fork.FRONTIER, block)
            check(chain.transact(tx.copy(type = type)).reason == "TYPE_${type}_TX_PRE_FORK")
        }
        val chain = Evm(Fork.OSAKA, block)
        chain.genesisAccount(payer, ZERO, num(10_000_000), NO_BYTES)
        chain.genesisAccount(target, ONE, ZERO, unhex("5f545f5260205ff3"))
        chain.genesisSlot(target, ZERO, num(42))
        val root = chain.stateRoot()
        val logs = chain.logsHash()
        fun reject(candidate: Tx, reason: String) {
            val result = chain.transact(candidate)
            check(result.reason == reason && !result.ok && result.gas == 0L && result.out.isEmpty()) { result }
            check(chain.stateRoot().contentEquals(root) && chain.logsHash().contentEquals(logs))
        }
        reject(tx.copy(limit = num(20_999)), "INTRINSIC_GAS_TOO_LOW")
        reject(tx.copy(limit = num(21_039), data = byteArrayOf(1)), "INTRINSIC_GAS_BELOW_FLOOR_GAS_COST")
        reject(tx.copy(limit = num(16_777_217)), "GAS_LIMIT_EXCEEDS_MAXIMUM")
        reject(tx.copy(limit = num(10_000_001)), "GAS_ALLOWANCE_EXCEEDED")
        reject(tx.copy(to = null, limit = num(1_000_000), data = ByteArray(49_153)), "INITCODE_SIZE_EXCEEDED")
        reject(tx.copy(nonce = ONE), "NONCE_MISMATCH_TOO_HIGH")
        reject(tx.copy(nonce = NONCE_MAX), "NONCE_IS_MAX")
        reject(tx.copy(value = num(10_000_001)), "INSUFFICIENT_ACCOUNT_FUNDS")
        reject(tx.copy(price = ONE.shiftLeft(255)), "GASLIMIT_PRICE_PRODUCT_OVERFLOW")
        reject(tx.copy(type = 2, priority = ONE), "PRIORITY_GREATER_THAN_MAX_FEE_PER_GAS")
        val blob = tx.copy(type = 3)
        val hash = ONE.shiftLeft(248)
        reject(blob.copy(to = null), "TYPE_3_TX_CONTRACT_CREATION")
        reject(blob, "TYPE_3_TX_ZERO_BLOBS")
        reject(blob.copy(blobs = List(10) { hash }), "TYPE_3_TX_MAX_BLOB_GAS_ALLOWANCE_EXCEEDED")
        reject(blob.copy(blobs = List(7) { hash }), "TYPE_3_TX_BLOB_COUNT_EXCEEDED")
        reject(blob.copy(blobs = listOf(ONE)), "TYPE_3_TX_INVALID_BLOB_VERSIONED_HASH")
        reject(blob.copy(blobs = listOf(hash)), "INSUFFICIENT_MAX_FEE_PER_BLOB_GAS")
        reject(tx.copy(type = 4), "TYPE_4_EMPTY_AUTHORIZATION_LIST")
        reject(tx.copy(type = 4, to = null), "TYPE_4_TX_CONTRACT_CREATION")

        // The original nonce and slot survive all rejections. Compare an
        // access-list-warmed read against the same read cold in the next tx.
        val warm = chain.transact(tx.copy(type = 1, access = listOf(target to listOf(ZERO))))
        val cold = chain.transact(tx.copy(nonce = ONE))
        check(warm.ok && cold.ok && warm.gas - cold.gas == 2400L + 1900 - 2000)
        check(warm.out.contentEquals(cold.out) && BigInteger(1, cold.out) == num(42))
    }

    private fun creations() {
        for (tier in -1..1) {
            val chain = Evm(Fork.OSAKA, block, tier)
            chain.genesisAccount(payer, ZERO, ONE, NO_BYTES)
            // Return one STOP byte. The zero data byte is charged at four
            // gas. The initcode uses PUSH1/PUSH0/MSTORE8/PUSH1/PUSH0/RETURN.
            val code = unhex("60005f5360015ff3")
            val exact = 53_000L + 4 + 7 * 16 + 2 + 13 + 3 + 200
            val creation = tx.copy(to = null, data = code, limit = num(exact))
            val first = chain.transact(creation)
            check(first.ok && first.gas == exact) { first }
            val second = chain.transact(creation.copy(nonce = ONE, limit = num(exact - 1)))
            check(!second.ok && second.reason == null && second.gas == exact - 1) { second }
            val invalid = chain.transact(creation.copy(nonce = num(2), data = unhex("60ef5f5360015ff3")))
            check(!invalid.ok && invalid.reason == null && invalid.gas == exact) { invalid }
        }
    }
}

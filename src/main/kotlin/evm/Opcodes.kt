package evm

object Fork {
    const val FRONTIER = 0
    const val HOMESTEAD = 1
    const val TANGERINE = 2
    const val SPURIOUS = 3
    const val BYZANTIUM = 4
    const val CONSTANTINOPLE = 5
    const val PETERSBURG = 6
    const val ISTANBUL = 7
    const val BERLIN = 8
    const val LONDON = 9
    const val PARIS = 10
    const val SHANGHAI = 11
    const val CANCUN = 12
    const val PRAGUE = 13
    const val OSAKA = 14
}

/** Packed static gas, input height and output height, indexed by opcode. */
internal object Opcodes {
    // Keep the hot DEX switch contiguous even though EVM opcode numbers have gaps.
    val handlers = IntArray(256) { op ->
        when (op) {
            0 -> 1
            in 0x5f..0x7f -> 2
            in 0x80..0x8f -> 3
            in 0x90..0x9f -> 4
            0x15 -> 5
            0x19 -> 6
            0x56, 0x57 -> 7
            0x5b -> 8
            0x50 -> 9
            0x01 -> 10
            0x03 -> 11
            0x16 -> 12
            0x17 -> 13
            0x18 -> 14
            in 0x10..0x14 -> 15
            else -> 0
        }
    }
    // Dense classes for the out-of-line executor's packed-switch. Zero goes to the host.
    val kinds = IntArray(256) { op ->
        when (op) {
            0x08, 0x09 -> 1
            0x1e -> 2
            in 0x01..0x07, 0x0b, in 0x10..0x1d -> 3
            0x0a -> 4
            0x20 -> 5
            0x35 -> 6
            0x36 -> 7
            0x37, 0x39, 0x3e, 0x5e -> 8
            0x38 -> 9
            0x3d -> 10
            0x50 -> 11
            0x51 -> 12
            0x52 -> 13
            0x53 -> 14
            0x54, 0x55, 0x5c, 0x5d -> 15
            0x58 -> 16
            0x59 -> 17
            0x5a -> 18
            0xf3, 0xfd -> 19
            else -> 0
        }
    }
    val tables = Array(Fork.OSAKA + 1) { fork ->
        val table = IntArray(256) { -1 }
        fun set(op: Int, gas: Int, inputs: Int, outputs: Int) {
            table[op] = (gas shl 10) or (inputs shl 5) or outputs
        }
        set(0, 0, 0, 0)
        for (op in 1..11) {
            val gas = when (op) {
                1, 3 -> 3
                8, 9 -> 8
                10 -> 10
                else -> 5
            }
            set(op, gas, if (op == 8 || op == 9) 3 else 2, 1)
        }
        for (op in 0x10..0x1a) set(op, 3, if (op == 0x15 || op == 0x19) 1 else 2, 1)
        if (fork >= Fork.CONSTANTINOPLE) for (op in 0x1b..0x1d) set(op, 3, 2, 1)
        if (fork >= Fork.OSAKA) set(0x1e, 5, 1, 1)
        set(0x20, 30, 2, 1)
        val ext = if (fork >= Fork.BERLIN) 100 else if (fork >= Fork.TANGERINE) 700 else 20
        val bal = when {
            fork >= Fork.BERLIN -> 100
            fork >= Fork.ISTANBUL -> 700
            fork >= Fork.TANGERINE -> 400
            else -> 20
        }
        for (op in 0x30..0x3e) set(op, 2, 0, 1)
        set(0x31, bal, 1, 1)
        set(0x35, 3, 1, 1)
        set(0x37, 3, 3, 0)
        set(0x39, 3, 3, 0)
        set(0x3b, ext, 1, 1)
        set(0x3c, ext, 4, 0)
        set(0x3e, 3, 3, 0)
        if (fork < Fork.BYZANTIUM) { table[0x3d] = -1; table[0x3e] = -1 }
        if (fork >= Fork.CONSTANTINOPLE) set(0x3f, if (fork >= Fork.BERLIN) 100 else if (fork >= Fork.ISTANBUL) 700 else 400, 1, 1)
        set(0x40, 20, 1, 1)
        for (op in 0x41..0x45) set(op, 2, 0, 1)
        if (fork >= Fork.ISTANBUL) { set(0x46, 2, 0, 1); set(0x47, 5, 0, 1) }
        if (fork >= Fork.LONDON) set(0x48, 2, 0, 1)
        if (fork >= Fork.CANCUN) { set(0x49, 3, 1, 1); set(0x4a, 2, 0, 1) }
        set(0x50, 2, 1, 0)
        set(0x51, 3, 1, 1)
        set(0x52, 3, 2, 0)
        set(0x53, 3, 2, 0)
        set(0x54, if (fork >= Fork.BERLIN) 100 else if (fork >= Fork.ISTANBUL) 800 else if (fork >= Fork.TANGERINE) 200 else 50, 1, 1)
        set(0x55, 0, 2, 0)
        set(0x56, 8, 1, 0)
        set(0x57, 10, 2, 0)
        for (op in 0x58..0x5a) set(op, 2, 0, 1)
        set(0x5b, 1, 0, 0)
        if (fork >= Fork.CANCUN) {
            set(0x5c, 100, 1, 1)
            set(0x5d, 100, 2, 0)
            set(0x5e, 3, 3, 0)
        }
        if (fork >= Fork.SHANGHAI) set(0x5f, 2, 0, 1)
        for (op in 0x60..0x7f) set(op, 3, 0, 1)
        for (op in 0x80..0x8f) set(op, 3, op - 0x7f, op - 0x7e)
        for (op in 0x90..0x9f) set(op, 3, op - 0x8e, op - 0x8e)
        for (op in 0xa0..0xa4) set(op, 375 * (op - 0x9f), op - 0x9e, 0)
        val call = if (fork >= Fork.BERLIN) 100 else if (fork >= Fork.TANGERINE) 700 else 40
        set(0xf0, 32000, 3, 1)
        set(0xf1, call, 7, 1)
        set(0xf2, call, 7, 1)
        set(0xf3, 0, 2, 0)
        if (fork >= Fork.HOMESTEAD) set(0xf4, call, 6, 1)
        if (fork >= Fork.CONSTANTINOPLE) set(0xf5, 32000, 4, 1)
        if (fork >= Fork.BYZANTIUM) { set(0xfa, call, 6, 1); set(0xfd, 0, 2, 0) }
        set(0xff, if (fork >= Fork.TANGERINE) 5000 else 0, 1, 0)
        table
    }
}

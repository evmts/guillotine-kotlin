package evm

/** Immutable bytecode snapshot. Only reached regions acquire decoded entries. */
internal class Schedule(val bytes: ByteArray, val fork: Int, val fusionEnabled: Boolean = true) {
    private val proofMemo = IntArray(64)
    private var prefix = 0
    private var jumps = LongArray(0)
    private val visitKeys = IntArray(64)
    private val visits = IntArray(64)
    var ops = IntArray(0)
        private set
    var immediates = LongArray(0)
        private set
    private var immediateIndex = IntArray(0)
    private var immediateCount = 0

    private fun byteAt(pc: Int) = bytes[pc].toInt() and 255

    fun hot(pc: Int): Boolean {
        val idx = (pc xor (pc ushr 5)) and 63
        if (visitKeys[idx] != pc + 1) {
            visitKeys[idx] = pc + 1
            visits[idx] = 1
            return false
        }
        if (visits[idx] < 3) visits[idx]++
        return visits[idx] == 3
    }

    fun immediateAt(pc: Int): Int = immediateIndex[pc]

    fun compiled(pc: Int): Boolean = ops.isNotEmpty() && ops[pc] != 0

    fun compile(start: Int) {
        if (ops.isEmpty()) {
            ops = IntArray(bytes.size)
            immediateIndex = IntArray(bytes.size)
        }
        var pc = start
        while (pc < bytes.size && ops[pc] == 0) {
            val op = byteAt(pc)
            var fusionId = 0
            val width = if (op in 0x60..0x7f) op - 0x5f else 0
            val next = pc + 1 + width
            if (width != 0) {
                val at = immediateCount
                if (at + 4 > immediates.size) immediates = immediates.copyOf(maxOf(16, at * 2))
                immediateIndex[pc] = at
                readWord(bytes, pc + 1, width, immediates, at)
                immediateCount += 4
                if (fusionEnabled && next < bytes.size && Opcodes.tables[fork][byteAt(next)] >= 0) {
                    when (val second = byteAt(next)) {
                        0x01, 0x02, 0x03, 0x16, 0x17, 0x18, 0x1b, 0x1c, 0x1d, 0x51, 0x52, 0x56, 0x57 -> fusionId = second
                    }
                }
            }
            if (fusionEnabled && next < bytes.size) {
                val second = byteAt(next)
                val third = if (next + 1 < bytes.size) byteAt(next + 1) else -1
                when {
                    op in 0x60..0x7f && second == 0x90 && third == 4 -> fusionId = PUSH_SWAP_DIV
                    op == 0x15 && endsInJumpi(next) -> fusionId = ISZERO_PUSH_JUMPI
                    op in 0x80..0x8f && second in 0x80..0x8f && third in 0x10..0x14 &&
                        next + 2 < bytes.size && endsInJumpi(next + 2) -> fusionId = DUP_CMP_JUMPI
                    op == 0x50 && second == 0x50 -> {
                        var count = 2
                        while (count < 32 && pc + count < bytes.size && byteAt(pc + count) == 0x50) count++
                        fusionId = POP_RUN + count
                    }
                    op == 0x90 && second == 0x50 -> fusionId = SWAP_POP
                    op == 0x80 && second == 0x91 && third == 1 -> fusionId = DUP_SWAP_ADD
                    op == 0x80 && second == 0x91 && third == 2 -> fusionId = DUP_SWAP_MUL
                    op in 0x80..0x8f && second == 1 && third == 0x51 -> fusionId = DUP_ADD_MLOAD
                    fork >= Fork.CONSTANTINOPLE && op == 0x51 && second == 0x60 && third >= 192 &&
                        next + 2 < bytes.size && byteAt(next + 2) == 0x1d -> fusionId = MLOAD_PUSH_SAR
                }
            }
            ops[pc] = (fusionId shl 9) or (op + 1)
            if (op == 0 || op == 0x56 || op == 0x57 || op >= 0xf0 ||
                Opcodes.tables[fork][op] < 0 || next >= bytes.size || byteAt(next) == 0x5b) break
            pc = next
        }
    }

    fun memoized(pc: Int): Boolean = proofMemo[(pc xor (pc ushr 5)) and 63] == pc + 1

    private fun endsInJumpi(pushPc: Int): Boolean {
        val push = byteAt(pushPc)
        if (push !in 0x60..0x7f) return false
        val next = pushPc + push - 0x5e
        return next < bytes.size && byteAt(next) == 0x57
    }

    private fun growProofs() {
        jumps = LongArray((bytes.size + 63) ushr 6)
    }

    fun prove(target: Int): Boolean {
        if (target < prefix) return jumps[target ushr 6] and (1L shl target) != 0L
        var pc = target
        var attempts = 0
        var record = false
        while (pc > prefix) {
            if (++attempts > 64) {
                pc = prefix
                if (jumps.isEmpty()) growProofs()
                record = true
                break
            }
            var back = 1
            val reach = minOf(pc, 32)
            while (back <= reach && byteAt(pc - back) !in (0x5f + back)..0x7f) back++
            if (back > reach) break
            pc = maxOf(prefix, pc - back)
        }
        while (pc < target) {
            val byte = byteAt(pc)
            if (record && byte == 0x5b) {
                jumps[pc ushr 6] = jumps[pc ushr 6] or (1L shl pc)
            }
            pc += if (byte in 0x60..0x7f) byte - 0x5e else 1
        }
        if (record) prefix = minOf(pc, bytes.size)
        if (pc != target) return false
        proofMemo[(target xor (target ushr 5)) and 63] = target + 1
        return true
    }

    companion object {
        const val SWAP_POP = 512
        const val DUP_SWAP_ADD = 513
        const val DUP_SWAP_MUL = 514
        const val DUP_ADD_MLOAD = 515
        const val MLOAD_PUSH_SAR = 516
        const val PUSH_SWAP_DIV = 517
        const val ISZERO_PUSH_JUMPI = 518
        const val DUP_CMP_JUMPI = 519
        const val POP_RUN = 544

        /** Big-endian input as four little-endian limbs, right-zero padded on truncation. */
        fun readWord(data: ByteArray, pos: Int, width: Int, out: LongArray, at: Int) {
            out[at] = 0
            out[at + 1] = 0
            out[at + 2] = 0
            out[at + 3] = 0
            val available = minOf(width, data.size - pos)
            var i = 0
            while (i < available) {
                val shift = width - i - 1
                val limb = at + (shift ushr 3)
                out[limb] = out[limb] or ((data[pos + i].toLong() and 255) shl ((shift and 7) * 8))
                i++
            }
        }
    }
}

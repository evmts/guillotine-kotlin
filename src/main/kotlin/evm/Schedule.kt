package evm

/**
 * Tier 1 handler ids. They are dense so the dispatch `when` compiles to one DEX
 * packed-switch. An item is `handler or (argument shl 8)`.
 */
internal object T1 {
    const val BEGIN = 0        // followed by: static gas, (required height * 4 shl 16) or (growth * 4)
    const val COLD = 1         // argument: EVM opcode, executed out of line
    const val STOP = 2
    const val PUSHS = 3        // argument: value below 2^24
    const val PUSHW = 4        // argument: immediate word index
    const val POP = 5
    const val DUP = 6          // argument: depth - 1
    const val SWAP = 7         // argument: depth
    const val ADD = 8          // 8..22 carry their EVM opcode as the out-of-line fallback
    const val SUB = 9
    const val MUL = 10
    const val DIV = 11
    const val LT = 12
    const val GT = 13
    const val SLT = 14
    const val SGT = 15
    const val EQ = 16
    const val ISZERO = 17
    const val AND = 18
    const val OR = 19
    const val XOR = 20
    const val NOT = 21
    const val MLOAD = 22
    const val MSTORE = 23
    const val JUMP = 24
    const val JUMPI = 25
    const val GOTO = 26        // argument: stream index
    const val FALL = 27        // argument: pc of the JUMPDEST reached without a jump
    const val JUMPS = 28       // PUSH JUMP, argument: pc
    const val JUMPIS = 29      // PUSH JUMPI, argument: pc
    const val JUMPIG = 30      // PUSH JUMPI, argument: stream index
    const val JUMPZS = 31      // ISZERO PUSH JUMPI, argument: pc
    const val JUMPZG = 32      // ISZERO PUSH JUMPI, argument: stream index
    const val CMPJS = 33       // DUP DUP compare PUSH JUMPI, argument: pc; followed by operands
    const val CMPJG = 34       // same, argument: stream index
    const val BADJUMP = 35     // static jump to a non-JUMPDEST
    const val BADJUMPI = 36    // argument 0: fails when the condition is nonzero; 1: when zero
    const val FAIL = 37        // invalid opcode
    const val ADDK = 38        // PUSH k ADD
    const val SUBK = 39        // PUSH k SWAP1 SUB
    const val MULK = 40        // PUSH k MUL
    const val DIVK = 41        // PUSH k SWAP1 DIV
    const val ANDS = 42        // PUSH k AND, small k
    const val ANDW = 43        // PUSH w AND, argument: immediate word index
    const val SHL0 = 44        // PUSH k SHL; handler selects k / 64, argument: k % 64
    const val SHL1 = 45
    const val SHL2 = 46
    const val SHL3 = 47
    const val SHR0 = 48
    const val SHR1 = 49
    const val SHR2 = 50
    const val SHR3 = 51
    const val MLOADK = 52      // PUSH k MLOAD
    const val MSTOREK = 53     // PUSH k MSTORE
    const val NIP = 54         // SWAP1 POP
    const val POPN = 55        // POP run, argument: count
    const val DUPSWAPADD = 56  // DUP1 SWAP2 ADD
    const val DUPSWAPMUL = 57  // DUP1 SWAP2 MUL
    const val DUPADDMLOAD = 58 // DUPn ADD MLOAD, argument: n - 1
    const val MLOADSAR = 59    // MLOAD PUSH1 k SAR with k >= 192, argument: k - 192
    const val LTJ = 60         // compare PUSH JUMPI, argument: compare opcode; followed by target * 2 + resolved
    const val SAR0 = 61        // PUSH k SAR
    const val SAR1 = 62
    const val SAR2 = 63
    const val SAR3 = 64

    private val names = arrayOf("BEGIN", "COLD", "STOP", "PUSH", "PUSH", "POP", "DUP", "SWAP", "ADD", "SUB", "MUL",
        "DIV", "LT", "GT", "SLT", "SGT", "EQ", "ISZERO", "AND", "OR", "XOR", "NOT", "MLOAD", "MSTORE", "JUMP",
        "JUMPI", "GOTO", "FALL", "PUSH_JUMP", "PUSH_JUMPI", "PUSH_JUMPI", "ISZERO_PUSH_JUMPI", "ISZERO_PUSH_JUMPI",
        "DUP_DUP_CMP_PUSH_JUMPI", "DUP_DUP_CMP_PUSH_JUMPI", "PUSH_JUMP", "PUSH_JUMPI", "INVALID", "PUSH_ADD",
        "PUSH_SWAP1_SUB", "PUSH_MUL", "PUSH_SWAP1_DIV", "PUSH_AND", "PUSH_AND", "PUSH_SHL", "PUSH_SHL", "PUSH_SHL",
        "PUSH_SHL", "PUSH_SHR", "PUSH_SHR", "PUSH_SHR", "PUSH_SHR", "PUSH_MLOAD", "PUSH_MSTORE", "SWAP1_POP",
        "POP_RUN", "DUP1_SWAP2_ADD", "DUP1_SWAP2_MUL", "DUP_ADD_MLOAD", "MLOAD_PUSH_SAR", "CMP_PUSH_JUMPI",
        "PUSH_SAR", "PUSH_SAR", "PUSH_SAR", "PUSH_SAR")

    fun name(handler: Int): String? = names.getOrNull(handler)
}

/**
 * One bytecode snapshot. A region is the straight-line code from an arrival point
 * (frame start or JUMPDEST) to the next JUMPDEST or terminator. Regions compile
 * lazily into gas-checked blocks of primitive items.
 */
internal class Schedule(val bytes: ByteArray, val fork: Int, val fusionEnabled: Boolean = true,
                        layoutEnabled: Boolean = false) {
    /** Open-addressed arrival table: (pc + 1) in the high half; stream index or negated visit count below. */
    var map = LongArray(32)
        private set
    var shift = 27
        private set
    private var used = 0
    var stream = IntArray(1)
        private set
    private var size = 1
    var imm = LongArray(0)
        private set
    private var immCount = 0
    var compiles = 0
        private set
    private var full = bytes.size >= (1 shl 23)
    private var startIp = 0
    private var startVisits = 0
    private var prefix = 0
    private var jumps = LongArray(0)
    private val scratch = LongArray(4)

    /**
     * Profiling only. For the first pc of each item: bit 0 set, bit 1 a block-entry
     * dispatch precedes it, bits 2..11 the fusion handler or zero.
     */
    val layout: IntArray? = if (layoutEnabled) IntArray(bytes.size) else null

    private fun byteAt(pc: Int) = bytes[pc].toInt() and 255

    private fun find(pc: Int): Int {
        val m = map
        val mask = m.size - 1
        var h = (pc * GOLD) ushr shift
        while (true) {
            val key = (m[h] ushr 32).toInt()
            if (key == pc + 1 || key == 0) return h
            h = (h + 1) and mask
        }
    }

    private fun put(h: Int, pc: Int, value: Int) {
        if (map[h] == 0L) used++
        map[h] = ((pc + 1).toLong() shl 32) or (value.toLong() and 0xffffffffL)
        if (used * 2 > map.size) {
            val old = map
            map = LongArray(old.size * 2)
            shift--
            for (e in old) if (e != 0L) map[find((e ushr 32).toInt() - 1)] = e
        }
    }

    fun known(pc: Int): Boolean = map[find(pc)] != 0L

    /** A JUMPDEST byte at [pc] is an instruction rather than PUSH data. */
    fun valid(pc: Int): Boolean {
        val h = find(pc)
        if (map[h] != 0L) return true
        if (!prove(pc)) return false
        put(h, pc, 0)
        return true
    }

    /** Count an arrival at a JUMPDEST. Returns its stream index once compiled, else zero. */
    fun arrive(pc: Int, policy: Int): Int {
        val h = find(pc)
        val e = map[h]
        val value = e.toInt()
        if (value > 0) return value
        val visits = 1 - value
        if (policy < 0 && visits < HOT) {
            put(h, pc, -visits)
            return 0
        }
        val ip = compile(pc)
        put(h, pc, if (ip > 0) ip else -HOT)
        return ip
    }

    /** The frame entry is not a jump target unless it is also a JUMPDEST, so it stays out of the map. */
    fun arriveStart(policy: Int): Int {
        if (startIp > 0) return startIp
        if (policy < 0 && ++startVisits < HOT) return 0
        startVisits = HOT
        startIp = compile(0)
        return startIp
    }

    private fun emit(item: Int) {
        if (size == stream.size) stream = stream.copyOf(maxOf(64, size * 2))
        stream[size++] = item
    }

    fun patch(at: Int, item: Int) { stream[at] = item }

    private fun word(pc: Int, width: Int): Int {
        if (immCount + 4 > imm.size) imm = imm.copyOf(maxOf(16, immCount * 2))
        readWord(bytes, pc, width, imm, immCount)
        immCount += 4
        return (immCount - 4) ushr 2
    }

    /** A PUSH immediate below 2^24, or -1. */
    private fun small(pc: Int): Int {
        val width = byteAt(pc) - 0x5f
        if (width == 0) return 0
        readWord(bytes, pc + 1, width, scratch, 0)
        return if (scratch[1] or scratch[2] or scratch[3] == 0L && scratch[0] in 0..0xffffffL) scratch[0].toInt() else -1
    }

    // Block under construction.
    private var begin = -1
    private var gas = 0L
    private var height = 0
    private var need = 0
    private var growth = 0
    private var count = 0

    private fun account(op: Int, meta: Int) {
        if (begin < 0) {
            begin = size
            emit(T1.BEGIN); emit(0); emit(0)
            gas = 0; height = 0; need = 0; growth = 0; count = 0
        }
        val consumed = (meta ushr 5) and 31
        gas += (meta ushr 10).toLong()
        if (consumed - height > need) need = consumed - height
        height += (meta and 31) - consumed
        if (height > growth) growth = height
        count++
    }

    private fun close() {
        if (begin < 0) return
        stream[begin + 1] = gas.toInt()
        stream[begin + 2] = (minOf(need, 1025) * 4 shl 16) or minOf(growth * 4, 0xffff)
        begin = -1
    }

    private fun mark(pc: Int, first: Boolean, handler: Int) {
        val l = layout ?: return
        l[pc] = 1 or (if (first) 2 else 0) or (handler shl 2)
    }

    private fun compile(start: Int): Int {
        if (full || size.toLong() + 6L * (bytes.size - start) + 8 >= (1 shl 24)) {
            full = true
            return 0
        }
        compiles++
        val table = Opcodes.tables[fork]
        val n = bytes.size
        val region = size
        var pc = start
        begin = -1
        while (true) {
            if (pc >= n) {
                close()
                emit(T1.STOP)
                break
            }
            val op = byteAt(pc)
            if (op == 0x5b && pc != start) {
                close()
                val e = map[find(pc)].toInt()
                emit(if (e > 0) T1.GOTO or (e shl 8) else T1.FALL or (pc shl 8))
                break
            }
            val meta = table[op]
            if (meta < 0) {
                mark(pc, false, 0)
                close()
                emit(T1.FAIL)
                break
            }
            if (count >= 1024) close()
            val first = begin < 0 && op != 0x5b
            val width = if (op in 0x60..0x7f) op - 0x5f else 0
            val next = pc + 1 + width
            val second = if (next < n) byteAt(next) else -1
            val third = if (next + 1 < n) byteAt(next + 1) else -1
            val secondMeta = if (second >= 0) table[second] else -1
            val thirdMeta = if (third >= 0) table[third] else -1
            var length = 0
            var ends = false
            var terminates = false
            if (fusionEnabled && secondMeta >= 0) {
                val k = if (op in 0x5f..0x7f) small(pc) else -1
                if (op in 0x5f..0x7f && (second == 0x56 || second == 0x57)) {
                    // Static jump. Validity is proven lazily on the first taken transfer.
                    val ok = k >= 0 && k < n && byteAt(k) == 0x5b
                    account(op, meta); account(second, secondMeta)
                    emit(when {
                        second == 0x56 -> if (ok) T1.JUMPS or (k shl 8) else T1.BADJUMP
                        ok -> T1.JUMPIS or (k shl 8)
                        else -> T1.BADJUMPI
                    })
                    mark(pc, first, if (second == 0x56) T1.JUMPS else T1.JUMPIS)
                    length = width + 2
                    if (second == 0x56) terminates = true else ends = true
                } else if (op == 0x15 && second in 0x5f..0x7f && jumpiAfter(next)) {
                    val k2 = target(next)
                    account(op, meta); account(second, secondMeta); account(0x57, table[0x57])
                    emit(if (k2 >= 0) T1.JUMPZS or (k2 shl 8) else T1.BADJUMPI or (1 shl 8))
                    mark(pc, first, T1.JUMPZS)
                    length = 1 + (second - 0x5f) + 2
                    ends = true
                } else if (op in 0x80..0x8f && second in 0x80..0x8f && third in 0x10..0x14 && next + 2 < n &&
                    byteAt(next + 2) in 0x5f..0x7f && jumpiAfter(next + 2) && target(next + 2) >= 0) {
                    val pushPc = next + 2
                    account(op, meta); account(second, secondMeta); account(third, thirdMeta)
                    account(byteAt(pushPc), table[byteAt(pushPc)]); account(0x57, table[0x57])
                    val a = op - 0x80
                    val b = second - 0x80
                    // Left operand is the second DUP's value, right operand the first DUP's.
                    val left = if (b == 0) a else b - 1
                    emit(T1.CMPJS or (target(pushPc) shl 8))
                    emit(left or (a shl 8) or (third shl 16))
                    mark(pc, first, T1.CMPJS)
                    length = 3 + (byteAt(pushPc) - 0x5f) + 2
                    ends = true
                } else if (op in 0x10..0x14 && second in 0x5f..0x7f && jumpiAfter(next) && target(next) >= 0) {
                    account(op, meta); account(second, secondMeta); account(0x57, table[0x57])
                    emit(T1.LTJ or (op shl 8)); emit(target(next) shl 1)
                    mark(pc, first, T1.LTJ)
                    length = 1 + (second - 0x5f) + 2
                    ends = true
                } else if (op in 0x5f..0x7f && second == 0x90 && third == 0x03 && k >= 0) {
                    account(op, meta); account(second, secondMeta); account(third, thirdMeta)
                    emit(T1.SUBK or (k shl 8)); mark(pc, first, T1.SUBK)
                    length = width + 3
                } else if (op in 0x5f..0x7f && second == 0x90 && third == 0x04 && k > 0) {
                    account(op, meta); account(second, secondMeta); account(third, thirdMeta)
                    emit(T1.DIVK or (k shl 8)); mark(pc, first, T1.DIVK)
                    length = width + 3
                } else if (op in 0x5f..0x7f) {
                    val handler = when {
                        k >= 0 && second == 0x01 -> T1.ADDK
                        k >= 0 && second == 0x02 -> T1.MULK
                        k >= 0 && second == 0x16 -> T1.ANDS
                        k < 0 && second == 0x16 -> T1.ANDW
                        k in 0..255 && second == 0x1b -> T1.SHL0 + (k ushr 6)
                        k in 0..255 && second == 0x1c -> T1.SHR0 + (k ushr 6)
                        k in 0..255 && second == 0x1d -> T1.SAR0 + (k ushr 6)
                        k >= 0 && second == 0x51 -> T1.MLOADK
                        k >= 0 && second == 0x52 -> T1.MSTOREK
                        else -> -1
                    }
                    if (handler >= 0) {
                        account(op, meta); account(second, secondMeta)
                        val argument = when (handler) {
                            T1.ANDW -> word(pc + 1, width)
                            in T1.SHL0..T1.SHR3, in T1.SAR0..T1.SAR3 -> k and 63
                            else -> k
                        }
                        emit(handler or (argument shl 8)); mark(pc, first, handler)
                        length = width + 2
                    }
                } else if (op == 0x90 && second == 0x50) {
                    account(op, meta); account(second, secondMeta)
                    emit(T1.NIP); mark(pc, first, T1.NIP)
                    length = 2
                } else if (op == 0x50 && second == 0x50) {
                    var run = 0
                    while (run < 32 && pc + run < n && byteAt(pc + run) == 0x50) { account(0x50, meta); run++ }
                    emit(T1.POPN or (run shl 8)); mark(pc, first, T1.POPN)
                    length = run
                } else if (op == 0x80 && second == 0x91 && (third == 0x01 || third == 0x02)) {
                    account(op, meta); account(second, secondMeta); account(third, thirdMeta)
                    val handler = if (third == 0x01) T1.DUPSWAPADD else T1.DUPSWAPMUL
                    emit(handler); mark(pc, first, handler)
                    length = 3
                } else if (op in 0x81..0x8f && second == 0x01 && third == 0x51) {
                    account(op, meta); account(second, secondMeta); account(third, thirdMeta)
                    emit(T1.DUPADDMLOAD or ((op - 0x80) shl 8)); mark(pc, first, T1.DUPADDMLOAD)
                    length = 3
                } else if (op == 0x51 && second == 0x60 && third >= 192 && next + 2 < n && byteAt(next + 2) == 0x1d &&
                    table[0x1d] >= 0) {
                    account(op, meta); account(second, secondMeta); account(0x1d, table[0x1d])
                    emit(T1.MLOADSAR or ((third - 192) shl 8)); mark(pc, first, T1.MLOADSAR)
                    length = 4
                }
            }
            if (length == 0) {
                account(op, meta)
                mark(pc, first, 0)
                length = 1 + width
                when (op) {
                    0x00 -> { emit(T1.STOP); terminates = true }
                    0x01 -> emit(T1.ADD or (op shl 8))
                    0x02 -> emit(T1.MUL or (op shl 8))
                    0x03 -> emit(T1.SUB or (op shl 8))
                    0x04 -> emit(T1.DIV or (op shl 8))
                    0x10 -> emit(T1.LT or (op shl 8))
                    0x11 -> emit(T1.GT or (op shl 8))
                    0x12 -> emit(T1.SLT or (op shl 8))
                    0x13 -> emit(T1.SGT or (op shl 8))
                    0x14 -> emit(T1.EQ or (op shl 8))
                    0x15 -> emit(T1.ISZERO or (op shl 8))
                    0x16 -> emit(T1.AND or (op shl 8))
                    0x17 -> emit(T1.OR or (op shl 8))
                    0x18 -> emit(T1.XOR or (op shl 8))
                    0x19 -> emit(T1.NOT or (op shl 8))
                    0x50 -> emit(T1.POP)
                    0x51 -> emit(T1.MLOAD or (op shl 8))
                    0x52 -> emit(T1.MSTORE or (op shl 8))
                    0x56 -> { emit(T1.JUMP); terminates = true }
                    0x57 -> { emit(T1.JUMPI); ends = true }
                    0x58 -> emit(T1.PUSHS or (pc shl 8))
                    0x5b -> {}
                    in 0x5f..0x7f -> {
                        val k = small(pc)
                        emit(if (k >= 0) T1.PUSHS or (k shl 8) else T1.PUSHW or (word(pc + 1, width) shl 8))
                    }
                    in 0x80..0x8f -> emit(T1.DUP or ((op - 0x80) shl 8))
                    in 0x90..0x9f -> emit(T1.SWAP or ((op - 0x8f) shl 8))
                    else -> {
                        emit(T1.COLD or (op shl 8))
                        // Exact remaining gas is observable here, so the block charge must stop.
                        if (op == 0x5a || op == 0x55 || op == 0xf0 || op == 0xf1 || op == 0xf2 || op == 0xf4 ||
                            op == 0xf5 || op == 0xfa) ends = true
                        if (op == 0xf3 || op == 0xfd || op == 0xff) terminates = true
                    }
                }
            }
            pc += length
            if (terminates) {
                close()
                break
            }
            if (ends) close()
        }
        return region
    }

    /** The PUSH at [pushPc] names a JUMPDEST byte, else -1. */
    private fun target(pushPc: Int): Int {
        val k = small(pushPc)
        return if (k >= 0 && k < bytes.size && byteAt(k) == 0x5b) k else -1
    }

    private fun jumpiAfter(pushPc: Int): Boolean {
        val after = pushPc + byteAt(pushPc) - 0x5e
        return after < bytes.size && byteAt(after) == 0x57 && Opcodes.tables[fork][byteAt(pushPc)] >= 0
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
            if (++attempts > 16) {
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
        return pc == target
    }

    companion object {
        const val GOLD = -1640531527
        const val HOT = 3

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

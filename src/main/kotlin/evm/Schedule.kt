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
    const val SWAPPOP = 54     // SWAPn POP, argument: n
    const val POPN = 55        // POP run, argument: count
    const val DUPSWAPADD = 56  // DUP1 SWAP2 ADD
    const val DUPSWAPMUL = 57  // DUP1 SWAP2 MUL
    const val DUPADDMLOAD = 58 // DUPn ADD MLOAD, argument: n - 1
    const val MLOADSAR = 59    // MLOAD PUSH1 k SAR with k >= 192, argument: k - 192
    // 60, 65: compare [ISZERO] PUSH JUMPI. Argument: opcode, bit 8 negates, bits 9.. hold n for a leading DUPn.
    // Followed by target * 2 + resolved.
    const val LTJ = 60
    const val SAR0 = 61        // PUSH k SAR
    const val SAR1 = 62
    const val SAR2 = 63
    const val SAR3 = 64
    const val DLTJ = 65
    const val EQKJ = 66        // constant-equality branch; argument: depth, bit 4 wide. Followed by constant, target
    const val SWAPJ = 67       // SWAP1 JUMP
    const val POPNJ = 68       // POP run then JUMP, argument: count
    const val MATH2 = 69       // binary arithmetic out of line, argument: opcode
    const val MATH3 = 70       // ADDMOD and MULMOD, argument: opcode
    const val SLOAD = 71       // argument: opcode (SLOAD or TLOAD)

    private val names = arrayOf("BEGIN", "COLD", "STOP", "PUSH", "PUSH", "POP", "DUP", "SWAP", "ADD", "SUB", "MUL",
        "DIV", "LT", "GT", "SLT", "SGT", "EQ", "ISZERO", "AND", "OR", "XOR", "NOT", "MLOAD", "MSTORE", "JUMP",
        "JUMPI", "GOTO", "FALL", "PUSH_JUMP", "PUSH_JUMPI", "PUSH_JUMPI", "ISZERO_PUSH_JUMPI", "ISZERO_PUSH_JUMPI",
        "DUP_DUP_CMP_PUSH_JUMPI", "DUP_DUP_CMP_PUSH_JUMPI", "PUSH_JUMP", "PUSH_JUMPI", "INVALID", "PUSH_ADD",
        "PUSH_SWAP1_SUB", "PUSH_MUL", "PUSH_SWAP1_DIV", "PUSH_AND", "PUSH_AND", "PUSH_SHL", "PUSH_SHL", "PUSH_SHL",
        "PUSH_SHL", "PUSH_SHR", "PUSH_SHR", "PUSH_SHR", "PUSH_SHR", "PUSH_MLOAD", "PUSH_MSTORE", "SWAP1_POP",
        "POP_RUN", "DUP1_SWAP2_ADD", "DUP1_SWAP2_MUL", "DUP_ADD_MLOAD", "MLOAD_PUSH_SAR", "CMP_PUSH_JUMPI",
        "PUSH_SAR", "PUSH_SAR", "PUSH_SAR", "PUSH_SAR", "DUP_CMP_PUSH_JUMPI", "EQ_CONST_PUSH_JUMPI", "SWAP1_JUMP",
        "POP_RUN_JUMP", "MATH2", "MATH3", "SLOAD", "CONST_FOLD", "CONST_FOLD_AND")
    const val FOLD = 72        // layout only: a folded constant expression dispatched as PUSH
    const val FOLDAND = 73     // layout only: a folded mask dispatched as PUSH_AND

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
        val end = pc + 1 + width
        if (end > bytes.size) {
            readWord(bytes, pc + 1, width, scratch, 0)
            return if (scratch[1] or scratch[2] or scratch[3] == 0L && scratch[0] in 0..0xffffffL) scratch[0].toInt() else -1
        }
        var at = pc + 1
        while (at < end - 3) if (bytes[at++].toInt() != 0) return -1
        var value = 0
        while (at < end) value = (value shl 8) or byteAt(at++)
        return value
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

    private var ends = false
    private var terminates = false

    private fun pushAt(pc: Int, table: IntArray) = pc < bytes.size && byteAt(pc) in 0x5f..0x7f && table[byteAt(pc)] >= 0
    private fun after(pc: Int): Int {
        val op = byteAt(pc)
        return pc + 1 + (if (op in 0x60..0x7f) op - 0x5f else 0)
    }
    private fun opAt(pc: Int) = if (pc < bytes.size) byteAt(pc) else -1
    private fun charge(pc: Int, table: IntArray) { val op = byteAt(pc); account(op, table[op]) }

    private fun wordOf(src: LongArray): Int {
        if (immCount + 4 > imm.size) imm = imm.copyOf(maxOf(16, immCount * 2))
        System.arraycopy(src, 0, imm, immCount, 4)
        immCount += 4
        return (immCount - 4) ushr 2
    }

    private val folded = LongArray(4)

    /** PUSH a PUSH b SHL at [pc] as a constant in [folded]. Returns the pc after SHL, or -1. */
    private fun foldShift(pc: Int, table: IntArray): Int {
        if (!pushAt(pc, table)) return -1
        val second = after(pc)
        if (!pushAt(second, table)) return -1
        val third = after(second)
        if (opAt(third) != 0x1b || table[0x1b] < 0) return -1
        val k = small(second)
        if (k < 0) return -1
        readWord(bytes, pc + 1, byteAt(pc) - 0x5f, folded, 0)
        if (k >= 256) { folded.fill(0); return third + 1 }
        val whole = k ushr 6
        val bits = k and 63
        for (i in 3 downTo 0) {
            val lo = if (i - whole >= 0) folded[i - whole] shl bits else 0L
            val carry = if (i - whole > 0 && bits != 0) folded[i - whole - 1] ushr (64 - bits) else 0L
            folded[i] = lo or carry
        }
        return third + 1
    }

    /** Emits a superinstruction for the code at [pc] and returns its byte length, or zero. */
    private fun fuse(pc: Int, op: Int, first: Boolean, table: IntArray): Int {
        val n = bytes.size
        val meta = table[op]
        val width = if (op in 0x60..0x7f) op - 0x5f else 0
        val next = pc + 1 + width
        val second = opAt(next)
        if (second < 0 || table[second] < 0) return 0
        val third = opAt(next + 1)
        if (op in 0x5f..0x7f) {
            val k = small(pc)
            if (second == 0x56 || second == 0x57) {
                // Static jump. Validity is proven lazily on the first taken transfer.
                val ok = k >= 0 && k < n && byteAt(k) == 0x5b
                account(op, meta); account(second, table[second])
                emit(when {
                    second == 0x56 -> if (ok) T1.JUMPS or (k shl 8) else T1.BADJUMP
                    ok -> T1.JUMPIS or (k shl 8)
                    else -> T1.BADJUMPI
                })
                mark(pc, first, if (second == 0x56) T1.JUMPS else T1.JUMPIS)
                if (second == 0x56) terminates = true else ends = true
                return width + 2
            }
            // c - folded: PUSH c PUSH a PUSH b SHL SUB, optionally consumed by AND.
            val pushes = second in 0x5f..0x7f
            val shifted = if (pushes && opAt(after(next)) in 0x5f..0x7f) foldShift(next, table) else -1
            if (shifted > 0 && opAt(shifted) == 0x03) {
                readWord(bytes, pc + 1, width, scratch, 0)
                // SUB computes top - next = (a << b) - c.
                var borrow = 0L
                for (i in 0..3) {
                    val l = folded[i]
                    val r = scratch[i]
                    folded[i] = l - r - borrow
                    borrow = if (java.lang.Long.compareUnsigned(l, r) < 0 || (l == r && borrow != 0L)) 1 else 0
                }
                var at = pc
                while (at <= shifted) { charge(at, table); at = after(at) }
                val masks = opAt(at) == 0x16
                if (masks) { charge(at, table); at++ }
                emit((if (masks) T1.ANDW else T1.PUSHW) or (wordOf(folded) shl 8))
                mark(pc, first, if (masks) T1.FOLDAND else T1.FOLD)
                return at - pc
            }
            val plain = if (pushes && opAt(after(next)) == 0x1b) foldShift(pc, table) else -1
            if (plain > 0) {
                var at = pc
                while (at < plain) { charge(at, table); at = after(at) }
                emit(if (folded[1] or folded[2] or folded[3] == 0L && folded[0] in 0..0xffffffL)
                    T1.PUSHS or (folded[0].toInt() shl 8) else T1.PUSHW or (wordOf(folded) shl 8))
                mark(pc, first, T1.FOLD)
                return plain - pc
            }
            if (second in 0x81..0x8f && third == 0x14) {
                val length = constantBranch(pc, pc, next + 2, second - 0x81, first, table)
                if (length > 0) return length
            }
            if (second == 0x90 && third == 0x03 && k >= 0) {
                account(op, meta); account(second, table[second]); account(third, table[third])
                emit(T1.SUBK or (k shl 8)); mark(pc, first, T1.SUBK)
                return width + 3
            }
            if (second == 0x90 && third == 0x04 && k > 0) {
                account(op, meta); account(second, table[second]); account(third, table[third])
                emit(T1.DIVK or (k shl 8)); mark(pc, first, T1.DIVK)
                return width + 3
            }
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
                else -> return 0
            }
            account(op, meta); account(second, table[second])
            val argument = when (handler) {
                T1.ANDW -> word(pc + 1, width)
                in T1.SHL0..T1.SHR3, in T1.SAR0..T1.SAR3 -> k and 63
                else -> k
            }
            emit(handler or (argument shl 8)); mark(pc, first, handler)
            return width + 2
        }
        if (op == 0x15 && second in 0x5f..0x7f && jumpiAfter(next)) {
            val k2 = target(next)
            account(op, meta); account(second, table[second]); account(0x57, table[0x57])
            emit(if (k2 >= 0) T1.JUMPZS or (k2 shl 8) else T1.BADJUMPI or (1 shl 8))
            mark(pc, first, T1.JUMPZS)
            ends = true
            return 1 + (second - 0x5f) + 2
        }
        if (op in 0x80..0x8f) {
            if (second in 0x80..0x8f && third in 0x10..0x14 && pushAt(next + 2, table) && jumpiAfter(next + 2) &&
                target(next + 2) >= 0) {
                val pushPc = next + 2
                account(op, meta); account(second, table[second]); account(third, table[third])
                charge(pushPc, table); account(0x57, table[0x57])
                val a = op - 0x80
                val b = second - 0x80
                // Left operand is the second DUP's value, right operand the first DUP's.
                val left = if (b == 0) a else b - 1
                emit(T1.CMPJS or (target(pushPc) shl 8))
                emit(left or (a shl 8) or (third shl 16))
                mark(pc, first, T1.CMPJS)
                ends = true
                return after(pushPc) + 1 - pc
            }
            if (pushAt(next, table) && opAt(after(next)) == 0x14) {
                val length = constantBranch(pc, next, after(next) + 1, op - 0x80, first, table)
                if (length > 0) return length
            }
            if (op >= 0x81 && second in 0x10..0x14) {
                val length = compareBranch(pc, next, op - 0x7f, first, table)
                if (length > 0) return length
            }
            if (op == 0x80 && second == 0x91 && (third == 0x01 || third == 0x02)) {
                account(op, meta); account(second, table[second]); account(third, table[third])
                val handler = if (third == 0x01) T1.DUPSWAPADD else T1.DUPSWAPMUL
                emit(handler); mark(pc, first, handler)
                return 3
            }
            if (op >= 0x81 && second == 0x01 && third == 0x51) {
                account(op, meta); account(second, table[second]); account(third, table[third])
                emit(T1.DUPADDMLOAD or ((op - 0x80) shl 8)); mark(pc, first, T1.DUPADDMLOAD)
                return 3
            }
            return 0
        }
        if (op in 0x10..0x14) return compareBranch(pc, pc, 0, first, table)
        if (op in 0x90..0x9f && second == 0x50) {
            account(op, meta); account(second, table[second])
            emit(T1.SWAPPOP or ((op - 0x8f) shl 8)); mark(pc, first, T1.SWAPPOP)
            return 2
        }
        if (op == 0x90 && second == 0x56) {
            account(op, meta); account(second, table[second])
            emit(T1.SWAPJ); mark(pc, first, T1.SWAPJ)
            terminates = true
            return 2
        }
        if (op == 0x50 && (second == 0x50 || second == 0x56)) {
            var run = 0
            while (run < 32 && opAt(pc + run) == 0x50) { account(0x50, meta); run++ }
            if (opAt(pc + run) == 0x56) {
                account(0x56, table[0x56])
                emit(T1.POPNJ or (run shl 8)); mark(pc, first, T1.POPNJ)
                terminates = true
                return run + 1
            }
            emit(T1.POPN or (run shl 8)); mark(pc, first, T1.POPN)
            return run
        }
        if (op == 0x51 && second == 0x60 && third >= 192 && opAt(next + 2) == 0x1d && table[0x1d] >= 0) {
            account(op, meta); account(second, table[second]); account(0x1d, table[0x1d])
            emit(T1.MLOADSAR or ((third - 192) shl 8)); mark(pc, first, T1.MLOADSAR)
            return 4
        }
        return 0
    }

    /** [DUPn] compare [ISZERO] PUSH JUMPI, with the compare at [cmpPc]. [dup] is n or zero. */
    private fun compareBranch(pc: Int, cmpPc: Int, dup: Int, first: Boolean, table: IntArray): Int {
        var at = cmpPc + 1
        val negate = opAt(at) == 0x15
        if (negate) at++
        if (!pushAt(at, table) || !jumpiAfter(at) || target(at) < 0) return 0
        var charged = pc
        while (charged <= at) { charge(charged, table); charged = after(charged) }
        account(0x57, table[0x57])
        emit((if (dup == 0) T1.LTJ else T1.DLTJ) or ((byteAt(cmpPc) or (if (negate) 256 else 0) or (dup shl 9)) shl 8))
        emit(target(at) shl 1)
        mark(pc, first, if (dup == 0) T1.LTJ else T1.DLTJ)
        ends = true
        return after(at) + 1 - pc
    }

    /** A PUSH at [constPc] compared for equality with the word [depth] below the top, then PUSH JUMPI at [pushPc]. */
    private fun constantBranch(pc: Int, constPc: Int, pushPc: Int, depth: Int, first: Boolean, table: IntArray): Int {
        if (!pushAt(pushPc, table) || !jumpiAfter(pushPc) || target(pushPc) < 0) return 0
        var charged = pc
        while (charged <= pushPc) { charge(charged, table); charged = after(charged) }
        account(0x57, table[0x57])
        val k = small(constPc)
        emit(T1.EQKJ or ((depth or (if (k < 0) 16 else 0)) shl 8))
        emit(if (k >= 0) k else word(constPc + 1, byteAt(constPc) - 0x5f))
        emit(target(pushPc) shl 1)
        mark(pc, first, T1.EQKJ)
        ends = true
        return after(pushPc) + 1 - pc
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
            ends = false
            terminates = false
            var length = if (fusionEnabled) fuse(pc, op, first, table) else 0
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
                    0x05, 0x06, 0x07, 0x0b, 0x1a, 0x1b, 0x1c, 0x1d -> emit(T1.MATH2 or (op shl 8))
                    0x08, 0x09 -> emit(T1.MATH3 or (op shl 8))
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
                    0x54, 0x5c -> emit(T1.SLOAD or (op shl 8))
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

    /**
     * Is [target] an instruction boundary? Walking backward, bit k of `landing` says
     * whether decoding from the position k + 1 bytes ahead reaches [target] exactly.
     * No instruction is longer than 33 bytes, so every 33 consecutive positions hold
     * a true boundary: once 33 neighbours agree, their answer is the truth.
     */
    fun prove(target: Int): Boolean {
        if (target < prefix) return jumps[target ushr 6] and (1L shl target) != 0L
        var landing = 1L
        var run = 0
        var last = -1L
        var i = target - 1
        val limit = maxOf(prefix, target - 768)
        while (i >= limit) {
            val byte = byteAt(i)
            val length = if (byte in 0x60..0x7f) byte - 0x5e else 1
            val lands = (landing ushr (length - 1)) and 1L
            if (i == prefix) return lands == 1L
            if (lands == last) {
                if (++run == 33) return lands == 1L
            } else {
                last = lands
                run = 1
            }
            landing = (landing shl 1) or lands
            i--
        }
        if (target == prefix) return true
        // Adversarial code: decode forward once and remember every JUMPDEST on the way.
        if (jumps.isEmpty()) growProofs()
        var pc = prefix
        while (pc < target) {
            val byte = byteAt(pc)
            if (byte == 0x5b) jumps[pc ushr 6] = jumps[pc ushr 6] or (1L shl pc)
            pc += if (byte in 0x60..0x7f) byte - 0x5e else 1
        }
        prefix = minOf(pc, bytes.size)
        return pc == target
    }

    companion object {
        const val GOLD = -1640531527
        const val HOT = 12

        /** Big-endian input as four little-endian limbs, right-zero padded on truncation. */
        fun readWord(data: ByteArray, pos: Int, width: Int, out: LongArray, at: Int) {
            out[at] = 0
            out[at + 1] = 0
            out[at + 2] = 0
            out[at + 3] = 0
            if (width <= 0) return
            if (pos < 0 || width > data.size - pos) {
                val available = minOf(width, data.size - pos)
                var i = 0
                while (i < available) {
                    val shift = width - i - 1
                    val limb = at + (shift ushr 3)
                    out[limb] = out[limb] or ((data[pos + i].toLong() and 255) shl ((shift and 7) * 8))
                    i++
                }
                return
            }
            var p = pos
            var limb = (width - 1) ushr 3
            var count = width - (limb shl 3)
            while (limb >= 0) {
                var acc = 0L
                while (count-- > 0) acc = (acc shl 8) or (data[p++].toLong() and 255)
                out[at + limb] = acc
                limb--
                count = 8
            }
        }
    }
}

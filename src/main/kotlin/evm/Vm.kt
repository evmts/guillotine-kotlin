package evm

open class VmHost {
    open fun opcode(vm: Vm, op: Int, stack: LongArray, top: Int): Boolean = false
}

open class VmTrace {
    open fun enter(vm: Vm) {}
    open fun step(vm: Vm, pc: Int, op: Int, cost: Int, stack: LongArray, words: Int, tier: Int) {}
    open fun dispatch(vm: Vm, pc: Int, op: Int, tier: Int) {}
    open fun compile(vm: Vm, nanos: Long) {}
    open fun promote(vm: Vm) {}
    open fun proof(vm: Vm) {}
}

/** A reusable, thread-confined EVM frame. Sibling and child frames may share the SlotStore. */
class Vm(val host: VmHost = VmHost(), val slots: SlotStore = SlotStore(), val fusionEnabled: Boolean = true) {
    companion object {
        val EMPTY = ByteArray(0)
        fun fusionName(op: Int): String? = when (op) {
            257 -> "PUSH_ADD"
            258 -> "PUSH_MUL"
            259 -> "PUSH_SUB"
            278 -> "PUSH_AND"
            279 -> "PUSH_OR"
            280 -> "PUSH_XOR"
            283 -> "PUSH_SHL"
            284 -> "PUSH_SHR"
            285 -> "PUSH_SAR"
            337 -> "PUSH_MLOAD"
            338 -> "PUSH_MSTORE"
            342 -> "PUSH_JUMP"
            343 -> "PUSH_JUMPI"
            Schedule.SWAP_POP -> "SWAP1_POP"
            Schedule.DUP_SWAP_ADD -> "DUP1_SWAP2_ADD"
            Schedule.DUP_SWAP_MUL -> "DUP1_SWAP2_MUL"
            Schedule.DUP_ADD_MLOAD -> "DUP_ADD_MLOAD"
            Schedule.MLOAD_PUSH_SAR -> "MLOAD_PUSH_SAR"
            Schedule.PUSH_SWAP_DIV -> "PUSH_SWAP1_DIV"
            Schedule.ISZERO_PUSH_JUMPI -> "ISZERO_PUSH_JUMPI"
            Schedule.DUP_CMP_JUMPI -> "DUP_DUP_CMP_PUSH_JUMPI"
            in Schedule.POP_RUN + 2..Schedule.POP_RUN + 32 -> "POP_RUN_${op - Schedule.POP_RUN}"
            else -> null
        }
    }

    internal val stack = LongArray(1024 * 4)
    private val math = U256()
    private val keccak = Keccak()
    private var cache: Schedule? = null
    private var resumePc = 0
    private var resumeTop = -4
    private var slotMark = 0
    internal var suspended = false
    var code: ByteArray = EMPTY
        private set
    var input: ByteArray = EMPTY
        private set
    var memory: ByteArray = EMPTY
        private set
    var memSize = 0
        private set
    var gasLeft = 0L
    var refund = 0L
    var depth = 1
    var isStatic = false
    var account = 0
    var fork = Fork.OSAKA
        private set
    var tier = -1
        private set
    var trace: VmTrace? = null
        private set
    var returnData: ByteArray = EMPTY
    var output: ByteArray = EMPTY
        private set
    var error: String? = null
        private set

    fun index(stack: LongArray, at: Int): Int {
        val lo = stack[at]
        if (stack[at + 1] or stack[at + 2] or stack[at + 3] != 0L || lo < 0 || lo > Int.MAX_VALUE) return Int.MAX_VALUE
        return lo.toInt()
    }

    fun charge(cost: Long): Boolean {
        if (cost < 0 || gasLeft < cost) return false
        gasLeft -= cost
        return true
    }

    fun expand(offset: Int, length: Int): Boolean {
        if (length == 0) return true
        val end = offset.toLong() + length
        if (offset < 0 || length < 0 || end > Int.MAX_VALUE - 31L) return false
        if (end <= memSize) return true
        val words = (end + 31) ushr 5
        val old = memSize.toLong() ushr 5
        val delta = 3 * (words - old) + (words * words ushr 9) - (old * old ushr 9)
        if (!charge(delta)) return false
        val size = words.toInt() * 32
        if (size > memory.size) growMemory(size)
        memSize = size
        return true
    }

    private fun growMemory(size: Int) {
        val doubled = minOf(memory.size.toLong() * 2, Int.MAX_VALUE - 31L).toInt()
        memory = memory.copyOf(maxOf(size, doubled, 256))
    }

    private fun returnBytes(offset: Int, length: Int): ByteArray =
        if (length == 0) EMPTY else memory.copyOfRange(offset, offset + length)

    private fun start(bytes: ByteArray, gas: Long, data: ByteArray, revision: Int, policy: Int, shared: Schedule?) {
        require(gas >= 0 && revision in Fork.FRONTIER..Fork.OSAKA && policy in -1..1)
        java.util.Arrays.fill(memory, 0, memSize, 0.toByte())
        memSize = 0
        gasLeft = gas
        refund = 0
        output = EMPTY
        returnData = EMPTY
        error = null
        input = data
        fork = revision
        tier = policy
        val prior = cache
        val schedule = shared ?: if (prior != null && prior.fork == revision && prior.fusionEnabled == fusionEnabled &&
            prior.bytes.contentEquals(bytes)) prior else Schedule(bytes.copyOf(), revision, fusionEnabled)
        cache = schedule
        code = schedule.bytes
    }

    internal fun prepare(code: ByteArray, gas: Long, input: ByteArray, fork: Int, tier: Int, observer: VmTrace?,
                         shared: Schedule? = null) {
        trace = observer
        start(code, gas, input, fork, tier, shared)
        slotMark = slots.mark()
        resumePc = 0
        resumeTop = -4
        suspended = false
    }

    fun run(code: ByteArray, gas: Long, input: ByteArray = EMPTY, fork: Int = Fork.OSAKA, tier: Int = -1): Boolean {
        prepare(code, gas, input, fork, tier, null)
        return advance()
    }

    fun runTraced(code: ByteArray, gas: Long, input: ByteArray, fork: Int, tier: Int, trace: VmTrace): Boolean {
        prepare(code, gas, input, fork, tier, trace)
        return advance()
    }

    internal fun advance(): Boolean {
        val schedule = checkNotNull(cache)
        val observer = trace
        val ok = if (observer == null) dispatchFast(schedule) else dispatchObserved(schedule, observer)
        return finish(ok, slotMark)
    }

    private fun dispatchFast(schedule: Schedule) = execute(schedule, false, null)
    private fun dispatchObserved(schedule: Schedule, observer: VmTrace) = execute(schedule, true, observer)

    private fun finish(success: Boolean, mark: Int): Boolean {
        if (!success) {
            slots.revert(mark)
            refund = 0
            if (error != "revert") gasLeft = 0
        }
        return success
    }

    private fun fail(reason: String): Boolean {
        error = reason
        return false
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun storeTop(top: Int, t0: Long, t1: Long, t2: Long, t3: Long) {
        if (top >= 0) {
            stack[top] = t0
            stack[top + 1] = t1
            stack[top + 2] = t2
            stack[top + 3] = t3
        }
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun execute(schedule: Schedule, observing: Boolean, observer: VmTrace?): Boolean {
        var pc = resumePc
        var top = resumeTop
        var t0 = 0L
        var t1 = 0L
        var t2 = 0L
        var t3 = 0L
        if (top >= 0) { t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3] }
        var entry = true
        var active = false
        var tracedComponents = 0
        val handlers = Opcodes.handlers
        val tables = Opcodes.tables[fork]
        while (pc < code.size) {
            if (entry) {
                active = if (observing) selectObserved(schedule, pc, observer!!, active) else selectFast(schedule, pc)
                entry = false
            }
            val item = if (active) schedule.ops[pc] else 0
            val op = if (active) (item and 511) - 1 else code[pc].toInt() and 255
            val meta = tables[op]
            val cost = if (meta >= 0) meta ushr 10 else 0
            val second = item ushr 9
            val fused = when {
                second == 0 || (observing && tracedComponents != 0) -> false
                second < 256 -> top < 4092 && (top >= 0 || second == 0x56 || second == 0x51) && gasLeft >= cost + (tables[second] ushr 10)
                else -> canFuse(second, op, pc, top)
            }
            if (observing) {
                storeTop(top, t0, t1, t2, t3)
                if (tracedComponents == 0) {
                    val id = if (!fused) op else if (second < 256) 256 + second else second
                    observer!!.dispatch(this, pc, id, if (active) 1 else 0)
                    if (fused) tracedComponents = when {
                        second >= Schedule.POP_RUN -> second - Schedule.POP_RUN - 1
                        second == Schedule.DUP_CMP_JUMPI -> 4
                        second < 256 || second == Schedule.SWAP_POP -> 1
                        else -> 2
                    }
                } else tracedComponents--
                observer!!.step(this, pc, op, cost, stack, (top + 4) ushr 2, if (active) 1 else 0)
            }
            var newTop = checkOpcode(meta, top)
            if (newTop == Int.MIN_VALUE) return false
            val origin = pc++
            var readFrom = -1
            var words = stack
            if (!observing && fused) {
                storeTop(top, t0, t1, t2, t3)
                val result = executeFusion(schedule, second, op, origin, top)
                if (result < 0) return false
                newTop = result.toInt() - 4
                pc = (result ushr 32).toInt()
                readFrom = newTop
            } else when (handlers[op]) {
                1 -> return true
                2 -> {
                    storeTop(top, t0, t1, t2, t3)
                    val width = op - 0x5f
                    if (width == 0) { t0 = 0; t1 = 0; t2 = 0; t3 = 0 }
                    else if (active) {
                        readFrom = schedule.immediateAt(origin)
                        words = schedule.immediates
                    } else if (width <= 8 && width <= code.size - pc) {
                        t0 = 0
                        for (i in pc until pc + width) t0 = (t0 shl 8) or (code[i].toLong() and 255)
                        t1 = 0; t2 = 0; t3 = 0
                    } else {
                        Schedule.readWord(code, pc, width, stack, newTop)
                        readFrom = newTop
                    }
                    pc += width
                }
                3 -> {
                    storeTop(top, t0, t1, t2, t3)
                    readFrom = top - (op - 0x80) * 4
                }
                4 -> {
                    val i = top - (op - 0x8f) * 4
                    var old = stack[i]; stack[i] = t0; t0 = old
                    old = stack[i + 1]; stack[i + 1] = t1; t1 = old
                    old = stack[i + 2]; stack[i + 2] = t2; t2 = old
                    old = stack[i + 3]; stack[i + 3] = t3; t3 = old
                }
                5 -> { t0 = if (t0 or t1 or t2 or t3 == 0L) 1 else 0; t1 = 0; t2 = 0; t3 = 0 }
                6 -> { t0 = t0.inv(); t1 = t1.inv(); t2 = t2.inv(); t3 = t3.inv() }
                7 -> {
                    val b = top - 4
                    if (op == 0x56 || stack[b] or stack[b + 1] or stack[b + 2] or stack[b + 3] != 0L) {
                        if (t1 or t2 or t3 != 0L || !jump(schedule, t0, observing, observer)) return fail("invalid jump")
                        pc = t0.toInt()
                    }
                    readFrom = newTop
                    entry = true
                }
                8 -> {}
                else -> {
                    storeTop(top, t0, t1, t2, t3)
                    if (!ordinary(op, origin, top, newTop)) return false
                    if (op >= 0xf0) {
                        if (op == 0xf3 || op == 0xff) return true
                        if (suspended) {
                            resumePc = pc
                            resumeTop = newTop
                            return true
                        }
                    }
                    readFrom = newTop
                }
            }
            if (readFrom >= 0) {
                t0 = words[readFrom]; t1 = words[readFrom + 1]
                t2 = words[readFrom + 2]; t3 = words[readFrom + 3]
            }
            top = newTop
            if (pc < code.size && (code[pc].toInt() == 0x5b || (active && !schedule.compiled(pc)))) entry = true
        }
        return true
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun jump(schedule: Schedule, target: Long, observing: Boolean, observer: VmTrace?): Boolean {
        if (target < 0 || target >= code.size || code[target.toInt()].toInt() != 0x5b) return false
        val pc = target.toInt()
        if (schedule.memoized(pc)) return true
        if (observing) observer!!.proof(this)
        return schedule.prove(pc)
    }

    private fun selectFast(schedule: Schedule, pc: Int): Boolean {
        if (tier == 0) return false
        if (schedule.compiled(pc)) return true
        if (tier == -1 && !schedule.hot(pc)) return false
        schedule.compile(pc)
        return true
    }

    private fun selectObserved(schedule: Schedule, pc: Int, observer: VmTrace, wasActive: Boolean): Boolean {
        if (tier == 0) return false
        if (!schedule.compiled(pc)) {
            if (tier == -1 && !schedule.hot(pc)) return false
            val start = System.nanoTime()
            schedule.compile(pc)
            observer.compile(this, System.nanoTime() - start)
        }
        if (tier == -1 && !wasActive) observer.promote(this)
        return true
    }

    private fun checkOpcode(meta: Int, top: Int): Int {
        if (meta >= 0) {
            val consumed = (meta ushr 5) and 31
            val next = top + 4 * ((meta and 31) - consumed)
            if (top + 4 < 4 * consumed) fail("stack underflow")
            else if (next >= 4096) fail("stack overflow")
            else if (!charge((meta ushr 10).toLong())) fail("out of gas")
            else return next
        } else fail("invalid opcode")
        return Int.MIN_VALUE
    }

    private fun executeFusion(schedule: Schedule, id: Int, op: Int, pc: Int, top: Int): Long {
        var at = top
        val next = when {
            id < 256 -> {
                if (id == 0x57 || id == 0x52) at -= 4
                if (id == 0x51) at += 4
                fusedPush(schedule, op, id, pc, top)
            }
            id >= Schedule.POP_RUN -> {
                val count = id - Schedule.POP_RUN
                gasLeft -= 2L * (count - 1)
                at -= count * 4
                pc + count
            }
            id == Schedule.ISZERO_PUSH_JUMPI || id == Schedule.DUP_CMP_JUMPI -> {
                val pushPc = if (id == Schedule.ISZERO_PUSH_JUMPI) pc + 1 else pc + 3
                val take = if (id == Schedule.ISZERO_PUSH_JUMPI) {
                    at -= 4
                    gasLeft -= 13
                    zero(top)
                } else {
                    gasLeft -= 19
                    val a = top - (op - 0x80) * 4
                    val dup = (code[pc + 1].toInt() and 255) - 0x80
                    val b = if (dup == 0) a else top - (dup - 1) * 4
                    compareWords(code[pc + 2].toInt(), b, a)
                }
                if (take) target(schedule, pushPc) else pushPc + (code[pushPc].toInt() and 255) - 0x5d
            }
            id == Schedule.PUSH_SWAP_DIV -> {
                gasLeft -= 8
                System.arraycopy(stack, top, stack, top + 4, 4)
                System.arraycopy(schedule.immediates, schedule.immediateAt(pc), stack, top, 4)
                math.binary(4, stack, top + 4, top)
                pc + (op - 0x5f) + 3
            }
            else -> {
                if (!extraFusion(id, op, pc, top)) return -1L
                if (id == Schedule.SWAP_POP) at -= 4
                pc + when (id) {
                    Schedule.SWAP_POP -> 2
                    Schedule.MLOAD_PUSH_SAR -> 4
                    else -> 3
                }
            }
        }
        return (next.toLong() shl 32) or (at + 4).toLong()
    }

    private fun compareWords(op: Int, left: Int, right: Int): Boolean {
        for (i in 3 downTo 0) {
            val a = stack[left + i]
            val b = stack[right + i]
            if (a != b) {
                val lt = if (i == 3 && (op == 0x12 || op == 0x13)) a < b else java.lang.Long.compareUnsigned(a, b) < 0
                return when (op) { 0x10, 0x12 -> lt; 0x11, 0x13 -> !lt; else -> false }
            }
        }
        return op == 0x14
    }

    private fun target(schedule: Schedule, pushPc: Int): Int {
        val at = schedule.immediateAt(pushPc)
        val imm = schedule.immediates
        if (imm[at + 1] or imm[at + 2] or imm[at + 3] != 0L || !jump(schedule, imm[at], false, null)) {
            fail("invalid jump")
            return -1
        }
        return imm[at].toInt()
    }

    private fun fusedPush(schedule: Schedule, push: Int, second: Int, pc: Int, top: Int): Int {
        val at = schedule.immediateAt(pc)
        val imm = schedule.immediates
        gasLeft -= (Opcodes.tables[fork][second] ushr 10).toLong()
        when (second) {
            0x56, 0x57 -> {
                if (second == 0x56 || !zero(top)) {
                    return target(schedule, pc)
                }
            }
            0x51, 0x52 -> {
                System.arraycopy(imm, at, stack, top + 4, 4)
                if (!ordinary(second, pc + push - 0x5e, top + 4, if (second == 0x51) top + 4 else top - 4)) return -1
            }
            0x16 -> for (i in 0..3) stack[top+i] = stack[top+i] and imm[at+i]
            0x17 -> for (i in 0..3) stack[top+i] = stack[top+i] or imm[at+i]
            0x18 -> for (i in 0..3) stack[top+i] = stack[top+i] xor imm[at+i]
            else -> {
                System.arraycopy(imm, at, stack, top + 4, 4)
                math.binary(second, stack, top + 4, top)
            }
        }
        return pc + (push - 0x5f) + 2
    }

    private fun canFuse(id: Int, op: Int, pc: Int, top: Int): Boolean = when (id) {
        in Schedule.POP_RUN + 2..Schedule.POP_RUN + 32 -> {
            val count = id - Schedule.POP_RUN
            top + 4 >= count * 4 && gasLeft >= 2L * count
        }
        Schedule.PUSH_SWAP_DIV -> top in 0..4088 && gasLeft >= 11
        Schedule.ISZERO_PUSH_JUMPI -> top in 0..4088 && gasLeft >= 16
        Schedule.DUP_CMP_JUMPI -> top < 4088 && top >= (op - 0x80) * 4 &&
            top + 4 >= ((code[pc + 1].toInt() and 255) - 0x80) * 4 && gasLeft >= 22
        Schedule.SWAP_POP -> top >= 4 && gasLeft >= 5
        Schedule.DUP_SWAP_ADD -> top in 4..4088 && gasLeft >= 9
        Schedule.DUP_SWAP_MUL -> top in 4..4088 && gasLeft >= 11
        Schedule.DUP_ADD_MLOAD -> top >= (op - 0x80) * 4 && top < 4092 && gasLeft >= 9
        else -> top in 0..4088 && gasLeft >= 9
    }

    // The entry opcode's static gas has already been paid. Component-level tracing
    // walks the original opcodes while recording one dispatch for this same region.
    private fun extraFusion(id: Int, op: Int, pc: Int, top: Int): Boolean {
        when (id) {
            Schedule.SWAP_POP -> {
                gasLeft -= 2
                System.arraycopy(stack, top, stack, top - 4, 4)
            }
            Schedule.DUP_SWAP_ADD, Schedule.DUP_SWAP_MUL -> {
                val add = id == Schedule.DUP_SWAP_ADD
                gasLeft -= if (add) 6 else 8
                System.arraycopy(stack, top - 4, stack, top + 4, 4)
                System.arraycopy(stack, top, stack, top - 4, 4)
                math.binary(if (add) 1 else 2, stack, top + 4, top)
            }
            Schedule.DUP_ADD_MLOAD -> {
                gasLeft -= 6
                System.arraycopy(stack, top - (op - 0x80) * 4, stack, top + 4, 4)
                math.binary(1, stack, top + 4, top)
                val addr = index(stack, top)
                if (!expand(addr, 32)) return fail("out of gas")
                Schedule.readWord(memory, addr, 32, stack, top)
            }
            Schedule.MLOAD_PUSH_SAR -> {
                val addr = index(stack, top)
                if (!expand(addr, 32) || !charge(6)) return fail("out of gas")
                var high = 0L
                for (i in addr until addr + 8) high = (high shl 8) or (memory[i].toLong() and 255)
                stack[top] = high shr ((code[pc + 2].toInt() and 255) - 192)
                val sign = high shr 63
                stack[top + 1] = sign
                stack[top + 2] = sign
                stack[top + 3] = sign
            }
        }
        return true
    }

    private fun scalar(at: Int, value: Long) {
        stack[at] = value
        stack[at + 1] = 0
        stack[at + 2] = 0
        stack[at + 3] = 0
    }

    private fun ordinary(op: Int, pc: Int, top: Int, result: Int): Boolean {
        when (op) {
            0x08, 0x09 -> math.ternary(op, stack, top, top - 4, result)
            0x1e -> math.unary(op, stack, top)
            in 1..11, in 0x10..0x1d -> {
                if (op == 0x0a) {
                    var size = 0
                    for (i in 3 downTo 0) {
                        val limb = stack[result + i]
                        if (limb != 0L) {
                            size = 8 * (i + 1) - (java.lang.Long.numberOfLeadingZeros(limb) ushr 3)
                            break
                        }
                    }
                    if (!charge(size * (if (fork >= Fork.SPURIOUS) 50L else 10L))) return fail("out of gas")
                }
                math.binary(op, stack, top, result)
            }
            0x20 -> {
                val size = index(stack, top - 4)
                val offset = if (size == 0) 0 else index(stack, top)
                if (!expand(offset, size) || !charge(6 * ((size.toLong() + 31) ushr 5))) return fail("out of gas")
                keccak.hash(memory, offset, size, stack, result)
            }
            0x35 -> Schedule.readWord(input, index(stack, top), 32, stack, result)
            0x36 -> scalar(result, input.size.toLong())
            0x37, 0x39, 0x3e, 0x5e -> if (!copy(op, top)) return false
            0x38 -> scalar(result, code.size.toLong())
            0x3d -> scalar(result, returnData.size.toLong())
            0x50 -> {}
            0x51, 0x52, 0x53 -> {
                val offset = index(stack, top)
                val size = if (op == 0x53) 1 else 32
                if (!expand(offset, size)) return fail("out of gas")
                when (op) {
                    0x51 -> Schedule.readWord(memory, offset, 32, stack, result)
                    0x53 -> memory[offset] = stack[top - 4].toByte()
                    else -> {
                        for (i in 0 until 32) {
                            val limb = stack[top - 4 + (i ushr 3)]
                            memory[offset + 31 - i] = (limb ushr (8 * (i and 7))).toByte()
                        }
                    }
                }
            }
            0x54, 0x55, 0x5c, 0x5d -> if (!storage(op, top)) return false
            0x58 -> scalar(result, pc.toLong())
            0x59 -> scalar(result, memSize.toLong())
            0x5a -> scalar(result, gasLeft)
            0xf3, 0xfd -> {
                val length = index(stack, top - 4)
                val offset = if (length == 0) 0 else index(stack, top)
                if (!expand(offset, length)) return fail("out of gas")
                output = returnBytes(offset, length)
                if (op == 0xfd) return fail("revert")
            }
            else -> {
                if (isStatic && (op in 0xa0..0xa4 || op == 0xf0 || op == 0xf5 || op == 0xff)) return fail("static state change")
                if (isStatic && op == 0xf1 && !zero(top - 8)) return fail("static state change")
                if (!host.opcode(this, op, stack, top)) return fail("host operation failed")
            }
        }
        return true
    }

    private fun copy(op: Int, top: Int): Boolean {
        val size = index(stack, top - 8)
        val src = index(stack, top - 4)
        val dest = index(stack, top)
        if (op == 0x3e && src.toLong() + size > returnData.size.toLong()) return fail("return data bounds")
        if (size == 0) return true
        if (!expand(dest, size) || !charge(3 * ((size.toLong() + 31) ushr 5))) return fail("out of gas")
        if (op == 0x5e && !expand(src, size)) return fail("out of gas")
        val source = when (op) {
            0x37 -> input
            0x39 -> code
            0x3e -> returnData
            else -> memory
        }
        val available = minOf(size, maxOf(0, source.size - src))
        if (available != 0) System.arraycopy(source, src, memory, dest, available)
        if (available < size) java.util.Arrays.fill(memory, dest + available, dest + size, 0.toByte())
        return true
    }

    private fun zero(at: Int): Boolean = stack[at] or stack[at + 1] or stack[at + 2] or stack[at + 3] == 0L

    private fun storage(op: Int, top: Int): Boolean {
        if (isStatic && (op == 0x55 || op == 0x5d)) return fail("static state change")
        if (op == 0x55 && fork >= Fork.ISTANBUL && gasLeft <= 2300) return fail("out of gas")
        val slot = slots.slot(account, stack[top], stack[top + 1], stack[top + 2], stack[top + 3])
        if (op == 0x5c || op == 0x54) {
            if (op == 0x54 && fork >= Fork.BERLIN && !slots.warm(slot) && !charge(2000)) return fail("out of gas")
            for (i in 0..3) stack[top + i] = if (op == 0x54) slots.current(slot, i) else slots.transient(slot, i)
            return true
        }
        val at = top - 4
        if (op == 0x5d) {
            slots.writeTransient(slot, stack[at], stack[at + 1], stack[at + 2], stack[at + 3])
            return true
        }
        if (fork >= Fork.BERLIN && !slots.warm(slot) && !charge(2100)) return fail("out of gas")
        var currentBits = 0L
        var originalBits = 0L
        var curNew = 0L
        var origCur = 0L
        var origNew = 0L
        for (i in 0..3) {
            val current = slots.current(slot, i)
            val original = slots.original(slot, i)
            val value = stack[at + i]
            currentBits = currentBits or current
            originalBits = originalBits or original
            curNew = curNew or (current xor value)
            origCur = origCur or (original xor current)
            origNew = origNew or (original xor value)
        }
        val isZero = zero(at)
        val metered = fork == Fork.CONSTANTINOPLE || fork >= Fork.ISTANBUL
        val readCost = if (fork >= Fork.BERLIN) 100L else if (fork >= Fork.ISTANBUL) 800L else 200L
        val resetCost = if (fork >= Fork.BERLIN) 2900L else 5000L
        val clearRefund = if (fork >= Fork.LONDON) 4800L else 15000L
        var delta = 0L
        val cost = when {
            !metered -> {
                if (currentBits != 0L && isZero) delta = clearRefund
                if (currentBits == 0L && !isZero) 20000L else 5000L
            }
            curNew == 0L -> readCost
            origCur == 0L -> {
                if (originalBits != 0L && isZero) delta = clearRefund
                if (originalBits == 0L) 20000L else resetCost
            }
            else -> {
                if (originalBits != 0L) {
                    if (currentBits == 0L) delta -= clearRefund
                    if (isZero) delta += clearRefund
                }
                if (origNew == 0L) delta += (if (originalBits == 0L) 20000L else resetCost) - readCost
                readCost
            }
        }
        if (!charge(cost)) return fail("out of gas")
        refund += delta
        slots.write(slot, stack[at], stack[at + 1], stack[at + 2], stack[at + 3])
        return true
    }
}

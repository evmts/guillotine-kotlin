package evm

open class VmHost {
    open fun opcode(vm: Vm, op: Int, stack: LongArray, top: Int): Boolean = false
}

/**
 * Observers see original opcodes. [stack] is the shared slab: word `i` of the frame
 * starts at `vm.stackBase + 4 * i`. A dispatch id of 256 or more is a Tier 1
 * superinstruction, and -1 is a Tier 1 block-entry or region-link dispatch.
 */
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
        private val NO_STACK = LongArray(0)
        private const val RUN = 0
        private const val DONE = 1
        private const val FAILED = 2
        private const val SWITCH = 3
        private const val MIN = Long.MIN_VALUE
        fun fusionName(op: Int): String? = if (op >= 256) T1.name(op - 256) else null
    }

    /** Words live at `floor + 4 + 4 * i`. The four limbs at `floor` absorb the cached top of an empty stack. */
    internal var stack = NO_STACK
    internal var floor = 0
    val stackBase: Int get() = floor + 4
    private val math = U256()
    private val keccak = Keccak()
    private var cache: Schedule? = null
    private var resumePc = 0
    private var resumeIp = 0
    private var resumeTop = 0
    private var skipArrival = false
    private var observedActive = false
    private var nextIp = 0
    private var nextTop = 0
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

    /** Allocate and touch the first memory kilobyte ahead of the first frame. */
    internal fun reserve() {
        if (memory.size < 1024) memory = ByteArray(1024)
        java.util.Arrays.fill(memory, 0.toByte())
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
            (prior.layout != null || trace == null) && prior.bytes.contentEquals(bytes)) prior
            else Schedule(bytes.copyOf(), revision, fusionEnabled, trace != null)
        cache = schedule
        code = schedule.bytes
    }

    internal fun prepare(code: ByteArray, gas: Long, input: ByteArray, fork: Int, tier: Int, observer: VmTrace?,
                         shared: Schedule? = null) {
        trace = observer
        start(code, gas, input, fork, tier, shared)
        slotMark = slots.mark()
        resumePc = 0
        resumeIp = 0
        resumeTop = floor
        suspended = false
        skipArrival = false
        observedActive = false
        if (observer != null) observer.enter(this)
        if (tier != 0 && this.code.isNotEmpty()) {
            val schedule = cache!!
            // The frame entry is counted here, not again when Tier 0 decodes a JUMPDEST at pc 0.
            skipArrival = this.code[0].toInt() == 0x5b
            if (observer == null) resumeIp = schedule.arriveStart(tier)
            else {
                val before = schedule.compiles
                val began = System.nanoTime()
                observedActive = schedule.arriveStart(tier) > 0
                if (schedule.compiles != before) observer.compile(this, System.nanoTime() - began)
                if (observedActive && tier == -1) observer.promote(this)
            }
        }
    }

    fun run(code: ByteArray, gas: Long, input: ByteArray = EMPTY, fork: Int = Fork.OSAKA, tier: Int = -1): Boolean {
        if (stack.isEmpty()) stack = LongArray(4096 + 16)
        prepare(code, gas, input, fork, tier, null)
        return advance()
    }

    fun runTraced(code: ByteArray, gas: Long, input: ByteArray, fork: Int, tier: Int, trace: VmTrace): Boolean {
        if (stack.isEmpty()) stack = LongArray(4096 + 16)
        prepare(code, gas, input, fork, tier, trace)
        return advance()
    }

    internal fun advance(): Boolean {
        val schedule = checkNotNull(cache)
        val observer = trace
        var status: Int
        if (observer != null) status = interpretObserved(schedule, observer)
        else do {
            status = if (resumeIp != 0) tier1(schedule) else interpretFast(schedule)
        } while (status == SWITCH)
        return finish(status == DONE, slotMark)
    }

    private fun interpretFast(schedule: Schedule) = interpret(schedule, false, null)
    private fun interpretObserved(schedule: Schedule, observer: VmTrace) = interpret(schedule, true, observer)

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

    private fun failed(reason: String): Int {
        error = reason
        return FAILED
    }

    // ---------------------------------------------------------------- Tier 0

    /**
     * Decodes bytecode directly with per-opcode gas and stack checks. The observed
     * specialization also reports the dispatches Tier 1 would make for the same code.
     */
    @Suppress("NOTHING_TO_INLINE")
    private inline fun interpret(schedule: Schedule, observing: Boolean, observer: VmTrace?): Int {
        val stack = this.stack
        val code = this.code
        val policy = tier
        var pc = resumePc
        var top = resumeTop
        var t0 = stack[top]
        var t1 = stack[top + 1]
        var t2 = stack[top + 2]
        var t3 = stack[top + 3]
        var skip = skipArrival
        skipArrival = false
        var active = observedActive
        var linear = pc != 0
        var gas = gasLeft
        val floor = this.floor
        val handlers = Opcodes.handlers
        val tables = Opcodes.tables[fork]
        while (pc < code.size) {
            val op = code[pc].toInt() and 255
            if (op == 0x5b && policy != 0) {
                if (skip) skip = false
                else if (observing) {
                    if (active && linear) observer!!.dispatch(this, pc, -1, 1)
                    val before = schedule.compiles
                    val began = System.nanoTime()
                    val now = schedule.arrive(pc, policy) > 0
                    if (schedule.compiles != before) observer!!.compile(this, System.nanoTime() - began)
                    if (now && !active && policy == -1) observer!!.promote(this)
                    active = now
                } else {
                    val ip = schedule.arrive(pc, policy)
                    if (ip > 0) {
                        stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                        resumePc = pc
                        resumeIp = ip
                        resumeTop = top
                        gasLeft = gas
                        return SWITCH
                    }
                }
            }
            val meta = tables[op]
            val cost = if (meta >= 0) meta ushr 10 else 0
            if (observing) {
                gasLeft = gas
                stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                if (!active) observer!!.dispatch(this, pc, op, 0)
                else {
                    val l = schedule.layout!![pc]
                    if (l and 2 != 0) observer!!.dispatch(this, pc, -1, 1)
                    if (l != 0) observer!!.dispatch(this, pc, if (l ushr 2 == 0) op else 256 + (l ushr 2), 1)
                }
                observer!!.step(this, pc, op, cost, stack, (top - floor) ushr 2, if (active) 1 else 0)
            }
            if (meta < 0) return failed("invalid opcode")
            val consumed = (meta ushr 5) and 31
            val newTop = top + 4 * ((meta and 31) - consumed)
            if (top - floor < 4 * consumed) return failed("stack underflow")
            if (newTop - floor > 4096) return failed("stack overflow")
            gas -= cost
            if (gas < 0) return failed("out of gas")
            val origin = pc++
            var readFrom = -1
            linear = true
            when (handlers[op]) {
                1 -> {
                    gasLeft = gas
                    return DONE
                }
                2 -> {
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    val width = op - 0x5f
                    if (width <= 8 && width <= code.size - pc) {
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
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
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
                        if (t1 or t2 or t3 != 0L || t0 < 0 || t0 >= code.size || code[t0.toInt()].toInt() != 0x5b)
                            return failed("invalid jump")
                        if (observing && !schedule.known(t0.toInt())) observer!!.proof(this)
                        if (!schedule.valid(t0.toInt())) return failed("invalid jump")
                        pc = t0.toInt()
                        linear = false
                    }
                    readFrom = newTop
                }
                8 -> {}
                9 -> readFrom = newTop
                10 -> {
                    val b0 = stack[newTop]; val b1 = stack[newTop + 1]; val b2 = stack[newTop + 2]; val b3 = stack[newTop + 3]
                    val s0 = t0 + b0
                    var c = ((t0 and b0) or ((t0 or b0) and s0.inv())) ushr 63
                    val s1 = t1 + b1 + c
                    c = ((t1 and b1) or ((t1 or b1) and s1.inv())) ushr 63
                    val s2 = t2 + b2 + c
                    c = ((t2 and b2) or ((t2 or b2) and s2.inv())) ushr 63
                    t3 = t3 + b3 + c
                    t0 = s0; t1 = s1; t2 = s2
                }
                11 -> {
                    val b0 = stack[newTop]; val b1 = stack[newTop + 1]; val b2 = stack[newTop + 2]; val b3 = stack[newTop + 3]
                    val d0 = t0 - b0
                    var c = ((t0.inv() and b0) or ((t0.inv() or b0) and d0)) ushr 63
                    val d1 = t1 - b1 - c
                    c = ((t1.inv() and b1) or ((t1.inv() or b1) and d1)) ushr 63
                    val d2 = t2 - b2 - c
                    c = ((t2.inv() and b2) or ((t2.inv() or b2) and d2)) ushr 63
                    t3 = t3 - b3 - c
                    t0 = d0; t1 = d1; t2 = d2
                }
                12 -> {
                    t0 = t0 and stack[newTop]; t1 = t1 and stack[newTop + 1]
                    t2 = t2 and stack[newTop + 2]; t3 = t3 and stack[newTop + 3]
                }
                13 -> {
                    t0 = t0 or stack[newTop]; t1 = t1 or stack[newTop + 1]
                    t2 = t2 or stack[newTop + 2]; t3 = t3 or stack[newTop + 3]
                }
                14 -> {
                    t0 = t0 xor stack[newTop]; t1 = t1 xor stack[newTop + 1]
                    t2 = t2 xor stack[newTop + 2]; t3 = t3 xor stack[newTop + 3]
                }
                15 -> {
                    val r = compare(op, t3, t2, t1, t0, stack[newTop + 3], stack[newTop + 2], stack[newTop + 1], stack[newTop])
                    t0 = if (r) 1 else 0; t1 = 0; t2 = 0; t3 = 0
                }
                else -> {
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    gasLeft = gas
                    if (!ordinary(op, origin, top, newTop)) return FAILED
                    gas = gasLeft
                    if (op >= 0xf0) {
                        if (op == 0xf3 || op == 0xff) return DONE
                        if (suspended) {
                            resumePc = pc
                            resumeIp = 0
                            resumeTop = newTop
                            observedActive = active
                            return DONE
                        }
                    }
                    readFrom = newTop
                }
            }
            if (readFrom >= 0) {
                t0 = stack[readFrom]; t1 = stack[readFrom + 1]
                t2 = stack[readFrom + 2]; t3 = stack[readFrom + 3]
            }
            top = newTop
        }
        gasLeft = gas
        return DONE
    }

    // ---------------------------------------------------------------- Tier 1

    @Suppress("NOTHING_TO_INLINE")
    private inline fun be(m: ByteArray, o: Int): Long =
        (m[o].toLong() shl 56) or ((m[o + 1].toLong() and 255) shl 48) or ((m[o + 2].toLong() and 255) shl 40) or
        ((m[o + 3].toLong() and 255) shl 32) or ((m[o + 4].toLong() and 255) shl 24) or
        ((m[o + 5].toLong() and 255) shl 16) or ((m[o + 6].toLong() and 255) shl 8) or (m[o + 7].toLong() and 255)

    @Suppress("NOTHING_TO_INLINE")
    private inline fun putBe(m: ByteArray, o: Int, v: Long) {
        m[o] = (v ushr 56).toByte(); m[o + 1] = (v ushr 48).toByte(); m[o + 2] = (v ushr 40).toByte()
        m[o + 3] = (v ushr 32).toByte(); m[o + 4] = (v ushr 24).toByte(); m[o + 5] = (v ushr 16).toByte()
        m[o + 6] = (v ushr 8).toByte(); m[o + 7] = v.toByte()
    }

    /** Left < right for LT/SLT, left > right for GT/SGT, equality for EQ. Limbs are most significant first. */
    @Suppress("NOTHING_TO_INLINE")
    private inline fun compare(op: Int, l3: Long, l2: Long, l1: Long, l0: Long,
                               r3: Long, r2: Long, r1: Long, r0: Long): Boolean {
        if (op == 0x14) return ((l3 xor r3) or (l2 xor r2) or (l1 xor r1) or (l0 xor r0)) == 0L
        val flip = if (op >= 0x12) 0L else MIN
        val less = if (l3 != r3) (l3 xor flip) < (r3 xor flip)
            else if (l2 != r2) (l2 xor MIN) < (r2 xor MIN)
            else if (l1 != r1) (l1 xor MIN) < (r1 xor MIN)
            else if (l0 != r0) (l0 xor MIN) < (r0 xor MIN)
            else return false
        return less == (op and 1 == 0)
    }

    /**
     * Executes compiled blocks. Each BEGIN pays a block's static gas and proves its
     * stack bounds once. The top word stays in four locals. Handlers that finish
     * inline `continue`; anything else leaves the `when` for the single out-of-line call.
     */
    private fun tier1(schedule: Schedule): Int {
        var stream = schedule.stream
        val stack = this.stack
        val floor = this.floor
        var ip = resumeIp
        var top = resumeTop
        var gas = gasLeft
        var t0 = stack[top]
        var t1 = stack[top + 1]
        var t2 = stack[top + 2]
        var t3 = stack[top + 3]
        while (true) {
            val item = stream[ip++]
            val arg = item ushr 8
            when (item and 255) {
                T1.BEGIN -> {
                    val cost = stream[ip]
                    val bounds = stream[ip + 1]
                    val h = top - floor
                    if (gas >= cost && h >= (bounds ushr 16) && h + (bounds and 0xffff) <= 4096) {
                        gas -= cost
                        ip += 2
                        continue
                    }
                }
                T1.STOP -> {
                    gasLeft = gas
                    return DONE
                }
                T1.PUSHS -> {
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    top += 4
                    t0 = arg.toLong(); t1 = 0; t2 = 0; t3 = 0
                    continue
                }
                T1.PUSHW -> {
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    top += 4
                    val imm = schedule.imm
                    val at = arg shl 2
                    t0 = imm[at]; t1 = imm[at + 1]; t2 = imm[at + 2]; t3 = imm[at + 3]
                    continue
                }
                T1.POP -> {
                    top -= 4
                    t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                    continue
                }
                T1.DUP -> {
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    val from = top - (arg shl 2)
                    top += 4
                    t0 = stack[from]; t1 = stack[from + 1]; t2 = stack[from + 2]; t3 = stack[from + 3]
                    continue
                }
                T1.SWAP -> {
                    val i = top - (arg shl 2)
                    var old = stack[i]; stack[i] = t0; t0 = old
                    old = stack[i + 1]; stack[i + 1] = t1; t1 = old
                    old = stack[i + 2]; stack[i + 2] = t2; t2 = old
                    old = stack[i + 3]; stack[i + 3] = t3; t3 = old
                    continue
                }
                T1.ADD -> {
                    top -= 4
                    val b0 = stack[top]; val b1 = stack[top + 1]; val b2 = stack[top + 2]; val b3 = stack[top + 3]
                    val s0 = t0 + b0
                    var c = ((t0 and b0) or ((t0 or b0) and s0.inv())) ushr 63
                    val s1 = t1 + b1 + c
                    c = ((t1 and b1) or ((t1 or b1) and s1.inv())) ushr 63
                    val s2 = t2 + b2 + c
                    c = ((t2 and b2) or ((t2 or b2) and s2.inv())) ushr 63
                    t3 = t3 + b3 + c
                    t0 = s0; t1 = s1; t2 = s2
                    continue
                }
                T1.SUB -> {
                    top -= 4
                    val b0 = stack[top]; val b1 = stack[top + 1]; val b2 = stack[top + 2]; val b3 = stack[top + 3]
                    val d0 = t0 - b0
                    var c = ((t0.inv() and b0) or ((t0.inv() or b0) and d0)) ushr 63
                    val d1 = t1 - b1 - c
                    c = ((t1.inv() and b1) or ((t1.inv() or b1) and d1)) ushr 63
                    val d2 = t2 - b2 - c
                    c = ((t2.inv() and b2) or ((t2.inv() or b2) and d2)) ushr 63
                    t3 = t3 - b3 - c
                    t0 = d0; t1 = d1; t2 = d2
                    continue
                }
                T1.MUL -> {
                    val i = top - 4
                    val b0 = stack[i]
                    if ((t1 or t2 or t3 or stack[i + 1] or stack[i + 2] or stack[i + 3]) == 0L) {
                        val x0 = t0 and 0xffffffffL
                        val x1 = t0 ushr 32
                        val y0 = b0 and 0xffffffffL
                        val y1 = b0 ushr 32
                        val mid = x1 * y0 + ((x0 * y0) ushr 32)
                        t1 = x1 * y1 + (mid ushr 32) + (((mid and 0xffffffffL) + x0 * y1) ushr 32)
                        t0 *= b0
                        top = i
                        continue
                    }
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    math.binary(0x02, stack, top, i)
                    top = i
                    t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                    continue
                }
                T1.DIV -> {
                    val i = top - 4
                    val b0 = stack[i]
                    if ((t1 or t2 or t3 or stack[i + 1] or stack[i + 2] or stack[i + 3]) == 0L && t0 >= 0L && b0 > 0L) {
                        t0 /= b0
                        top = i
                        continue
                    }
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    math.binary(0x04, stack, top, i)
                    top = i
                    t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                    continue
                }
                T1.MATH2 -> {
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    math.binary(arg, stack, top, top - 4)
                    top -= 4
                    t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                    continue
                }
                T1.MATH3 -> {
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    math.ternary(arg, stack, top, top - 4, top - 8)
                    top -= 8
                    t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                    continue
                }
                T1.SLOAD -> {
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    gasLeft = gas
                    if (!storage(arg, top)) return FAILED
                    gas = gasLeft
                    t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                    continue
                }
                T1.LT, T1.GT, T1.SLT, T1.SGT, T1.EQ -> {
                    top -= 4
                    val r = compare(arg, t3, t2, t1, t0, stack[top + 3], stack[top + 2], stack[top + 1], stack[top])
                    t0 = if (r) 1 else 0; t1 = 0; t2 = 0; t3 = 0
                    continue
                }
                T1.ISZERO -> {
                    t0 = if ((t0 or t1 or t2 or t3) == 0L) 1 else 0; t1 = 0; t2 = 0; t3 = 0
                    continue
                }
                T1.AND -> {
                    top -= 4
                    t0 = t0 and stack[top]; t1 = t1 and stack[top + 1]; t2 = t2 and stack[top + 2]; t3 = t3 and stack[top + 3]
                    continue
                }
                T1.OR -> {
                    top -= 4
                    t0 = t0 or stack[top]; t1 = t1 or stack[top + 1]; t2 = t2 or stack[top + 2]; t3 = t3 or stack[top + 3]
                    continue
                }
                T1.XOR -> {
                    top -= 4
                    t0 = t0 xor stack[top]; t1 = t1 xor stack[top + 1]; t2 = t2 xor stack[top + 2]; t3 = t3 xor stack[top + 3]
                    continue
                }
                T1.NOT -> {
                    t0 = t0.inv(); t1 = t1.inv(); t2 = t2.inv(); t3 = t3.inv()
                    continue
                }
                T1.MLOAD -> {
                    if ((t1 or t2 or t3) == 0L && t0 >= 0L && t0 <= (memSize - 32).toLong()) {
                        val o = t0.toInt()
                        val m = memory
                        t3 = be(m, o); t2 = be(m, o + 8); t1 = be(m, o + 16); t0 = be(m, o + 24)
                        continue
                    }
                }
                T1.MSTORE -> {
                    if ((t1 or t2 or t3) == 0L && t0 >= 0L && t0 <= (memSize - 32).toLong()) {
                        val o = t0.toInt()
                        val m = memory
                        val v = top - 4
                        putBe(m, o, stack[v + 3]); putBe(m, o + 8, stack[v + 2])
                        putBe(m, o + 16, stack[v + 1]); putBe(m, o + 24, stack[v])
                        top -= 8
                        t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                        continue
                    }
                }
                T1.JUMP, T1.JUMPI -> {
                    val pop = if (item and 255 == T1.JUMP) 4 else 8
                    val c = top - 4
                    if (pop == 8 && (stack[c] or stack[c + 1] or stack[c + 2] or stack[c + 3]) == 0L) {
                        top -= 8
                        t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                        continue
                    }
                    if ((t1 or t2 or t3) == 0L && t0 >= 0L && t0 < 0x1000000L) {
                        val target = t0.toInt()
                        val e = schedule.map[(target * Schedule.GOLD) ushr schedule.shift]
                        if ((e ushr 32).toInt() == target + 1 && e.toInt() > 0) {
                            ip = e.toInt()
                            top -= pop
                            t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                            continue
                        }
                    }
                }
                T1.GOTO -> {
                    ip = arg
                    continue
                }
                T1.JUMPIG, T1.JUMPIS, T1.JUMPZG, T1.JUMPZS -> {
                    val handler = item and 255
                    val zero = (t0 or t1 or t2 or t3) == 0L
                    if (zero == (handler >= T1.JUMPZS)) {
                        if (handler == T1.JUMPIG || handler == T1.JUMPZG) {
                            ip = arg
                            top -= 4
                            t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                            continue
                        }
                    } else {
                        top -= 4
                        t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                        continue
                    }
                }
                T1.CMPJS, T1.CMPJG -> {
                    val x = stream[ip++]
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    val l = top - ((x and 255) shl 2)
                    val r = top - (((x ushr 8) and 255) shl 2)
                    if (!compare(x ushr 16, stack[l + 3], stack[l + 2], stack[l + 1], stack[l],
                            stack[r + 3], stack[r + 2], stack[r + 1], stack[r])) continue
                    if (item and 255 == T1.CMPJG) {
                        ip = arg
                        continue
                    }
                }
                T1.LTJ -> {
                    val x = stream[ip++]
                    val b = top - 4
                    val taken = compare(arg and 255, t3, t2, t1, t0, stack[b + 3], stack[b + 2], stack[b + 1], stack[b]) !=
                        (arg and 256 != 0)
                    if (!taken || x and 1 != 0) {
                        if (taken) ip = x ushr 1
                        top -= 8
                        t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                        continue
                    }
                }
                T1.DLTJ -> {
                    val x = stream[ip++]
                    val a = top - (((arg ushr 9) - 1) shl 2)
                    val taken = compare(arg and 255, stack[a + 3], stack[a + 2], stack[a + 1], stack[a], t3, t2, t1, t0) !=
                        (arg and 256 != 0)
                    if (!taken || x and 1 != 0) {
                        if (taken) ip = x ushr 1
                        top -= 4
                        t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                        continue
                    }
                }
                T1.EQKJ -> {
                    val c = stream[ip]
                    val x = stream[ip + 1]
                    ip += 2
                    val depth = arg and 15
                    var equal: Boolean
                    if (arg and 16 == 0) {
                        if (depth == 0) equal = t0 == c.toLong() && (t1 or t2 or t3) == 0L
                        else {
                            val i = top - (depth shl 2)
                            equal = stack[i] == c.toLong() && (stack[i + 1] or stack[i + 2] or stack[i + 3]) == 0L
                        }
                    } else {
                        val imm = schedule.imm
                        val at = c shl 2
                        if (depth == 0) equal = t0 == imm[at] && t1 == imm[at + 1] && t2 == imm[at + 2] && t3 == imm[at + 3]
                        else {
                            val i = top - (depth shl 2)
                            equal = stack[i] == imm[at] && stack[i + 1] == imm[at + 1] && stack[i + 2] == imm[at + 2] &&
                                stack[i + 3] == imm[at + 3]
                        }
                    }
                    if (!equal) continue
                    if (x and 1 != 0) {
                        ip = x ushr 1
                        continue
                    }
                }
                T1.SWAPJ, T1.POPNJ -> {
                    val swap = item and 255 == T1.SWAPJ
                    val at = if (swap) top - 4 else top - (arg shl 2)
                    val target = stack[at]
                    if ((stack[at + 1] or stack[at + 2] or stack[at + 3]) == 0L && target >= 0L && target < 0x1000000L) {
                        val e = schedule.map[(target.toInt() * Schedule.GOLD) ushr schedule.shift]
                        if ((e ushr 32).toInt() == target.toInt() + 1 && e.toInt() > 0) {
                            ip = e.toInt()
                            if (swap) top -= 4
                            else {
                                top = at - 4
                                t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                            }
                            continue
                        }
                    }
                }
                T1.BADJUMPI -> {
                    if (((t0 or t1 or t2 or t3) == 0L) == (arg == 0)) {
                        top -= 4
                        t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                        continue
                    }
                }
                T1.ADDK -> {
                    val s = t0 + arg
                    if ((t0 and s.inv()) < 0L) { if (++t1 == 0L) { if (++t2 == 0L) t3++ } }
                    t0 = s
                    continue
                }
                T1.SUBK -> {
                    val d = t0 - arg
                    if ((t0.inv() and d) < 0L) { if (t1-- == 0L) { if (t2-- == 0L) t3-- } }
                    t0 = d
                    continue
                }
                T1.MULK -> {
                    if ((t1 or t2 or t3) == 0L && (t0 ushr 39) == 0L) {
                        t0 *= arg
                        continue
                    }
                    // Four limbs times a constant below 2^24, in 32-bit halves.
                    val k = arg.toLong()
                    var p = (t0 and 0xffffffffL) * k
                    var q = (t0 ushr 32) * k + (p ushr 32)
                    t0 = (q shl 32) or (p and 0xffffffffL)
                    p = (t1 and 0xffffffffL) * k + (q ushr 32)
                    q = (t1 ushr 32) * k + (p ushr 32)
                    t1 = (q shl 32) or (p and 0xffffffffL)
                    p = (t2 and 0xffffffffL) * k + (q ushr 32)
                    q = (t2 ushr 32) * k + (p ushr 32)
                    t2 = (q shl 32) or (p and 0xffffffffL)
                    p = (t3 and 0xffffffffL) * k + (q ushr 32)
                    q = (t3 ushr 32) * k + (p ushr 32)
                    t3 = (q shl 32) or (p and 0xffffffffL)
                    continue
                }
                T1.DIVK -> {
                    if ((t1 or t2 or t3) == 0L && t0 >= 0L) {
                        t0 /= arg
                        continue
                    }
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    math.divSmall(stack, top, arg.toLong())
                    t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                    continue
                }
                T1.ANDS -> {
                    t0 = t0 and arg.toLong(); t1 = 0; t2 = 0; t3 = 0
                    continue
                }
                T1.ANDW -> {
                    val imm = schedule.imm
                    val at = arg shl 2
                    t0 = t0 and imm[at]; t1 = t1 and imm[at + 1]; t2 = t2 and imm[at + 2]; t3 = t3 and imm[at + 3]
                    continue
                }
                T1.SHL0 -> {
                    val inv = 63 - arg
                    t3 = (t3 shl arg) or ((t2 ushr 1) ushr inv)
                    t2 = (t2 shl arg) or ((t1 ushr 1) ushr inv)
                    t1 = (t1 shl arg) or ((t0 ushr 1) ushr inv)
                    t0 = t0 shl arg
                    continue
                }
                T1.SHL1 -> {
                    val inv = 63 - arg
                    t3 = (t2 shl arg) or ((t1 ushr 1) ushr inv)
                    t2 = (t1 shl arg) or ((t0 ushr 1) ushr inv)
                    t1 = t0 shl arg
                    t0 = 0
                    continue
                }
                T1.SHL2 -> {
                    t3 = (t1 shl arg) or ((t0 ushr 1) ushr (63 - arg))
                    t2 = t0 shl arg
                    t1 = 0; t0 = 0
                    continue
                }
                T1.SHL3 -> {
                    t3 = t0 shl arg
                    t2 = 0; t1 = 0; t0 = 0
                    continue
                }
                T1.SHR0 -> {
                    val inv = 63 - arg
                    t0 = (t0 ushr arg) or ((t1 shl 1) shl inv)
                    t1 = (t1 ushr arg) or ((t2 shl 1) shl inv)
                    t2 = (t2 ushr arg) or ((t3 shl 1) shl inv)
                    t3 = t3 ushr arg
                    continue
                }
                T1.SHR1 -> {
                    val inv = 63 - arg
                    t0 = (t1 ushr arg) or ((t2 shl 1) shl inv)
                    t1 = (t2 ushr arg) or ((t3 shl 1) shl inv)
                    t2 = t3 ushr arg
                    t3 = 0
                    continue
                }
                T1.SHR2 -> {
                    t0 = (t2 ushr arg) or ((t3 shl 1) shl (63 - arg))
                    t1 = t3 ushr arg
                    t2 = 0; t3 = 0
                    continue
                }
                T1.SHR3 -> {
                    t0 = t3 ushr arg
                    t1 = 0; t2 = 0; t3 = 0
                    continue
                }
                T1.SAR0 -> {
                    val inv = 63 - arg
                    t0 = (t0 ushr arg) or ((t1 shl 1) shl inv)
                    t1 = (t1 ushr arg) or ((t2 shl 1) shl inv)
                    t2 = (t2 ushr arg) or ((t3 shl 1) shl inv)
                    t3 = t3 shr arg
                    continue
                }
                T1.SAR1 -> {
                    val inv = 63 - arg
                    t0 = (t1 ushr arg) or ((t2 shl 1) shl inv)
                    t1 = (t2 ushr arg) or ((t3 shl 1) shl inv)
                    t2 = t3 shr arg
                    t3 = t3 shr 63
                    continue
                }
                T1.SAR2 -> {
                    t0 = (t2 ushr arg) or ((t3 shl 1) shl (63 - arg))
                    t1 = t3 shr arg
                    t2 = t3 shr 63
                    t3 = t2
                    continue
                }
                T1.SAR3 -> {
                    t0 = t3 shr arg
                    t1 = t3 shr 63
                    t2 = t1; t3 = t1
                    continue
                }
                T1.MLOADK -> {
                    if (arg <= memSize - 32) {
                        stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                        top += 4
                        val m = memory
                        t3 = be(m, arg); t2 = be(m, arg + 8); t1 = be(m, arg + 16); t0 = be(m, arg + 24)
                        continue
                    }
                }
                T1.MSTOREK -> {
                    if (arg <= memSize - 32) {
                        val m = memory
                        putBe(m, arg, t3); putBe(m, arg + 8, t2); putBe(m, arg + 16, t1); putBe(m, arg + 24, t0)
                        top -= 4
                        t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                        continue
                    }
                }
                T1.SWAPPOP -> {
                    if (arg != 1) {
                        val i = top - (arg shl 2)
                        stack[i] = t0; stack[i + 1] = t1; stack[i + 2] = t2; stack[i + 3] = t3
                        top -= 4
                        t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                    } else top -= 4
                    continue
                }
                T1.POPN -> {
                    top -= arg shl 2
                    t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                    continue
                }
                T1.DUPSWAPADD -> {
                    val i = top - 4
                    val b0 = stack[i]; val b1 = stack[i + 1]; val b2 = stack[i + 2]; val b3 = stack[i + 3]
                    stack[i] = t0; stack[i + 1] = t1; stack[i + 2] = t2; stack[i + 3] = t3
                    val s0 = t0 + b0
                    var c = ((t0 and b0) or ((t0 or b0) and s0.inv())) ushr 63
                    val s1 = t1 + b1 + c
                    c = ((t1 and b1) or ((t1 or b1) and s1.inv())) ushr 63
                    val s2 = t2 + b2 + c
                    c = ((t2 and b2) or ((t2 or b2) and s2.inv())) ushr 63
                    t3 = t3 + b3 + c
                    t0 = s0; t1 = s1; t2 = s2
                    continue
                }
                T1.DUPSWAPMUL -> {
                    val i = top - 4
                    val b0 = stack[i]
                    if ((t1 or t2 or t3 or stack[i + 1] or stack[i + 2] or stack[i + 3]) == 0L) {
                        stack[i] = t0
                        val x0 = t0 and 0xffffffffL
                        val x1 = t0 ushr 32
                        val y0 = b0 and 0xffffffffL
                        val y1 = b0 ushr 32
                        val mid = x1 * y0 + ((x0 * y0) ushr 32)
                        t1 = x1 * y1 + (mid ushr 32) + (((mid and 0xffffffffL) + x0 * y1) ushr 32)
                        t0 *= b0
                        continue
                    }
                    System.arraycopy(stack, i, stack, top + 4, 4)
                    stack[i] = t0; stack[i + 1] = t1; stack[i + 2] = t2; stack[i + 3] = t3
                    stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
                    math.binary(0x02, stack, top + 4, top)
                    t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
                    continue
                }
                T1.DUPADDMLOAD -> {
                    val i = top - (arg shl 2)
                    val x0 = stack[i]
                    if ((t1 or t2 or t3 or stack[i + 1] or stack[i + 2] or stack[i + 3]) == 0L &&
                        t0 >= 0L && x0 >= 0L && t0 < 0x20000000L && x0 < 0x20000000L && t0 + x0 <= (memSize - 32).toLong()) {
                        val o = (t0 + x0).toInt()
                        val m = memory
                        t3 = be(m, o); t2 = be(m, o + 8); t1 = be(m, o + 16); t0 = be(m, o + 24)
                        continue
                    }
                }
                T1.MLOADSAR -> {
                    if ((t1 or t2 or t3) == 0L && t0 >= 0L && t0 <= (memSize - 32).toLong()) {
                        val o = t0.toInt()
                        val high = be(memory, o)
                        t0 = high shr arg
                        t1 = high shr 63; t2 = t1; t3 = t1
                        continue
                    }
                }
                else -> {}
            }
            stack[top] = t0; stack[top + 1] = t1; stack[top + 2] = t2; stack[top + 3] = t3
            gasLeft = gas
            val status = slow(schedule, item, ip, top)
            if (status != RUN) return status
            ip = nextIp
            top = nextTop
            gas = gasLeft
            stream = schedule.stream
            t0 = stack[top]; t1 = stack[top + 1]; t2 = stack[top + 2]; t3 = stack[top + 3]
        }
    }

    /** Everything Tier 1 does not finish inline. The cached top is already in [stack] and gas in [gasLeft]. */
    private fun slow(schedule: Schedule, item: Int, ip: Int, top: Int): Int {
        val arg = item ushr 8
        val stack = this.stack
        nextIp = ip
        nextTop = top
        when (val handler = item and 255) {
            T1.BEGIN -> {
                val h = top - floor
                val bounds = schedule.stream[ip + 1]
                return failed(if (h < (bounds ushr 16)) "stack underflow"
                    else if (h + (bounds and 0xffff) > 4096) "stack overflow" else "out of gas")
            }
            T1.COLD, in T1.ADD..T1.MSTORE -> {
                val meta = Opcodes.tables[fork][arg]
                val result = top + 4 * ((meta and 31) - ((meta ushr 5) and 31))
                if (!ordinary(arg, 0, top, result)) return FAILED
                if (arg >= 0xf0) {
                    if (arg == 0xf3 || arg == 0xff) return DONE
                    if (suspended) {
                        resumeIp = ip
                        resumeTop = result
                        return DONE
                    }
                }
                nextTop = result
            }
            T1.JUMP -> return transfer(schedule, stack, top, top - 4, -1, 0)
            T1.JUMPI -> return transfer(schedule, stack, top, top - 8, -1, 0)
            T1.JUMPS -> return transferTo(schedule, arg, top, ip - 1, T1.GOTO)
            T1.JUMPIS -> return transferTo(schedule, arg, top - 4, ip - 1, T1.JUMPIG)
            T1.JUMPZS -> return transferTo(schedule, arg, top - 4, ip - 1, T1.JUMPZG)
            T1.CMPJS -> return transferTo(schedule, arg, top, ip - 2, T1.CMPJG)
            T1.LTJ, T1.DLTJ, T1.EQKJ -> {
                val target = schedule.stream[ip - 1] ushr 1
                val result = if (handler == T1.LTJ) top - 8 else if (handler == T1.DLTJ) top - 4 else top
                val status = transferTo(schedule, target, result, -1, 0)
                if (status == RUN) schedule.patch(ip - 1, (nextIp shl 1) or 1)
                return status
            }
            T1.SWAPJ -> {
                for (i in 0..3) {
                    val word = stack[top + i]
                    stack[top + i] = stack[top - 4 + i]
                    stack[top - 4 + i] = word
                }
                return transfer(schedule, stack, top, top - 4, -1, 0)
            }
            T1.POPNJ -> return transfer(schedule, stack, top - (arg shl 2), top - (arg shl 2) - 4, -1, 0)
            T1.FALL -> return arriveAt(schedule, arg, top, ip - 1, T1.GOTO)
            T1.BADJUMP, T1.BADJUMPI -> return failed("invalid jump")
            T1.FAIL -> return failed("invalid opcode")
            T1.MLOADK -> {
                scalar(top + 4, arg.toLong())
                if (!ordinary(0x51, 0, top + 4, top + 4)) return FAILED
                nextTop = top + 4
            }
            T1.MSTOREK -> {
                scalar(top + 4, arg.toLong())
                if (!ordinary(0x52, 0, top + 4, top - 4)) return FAILED
                nextTop = top - 4
            }
            T1.DUPADDMLOAD -> {
                System.arraycopy(stack, top - (arg shl 2), stack, top + 4, 4)
                math.binary(0x01, stack, top + 4, top)
                if (!ordinary(0x51, 0, top, top)) return FAILED
            }
            T1.MLOADSAR -> {
                if (!ordinary(0x51, 0, top, top)) return FAILED
                scalar(top + 4, (192 + arg).toLong())
                math.binary(0x1d, stack, top + 4, top)
            }
            else -> throw IllegalStateException("tier 1 handler $handler")
        }
        return RUN
    }

    /** Dynamic jump whose target is the word at [at]. */
    private fun transfer(schedule: Schedule, stack: LongArray, at: Int, result: Int, patchAt: Int, patched: Int): Int {
        val target = stack[at]
        if (stack[at + 1] or stack[at + 2] or stack[at + 3] != 0L || target < 0 || target >= code.size)
            return failed("invalid jump")
        return transferTo(schedule, target.toInt(), result, patchAt, patched)
    }

    private fun transferTo(schedule: Schedule, target: Int, result: Int, patchAt: Int, patched: Int): Int {
        if (target >= code.size || code[target].toInt() != 0x5b || !schedule.valid(target)) return failed("invalid jump")
        return arriveAt(schedule, target, result, patchAt, patched)
    }

    /** Continue in Tier 1 when the region at [target] is compiled, else hand the frame to Tier 0. */
    private fun arriveAt(schedule: Schedule, target: Int, result: Int, patchAt: Int, patched: Int): Int {
        val ip = schedule.arrive(target, tier)
        if (ip > 0) {
            if (patchAt >= 0) schedule.patch(patchAt, patched or (ip shl 8))
            nextIp = ip
            nextTop = result
            return RUN
        }
        resumePc = target
        resumeIp = 0
        resumeTop = result
        skipArrival = true
        return SWITCH
    }

    private fun scalar(at: Int, value: Long) {
        stack[at] = value
        stack[at + 1] = 0
        stack[at + 2] = 0
        stack[at + 3] = 0
    }

    private fun ordinary(op: Int, pc: Int, top: Int, result: Int): Boolean {
        val stack = this.stack
        when (Opcodes.kinds[op]) {
            1 -> math.ternary(op, stack, top, top - 4, result)
            2 -> math.unary(op, stack, top)
            3 -> math.binary(op, stack, top, result)
            4 -> {
                var size = 0
                for (i in 3 downTo 0) {
                    val limb = stack[result + i]
                    if (limb != 0L) {
                        size = 8 * (i + 1) - (java.lang.Long.numberOfLeadingZeros(limb) ushr 3)
                        break
                    }
                }
                if (!charge(size * (if (fork >= Fork.SPURIOUS) 50L else 10L))) return fail("out of gas")
                math.binary(op, stack, top, result)
            }
            5 -> {
                val size = index(stack, top - 4)
                val offset = if (size == 0) 0 else index(stack, top)
                if (!expand(offset, size) || !charge(6 * ((size.toLong() + 31) ushr 5))) return fail("out of gas")
                keccak.hash(memory, offset, size, stack, result)
            }
            6 -> Schedule.readWord(input, index(stack, top), 32, stack, result)
            7 -> scalar(result, input.size.toLong())
            8 -> if (!copy(op, top)) return false
            9 -> scalar(result, code.size.toLong())
            10 -> scalar(result, returnData.size.toLong())
            11 -> {}
            12 -> {
                val offset = index(stack, top)
                if (!expand(offset, 32)) return fail("out of gas")
                Schedule.readWord(memory, offset, 32, stack, result)
            }
            13 -> {
                val offset = index(stack, top)
                if (!expand(offset, 32)) return fail("out of gas")
                val m = memory
                putBe(m, offset, stack[top - 1]); putBe(m, offset + 8, stack[top - 2])
                putBe(m, offset + 16, stack[top - 3]); putBe(m, offset + 24, stack[top - 4])
            }
            14 -> {
                val offset = index(stack, top)
                if (!expand(offset, 1)) return fail("out of gas")
                memory[offset] = stack[top - 4].toByte()
            }
            15 -> if (!storage(op, top)) return false
            16 -> scalar(result, pc.toLong())
            17 -> scalar(result, memSize.toLong())
            18 -> scalar(result, gasLeft)
            19 -> {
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

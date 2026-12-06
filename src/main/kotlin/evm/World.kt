package evm

import java.math.BigInteger

internal val NO_BYTES = ByteArray(0)
internal val ADDRESS_MASK = ONE.shiftLeft(160) - ONE
internal val NONCE_MAX = ONE.shiftLeft(64) - ONE
internal data class Account(val id: Int, val address: BigInteger, var balance: BigInteger = ZERO,
    var nonce: BigInteger = ZERO, var code: ByteArray = NO_BYTES, var exists: Boolean = false,
    var warm: Boolean = false, var touched: Boolean = false, var destroyed: Boolean = false, var created: Boolean = false,
    val addressBytes: ByteArray = address.fixed(20)) {
    private var schedule: Schedule? = null
    // Code arrays are replaced, never edited in place, so identity names the bytecode.
    fun schedule(fork: Int, fusionEnabled: Boolean, layout: Boolean): Schedule {
        val prior = schedule
        if (prior != null && prior.bytes === code && prior.fork == fork && prior.fusionEnabled == fusionEnabled &&
            (prior.layout != null || !layout)) return prior
        return Schedule(code, fork, fusionEnabled, layout).also { schedule = it }
    }

    fun empty() = balance.signum() == 0 && nonce.signum() == 0 && code.isEmpty()
    fun delegation() = code.size == 23 && code[0] == 0xef.toByte() && code[1].toInt() == 1 && code[2].toInt() == 0
}
data class Block(val number: BigInteger, val time: BigInteger, val coinbase: BigInteger,
    val baseFee: BigInteger, val random: BigInteger, val limit: BigInteger, val chain: BigInteger,
    val blobFee: BigInteger = ONE, val maxBlobs: Int = 6)
data class Tx(val sender: BigInteger, val to: BigInteger?, val value: BigInteger, val data: ByteArray,
    val limit: BigInteger, val nonce: BigInteger, val price: BigInteger, val type: Int = 0,
    val priority: BigInteger = ZERO, val access: List<Pair<BigInteger,List<BigInteger>>> = emptyList(),
    val blobs: List<BigInteger> = emptyList(), val blobCap: BigInteger = ZERO, val auth: List<Authorization> = emptyList())
data class Authorization(val chain:BigInteger,val target:BigInteger,val nonce:BigInteger,val parity:BigInteger,val r:BigInteger,val s:BigInteger)
data class Outcome(val ok: Boolean, val gas: Long, val out: ByteArray = NO_BYTES, val reason: String? = null, val refund:Long=0)
internal data class Checkpoint(val accounts: Int, val slots: Int, val logs: Int)

internal open class World(val forkId: Int, val block: Block, val policy: Int, val fusionEnabled: Boolean = true,
                          val profiled: Boolean = false): VmHost() {
    // One slab holds every frame's EVM stack. A child starts above its caller's top word.
    private var slab = LongArray(2 * 4096 + 64)
    val accounts = ArrayList<Account>()
    private val ids = HashMap<BigInteger, Int>()
    private val addresses = IntArray(256)
    private val addressWords = LongArray(256 * 3)
    private val environmentKeys = arrayOfNulls<BigInteger>(64)
    private val environmentWords = LongArray(64 * 4)
    val store = SlotStore()
    private val journal = AccountJournal()
    private val logs = ReceiptLogs()
    // A held frame's child result is delivered into a primitive stack slot. Each
    // nesting depth reuses its continuation and VM between sibling calls.
    private class Continuation {
        var accountMark = 0
        var slotMark = 0
        var logMark = 0
        var deployment: Account? = null
        var resultIndex = 0
        var resultAddress: BigInteger? = null
        var copyTo = 0
        var copyLimit = 0
    }
    private val frames = ArrayList<Vm>()
    private val continuations = ArrayList<Continuation>()
    private val callers = ArrayList<BigInteger>()
    private val values = ArrayList<BigInteger>()
    init {
        // The top-level frame exists before the first transaction, and the pages its
        // first words and first memory kilobyte live on are already faulted in.
        val top = Vm(this, store, fusionEnabled)
        top.reserve()
        frames.add(top)
        callers.add(ZERO)
        values.add(ZERO)
        java.util.Arrays.fill(slab, 0, 1024, 0L)
    }
    lateinit var tx: Tx
    var price = ZERO
    var observer: VmTrace? = null
    var authorizationRefund = 0L
    open fun precompile(id:Int, input:ByteArray, gas:Long):PrecompileResult? =
        Precompiles.run(id,input,gas,forkId)

    fun account(address: BigInteger): Account {
        val id = ids[address]
        if (id != null) return accounts[id]
        val a = Account(accounts.size,address)
        accounts.add(a); ids[address] = a.id
        return a
    }
    fun seedStorage(a: Account, key: BigInteger, v: BigInteger) {
        val w = LongArray(4); w.putNum(0,key)
        val i = store.slot(a.id,w[0],w[1],w[2],w[3])
        w.putNum(0,v); store.seed(i,w[0],w[1],w[2],w[3])
    }
    fun accessSlot(a:Account,key:BigInteger) {
        val w = LongArray(4); w.putNum(0,key)
        store.warm(store.slot(a.id,w[0],w[1],w[2],w[3]))
    }
    fun save(a: Account) = journal.save(a)
    fun touch(a: Account) {
        if (!a.touched) { save(a); a.touched = true; a.exists = true }
    }
    fun warm(a: Account): Boolean {
        if (a.warm || (forkId >= Fork.BERLIN && a.address.bitLength() <= 9 &&
                    Precompiles.active(a.address.toInt(), forkId))) return true
        save(a); a.warm = true; return false
    }
    fun adjust(a:Account, amount: BigInteger) {
        touch(a)
        if (amount.signum() != 0) { save(a); a.balance += amount }
    }
    fun checkpoint() = Checkpoint(journal.size,store.mark(),logs.size)
    fun revert(cp:Checkpoint) = revertTo(cp.accounts, cp.slots, cp.logs)

    private fun revertTo(accountMark: Int, slotMark: Int, logMark: Int) {
        journal.revert(accountMark, accounts)
        logs.revert(logMark)
        store.revert(slotMark)
    }

    private fun beginFrame(depth: Int): Continuation {
        while (continuations.size < depth) continuations.add(Continuation())
        val frame = continuations[depth - 1]
        frame.accountMark = journal.size
        frame.slotMark = store.mark()
        frame.logMark = logs.size
        return frame
    }
    fun finish() {
        for (a in accounts) if (a.destroyed || (a.touched && a.empty() && forkId >= Fork.SPURIOUS)) {
            save(a); a.exists = false
        }
    }
    /** Close the last transaction before accepting another on the same chain state. */
    fun nextTransaction() {
        for (i in 0 until store.size) {
            if (!accounts[store.account(i)].exists) store.seed(i,0,0,0,0)
        }
        store.endTransaction()
        for (i in accounts.indices) {
            val a = accounts[i]
            if (!a.exists) { a.balance = ZERO; a.nonce = ZERO; a.code = NO_BYTES }
            a.touched = false; a.warm = false; a.destroyed = false; a.created = false
        }
        journal.clear()
        logs.revert(0)
    }
    fun stateRoot(): ByteArray {
        val groups = HashMap<Int,MutableList<Pair<ByteArray,ByteArray>>>()
        for (i in 0 until store.size) {
            val v = LongArray(4) { store.current(i,it) }.num(0)
            if (v.signum() != 0) groups.getOrPut(store.account(i)) { ArrayList() }
                .add(LongArray(4) { store.key(i,it) }.wordBytes(0) to Rlp.number(v))
        }
        return Trie.root(accounts.filter { it.exists }.map {
            it.address.fixed(20) to Rlp.list(listOf(Rlp.number(it.nonce), Rlp.number(it.balance),
                Rlp.bytes(Trie.root(groups[it.id].orEmpty())),Rlp.bytes(hashBytes(it.code))))
        })
    }
    fun logsHash() = logs.hash()
    private fun prepareFrame(depth: Int, floor: Int, account: Account, caller: BigInteger, value: BigInteger,
                             stat: Boolean, input: ByteArray, gas: Long,
                             deployment: Account?, schedule: Schedule) {
        while (frames.size < depth) {
            frames.add(Vm(this, store, fusionEnabled))
            callers.add(ZERO)
            values.add(ZERO)
        }
        if (floor + 4096 + 16 > slab.size) {
            slab = slab.copyOf(maxOf(floor + 4096 + 16, slab.size * 2))
            for (frame in frames) frame.stack = slab
        }
        val i = depth - 1
        val vm = frames[i]
        vm.stack = slab
        vm.floor = floor
        vm.account = account.id
        vm.depth = depth
        vm.isStatic = stat
        callers[i] = caller
        values[i] = value
        continuations[i].deployment = deployment
        vm.prepare(schedule.bytes, gas, input, forkId, policy, observer, schedule)
    }

    // Host CALL/CREATE handlers stage work and return. Nested EVM frames never
    // consume nested Android/Java stack frames, including at the depth limit.
    private fun drive(startDepth: Int): Outcome {
        var index = startDepth - 1
        while (true) {
            val vm = frames[index]
            var ok = vm.advance()
            if (vm.suspended) {
                index++
                continue
            }
            val child = continuations[index]
            var gas = vm.gasLeft
            var out = vm.output
            var reason = vm.error
            var refund = vm.refund
            val deployment = child.deployment
            if (deployment != null) {
                val deposited = deposit(deployment,Outcome(ok,gas,out,reason,refund))
                ok = deposited.ok
                gas = deposited.gas
                out = deposited.out
                reason = deposited.reason
                refund = deposited.refund
            }
            if (!ok) revertTo(child.accountMark,child.slotMark,child.logMark)
            if (index == startDepth - 1) return Outcome(ok,gas,out,reason,refund)
            index--
            deliver(frames[index],continuations[index],ok,gas,out,refund)
        }
    }

    private fun deliver(vm: Vm, continuation: Continuation, ok: Boolean, gas: Long,
                        out: ByteArray, refund: Long) {
        vm.gasLeft += gas
        if (ok) vm.refund += refund
        val address = continuation.resultAddress
        vm.returnData = if (address == null || !ok) out else NO_BYTES
        if (address == null) {
            val count = minOf(continuation.copyLimit, out.size)
            if (count != 0) System.arraycopy(out, 0, vm.memory, continuation.copyTo, count)
        }
        vm.stack.putNum(continuation.resultIndex, if (ok) address ?: ONE else ZERO)
        vm.suspended = false
    }

    fun message(depth: Int, a: Account, target: Account, caller: BigInteger, value: BigInteger,
                gas: Long, input: ByteArray, op: Int, stat: Boolean): Outcome =
        prepareMessage(depth, 0, a, target, caller, value, gas, input, op, stat) ?: drive(depth)

    private fun prepareMessage(depth: Int, floor: Int, a: Account, target: Account, caller: BigInteger, value: BigInteger,
                               gas: Long, input: ByteArray, op: Int, stat: Boolean): Outcome? {
        val mark = beginFrame(depth)
        if (op == 0xf1) {
            if (forkId < Fork.SPURIOUS || a.exists || value.signum() != 0) touch(a)
            if (value.signum() != 0) { adjust(account(caller),-value); adjust(a,value) }
        } else if (op == 0xfa && a.exists) touch(a)
        val pre = if (target.address.bitLength() <= 9) precompile(target.address.toInt(),input,gas) else null
        if (pre != null) {
            if (!pre.success) revertTo(mark.accountMark,mark.slotMark,mark.logMark)
            return Outcome(pre.success, pre.gasLeft, pre.output)
        }
        val resolved = if (forkId >= Fork.PRAGUE && target.delegation())
            account(BigInteger(1, target.code.copyOfRange(3, 23))) else target
        if (resolved.code.isEmpty()) return Outcome(true, gas)
        prepareFrame(depth, floor, a, caller, value, stat, input, gas, null,
            resolved.schedule(forkId, fusionEnabled, profiled || observer != null))
        return null
    }
    fun deployment(sender:Account, nonce:BigInteger, salt:ByteArray?, init:ByteArray): Account {
        val encoded = if (salt == null) Rlp.list(listOf(Rlp.bytes(sender.address.fixed(20)),Rlp.number(nonce)))
            else byteArrayOf(-1) + sender.address.fixed(20) + salt + hashBytes(init)
        return account(BigInteger(1,hashBytes(encoded).copyOfRange(12,32)))
    }
    fun create(depth: Int, sender: Account, dest: Account, value: BigInteger, gas: Long, init: ByteArray): Outcome =
        prepareCreate(depth, 0, sender, dest, value, gas, init) ?: drive(depth)

    private fun prepareCreate(depth: Int, floor: Int, sender: Account, dest: Account, value: BigInteger, gas: Long, init: ByteArray): Outcome? {
        if (forkId >= Fork.BERLIN) warm(dest)
        if (dest.nonce.signum() != 0 || dest.code.isNotEmpty() || (0 until store.size).any { i ->
                store.account(i)==dest.id && (0..3).any { store.current(i,it)!=0L }
            }) return Outcome(false,0)
        beginFrame(depth)
        touch(dest); save(dest); dest.created=true; dest.nonce=if (forkId>=Fork.SPURIOUS) ONE else ZERO
        adjust(sender,-value); adjust(dest,value)
        if (init.isEmpty()) return Outcome(true, gas)
        prepareFrame(depth, floor, dest, sender.address, value, false, NO_BYTES, gas, dest,
            Schedule(init, forkId, fusionEnabled, profiled || observer != null))
        return null
    }

    private fun deposit(dest: Account, result: Outcome): Outcome {
        if (!result.ok) return result
        val cost = 200L * result.out.size
        if ((forkId >= Fork.SPURIOUS && result.out.size > 24576) ||
            (forkId >= Fork.LONDON && result.out.isNotEmpty() && result.out[0] == 0xef.toByte()) ||
            (forkId >= Fork.HOMESTEAD && result.gas < cost)) return Outcome(false, 0)
        if (result.gas < cost) return result
        dest.code = result.out
        return result.copy(gas = result.gas - cost)
    }
    fun aggregateRefund(depth:Int): Long {
        var total = authorizationRefund
        for (i in 0 until depth) total += frames[i].refund
        return total.coerceAtLeast(0)
    }
    private fun address(s:LongArray, i:Int): Account {
        val a = s[i]; val b = s[i+1]; val c = s[i+2] and 0xffffffffL
        val index = ((a xor (a ushr 32) xor b xor c) * -7046029254386353131L ushr 56).toInt()
        val pos = index * 3
        val cached = addresses[index]
        if (cached != 0 && addressWords[pos] == a && addressWords[pos+1] == b && addressWords[pos+2] == c)
            return accounts[cached-1]
        val found = account(s.num(i).and(ADDRESS_MASK))
        addressWords[pos] = a; addressWords[pos+1] = b; addressWords[pos+2] = c
        addresses[index] = found.id+1
        return found
    }
    private fun writeEnvironment(stack: LongArray, at: Int, value: BigInteger) {
        if (value.bitLength() < 64) {
            stack.putNum(at,value)
            return
        }
        val index = (System.identityHashCode(value) ushr 2) and 63
        if (environmentKeys[index] !== value) {
            environmentKeys[index] = value
            environmentWords.putNum(index*4,value)
        }
        System.arraycopy(environmentWords,index*4,stack,at,4)
    }
    private fun access(vm:Vm,a:Account) = forkId<Fork.BERLIN || warm(a) || vm.charge(2500)
    override fun opcode(vm:Vm,op:Int,stack:LongArray,top:Int):Boolean {
        val a=accounts[vm.account]
        when (op) {
            0x30,0x32,0x33,0x34,0x3a, in 0x41..0x48,0x4a -> writeEnvironment(stack,top+4,when(op) {
                0x30 -> a.address; 0x32 -> tx.sender; 0x33 -> callers[vm.depth-1]
                0x34 -> values[vm.depth-1]; 0x3a -> price; 0x41 -> block.coinbase
                0x42 -> block.time; 0x43 -> block.number; 0x44 -> block.random; 0x45 -> block.limit
                0x46 -> block.chain; 0x47 -> a.balance; 0x48 -> block.baseFee; else -> block.blobFee
            })
            0x31,0x3b,0x3c,0x3f -> {
                val target=address(stack,top)
                if (!access(vm,target)) return false
                when(op) {
                    0x31 -> writeEnvironment(stack,top,target.balance)
                    0x3b -> stack.putNum(top,BigInteger.valueOf(target.code.size.toLong()))
                    0x3f -> stack.putNum(top,if (target.exists && !target.empty()) BigInteger(1,hashBytes(target.code)) else ZERO)
                    else -> {
                        val dest=vm.index(stack,top-4); val start=vm.index(stack,top-8); val n=vm.index(stack,top-12)
                        if (!vm.expand(dest,n) || !vm.charge(3*((n+31L)/32))) return false
                        if (n>0) {
                            val k=minOf(n,(target.code.size-start).coerceAtLeast(0))
                            if(k>0) System.arraycopy(target.code,start,vm.memory,dest,k)
                            vm.memory.fill(0,dest+k,dest+n)
                        }
                    }
                }
            }
            0x40 -> {
                val n=stack.num(top)
                stack.putNum(top, if(n<block.number && block.number-n<=BigInteger.valueOf(256))
                    BigInteger(1,hashBytes(n.toString().toByteArray(Charsets.US_ASCII))) else ZERO)
            }
            0x49 -> stack.putNum(top,tx.blobs.getOrNull(vm.index(stack,top)) ?: ZERO)
            in 0xa0..0xa4 -> {
                val off=vm.index(stack,top); val n=vm.index(stack,top-4)
                if (vm.isStatic || !vm.charge(8L*n) || !vm.expand(off,n)) return false
                logs.append(a.addressBytes,stack,top-8,op-0xa0,vm.memory,off,n)
            }
            0xf1,0xf2,0xf4,0xfa -> return callOp(vm,a,op,stack,top)
            0xf0,0xf5 -> return createOp(vm,a,op,stack,top)
            0xff -> {
                val target=address(stack,top)
                if (vm.isStatic || (forkId>=Fork.BERLIN && !warm(target) && !vm.charge(2600))) return false
                val newCost= forkId>=Fork.TANGERINE && (if(forkId<Fork.SPURIOUS) !target.exists else target.empty() && a.balance.signum()!=0)
                if (newCost && !vm.charge(25000)) return false
                if (!a.destroyed && forkId<Fork.LONDON) vm.refund+=24000
                val destroy=forkId<Fork.CANCUN || a.created
                val value=a.balance
                if (destroy || a!==target) { adjust(a,-value); if (a!==target && (value.signum()!=0 || target.exists || forkId<Fork.SPURIOUS)) adjust(target,value) }
                if(destroy) { save(a); a.destroyed=true }
            }
            else -> return false
        }
        return true
    }
    private fun callOp(vm:Vm,a:Account,op:Int,s:LongArray,top:Int):Boolean {
        val hasValue=op==0xf1 || op==0xf2
        val target=address(s,top-4)
        val value=if(hasValue) s.num(top-8) else if(op==0xf4) values[vm.depth-1] else ZERO
        val paid=hasValue && value.signum()!=0
        if (!access(vm,target) || (vm.isStatic && op==0xf1 && paid)) return false
        if (forkId>=Fork.PRAGUE && target.delegation()) {
            val delegate=account(BigInteger(1,target.code.copyOfRange(3,23)))
            if(!vm.charge(if(warm(delegate)) 100 else 2600)) return false
        }
        val pos=top-if(hasValue) 12 else 8
        val off=vm.index(s,pos); val n=vm.index(s,pos-4); val dst=vm.index(s,pos-8); val len=vm.index(s,pos-12)
        if (!vm.expand(off,n) || !vm.expand(dst,len)) return false
        if (paid && !vm.charge(9000)) return false
        if (op==0xf1 && (if(forkId<Fork.SPURIOUS) !target.exists else paid && target.empty()) && !vm.charge(25000)) return false
        val requested = s[top]
        val wideGas = requested < 0 || (s[top+1] or s[top+2] or s[top+3]) != 0L
        if (forkId < Fork.TANGERINE && (wideGas || requested > vm.gasLeft)) return false
        val cap = if (forkId >= Fork.TANGERINE) vm.gasLeft - vm.gasLeft/64 else vm.gasLeft
        val sent = if (wideGas) cap else minOf(requested, cap)
        vm.gasLeft-=sent
        val childGas=sent+if(paid) 2300 else 0
        val continuation = continuations[vm.depth - 1]
        continuation.resultIndex = pos - 12
        continuation.resultAddress = null
        continuation.copyTo = dst
        continuation.copyLimit = len
        val immediate = if (vm.depth >= 1025 || (hasValue && value > a.balance)) Outcome(false, childGas) else {
            val input = if (n == 0) NO_BYTES else vm.memory.copyOfRange(off, off + n)
            prepareMessage(vm.depth + 1, top + 4, if (op == 0xf2 || op == 0xf4) a else target, target,
                if (op == 0xf4) callers[vm.depth - 1] else a.address, value, childGas, input, op, vm.isStatic || op == 0xfa)
        }
        if (immediate == null) vm.suspended = true else deliver(vm, continuation, immediate.ok, immediate.gas, immediate.out, immediate.refund)
        return true
    }
    private fun createOp(vm:Vm,a:Account,op:Int,s:LongArray,top:Int):Boolean {
        val value=s.num(top); val off=vm.index(s,top-4); val n=vm.index(s,top-8)
        if(vm.isStatic || (forkId>=Fork.SHANGHAI && n>49152) || !vm.expand(off,n)) return false
        val unit=(if(op==0xf5) 6 else 0)+(if(forkId>=Fork.SHANGHAI) 2 else 0)
        if(!vm.charge(unit*((n+31L)/32))) return false
        val pos=if(op==0xf5) top-12 else top-8
        vm.returnData=NO_BYTES
        if(vm.depth>=1025 || a.balance<value || a.nonce>=NONCE_MAX) { s.putNum(pos,ZERO); return true }
        val init=if(n==0) NO_BYTES else vm.memory.copyOfRange(off,off+n)
        val dest=deployment(a,a.nonce,if(op==0xf5) s.wordBytes(pos) else null,init)
        save(a); a.nonce+=ONE
        val gas=if(forkId>=Fork.TANGERINE) vm.gasLeft-vm.gasLeft/64 else vm.gasLeft
        vm.gasLeft -= gas
        val continuation = continuations[vm.depth - 1]
        continuation.resultIndex = pos
        continuation.resultAddress = dest.address
        val immediate = prepareCreate(vm.depth + 1, top + 4, a, dest, value, gas, init)
        if (immediate == null) vm.suspended = true else deliver(vm, continuation, immediate.ok, immediate.gas, immediate.out, immediate.refund)
        return true
    }
}

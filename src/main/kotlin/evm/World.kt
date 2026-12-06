package evm

import java.math.BigInteger

internal val NO_BYTES = ByteArray(0)
internal val ADDRESS_MASK = ONE.shiftLeft(160) - ONE
internal val NONCE_MAX = ONE.shiftLeft(64) - ONE
internal data class Account(val id: Int, val address: BigInteger, var balance: BigInteger = ZERO,
    var nonce: BigInteger = ZERO, var code: ByteArray = NO_BYTES, var exists: Boolean = false,
    var warm: Boolean = false, var touched: Boolean = false, var destroyed: Boolean = false, var created: Boolean = false) {
    fun empty() = balance.signum() == 0 && nonce.signum() == 0 && code.isEmpty()
    fun delegation() = code.size == 23 && code[0] == 0xef.toByte() && code[1].toInt() == 1 && code[2].toInt() == 0
}
internal data class Block(val number: BigInteger, val time: BigInteger, val coinbase: BigInteger,
    val baseFee: BigInteger, val random: BigInteger, val limit: BigInteger, val chain: BigInteger,
    val blobFee: BigInteger = ONE, val maxBlobs: Int = 6)
internal data class Tx(val sender: BigInteger, val to: BigInteger?, val value: BigInteger, val data: ByteArray,
    val limit: BigInteger, val nonce: BigInteger, val price: BigInteger, val type: Int = 0,
    val priority: BigInteger = ZERO, val access: List<Pair<BigInteger,List<BigInteger>>> = emptyList(),
    val blobs: List<BigInteger> = emptyList(), val blobCap: BigInteger = ZERO, val auth: List<Authorization> = emptyList())
internal data class Authorization(val chain:BigInteger,val target:BigInteger,val nonce:BigInteger,val parity:BigInteger,val r:BigInteger,val s:BigInteger)
internal data class Outcome(val ok: Boolean, val gas: Long, val out: ByteArray = NO_BYTES, val reason: String? = null, val refund:Long=0)
internal data class Checkpoint(val accounts: Int, val slots: Int, val logs: Int)

internal class World(val forkId: Int, val block: Block, val policy: Int): VmHost() {
    val accounts = ArrayList<Account>()
    private val ids = HashMap<BigInteger, Int>()
    val store = SlotStore()
    private val journal = ArrayList<Account>()
    private val logs = ArrayList<ByteArray>()
    private val frames = ArrayList<Vm>()
    private val callers = ArrayList<BigInteger>()
    private val values = ArrayList<BigInteger>()
    lateinit var tx: Tx
    var price = ZERO
    var observer: VmTrace? = null
    var onPrecompile: ((Int) -> Unit)? = null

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
    fun save(a: Account) { journal.add(a.copy()) }
    fun touch(a: Account) {
        if (!a.touched) { save(a); a.touched = true; a.exists = true }
    }
    fun warm(a: Account): Boolean {
        if (a.warm) return true
        save(a); a.warm = true; return false
    }
    fun adjust(a:Account, amount: BigInteger) {
        touch(a)
        if (amount.signum() != 0) { save(a); a.balance += amount }
    }
    fun checkpoint() = Checkpoint(journal.size,store.mark(),logs.size)
    fun revert(cp:Checkpoint) {
        while (journal.size > cp.accounts) {
            val x = journal.removeAt(journal.lastIndex); val a = accounts[x.id]
            a.balance=x.balance; a.nonce=x.nonce; a.code=x.code; a.exists=x.exists; a.warm=x.warm
            a.touched=x.touched; a.destroyed=x.destroyed; a.created=x.created
        }
        while (logs.size > cp.logs) logs.removeAt(logs.lastIndex)
        store.revert(cp.slots)
    }
    fun finish() {
        for (a in accounts) if (a.destroyed || (a.touched && a.empty() && forkId >= Fork.SPURIOUS)) {
            save(a); a.exists = false
        }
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
    fun logsHash() = hashBytes(Rlp.list(logs))
    private fun frame(depth:Int, a:Account, caller:BigInteger, value:BigInteger, stat:Boolean, code:ByteArray, input:ByteArray, gas:Long): Outcome {
        if (code.isEmpty()) return Outcome(true,gas)
        while (frames.size < depth) { frames.add(Vm(this,store)); callers.add(ZERO); values.add(ZERO) }
        val vm = frames[depth-1]; vm.account = a.id; vm.depth=depth; vm.isStatic=stat
        callers[depth-1]=caller; values[depth-1]=value
        val trace=observer
        val ok=if (trace == null) vm.run(code,gas,input,forkId,policy) else vm.runTraced(code,gas,input,forkId,policy,trace)
        return Outcome(ok,vm.gasLeft,vm.output,vm.error,vm.refund)
    }
    fun message(depth:Int, a:Account, target:Account, caller:BigInteger, value:BigInteger,
                gas:Long, input:ByteArray, op:Int, stat:Boolean): Outcome {
        val cp = checkpoint()
        if (op == 0xf1) {
            if (forkId < Fork.SPURIOUS || a.exists || value.signum() != 0) touch(a)
            if (value.signum() != 0) { adjust(account(caller),-value); adjust(a,value) }
        } else if (op == 0xfa && a.exists) touch(a)
        val pre = if (target.address.bitLength() <= 9) Precompiles.run(target.address.toInt(),input,gas,forkId) else null
        val result = if (pre == null) {
            val resolved = if (forkId >= Fork.PRAGUE && target.delegation()) account(BigInteger(1,target.code.copyOfRange(3,23))) else target
            frame(depth,a,caller,value,stat,resolved.code,input,gas)
        } else {
            onPrecompile?.invoke(target.address.toInt())
            Outcome(pre.success,pre.gasLeft,pre.output)
        }
        if (!result.ok) revert(cp)
        return result
    }
    fun deployment(sender:Account, nonce:BigInteger, salt:ByteArray?, init:ByteArray): Account {
        val encoded = if (salt == null) Rlp.list(listOf(Rlp.bytes(sender.address.fixed(20)),Rlp.number(nonce)))
            else byteArrayOf(-1) + sender.address.fixed(20) + salt + hashBytes(init)
        return account(BigInteger(1,hashBytes(encoded).copyOfRange(12,32)))
    }
    fun create(depth:Int,sender:Account,dest:Account,value:BigInteger,gas:Long,init:ByteArray): Outcome {
        if (forkId >= Fork.BERLIN) warm(dest)
        if (dest.nonce.signum() != 0 || dest.code.isNotEmpty() || (0 until store.size).any { i ->
                store.account(i)==dest.id && (0..3).any { store.current(i,it)!=0L }
            }) return Outcome(false,0)
        val cp=checkpoint()
        touch(dest); save(dest); dest.created=true; dest.nonce=if (forkId>=Fork.SPURIOUS) ONE else ZERO
        adjust(sender,-value); adjust(dest,value)
        var r=frame(depth,dest,sender.address,value,false,init,NO_BYTES,gas)
        if (r.ok) {
            val cost = 200L*r.out.size
            if ((forkId>=Fork.SPURIOUS && r.out.size>24576) ||
                (forkId>=Fork.LONDON && r.out.firstOrNull()==0xef.toByte()) ||
                (forkId>=Fork.HOMESTEAD && r.gas<cost)) r=Outcome(false,0)
            else if (r.gas>=cost) { dest.code=r.out; r=r.copy(gas=r.gas-cost) }
        }
        if (!r.ok) revert(cp)
        return r
    }
    fun aggregateRefund(depth:Int): Long = if (frames.size>=depth) frames[depth-1].refund else 0L
    private fun address(s:LongArray,i:Int) = account(s.num(i).and(ADDRESS_MASK))
    private fun access(vm:Vm,a:Account) = forkId<Fork.BERLIN || warm(a) || vm.charge(2500)
    override fun opcode(vm:Vm,op:Int,stack:LongArray,top:Int):Boolean {
        val a=accounts[vm.account]
        when (op) {
            0x30,0x32,0x33,0x34,0x3a, in 0x41..0x48,0x4a -> stack.putNum(top+4,when(op) {
                0x30 -> a.address; 0x32 -> tx.sender; 0x33 -> callers[vm.depth-1]
                0x34 -> values[vm.depth-1]; 0x3a -> price; 0x41 -> block.coinbase
                0x42 -> block.time; 0x43 -> block.number; 0x44 -> block.random; 0x45 -> block.limit
                0x46 -> block.chain; 0x47 -> a.balance; 0x48 -> block.baseFee; else -> block.blobFee
            })
            0x31,0x3b,0x3c,0x3f -> {
                val target=address(stack,top)
                if (!access(vm,target)) return false
                when(op) {
                    0x31 -> stack.putNum(top,target.balance)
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
                val topics = (0 until op-0xa0).map { Rlp.bytes(stack.wordBytes(top-8-it*4)) }
                val data=if(n==0) NO_BYTES else vm.memory.copyOfRange(off,off+n)
                logs.add(Rlp.list(listOf(Rlp.bytes(a.address.fixed(20)),Rlp.list(topics),Rlp.bytes(data))))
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
        val requested=s.num(top)
        if(forkId<Fork.TANGERINE && requested>BigInteger.valueOf(vm.gasLeft)) return false
        val cap=if(forkId>=Fork.TANGERINE) vm.gasLeft-vm.gasLeft/64 else vm.gasLeft
        val sent=requested.min(BigInteger.valueOf(cap)).toLong()
        vm.gasLeft-=sent
        val childGas=sent+if(paid) 2300 else 0
        val r=if (vm.depth>=1024 || (hasValue && value>a.balance)) Outcome(false,childGas) else {
            val input=if(n==0) NO_BYTES else vm.memory.copyOfRange(off,off+n)
            message(vm.depth+1,if(op==0xf2 || op==0xf4) a else target,target,
                if(op==0xf4) callers[vm.depth-1] else a.address,value,childGas,input,op,vm.isStatic || op==0xfa)
        }
        vm.gasLeft+=r.gas
        vm.refund+=if(r.ok) r.refund else 0
        vm.returnData=r.out
        val copied=minOf(len,r.out.size)
        if(copied>0) System.arraycopy(r.out,0,vm.memory,dst,copied)
        s.putNum(pos-12,if(r.ok) ONE else ZERO)
        return true
    }
    private fun createOp(vm:Vm,a:Account,op:Int,s:LongArray,top:Int):Boolean {
        val value=s.num(top); val off=vm.index(s,top-4); val n=vm.index(s,top-8)
        if(vm.isStatic || (forkId>=Fork.SHANGHAI && n>49152) || !vm.expand(off,n)) return false
        val unit=(if(op==0xf5) 6 else 0)+(if(forkId>=Fork.SHANGHAI) 2 else 0)
        if(!vm.charge(unit*((n+31L)/32))) return false
        val pos=if(op==0xf5) top-12 else top-8
        vm.returnData=NO_BYTES
        if(vm.depth>=1024 || a.balance<value || a.nonce>=NONCE_MAX) { s.putNum(pos,ZERO); return true }
        val init=if(n==0) NO_BYTES else vm.memory.copyOfRange(off,off+n)
        val dest=deployment(a,a.nonce,if(op==0xf5) s.wordBytes(pos) else null,init)
        save(a); a.nonce+=ONE
        val gas=if(forkId>=Fork.TANGERINE) vm.gasLeft-vm.gasLeft/64 else vm.gasLeft
        val r=create(vm.depth+1,a,dest,value,gas,init)
        vm.gasLeft-=gas-r.gas
        if(r.ok) vm.refund+=r.refund else vm.returnData=r.out
        s.putNum(pos,if(r.ok) dest.address else ZERO)
        return true
    }
}

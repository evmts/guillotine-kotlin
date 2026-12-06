package evm

import java.io.Writer

internal object OpNames {
    val names=Array(256) { "INVALID" }.apply {
        fun at(start:Int,labels:String) { for((i,s) in labels.split(' ').withIndex()) this[start+i]=s }
        at(0,"STOP ADD MUL SUB DIV SDIV MOD SMOD ADDMOD MULMOD EXP SIGNEXTEND")
        at(16,"LT GT SLT SGT EQ ISZERO AND OR XOR NOT BYTE SHL SHR SAR CLZ")
        at(32,"KECCAK256")
        at(48,"ADDRESS BALANCE ORIGIN CALLER CALLVALUE CALLDATALOAD CALLDATASIZE CALLDATACOPY CODESIZE CODECOPY GASPRICE EXTCODESIZE EXTCODECOPY RETURNDATASIZE RETURNDATACOPY EXTCODEHASH")
        at(64,"BLOCKHASH COINBASE TIMESTAMP NUMBER PREVRANDAO GASLIMIT CHAINID SELFBALANCE BASEFEE BLOBHASH BLOBBASEFEE")
        at(80,"POP MLOAD MSTORE MSTORE8 SLOAD SSTORE JUMP JUMPI PC MSIZE GAS JUMPDEST TLOAD TSTORE MCOPY")
        for(i in 0..32) this[95+i]="PUSH$i"
        for(i in 1..16) { this[127+i]="DUP$i"; this[143+i]="SWAP$i" }
        for(i in 0..4) this[160+i]="LOG$i"
        at(240,"CREATE CALL CALLCODE RETURN DELEGATECALL CREATE2")
        this[250]="STATICCALL"; this[253]="REVERT"; this[255]="SELFDESTRUCT"
    }
}
internal class StepWriter(private val out:Writer):VmTrace() {
    var steps=0L
    override fun step(vm:Vm,pc:Int,op:Int,cost:Int,stack:LongArray,words:Int,tier:Int) {
        val line=linkedMapOf("step" to steps++,"pc" to pc,"op" to op,"opName" to if (op==0x44 && vm.fork<Fork.PARIS) "DIFFICULTY" else OpNames.names[op],"gas" to vm.gasLeft,"gasCost" to cost,
            "depth" to vm.depth,"stack" to (0 until words).map { "0x"+stack.num(vm.stackBase+it*4).toString(16) },"memSize" to vm.memSize,"refund" to (vm.host as World).aggregateRefund(vm.depth),"tier" to tier)
        out.write(json(line)); out.write("\n")
    }
}
internal class Profile:VmTrace() {
    val ops=LongArray(256); val tiers=LongArray(2); val pre=LongArray(257)
    private val trigrams=HashMap<Int,Long>(); private val fusions=HashMap<Int,Long>()
    private val previous=IntArray(1026)
    private val last=IntArray(1026)
    override fun enter(vm:Vm) { previous[vm.depth]=-1; last[vm.depth]=-1 }
    private var dispatches=0L; private var compiled=0L; private var nanos=0L; private var promoted=0L; private var proofs=0L
    override fun step(vm:Vm,pc:Int,op:Int,cost:Int,stack:LongArray,words:Int,tier:Int) {
        ops[op]++; tiers[tier]++
        val d=vm.depth
        if(previous[d]>=0) { val key=(previous[d] shl 16) or (last[d] shl 8) or op; trigrams[key]=(trigrams[key] ?: 0L)+1 }
        previous[d]=last[d]; last[d]=op
    }
    override fun dispatch(vm:Vm,pc:Int,op:Int,tier:Int) { dispatches++; if(op>=256) fusions[op]=(fusions[op] ?: 0L)+1 }
    override fun compile(vm:Vm,nanos:Long) { this.nanos+=nanos; compiled++ }
    override fun promote(vm:Vm) { promoted++ }
    override fun proof(vm:Vm) { proofs++ }
    fun fields():Map<String,Any?> {
        fun top(entries:Map<Int,Long>, name:(Int)->String)=entries.entries.sortedWith(compareByDescending<Map.Entry<Int,Long>> { it.value }.thenBy { it.key })
            .take(32).map { listOf(name(it.key),it.value) }
        return mapOf("total_evm_ops" to ops.sum(),"total_dispatches" to dispatches,"tier0_ops" to tiers[0],"tier1_ops" to tiers[1],
            "tier_promotions" to promoted,"blocks_compiled" to compiled,"compile_ns" to nanos,"jumpdest_proofs" to proofs,
            "sload_count" to ops[84],"sstore_count" to ops[85],"tload_count" to ops[92],"tstore_count" to ops[93],
            "keccak_count" to ops[32],"call_count" to ops[241]+ops[242]+ops[244]+ops[250],"create_count" to ops[240]+ops[245],
            "log_count" to (160..164).sumOf { ops[it] },"precompile_calls" to pre.indices.filter { pre[it]>0 }.associate { "0x"+it.toString(16).padStart(2,'0') to pre[it] },
            "top_opcodes" to top(ops.indices.filter { ops[it]>0 }.associateWith { ops[it] }) { OpNames.names[it] },
            "top_fusions" to top(fusions) { Vm.fusionName(it) ?: error("unknown fusion $it") },
            "top_trigrams" to top(trigrams) { "${OpNames.names[it ushr 16]},${OpNames.names[(it ushr 8) and 255]},${OpNames.names[it and 255]}" })
    }
}

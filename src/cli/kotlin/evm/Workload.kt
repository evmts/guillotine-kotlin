package evm

internal class Workload(val doc:Map<String,Any?>) {
    val name=doc["name"] as String
    val fork=doc["hardfork"] as String
    private val block=doc["block"].obj().let { Block(it.q("number"),it.q("timestamp"),it.q("coinbase"),
        it.q("basefee"),it.q("prevrandao"),it.q("gas_limit"),it.q("chain_id")) }
    fun world(policy:Int, profile:Profile? = null, fusionEnabled:Boolean = true):World {
        val w=if (profile==null) World(forkId(fork),block,policy,fusionEnabled) else object: World(forkId(fork),block,policy,fusionEnabled,true) {
            override fun precompile(id:Int,input:ByteArray,gas:Long):PrecompileResult? {
                val result=super.precompile(id,input,gas)
                if(result!=null) profile.pre[id]++
                return result
            }
        }
        for(entry in doc["accounts"].items()) {
            val d=entry.obj(); val a=w.account(d.q("address")); a.balance=d.q("balance")
            a.nonce=d.q("nonce"); a.code=raw(d["code"]); a.exists=true
            for(pair in d["storage"].items()) {
                val p=pair.items(); w.seedStorage(a,quantity(p[0]),quantity(p[1]))
            }
        }
        return w
    }
    val tx=doc["tx"].obj().let {
        val access=accessList(it["access_list"],"storage_keys")
        val caller=it.q("caller")
        val acc=doc["accounts"].items().firstOrNull { a->a.obj().q("address")==caller }
        Tx(caller,toAddress(it["to"]),it.q("value"),raw(it["input"]),it.q("gas_limit"),
            if(acc==null) ZERO else acc.obj().q("nonce"),it.q("gas_price"),if(access.isEmpty()) 0 else 1,access=access)
    }
}

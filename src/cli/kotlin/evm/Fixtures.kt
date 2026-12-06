package evm

import java.math.BigInteger

internal fun forkId(name:String): Int = when(name.uppercase().replace("_","")) {
    "FRONTIER"->Fork.FRONTIER; "HOMESTEAD"->Fork.HOMESTEAD
    "TANGERINE","TANGERINEWHISTLE","EIP150"->Fork.TANGERINE
    "SPURIOUS","SPURIOUSDRAGON","EIP158"->Fork.SPURIOUS
    "BYZANTIUM"->Fork.BYZANTIUM; "CONSTANTINOPLE"->Fork.CONSTANTINOPLE
    "PETERSBURG","CONSTANTINOPLEFIX"->Fork.PETERSBURG; "ISTANBUL"->Fork.ISTANBUL
    "BERLIN"->Fork.BERLIN; "LONDON"->Fork.LONDON; "MERGE","PARIS"->Fork.PARIS
    "SHANGHAI"->Fork.SHANGHAI; "CANCUN"->Fork.CANCUN; "PRAGUE"->Fork.PRAGUE; "OSAKA"->Fork.OSAKA
    else->error("unknown fork $name")
}
internal fun Map<String,Any?>.q(k:String)=quantity(this[k])
internal fun raw(v:Any?)=unhex(v as? String ?: "")
internal fun toAddress(v:Any?)=if(v==null || v=="" || v=="0x") null else quantity(v)
internal fun accessList(x:Any?,key:String)=x.items().map {
    val entry=it.obj()
    entry.q("address") to entry[key].items().map(::quantity)
}
private fun fakeExponential(n:BigInteger,d:BigInteger):BigInteger {
    var accum=d; var sum=ZERO; var i=ONE
    while(accum.signum()>0) { sum+=accum; accum=accum*n/(d*i); i+=ONE
        if(sum.bitLength()>d.bitLength()+257) return ONE.shiftLeft(256)-ONE
    }
    return sum/d
}
internal fun eestCase(test:Map<String,Any?>,fork:String,case:Map<String,Any?>,tier:Int):String? {
    val f=forkId(fork)
    val e=test.getValue("env").obj()
    val config=test["config"] as? Map<*,*>
    val schedule=(config?.get("blobSchedule") as? Map<*,*>)?.get(fork) as? Map<*,*>
    val fraction=quantity(schedule?.get("baseFeeUpdateFraction") ?: if(f>=Fork.PRAGUE) 5007716 else 3338477)
    val block=Block(e.q("currentNumber"),e.q("currentTimestamp"),e.q("currentCoinbase"),if(f>=Fork.LONDON) e.q("currentBaseFee") else ZERO,
        e.q(if(f>=Fork.PARIS) "currentRandom" else "currentDifficulty"),e.q("currentGasLimit"),quantity(config?.get("chainid") ?: 1),
        if(f>=Fork.CANCUN) fakeExponential(e.q("currentExcessBlobGas"),fraction) else ONE,
        quantity(schedule?.get("max") ?: if(f>=Fork.PRAGUE) 9 else 6).toInt())
    val w=World(f,block,tier)
    for((addr,info) in test.getValue("pre").obj()) {
        val a=w.account(quantity(addr)); val d=info.obj()
        a.balance=d.q("balance"); a.nonce=d.q("nonce"); a.exists=true; a.code=raw(d["code"])
        for((key,v) in d.getValue("storage").obj()) w.seedStorage(a,quantity(key),quantity(v))
    }
    val d=test.getValue("transaction").obj()
    val indexes=case.getValue("indexes").obj()
    val di=indexes.q("data").toInt()
    val decoded=validateTxBytes(raw(case["txbytes"]),f,block.chain)
    val result=if(decoded.exception!=null) Outcome(false,0,reason=decoded.exception) else {
        val access=d["accessLists"].items().getOrNull(di)
        val kind=when { d.containsKey("authorizationList")->4; d.containsKey("blobVersionedHashes")->3
            d.containsKey("maxFeePerGas")->2; access!=null->1; else->0 }
        val tx=Tx(decoded.sender ?: d.q("sender"),toAddress(d["to"]),quantity(d.getValue("value").items()[indexes.q("value").toInt()]),
            raw(d.getValue("data").items()[di]),quantity(d.getValue("gasLimit").items()[indexes.q("gas").toInt()]),
            d.q("nonce"),d.q(if(kind>=2) "maxFeePerGas" else "gasPrice"),if(decoded.type in 0..4) decoded.type else kind,
            d.q("maxPriorityFeePerGas"),accessList(access,"storageKeys"),d["blobVersionedHashes"].items().map(::quantity),
            d.q("maxFeePerBlobGas"),d["authorizationList"].items().map { auth ->
                val a=auth.obj()
                Authorization(a.q("chainId"),a.q("address"),a.q("nonce"),quantity(a["yParity"] ?: a["v"]),a.q("r"),a.q("s"))
            })
        w.transact(tx)
    }
    val expected=(case["expectException"] as? String).orEmpty().split('|').map { it.removePrefix("TransactionException.") }
    val root=w.stateRoot().hex(); val logs=w.logsHash().hex()
    val receipt = case["receipt"] as? Map<*, *>
    val gasMatches = receipt == null || BigInteger.valueOf(result.gas) == quantity(receipt["cumulativeGasUsed"])
    val statusMatches = when (val expectedStatus = receipt?.get("status")) {
        null -> true
        is Boolean -> result.ok == expectedStatus
        else -> result.ok == (quantity(expectedStatus) == ONE)
    }
    if (!gasMatches || !statusMatches) {
        return "receipt gas=${result.gas} expected=${receipt?.get("cumulativeGasUsed")} " +
            "success=${result.ok} expected=${receipt?.get("status")} ${stateDiff(w, case["state"])}"
    }
    return if(result.reason.orEmpty() in expected && root==case["hash"] && logs==case["logs"]) null
        else "exception=${result.reason} expected=$expected root=$root expected=${case["hash"]} logs=$logs expected=${case["logs"]} ${stateDiff(w, case["state"])}"
}

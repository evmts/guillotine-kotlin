package evm

import java.math.BigInteger

internal fun World.transact(t:Tx):Outcome {
    tx=t
    fun invalid(error:String)=Outcome(false,0,NO_BYTES,error)
    val f=forkId
    val creation=t.to==null
    if(t.type in 1..4 && f<intArrayOf(0,Fork.BERLIN,Fork.LONDON,Fork.CANCUN,Fork.PRAGUE)[t.type])
        return invalid("TYPE_${t.type}_TX_PRE_FORK")
    val zeros=t.data.count { it.toInt()==0 }.toLong()
    val rest=t.data.size-zeros
    var ig=21000L+zeros*4+rest*(if(f>=Fork.ISTANBUL) 16 else 68)
    if(creation && f>=Fork.HOMESTEAD) ig+=32000
    if(creation && f>=Fork.SHANGHAI) ig+=2*((t.data.size+31L)/32)
    for(e in t.access) ig+=2400+1900L*e.second.size
    ig+=25000L*t.auth.size
    val floor=if(f>=Fork.PRAGUE) 21000+10*(zeros+4*rest) else 0
    if(t.limit<BigInteger.valueOf(ig)) return invalid("INTRINSIC_GAS_TOO_LOW")
    if(t.limit<BigInteger.valueOf(floor)) return invalid("INTRINSIC_GAS_BELOW_FLOOR_GAS_COST")
    if(f>=Fork.OSAKA && t.limit>BigInteger.valueOf(16777216)) return invalid("GAS_LIMIT_EXCEEDS_MAXIMUM")
    if(t.limit>block.limit) return invalid("GAS_ALLOWANCE_EXCEEDED")
    if(creation && f>=Fork.SHANGHAI && t.data.size>49152) return invalid("INITCODE_SIZE_EXCEEDED")
    if(f>=Fork.LONDON && t.price<block.baseFee) return invalid("INSUFFICIENT_MAX_FEE_PER_GAS")
    if(t.type>=2 && t.priority>t.price) return invalid("PRIORITY_GREATER_THAN_MAX_FEE_PER_GAS")
    price=if(t.type>=2) (block.baseFee+t.priority).min(t.price) else t.price
    val blobGas=BigInteger.valueOf(131072L*t.blobs.size)
    if(t.type==3) {
        if(creation) return invalid("TYPE_3_TX_CONTRACT_CREATION")
        if(t.blobs.isEmpty()) return invalid("TYPE_3_TX_ZERO_BLOBS")
        if(t.blobs.size>block.maxBlobs) return invalid("TYPE_3_TX_MAX_BLOB_GAS_ALLOWANCE_EXCEEDED")
        if(f>=Fork.OSAKA && t.blobs.size>6) return invalid("TYPE_3_TX_BLOB_COUNT_EXCEEDED")
        if(t.blobs.any { it.shiftRight(248)!=ONE }) return invalid("TYPE_3_TX_INVALID_BLOB_VERSIONED_HASH")
        if(t.blobCap<block.blobFee) return invalid("INSUFFICIENT_MAX_FEE_PER_BLOB_GAS")
    }
    if(t.type==4) {
        if(creation) return invalid("TYPE_4_TX_CONTRACT_CREATION")
        if(t.auth.isEmpty()) return invalid("TYPE_4_EMPTY_AUTHORIZATION_LIST")
    }
    val sender=account(t.sender)
    if(t.nonce>=NONCE_MAX) return invalid("NONCE_IS_MAX")
    if(t.nonce!=sender.nonce) return invalid(if(t.nonce<sender.nonce) "NONCE_MISMATCH_TOO_LOW" else "NONCE_MISMATCH_TOO_HIGH")
    if(sender.code.isNotEmpty() && !sender.delegation()) return invalid("SENDER_NOT_EOA")
    val cost=t.limit*t.price
    if(cost.bitLength()>256) return invalid("GASLIMIT_PRICE_PRODUCT_OVERFLOW")
    if(cost+t.value+blobGas*t.blobCap>sender.balance) return invalid("INSUFFICIENT_ACCOUNT_FUNDS")
    // Long.MAX_VALUE suffices for the execution budget after block and transaction cap checks on usual chains.
    require(t.limit.bitLength()<=63) { "execution gas exceeds signed host range" }
    val gas=t.limit.toLong()
    adjust(sender,-(price*t.limit+blobGas*block.blobFee))
    save(sender); sender.nonce+=ONE
    if(f>=Fork.BERLIN) {
        warm(sender)
        val maxPre=if(f>=Fork.PRAGUE) 17 else if(f>=Fork.CANCUN) 10 else 9
        for(i in 1..maxPre) warm(account(BigInteger.valueOf(i.toLong())))
        if(f>=Fork.OSAKA) warm(account(BigInteger.valueOf(256)))
        if(f>=Fork.SHANGHAI) warm(account(block.coinbase))
        for((addr,keys) in t.access) { val a=account(addr); warm(a); for(k in keys) accessSlot(a,k) }
    }
    var refund=0L
    for(auth in t.auth) {
        if(auth.chain!=ZERO && auth.chain!=block.chain || auth.nonce>=NONCE_MAX || auth.parity>ONE ||
            auth.s.signum()==0 || auth.s>SECP_HALF || auth.r.signum()==0 || auth.r.bitLength()>256) continue
        val hash=hashBytes(byteArrayOf(5)+Rlp.list(listOf(Rlp.number(auth.chain),Rlp.bytes(auth.target.fixed(20)),Rlp.number(auth.nonce))))
        val msg=hash+(BigInteger.valueOf(27)+auth.parity).fixed(32)+auth.r.fixed(32)+auth.s.fixed(32)
        val out=Precompiles.run(1,msg,3000,f)!!.output
        if(out.size!=32) continue
        val a=account(BigInteger(1,out)); warm(a)
        if(a.code.isNotEmpty() && !a.delegation() || a.nonce!=auth.nonce) continue
        if(a.exists) refund+=12500
        touch(a); save(a); a.nonce+=ONE
        a.code=if(auth.target.signum()==0) NO_BYTES else byteArrayOf(0xef.toByte(),1,0)+auth.target.fixed(20)
    }
    authorizationRefund=refund
    val r=if(t.to==null) create(1,sender,deployment(sender,t.nonce,null,t.data),t.value,gas-ig,t.data)
    else {
        val a=account(t.to)
        if(f>=Fork.BERLIN) warm(a)
        if(f>=Fork.PRAGUE && a.delegation()) warm(account(BigInteger(1,a.code.copyOfRange(3,23))))
        message(1,a,a,t.sender,t.value,gas-ig,t.data,0xf1,false)
    }
    if(r.ok) refund+=r.refund
    var used=gas-r.gas
    used=maxOf(floor,used-minOf(refund.coerceAtLeast(0),used/(if(f>=Fork.LONDON) 5 else 2)))
    adjust(sender,price*BigInteger.valueOf(gas-used))
    adjust(account(block.coinbase),(price-if(f>=Fork.LONDON) block.baseFee else ZERO)*BigInteger.valueOf(used))
    finish()
    return Outcome(r.ok,used,r.out)
}
private val SECP_HALF=BigInteger("7fffffffffffffffffffffffffffffff5d576e7357a4501ddfe92f46681b20a0",16)

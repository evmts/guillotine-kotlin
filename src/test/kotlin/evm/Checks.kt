package evm

import java.math.BigInteger

fun main() {
    MathChecks.run()
    VmChecks.run()
    CopyChecks.run()
    TransactionChecks.run()
    BoundaryChecks.run()
    stateChecks()
    precompileVectorChecks()
    CryptoChecks.run()
    check(Trie.root(emptyList()).hex()=="0x56e81f171bcc55a6ff8345e692c0f86e5b48e01b996cadc001622fb5e363b421")
    check(hashBytes(Rlp.list(emptyList())).hex()=="0x1dcc4de8dec75d7aab85b567b6ccd41ad312451b948a7413f0a142fd40d49347")
    val w=World(Fork.OSAKA,Block(ONE,ZERO,ZERO,ZERO,ZERO,BigInteger.valueOf(30000000),ONE),-1)
    val payer=w.account(BigInteger.valueOf(1000)); payer.exists=true; payer.balance=BigInteger.TEN
    val dest=w.account(BigInteger.valueOf(2000)); dest.exists=true; dest.code=unhex("600160005560005460005260206000f3")
    val root=w.stateRoot(); val cp=w.checkpoint()
    val r=w.transact(Tx(payer.address,dest.address,ZERO,NO_BYTES,BigInteger.valueOf(100000),ZERO,ZERO))
    check(r.ok && r.gas==43224L && BigInteger(1,r.out)==ONE) { r }
    w.revert(cp); check(root.contentEquals(w.stateRoot()))
    // Each transaction must see a fresh original value, transient storage and access list.
    val chain=Evm(Fork.OSAKA,w.block)
    chain.genesisAccount(payer.address,ZERO,BigInteger.TEN,NO_BYTES)
    chain.genesisAccount(dest.address,ONE,ZERO,unhex("5f5c5f5260015f5d60015f5560205ff3"))
    val tx=Tx(payer.address,dest.address,ZERO,NO_BYTES,BigInteger.valueOf(100000),ZERO,ZERO)
    // Invalid arguments must not consume the genesis phase.
    val guarded=Evm(Fork.OSAKA,w.block)
    val malformed=tx.copy(value=ONE.negate())
    check(runCatching { guarded.transact(malformed) }.exceptionOrNull() is IllegalArgumentException)
    guarded.genesisAccount(payer.address,ZERO,BigInteger.TEN,NO_BYTES)
    check(guarded.transact(tx).ok)
    check(runCatching { guarded.genesisSlot(payer.address,ZERO,ONE) }.exceptionOrNull() is IllegalStateException)
    val first=chain.transact(tx)
    val second=chain.transact(tx.copy(nonce=ONE))
    check(first.ok && second.ok && first.gas-second.gas==19900L)
    check(first.out.contentEquals(ByteArray(32)) && second.out.contentEquals(first.out))
    val committed=chain.stateRoot()
    check(chain.transact(tx).reason=="NONCE_MISMATCH_TOO_LOW")
    check(committed.contentEquals(chain.stateRoot()))
    println("Arithmetic, Keccak, VM, trie and transaction checks passed")
}

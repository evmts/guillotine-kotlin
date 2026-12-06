package evm

import java.math.BigInteger

/** Thread-confined chain state. Addresses are unsigned 160-bit integers, slot keys and values are unsigned 256-bit integers. */
class Evm(fork: Int, block: Block, tier: Int = -1) {
    private val world = World(fork, block, tier)
    private var started = false

    init {
        require(fork in Fork.FRONTIER..Fork.OSAKA && tier in -1..1)
    }

    fun genesisAccount(address: BigInteger, nonce: BigInteger, balance: BigInteger, code: ByteArray) {
        check(!started)
        require(address in ZERO..ADDRESS_MASK && nonce in ZERO..NONCE_MAX && balance.signum() >= 0 && balance.bitLength() <= 256)
        val a = world.account(address)
        require(!a.exists)
        a.exists = true; a.nonce = nonce; a.balance = balance; a.code = code.copyOf()
    }

    fun genesisSlot(address: BigInteger, key: BigInteger, value: BigInteger) {
        check(!started)
        require(address in ZERO..ADDRESS_MASK && key.signum() >= 0 && key.bitLength() <= 256 && value.signum() >= 0 && value.bitLength() <= 256)
        val a = world.account(address)
        require(a.exists)
        world.seedStorage(a, key, value)
    }

    /** Execute a decoded transaction. An invalid transaction returns its rejection reason and preserves the state root. */
    fun transact(tx: Tx): Outcome {
        if (started) world.nextTransaction()
        started = true
        require(tx.sender in ZERO..ADDRESS_MASK && (tx.to == null || tx.to in ZERO..ADDRESS_MASK))
        require(tx.type in 0..4 && tx.value.signum() >= 0 && tx.value.bitLength() <= 256)
        require(tx.limit.signum() >= 0 && tx.nonce.signum() >= 0 && tx.price.signum() >= 0 && tx.priority.signum() >= 0)
        return world.transact(tx)
    }

    fun stateRoot(): ByteArray = world.stateRoot()
    fun logsHash(): ByteArray = world.logsHash()
}

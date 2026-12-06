package evm

import java.math.BigInteger

/** Account snapshots share immutable balances, nonces and bytecode with the live account. */
internal class AccountJournal {
    private var ids = IntArray(64)
    private var flags = IntArray(64)
    private var balances = arrayOfNulls<BigInteger>(64)
    private var nonces = arrayOfNulls<BigInteger>(64)
    private var codes = arrayOfNulls<ByteArray>(64)
    var size = 0
        private set

    fun save(a: Account) {
        if (size == ids.size) {
            ids = ids.copyOf(size * 2)
            flags = flags.copyOf(size * 2)
            balances = balances.copyOf(size * 2)
            nonces = nonces.copyOf(size * 2)
            codes = codes.copyOf(size * 2)
        }
        ids[size] = a.id
        flags[size] = (if (a.exists) 1 else 0) or (if (a.warm) 2 else 0) or
            (if (a.touched) 4 else 0) or (if (a.destroyed) 8 else 0) or (if (a.created) 16 else 0)
        balances[size] = a.balance
        nonces[size] = a.nonce
        codes[size] = a.code
        size++
    }
    fun revert(mark: Int, accounts: List<Account>) {
        while (size > mark) {
            val i = --size
            val a = accounts[ids[i]]
            val f = flags[i]
            a.exists = f and 1 != 0
            a.warm = f and 2 != 0
            a.touched = f and 4 != 0
            a.destroyed = f and 8 != 0
            a.created = f and 16 != 0
            a.balance = balances[i]!!
            a.nonce = nonces[i]!!
            a.code = codes[i]!!
            balances[i] = null; nonces[i] = null; codes[i] = null
        }
    }
    fun clear() {
        balances.fill(null, 0, size)
        nonces.fill(null, 0, size)
        codes.fill(null, 0, size)
        size = 0
    }
}

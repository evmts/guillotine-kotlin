package evm

/** A transaction's slot index is stable across table growth and nested frame reverts. */
class SlotStore {
    private var buckets = IntArray(128)
    private val memo = IntArray(64)
    private var accounts = IntArray(64)
    private var keys = LongArray(64 * 4)
    private var values = LongArray(64 * 4)
    private var originals = LongArray(64 * 4)
    private var temporaries = LongArray(64 * 4)
    private var warmth = BooleanArray(64)
    private val undo = UndoLog()
    var size: Int = 0
        private set

    private fun hash(account: Int, a: Long, b: Long, c: Long, d: Long): Long {
        val h = (account.toLong() xor a xor java.lang.Long.rotateLeft(b, 17) xor
            java.lang.Long.rotateLeft(c, 31) xor java.lang.Long.rotateLeft(d, 47)) * -7046029254386353131L
        return h xor (h ushr 32)
    }

    private fun matches(index: Int, account: Int, a: Long, b: Long, c: Long, d: Long): Boolean {
        val p = index * 4
        return accounts[index] == account && keys[p] == a && keys[p + 1] == b &&
            keys[p + 2] == c && keys[p + 3] == d
    }

    fun slot(account: Int, k0: Long, k1: Long, k2: Long, k3: Long): Int {
        val hash = hash(account, k0, k1, k2, k3)
        val line = (hash ushr 58).toInt()
        val cached = memo[line] - 1
        if (cached >= 0 && matches(cached, account, k0, k1, k2, k3)) return cached
        var bucket = hash.toInt() and (buckets.size - 1)
        while (buckets[bucket] != 0) {
            val index = buckets[bucket] - 1
            if (matches(index, account, k0, k1, k2, k3)) {
                memo[line] = index + 1
                return index
            }
            bucket = (bucket + 1) and (buckets.size - 1)
        }
        if (size == accounts.size) {
            grow()
            bucket = hash.toInt() and (buckets.size - 1)
            while (buckets[bucket] != 0) bucket = (bucket + 1) and (buckets.size - 1)
        }
        val index = size++
        accounts[index] = account
        val p = index * 4
        keys[p] = k0
        keys[p + 1] = k1
        keys[p + 2] = k2
        keys[p + 3] = k3
        buckets[bucket] = index + 1
        memo[line] = index + 1
        return index
    }

    private fun grow() {
        accounts = accounts.copyOf(size * 2)
        keys = keys.copyOf(size * 8)
        values = values.copyOf(size * 8)
        originals = originals.copyOf(size * 8)
        temporaries = temporaries.copyOf(size * 8)
        warmth = warmth.copyOf(size * 2)
        buckets = IntArray(size * 4)
        val mask = buckets.size - 1
        for (i in 0 until size) {
            val p = i * 4
            var b = hash(accounts[i], keys[p], keys[p + 1], keys[p + 2], keys[p + 3]).toInt() and mask
            while (buckets[b] != 0) b = (b + 1) and mask
            buckets[b] = i + 1
        }
    }

    fun account(slot: Int): Int = accounts[slot]
    fun key(slot: Int, limb: Int): Long = keys[slot * 4 + limb]
    fun current(slot: Int, limb: Int): Long = values[slot * 4 + limb]
    fun original(slot: Int, limb: Int): Long = originals[slot * 4 + limb]
    fun transient(slot: Int, limb: Int): Long = temporaries[slot * 4 + limb]

    fun seed(slot: Int, v0: Long, v1: Long, v2: Long, v3: Long) {
        val p = slot * 4
        values[p] = v0
        values[p + 1] = v1
        values[p + 2] = v2
        values[p + 3] = v3
        System.arraycopy(values, p, originals, p, 4)
    }

    fun warm(slot: Int): Boolean {
        if (warmth[slot]) return true
        undo.save(slot, UndoLog.WARM, values)
        warmth[slot] = true
        return false
    }

    fun write(slot: Int, v0: Long, v1: Long, v2: Long, v3: Long) =
        change(values, UndoLog.STORAGE, slot, v0, v1, v2, v3)

    fun writeTransient(slot: Int, v0: Long, v1: Long, v2: Long, v3: Long) =
        change(temporaries, UndoLog.TRANSIENT, slot, v0, v1, v2, v3)

    private fun change(target: LongArray, kind: Int, slot: Int, a: Long, b: Long, c: Long, d: Long) {
        val p = slot * 4
        if (target[p] == a && target[p + 1] == b && target[p + 2] == c && target[p + 3] == d) return
        undo.save(slot, kind, target)
        target[p] = a
        target[p + 1] = b
        target[p + 2] = c
        target[p + 3] = d
    }

    fun mark(): Int = undo.size
    fun revert(mark: Int) = undo.revert(mark, values, temporaries, warmth)

    /** Accept persistent writes and start a new transaction over this state. */
    fun endTransaction() {
        System.arraycopy(values, 0, originals, 0, size * 4)
        temporaries.fill(0, 0, size * 4)
        warmth.fill(false, 0, size)
        undo.clear()
    }

    fun clear() {
        buckets.fill(0)
        memo.fill(0)
        values.fill(0, 0, size * 4)
        originals.fill(0, 0, size * 4)
        temporaries.fill(0, 0, size * 4)
        warmth.fill(false, 0, size)
        size = 0
        undo.clear()
    }
}

private class UndoLog {
    companion object {
        const val STORAGE = 0
        const val TRANSIENT = 1
        const val WARM = 2
    }
    private var entries = IntArray(128)
    private var old = LongArray(128 * 4)
    var size = 0
        private set

    private fun grow() {
        entries = entries.copyOf(size * 2)
        old = old.copyOf(size * 8)
    }

    fun save(slot: Int, kind: Int, state: LongArray) {
        if (size == entries.size) grow()
        entries[size] = (slot shl 2) or kind
        if (kind != WARM) System.arraycopy(state, slot * 4, old, size * 4, 4)
        size++
    }

    fun revert(mark: Int, values: LongArray, temporaries: LongArray, warmth: BooleanArray) {
        require(mark in 0..size)
        while (size > mark) {
            val entry = entries[--size]
            val slot = entry ushr 2
            when (entry and 3) {
                STORAGE -> System.arraycopy(old, size * 4, values, slot * 4, 4)
                TRANSIENT -> System.arraycopy(old, size * 4, temporaries, slot * 4, 4)
                WARM -> warmth[slot] = false
            }
        }
    }

    fun clear() { size = 0 }
}

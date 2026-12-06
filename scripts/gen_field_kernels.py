"""Regenerate the unrolled Montgomery limb kernels.

    python3 scripts/gen_field_kernels.py src/main/kotlin/evm/FieldKernels.kt

The generator ends with a numeric self-test of every shift-based constant multiply.
"""
import sys

SECP = 2**256 - 2**32 - 977
P256 = 2**256 - 2**224 + 2**192 + 2**96 - 1

def limbs(p, n, b): return [(p >> (b*i)) & ((1<<b)-1) for i in range(n)]

def const_term(q, c, B):
    if c == 0: return None
    if c & (c-1) == 0: return f"({q} shl {c.bit_length()-1})"
    if (c+1) & c == 0: return f"(({q} shl {c.bit_length()}) - {q})"
    low = (c & -c).bit_length()-1
    hi = c >> low
    if (hi+1) & hi == 0: return f"(({q} shl {low + hi.bit_length()}) - ({q} shl {low}))"
    d = (1<<B) - c
    if d > 1 and ((d-1) & (d-2)) == 0: return f"(({q} shl {B}) - ({q} shl {(d-1).bit_length()-1}) - {q})"
    return f"{q} * {hex(c)}L"

def kernel(n, bits, square, modulus=None):
    L=[]
    args = "s: Arena, r: Int, a: Int" + ("" if square else ", b: Int")
    L.append(f"    override fun {'sqr' if square else 'mul'}({args}) {{")
    L.append("        val m = s.m")
    L.append("        "+"; ".join(f"val a{j} = m[a + {j}]" for j in range(n)))
    if not square: L.append("        "+"; ".join(f"val b{j} = m[b + {j}]" for j in range(n)))
    mask=f"MASK{bits}"
    if modulus is None:
        L.append("        val p = this.p")
        L.append("        "+"; ".join(f"val p{j} = p[{j}]" for j in range(n)))
        L.append("        val k = this.k")
        pl=None; kk=None
    else:
        pl=limbs(modulus,n,bits); kk=(-pow(modulus,-1,1<<bits))%(1<<bits)
    def qp(i,j):
        if pl is None: return f"q{i} * p{j}"
        return const_term(f"q{i}", pl[j], bits)
    def prod(k):
        terms=[]
        if square:
            cross=[f"a{i} * a{k-i}" for i in range(max(0,k-n+1), (k+1)//2) if i < k-i]
            if cross: terms.append("((" + " + ".join(cross) + ") shl 1)")
            if k%2==0 and k//2 < n: terms.append(f"a{k//2} * a{k//2}")
        else:
            terms=[f"a{i} * b{k-i}" for i in range(max(0,k-n+1), min(k,n-1)+1)]
        return terms
    L.append("        var acc = 0L")
    for k in range(n):
        terms = prod(k) + [t for t in (qp(i,k-i) for i in range(0,k)) if t]
        L.append("        acc += " + " + ".join(terms))
        if pl is None: L.append(f"        val q{k} = ((acc and {mask}) * k) and {mask}")
        elif kk == 1: L.append(f"        val q{k} = acc and {mask}")
        else: L.append(f"        val q{k} = ((acc and {mask}) * {hex(kk)}L) and {mask}")
        L.append(f"        acc = (acc + {qp(k,0)}) ushr {bits}")
    for k in range(n, 2*n-1):
        terms = prod(k) + [t for t in (qp(i,k-i) for i in range(k-n+1, n)) if t]
        L.append("        acc += " + " + ".join(terms))
        L.append(f"        val t{k-n} = acc and {mask}")
        L.append(f"        acc = acc ushr {bits}")
    L.append(f"        val t{n-1} = acc")
    def pj(j): return f"p{j}" if pl is None else f"{hex(pl[j])}L"
    L.append(f"        var y = t0 - {pj(0)}; val d0 = y and {mask}")
    for j in range(1,n-1): L.append(f"        y = t{j} - {pj(j)} + (y shr 63); val d{j} = y and {mask}")
    L.append(f"        y = t{n-1} - {pj(n-1)} + (y shr 63)")
    L.append("        if (y >= 0) {")
    L.append("            "+"; ".join((f"m[r + {j}] = d{j}" if j else "m[r] = d0") for j in range(n-1))+f"; m[r + {n-1}] = y")
    L.append("        } else {")
    L.append("            "+"; ".join((f"m[r + {j}] = t{j}" if j else "m[r] = t0") for j in range(n)))
    L.append("        }")
    L.append("    }")
    return "\n".join(L)

def add(n,b):
    M=f"MASK{b}"; L=[]
    L.append("    override fun add(s: Arena, r: Int, a: Int, b: Int) {")
    L.append("        val m = s.m")
    L.append("        val p = this.p")
    L.append(f"        var x = m[a] + m[b]; val s0 = x and {M}")
    for j in range(1,n-1): L.append(f"        x = (x ushr {b}) + m[a + {j}] + m[b + {j}]; val s{j} = x and {M}")
    L.append(f"        val s{n-1} = (x ushr {b}) + m[a + {n-1}] + m[b + {n-1}]")
    L.append(f"        var y = s0 - p[0]; val d0 = y and {M}")
    for j in range(1,n-1): L.append(f"        y = s{j} - p[{j}] + (y shr 63); val d{j} = y and {M}")
    L.append(f"        y = s{n-1} - p[{n-1}] + (y shr 63)")
    L.append("        if (y >= 0) {")
    L.append("            "+"; ".join((f"m[r + {j}] = d{j}" if j else "m[r] = d0") for j in range(n-1))+f"; m[r + {n-1}] = y")
    L.append("        } else {")
    L.append("            "+"; ".join((f"m[r + {j}] = s{j}" if j else "m[r] = s0") for j in range(n)))
    L.append("        }")
    L.append("    }")
    return "\n".join(L)
def sub(n,b):
    M=f"MASK{b}"; L=[]
    L.append("    override fun sub(s: Arena, r: Int, a: Int, b: Int) {")
    L.append("        val m = s.m")
    L.append(f"        var x = m[a] - m[b]; val d0 = x and {M}")
    for j in range(1,n): L.append(f"        x = m[a + {j}] - m[b + {j}] + (x shr 63); val d{j} = x and {M}")
    L.append("        if (x < 0) {")
    L.append("            val p = this.p")
    L.append(f"            var y = d0 + p[0]; m[r] = y and {M}")
    for j in range(1,n): L.append(f"            y = (y ushr {b}) + d{j} + p[{j}]; m[r + {j}] = y and {M}")
    L.append("        } else {")
    L.append("            "+"; ".join((f"m[r + {j}] = d{j}" if j else "m[r] = d0") for j in range(n)))
    L.append("        }")
    L.append("    }")
    return "\n".join(L)

out=["""package evm

import java.math.BigInteger

// Generated limb kernels (scripts are not needed at build time). Each product
// column accumulates in one Long: nine 29-bit limbs give at most 18 products
// below 2^58 per column, fourteen 28-bit limbs at most 28 below 2^56.
private const val MASK28 = (1L shl 28) - 1
private const val MASK29 = (1L shl 29) - 1

/** Generic Montgomery field of at most 261 bits. */
internal open class Fp9(modulus: BigInteger) : Fp(modulus, 29) {
"""+kernel(9,29,False)+"\n\n"+kernel(9,29,True)+"\n\n"+add(9,29)+"\n\n"+sub(9,29)+"\n}\n",
"""/** Generic Montgomery field of at most 392 bits. */
internal class Fp14(modulus: BigInteger) : Fp(modulus, 28) {
"""+kernel(14,28,False)+"\n\n"+kernel(14,28,True)+"\n\n"+add(14,28)+"\n\n"+sub(14,28)+"\n}\n",
"""/** secp256k1 base field: the reduction multiplies by limbs of 2^256 - 2^32 - 977 with shifts. */
internal class FpSecp256k1 : Fp9(BigInteger("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f", 16)) {
"""+kernel(9,29,False,SECP)+"\n\n"+kernel(9,29,True,SECP)+"\n}\n",
"""/** P-256 base field: -1/p = 1 modulo the limb radix and every limb of p is a shift pattern. */
internal class FpP256 : Fp9(BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)) {
"""+kernel(9,29,False,P256)+"\n\n"+kernel(9,29,True,P256)+"\n}\n"]
open(sys.argv[1],"w").write("\n".join(out))
print([hex(x) for x in limbs(SECP,9,29)], hex((-pow(SECP,-1,1<<29))%(1<<29)))
print([hex(x) for x in limbs(P256,9,29)], (-pow(P256,-1,1<<29))%(1<<29))
print([const_term('q',c,29) for c in limbs(SECP,9,29)])
print([const_term('q',c,29) for c in limbs(P256,9,29)])
# numeric self-test of const_term expressions
import random
for c in limbs(SECP,9,29)+limbs(P256,9,29):
    t=const_term('q',c,29)
    if t is None: assert c==0; continue
    for _ in range(50):
        q=random.getrandbits(29)
        assert eval(t.replace('shl','<<').replace('L','')) == q*c, (t,c)
print("ok")

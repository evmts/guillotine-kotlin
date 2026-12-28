"""Cloudflare-only arithmetic checks and executable copy mutation controls."""
from pathlib import Path
from shutil import copytree
from subprocess import run
from tempfile import TemporaryDirectory
from z3 import And, Function, If, IntSort, Ints, Not, Solver, sat, unsat


def check(name, pre, claim, required=unsat):
    solver = Solver()
    solver.set(timeout=20000)
    solver.add(pre, Not(claim))
    answer = solver.check()
    if answer != required:
        raise AssertionError((name, answer, solver.model() if answer == sat else solver.reason_unknown()))
    print(name, answer, flush=True)


def arithmetic():
    # Nonnegative, saturated Vm.index inputs. Source subtraction fits Int;
    # RETURNDATACOPY adds in Long before comparing with the array size.
    cap = 2**31 - 1
    size, src, dst, length, i, old = Ints("size src dst length i old")
    domain = And(*[And(x >= 0, x <= cap) for x in (size, src, dst, length)])
    left = If(length > src, length - src, 0)
    available = If(left < size, left, size)
    byte = And(domain, i >= 0, i < size)
    check("padded byte partition", byte, (i < available) == (src + i < length))
    check("return bounds", domain, (src + size <= length) == And(src <= length, available == size))

    # Admitted nonempty expansion. Integer division is floor for nonnegative
    # inputs. The upper bound also keeps the corresponding Long square safe.
    end = dst + size
    fits = And(domain, size > 0, end <= cap - 31)
    words = (end + 31) / 32
    check("expansion rounds once", fits,
          And(32 * (words - 1) < end, end <= 32 * words, 32 * words <= cap,
              words * words < 2**63))
    # Telescoping depends only on charging differences of the same function,
    # including C(w) = 3*w + floor(w*w/512). Handle zero length separately.
    cost = Function("cost", IntSort(), IntSort())
    after_dst = If(And(size != 0, end > 32 * old), words, old)
    after_src = If(And(size != 0, src + size > 32 * after_dst), (src + size + 31) / 32, after_dst)
    high = If(src > dst, src, dst) + size
    final = If(And(size != 0, high > 32 * old), (high + 31) / 32, old)
    delta = cost(after_dst) - cost(old) + cost(after_src) - cost(after_dst)
    check("two expansions agree with high water mark", And(domain, old >= 0),
          And(after_src == final, delta == cost(final) - cost(old)))
    check("control: omit right padding", byte, i < available, sat)
    check("control: drop source expansion", And(fits, old == 0, src + size <= cap - 31),
          after_dst == final, sat)


def mutation_controls():
    edits = [
        ("omit source expansion", "op == 0x5e && !expand(src, size)", "op == 0x5e && !expand(dest, size)"),
        ("omit padding", "if (available < size)", "if (available > size)"),
        ("reject end boundary", "src.toLong() + size > returnData.size.toLong()",
         "src.toLong() + size >= returnData.size.toLong()"),
    ]
    with TemporaryDirectory() as tmp:
        root = Path(tmp)
        sources = copytree("src/main/kotlin", root / "sources")
        vm = sources / "evm/Vm.kt"
        original = vm.read_text()
        entry = root / "Main.kt"
        entry.write_text("package evm\nfun main() { CopyChecks.run() }\n")
        jar = root / "checks.jar"
        for name, before, after in [("baseline", None, None), *edits]:
            if before is not None:
                if original.count(before) != 1:
                    raise AssertionError(f"{name}: mutation site changed")
                vm.write_text(original.replace(before, after))
            run(["kotlinc", sources, "src/test/kotlin/evm/CopyChecks.kt", entry,
                 "-include-runtime", "-d", jar], check=True)
            result = run(["java", "-Xss16m", "-cp", jar, "evm.MainKt"], capture_output=True, text=True)
            if before is None:
                result.check_returncode()
            elif (result.returncode != 1 or "java.lang.IllegalStateException" not in result.stderr
                  or "at evm.CopyChecks." not in result.stderr):
                raise AssertionError((name, result.returncode, result.stderr))
            print(name, "passed" if before is None else "rejected", flush=True)


if __name__ == "__main__":
    arithmetic()
    mutation_controls()

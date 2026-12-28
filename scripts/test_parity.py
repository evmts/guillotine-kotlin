"""Exercise the host and adb report gates with Python assertion removal enabled."""
import contextlib
import io
import json
from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch


class KotlinParity(unittest.TestCase):
    def compare(self, change, android=False, exit_code=0):
        def runner(args, **kwargs):
            engine = args[args.index("--engine") + 1]
            candidate = engine == "guillotine-kotlin"
            if candidate:
                self.assertEqual(args[0] == "adb", android)
            row = dict(status="ok", success=True, engine=engine, mode=args[args.index("--mode") + 1],
                       workload="case0", hardfork="OSAKA", gas_used=21000, output_hex="0x",
                       median_ns=10, samples=3, sample_count=3)
            if candidate:
                row.update(change)
            return subprocess.CompletedProcess(args, exit_code if candidate else 0, json.dumps(row), "")

        manifest = [dict(name=f"case{i}", file=f"case{i}.json", hardfork="OSAKA") for i in range(45)]
        script = Path(__file__).with_name("parity.py")
        code = compile(script.read_text(), str(script), "exec", optimize=1)
        argv = ["parity.py", "--filter", "case0"] + (["--android"] if android else [])
        with patch.object(Path, "read_text", return_value=json.dumps(dict(workloads=manifest))), \
                patch("sys.argv", argv), patch.object(subprocess, "run", runner), \
                contextlib.redirect_stdout(io.StringIO()) as report, self.assertRaises(SystemExit) as exit:
            exec(code, {"__name__": "__main__"})
        return exit.exception.code, report.getvalue()

    def test_both_cli_paths_under_optimization(self):
        for android in (False, True):
            code, report = self.compare({}, android)
            self.assertEqual(code, 0)
            self.assertIn("Parity 2/2", report)
            for invalid in [dict(mode="other"), dict(hardfork="BERLIN"), dict(status="error"),
                            dict(median_ns=True), dict(samples=2), dict(gas_used=21000.0)]:
                with self.subTest(android=android, invalid=invalid):
                    code, report = self.compare(invalid, android)
                    self.assertEqual(code, 1)
                    self.assertIn("Parity 0/2", report)
            self.assertEqual(self.compare({}, android, exit_code=7)[0], 1)


if __name__ == "__main__":
    unittest.main()

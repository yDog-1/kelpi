import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


CHECK = Path(__file__).with_name("check_inventory.py")


class InventoryCheckTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.inventory = self.root / "inventory.md"
        self.core = self.root / "hc"
        self.core.write_text(
            "#!/usr/bin/env python3\n"
            "import os, sys\n"
            "if sys.argv[1:] == ['--version']: print(os.environ['VERSION'])\n"
            "elif sys.argv[1:] == ['schema']: print(os.environ['SCHEMA'])\n"
            "else: sys.exit(9)\n"
        )
        self.core.chmod(0o755)
        self.env = dict(os.environ, VERSION="hc 0.1.23", SCHEMA=json.dumps({"methods": [{"name": "hello"}, {"name": "terminal.run"}]}))

    def run_check(self, rows, **env):
        self.inventory.write_text("# Inventory\n\n| RPC | Group | Status |\n| --- | --- | --- |\n" + rows)
        return subprocess.run([sys.executable, str(CHECK), str(self.inventory), str(self.core)],
                              capture_output=True, text=True, env={**self.env, **env})

    def test_exact_inventory_and_unconstrained_columns(self):
        result = self.run_check("| `hello` | any | prose |\n| `terminal.run` | different | anything |\n")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("matches", result.stdout)

    def test_missing_extra_and_duplicate(self):
        result = self.run_check("| `hello` | x | y |\n| `hello` | x | y |\n| `extra` | x | y |\n")
        self.assertNotEqual(result.returncode, 0)
        for message in ("duplicate RPCs: hello", "missing RPCs: terminal.run", "extra RPCs: extra"):
            self.assertIn(message, result.stderr)

    def test_extra_rpc_without_outer_pipes(self):
        result = self.run_check(
            "| `hello` | any | test |\n"
            "| `terminal.run` | any | test |\n"
            "`terminal.start` | any | test\n"
        )
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertIn("extra RPCs: terminal.start", result.stderr)

    def test_bad_table_row(self):
        result = self.run_check("| hello | x | y |\n")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("first cell", result.stderr)

    def test_wrong_version(self):
        result = self.run_check("| `hello` | x | y |\n", VERSION="hc 0.1.23-extra")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("expected hc 0.1.23", result.stderr)

    def test_bad_schemas(self):
        for schema in ("", "not json", "{}", '{"methods": []}', '{"methods": [{}]}',
                       '{"methods": [{"name": "hello"}, {"name": "hello"}]}'):
            with self.subTest(schema=schema):
                result = self.run_check("| `hello` | x | y |\n", SCHEMA=schema)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("schema", result.stderr)

    def test_missing_inventory_and_executable(self):
        for args in ([str(self.root / "missing"), str(self.core)],
                     [str(self.inventory), str(self.root / "missing")]):
            self.inventory.write_text("| RPC |\n| --- |\n| `hello` |\n")
            result = subprocess.run([sys.executable, str(CHECK), *args], capture_output=True, text=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("failed", result.stderr)


if __name__ == "__main__":
    unittest.main()

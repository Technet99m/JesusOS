"""Run with JESUSD_PEER_GUARD set to the host build of peer_guard.c."""

import json
import os
from pathlib import Path
import sqlite3
import subprocess
import tempfile
import unittest


class PeerGuard(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.TemporaryDirectory()
        self.addCleanup(self.root.cleanup)
        self.db = sqlite3.connect(Path(self.root.name) / "statev2.sqlite")
        self.addCleanup(self.db.close)
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("CREATE TABLE peer_environment_links "
                        "(environment_id TEXT PRIMARY KEY, urls_json TEXT, secret_name TEXT)")
        self.db.execute("CREATE TABLE threads (id TEXT)")
        self.db.execute("INSERT INTO threads VALUES ('local')")
        self.link("studio", "http://127.0.0.1:40101/")
        self.link("other", "https://other.example")
        self.db.commit()

    def link(self, name, *urls):
        self.db.execute("INSERT OR REPLACE INTO peer_environment_links VALUES (?,?,?)",
                        (name, json.dumps(urls), "key-" + name))

    def guard(self, env="", url=""):
        self.db.commit()
        result = subprocess.run([os.environ["JESUSD_PEER_GUARD"], env, url],
                                cwd=self.root.name, capture_output=True, text=True, check=True)
        self.assertEqual(self.db.execute("SELECT * FROM threads").fetchall(), [("local",)])
        self.assertEqual(self.urls("other"), ["https://other.example"])
        self.assertEqual(result.stderr, "")
        return result.stdout.splitlines()

    def urls(self, name):
        row = self.db.execute("SELECT urls_json, secret_name FROM peer_environment_links "
                              "WHERE environment_id=?", (name,)).fetchone()
        self.assertEqual(row[1], "key-" + name)
        return json.loads(row[0])

    def test_owned_address(self):
        self.assertEqual(self.guard("studio", "http://127.0.0.1:40101"), [])
        self.assertEqual(self.urls("studio"), ["http://127.0.0.1:40101/"])

    def test_mismatched_environment(self):
        self.assertEqual(self.guard("wrong", "http://127.0.0.1:40101"), ["studio"])
        self.assertEqual(self.urls("studio"), [])

    def test_no_fallback_address(self):
        self.link("studio", "http://127.0.0.1:40101", "http://127.0.0.1:40102")
        self.assertEqual(self.guard("studio", "http://127.0.0.1:40101"), ["studio"])
        self.assertEqual(self.urls("studio"), [])

    def test_missing_state_and_restart_before_unlink(self):
        self.assertEqual(self.guard(), ["studio"])
        self.assertEqual(self.urls("studio"), [])
        self.assertEqual(self.guard("studio", "http://127.0.0.1:40101"), ["studio"])
        self.assertEqual(self.urls("studio"), [])


if __name__ == "__main__":
    unittest.main()

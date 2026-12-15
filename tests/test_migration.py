#!/usr/bin/env python3
"""Host tests for the migration transaction; never accesses a vehicle."""
from pathlib import Path
import os
import shutil
import sqlite3
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "migration/migrate.sh"
OLD = "dev.ev6.taximeter.prototype"
NEW = "dev.neevc5g.taximeter"


class MigrationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="taxi-migration-")
        self.root = Path(self.temp.name)
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.data = self.root / "data/data"
        self.old = self.data / OLD
        self.new = self.data / NEW
        self.old.mkdir(parents=True)
        self.new.mkdir()
        self.system = self.root / "data/system"
        self.system.mkdir()
        (self.root / "data/hmgapi/state").mkdir(parents=True)
        (self.root / "proc/sys/kernel/random").mkdir(parents=True)
        (self.root / "proc/sys/kernel/random/boot_id").write_text("test-boot\n")
        (self.system / "packages.list").write_text(f"{OLD} 10101 0 /data/data/{OLD}\n{NEW} 10102 0 /data/data/{NEW}\n")
        self.mod = self.root / "mod/app"
        self.mod.mkdir(parents=True)
        self.apks = self.root / "apks"
        self.apks.mkdir()
        for package, name in ((OLD, "LegacyTaximeter.apk"), (NEW, "Taximeter.apk")):
            content = (package + " signed APK").encode()
            (self.mod / name).write_bytes(content)
            (self.apks / (package + ".apk")).write_bytes(content)
        self.disabled = self.root / "disabled"
        self.disabled.mkdir()
        self.write_exec("cat", """#!/bin/sh
case "$1" in */proc/[0-9]*/stat) pid=${1%/stat}; pid=${pid##*/}; printf '%s (sh test) S' "$pid"; i=0; while [ "$i" -lt 18 ]; do printf ' 0'; i=$((i+1)); done; printf ' 12345\\n';; *) exec /bin/cat "$@";; esac
""")
        # Behave like the head unit's toolbox: no "id -u", no "chown -R".
        self.write_exec("id", "#!/bin/sh\n[ $# -eq 0 ] || { echo \"id: unknown option\" >&2; exit 1; }\necho 'uid=0(root) gid=0(root) context=kernel'\n")
        self.write_exec("chown", "#!/bin/sh\ncase \"$1\" in -*) echo \"No such user '$1'\" >&2; exit 1;; esac\n[ $# -eq 2 ] || exit 1\necho \"$1 $2\" >> \"$TAXIMETER_MIGRATION_TEST_ROOT/chowned\"\n")
        self.write_exec("sync", "#!/bin/sh\nexit 0\n")
        self.write_exec("am", "#!/bin/sh\nexit 0\n")
        self.write_exec("md5", "#!/usr/bin/env python3\nimport hashlib,sys\np=sys.argv[1]\nprint(hashlib.md5(open(p,'rb').read()).hexdigest()+'  '+p)\n")
        self.write_exec("cp", "#!/bin/sh\n[ \"${FAIL_COPY:-0}\" != 1 ] || exit 9\nexec /bin/cp \"$@\"\n")
        self.write_exec("mv", """#!/bin/sh
/bin/mv "$@" || exit $?
if [ "${HOLD_MOVE:-0}" = 1 ]; then
  case "$2" in */shared_prefs) sleep 3;; esac
fi
""")
        self.write_exec("pm", """#!/bin/sh
case "$1" in
  path) [ -f "$TAXIMETER_MIGRATION_TEST_ROOT/apks/$2.apk" ] || exit 0; echo "package:$TAXIMETER_MIGRATION_TEST_ROOT/apks/$2.apk" ;;
  list) for f in "$TAXIMETER_MIGRATION_TEST_ROOT"/disabled/*; do [ -f "$f" ] || continue; echo "package:${f##*/}"; done ;;
  disable) touch "$TAXIMETER_MIGRATION_TEST_ROOT/disabled/$2"; [ "${HOLD_DISABLE:-0}" != 1 ] || sleep 3; [ "${CRASH_AFTER_DISABLE:-0}" != 1 ] || kill -9 "$PPID"; [ "${FAIL_AFTER_DISABLE:-0}" != 1 ] || exit 9 ;;
  enable) [ -f "$TAXIMETER_MIGRATION_TEST_ROOT/apks/$2.apk" ] || exit 1; rm -f "$TAXIMETER_MIGRATION_TEST_ROOT/disabled/$2" ;;
  *) exit 1 ;;
esac
""")
        prefs = self.old / "shared_prefs"
        prefs.mkdir()
        (prefs / "meter.xml").write_text('<map><boolean name="running" value="false" /><int name="fare" value="1234" /></map>\n')
        dbdir = self.old / "databases"
        dbdir.mkdir()
        db = sqlite3.connect(dbdir / "trips.db")
        db.execute("create table trips (fare integer)")
        db.execute("insert into trips values (1234)")
        db.commit()
        db.close()
        files = self.old / "files"
        files.mkdir()
        (files / "settings.bin").write_bytes(b"test settings\x00\xff")

    def tearDown(self):
        self.temp.cleanup()

    def write_exec(self, name, body):
        path = self.bin / name
        path.write_text(body)
        path.chmod(0o755)

    def run_script(self, **extra):
        env = dict(os.environ, PATH=str(self.bin) + ":" + os.environ["PATH"],
                   TAXIMETER_MIGRATION_TEST_ROOT=str(self.root), HMGAPI_MOD_DIR=str(self.mod.parent), **extra)
        return subprocess.run(["sh", str(SCRIPT)], env=env, text=True, capture_output=True)

    def crash_while(self, event, **extra):
        import time
        env=dict(os.environ, PATH=str(self.bin)+":"+os.environ["PATH"], TAXIMETER_MIGRATION_TEST_ROOT=str(self.root), HMGAPI_MOD_DIR=str(self.mod.parent), **extra)
        process=subprocess.Popen(["sh", str(SCRIPT)], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for _ in range(200):
            if event.exists(): break
            if process.poll() is not None: break
            time.sleep(0.025)
        self.assertTrue(event.exists(), "migration did not reach requested crash point")
        process.kill()
        process.wait(timeout=5)

    def test_verified_copy_preserves_all_data_and_is_idempotent(self):
        result = self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        for relative in ("shared_prefs/meter.xml", "databases/trips.db", "files/settings.bin"):
            self.assertEqual((self.old / relative).read_bytes(), (self.new / relative).read_bytes())
        db = sqlite3.connect(self.new / "databases/trips.db")
        self.assertEqual(db.execute("pragma integrity_check").fetchone()[0], "ok")
        self.assertEqual(db.execute("select fare from trips").fetchone()[0], 1234)
        db.close()
        self.assertEqual((self.new / "files/.legacy-migration-v1").read_bytes(), b"ok\n")
        self.assertTrue((self.disabled / OLD).exists())
        self.assertFalse((self.disabled / NEW).exists())
        chowned = (self.root / "chowned").read_text().splitlines()
        for relative in ("shared_prefs", "shared_prefs/meter.xml", "databases/trips.db", "files/settings.bin"):
            self.assertTrue(any(line.startswith("10102:10102 ") and line.endswith("/" + relative) for line in chowned), relative)
        self.assertEqual(self.run_script().returncode, 0)

    def test_non_root_is_refused(self):
        self.write_exec("id", "#!/bin/sh\necho 'uid=2000(shell) gid=2000(shell)'\n")
        result = self.run_script()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("root required", result.stderr)
        self.assertFalse((self.disabled / OLD).exists())

    def test_active_trip_is_not_stopped_or_copied(self):
        (self.old / "shared_prefs/meter.xml").write_text('<map><boolean name="running" value="true" /></map>\n')
        result = self.run_script()
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.disabled / OLD).exists())
        self.assertFalse((self.new / "files/.legacy-migration-v1").exists())

    def test_active_trip_in_preferences_backup_is_not_stopped(self):
        (self.old / "shared_prefs/meter.xml.bak").write_text('<map><boolean name="running" value="true" /></map>\n')
        result = self.run_script()
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.disabled / OLD).exists())
        self.assertFalse((self.new / "files/.legacy-migration-v1").exists())

    def test_new_data_is_never_overwritten(self):
        (self.new / "shared_prefs").mkdir()
        (self.new / "shared_prefs/meter.xml").write_text("new data")
        result = self.run_script()
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual((self.new / "shared_prefs/meter.xml").read_text(), "new data")
        self.assertFalse((self.disabled / OLD).exists())

    def test_unexpected_regular_file_at_new_data_directory_is_preserved(self):
        (self.new / "shared_prefs").write_text("new data")
        result = self.run_script()
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual((self.new / "shared_prefs").read_text(), "new data")
        self.assertFalse((self.disabled / OLD).exists())

    def test_failed_copy_keeps_legacy_enabled(self):
        result = self.run_script(FAIL_COPY="1")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.disabled / OLD).exists())
        self.assertFalse((self.disabled / NEW).exists())
        self.assertFalse((self.new / "files/.legacy-migration-v1").exists())
        self.assertTrue((self.old / "databases/trips.db").exists())

    def test_failed_disable_that_already_changed_state_is_recovered(self):
        result = self.run_script(FAIL_AFTER_DISABLE="1")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.disabled / OLD).exists())
        self.assertFalse((self.new / "files/.legacy-migration-v1").exists())

    def test_existing_legacy_marker_is_not_mistaken_for_verified_migration(self):
        (self.old / "files/.legacy-migration-v1").write_bytes(b"ok\n")
        result = self.run_script()
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.disabled / OLD).exists())
        self.assertFalse((self.new / "files/.legacy-migration-v1").exists())

    def test_unexpected_apk_is_rejected(self):
        (self.apks / (NEW + ".apk")).write_bytes(b"different APK")
        result = self.run_script()
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.disabled / OLD).exists())
        self.assertFalse((self.new / "files/.legacy-migration-v1").exists())

    def test_fresh_install_needs_no_legacy_package(self):
        shutil.rmtree(self.old)
        (self.apks / (OLD + ".apk")).unlink()
        (self.system / "packages.list").write_text(f"{NEW} 10102 0 /data/data/{NEW}\n")
        result=self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("fresh installation", result.stdout)
        self.assertEqual((self.new / "files/.legacy-migration-v1").read_bytes(), b"ok\n")
        self.assertEqual(self.run_script().returncode, 0)

    def test_orphaned_legacy_data_is_never_ignored(self):
        (self.apks / (OLD + ".apk")).unlink()
        (self.system / "packages.list").write_text(f"{NEW} 10102 0 /data/data/{NEW}\n")
        result=self.run_script()
        self.assertNotEqual(result.returncode, 0)
        self.assertTrue((self.old / "databases/trips.db").exists())
        self.assertFalse((self.new / "files/.legacy-migration-v1").exists())

    def test_power_loss_after_disabling_old_restores_before_retry(self):
        self.crash_while(self.disabled / OLD, HOLD_DISABLE="1")
        self.assertTrue((self.disabled / OLD).exists())
        self.assertFalse((self.new / "files/.legacy-migration-v1").exists())
        recovery = self.run_script()
        self.assertNotEqual(recovery.returncode, 0)
        self.assertFalse((self.disabled / OLD).exists())
        self.assertTrue((self.old / "databases/trips.db").exists())
        self.assertEqual(self.run_script().returncode, 0)

    def test_recovery_precedes_changed_apk_verification(self):
        self.crash_while(self.disabled / OLD, HOLD_DISABLE="1")
        (self.apks / (NEW + ".apk")).write_bytes(b"updated")
        self.assertNotEqual(self.run_script().returncode, 0)
        self.assertFalse((self.disabled / OLD).exists())
        self.assertTrue((self.old / "databases/trips.db").exists())

    def test_recovery_restores_old_even_if_new_apk_missing(self):
        self.crash_while(self.disabled / OLD, HOLD_DISABLE="1")
        (self.apks / (NEW + ".apk")).unlink()
        self.assertNotEqual(self.run_script().returncode, 0)
        self.assertFalse((self.disabled / OLD).exists())
        self.assertTrue((self.old / "databases/trips.db").exists())
        self.assertTrue((self.root / "data/hmgapi/state/taximeter-migration-v1").exists())

    def test_reactivated_legacy_app_creates_persistent_conflict(self):
        self.assertEqual(self.run_script().returncode, 0)
        (self.disabled / OLD).unlink()
        self.assertNotEqual(self.run_script().returncode, 0)
        self.assertFalse((self.disabled / OLD).exists())
        self.assertTrue((self.new / "files/.legacy-migration-conflict").exists())
        self.assertTrue((self.old / "databases/trips.db").exists())
        self.assertTrue((self.new / "databases/trips.db").exists())
        (self.disabled / OLD).touch()
        self.assertNotEqual(self.run_script().returncode, 0)

    def test_reactivated_legacy_trip_is_not_interrupted(self):
        self.assertEqual(self.run_script().returncode, 0)
        (self.disabled / OLD).unlink()
        (self.old / "shared_prefs/meter.xml").write_text('<map><boolean name="running" value="true" /></map>')
        self.assertNotEqual(self.run_script().returncode, 0)
        self.assertFalse((self.disabled / OLD).exists())
        self.assertTrue((self.new / "files/.legacy-migration-conflict").exists())

    def test_incomplete_journal_before_disable_can_retry(self):
        j=self.root / "data/hmgapi/state/taximeter-migration-v1"
        j.mkdir()
        (j / "old-enabled").write_text("1\n")
        result=self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((self.new / "files/.legacy-migration-v1").exists())

    def test_empty_journal_after_commit_can_retry(self):
        self.assertEqual(self.run_script().returncode, 0)
        j=self.root / "data/hmgapi/state/taximeter-migration-v1"
        j.mkdir()
        result=self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(j.exists())

    def test_concurrent_migration_does_not_recover_live_transaction(self):
        env=dict(os.environ, PATH=str(self.bin)+":"+os.environ["PATH"], TAXIMETER_MIGRATION_TEST_ROOT=str(self.root), HMGAPI_MOD_DIR=str(self.mod.parent), HOLD_DISABLE="1")
        first=subprocess.Popen(["sh", str(SCRIPT)], env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        import time
        for _ in range(100):
            if (self.disabled / OLD).exists(): break
            time.sleep(0.05)
        self.assertTrue((self.disabled / OLD).exists())
        second=self.run_script()
        self.assertNotEqual(second.returncode, 0)
        self.assertTrue((self.disabled / OLD).exists())
        _, err=first.communicate(timeout=25)
        self.assertEqual(first.returncode, 0, err)

    def test_power_loss_mid_move_restores_old_and_never_overwrites_partial_target(self):
        old_prefs=(self.old / "shared_prefs/meter.xml").read_bytes()
        self.crash_while(self.new / "shared_prefs", HOLD_MOVE="1")
        self.assertTrue((self.disabled / OLD).exists())
        self.assertFalse((self.new / "files/.legacy-migration-v1").exists())
        self.assertNotEqual(self.run_script().returncode, 0)
        self.assertFalse((self.disabled / OLD).exists())
        self.assertEqual((self.old / "shared_prefs/meter.xml").read_bytes(), old_prefs)
        self.assertNotEqual(self.run_script().returncode, 0)
        self.assertEqual((self.new / "shared_prefs/meter.xml").read_bytes(), old_prefs)
        self.assertFalse((self.new / "files/.legacy-migration-v1").exists())


if __name__ == "__main__":
    unittest.main()

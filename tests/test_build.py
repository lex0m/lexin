"""Exercises real packaging/validation with stubbed Android/JDK toolchain outputs."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile

PROJECT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(PROJECT / 'tools'))
from buildmeta import source_digest, read_manifest_version
from verify_apk import manifest_components

DRIVER = r'''
import os, pathlib, shutil, sys, zipfile
p = pathlib.Path
name = p(sys.argv[0]).name
args = sys.argv[1:]
mode = os.environ.get("MOCK_FAILURE")
arg = lambda opt: p(args[args.index(opt) + 1])
if name == "aapt2":
    action = args[0]
    if action == "compile":
        arg("-o").write_bytes(b"fixture")
    elif action == "link":
        with zipfile.ZipFile(arg("-o"), "w") as z:
            z.writestr("AndroidManifest.xml", b"fixture")
            z.writestr("resources.arsc", b"fixture")
    elif action == "dump":
        print("package: name='io.github.lex0m.lexin' versionCode='82' versionName='1.7.33'")
        if mode == "badging": sys.exit(11)
    else:
        sys.exit(99)
elif name == "javac":
    arg("-d").joinpath("Dummy.class").write_bytes(b"fixture")
elif args[0] == "-cp":
    arg("--output").joinpath("classes.dex").write_bytes(p("fixture.dex").read_bytes())
    arg("--pg-map-output").write_text(p("fixture.map").read_text())
elif args[2] == "sign":
    shutil.copyfile(args[-1], arg("--out"))
    if mode == "structure":
        with zipfile.ZipFile(arg("--out"), "a") as z:
            z.writestr("lib/extra.so", b"extra")
elif args[2] == "verify":
    if mode == "signature": sys.exit(12)
else:
    sys.exit(99)
'''


class BuildTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix='lexin smoke ')
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        self.project = root / 'project with space'
        self.project.mkdir()
        for name in ('tools', 'assets', 'lib', 'libs', 'res'):
            shutil.copytree(PROJECT / name, self.project / name, ignore=shutil.ignore_patterns('__pycache__'))
        for name in ('AndroidManifest.xml', 'build.sh', 'proguard-rules.pro', 'obf-dict.txt'):
            shutil.copyfile(PROJECT / name, self.project / name)
        for name in ('src', 'dist'):
            (self.project / name).mkdir()
        self.dist = self.project / 'dist'
        _, comps = manifest_components(self.project / 'AndroidManifest.xml')
        classes = [s for _, s in comps] + ['io.github.lex0m.lexin.' + c for c in ('Entry', 'SilkCodec')]
        payload = b'dex\n' + b'\0'.join(('L' + c.replace('.', '/') + ';').encode() for c in classes)
        (self.project / 'fixture.dex').write_bytes(payload + b'\0silkToMp3')
        self.fixture_map = self.project / 'fixture.map'
        self.fixture_map.write_text('new mapping')
        home = root / 'jdk'
        (home / 'bin').mkdir(parents=True)
        for f in (home / 'bin/java', home / 'bin/javac', root / 'aapt2'):
            f.write_text(f'#!{sys.executable}\n' + DRIVER)
            f.chmod(0o755)
        for f in ('signer.jar', 'tools/r8.jar', 'libs/android-35.jar', 'libs/api-82-aliyun.jar', 'test.ks', 'anchor.salt'):
            p = root / f
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text('test fixture\n')
        self.env = dict(os.environ, PREFIX='', JAVA_HOME=str(home), AAPT2=str(root / 'aapt2'),
                        APKSIGNER_JAR=str(root / 'signer.jar'), WXMOD_DIR=str(root),
                        LEXIN_KEYSTORE=str(root / 'test.ks'), LEXIN_ANCHOR_SALT_FILE=str(root / 'anchor.salt'),
                        LEXIN_KS_PASS='test fixture', LEXIN_KEY_PASS='test fixture')
        self.old = {'lexin-1.7.33.apk': b'old apk', 'lexin.apk': b'old apk',
                    'mapping-1.7.33-82.txt': b'old mapping', 'SHA256SUMS': b'old hashes',
                    'lexin-1.7.22.apk': b'history', 'lexin-1.7.22.apk.idsig': b'history signature'}
        for name, data in self.old.items():
            (self.dist / name).write_bytes(data)

    def build(self, *flags, failure=''):
        return subprocess.run(['sh', str(self.project / 'build.sh'), *flags], cwd=self.tmp.name,
                              env=dict(self.env, MOCK_FAILURE=failure), text=True,
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=30)

    def snapshot(self):
        return {f.name: f.read_bytes() for f in self.dist.iterdir()}

    def assert_clean(self):
        self.assertFalse((self.project / '.tmp-build.lock').exists())
        self.assertFalse(list(self.dist.glob('.tmp-build.*')))

    def test_failures_preserve_all_outputs(self):
        for phase, marker in [('signature', '签名校验失败'), ('badging', '[7/7] verify'),
                              ('structure', 'APK 里有多余 native 条目')]:
            with self.subTest(phase=phase):
                run = self.build(failure=phase)
                self.assertNotEqual(run.returncode, 0, run.stdout)
                self.assertIn(marker, run.stdout)
                self.assertNotIn('DONE', run.stdout)
                self.assert_clean()
                self.assertEqual(self.snapshot(), self.old)

    def test_success_and_debug_isolation(self):
        run = self.build()
        self.assertEqual(run.returncode, 0, run.stdout)
        self.assert_clean()
        release = self.snapshot()
        self.assertNotEqual(release['lexin-1.7.33.apk'], self.old['lexin-1.7.33.apk'])
        self.assertEqual(release['lexin.apk'], release['lexin-1.7.33.apk'])
        with zipfile.ZipFile(self.dist / 'lexin.apk') as z:
            self.assertIn(b'versionCode=82', z.read('assets/build-info.txt'))
        for name in ('lexin-1.7.22.apk', 'lexin-1.7.22.apk.idsig'):
            self.assertEqual(release[name], self.old[name])
        self.fixture_map.write_text('debug mapping')
        run = self.build('--debug')
        self.assertEqual(run.returncode, 0, run.stdout)
        self.assert_clean()
        debug = self.snapshot()
        self.assertEqual(debug['mapping-1.7.33-82-debug.txt'], b'debug mapping')
        for name in set(release) - {'SHA256SUMS'}:
            self.assertEqual(debug[name], release[name])
        hashes = subprocess.run(['sha256sum', '-c', 'SHA256SUMS'], cwd=self.dist, check=True,
                                capture_output=True, text=True)
        self.assertIn('lexin-1.7.33-debug.apk: OK', hashes.stdout)

    def test_active_lock_is_not_removed(self):
        lock = self.project / '.tmp-build.lock'
        lock.mkdir()
        run = self.build()
        self.assertEqual(run.returncode, 8, run.stdout)
        self.assertTrue(lock.is_dir())
        self.assertEqual(self.snapshot(), self.old)

    def test_source_digest_covers_real_inputs_not_build_outputs(self):
        self.assertEqual(read_manifest_version(self.project / 'AndroidManifest.xml'), ('1.7.33', '82'))
        orig = source_digest(self.project)
        (self.dist / 'scratch').write_bytes(b'irrelevant')
        self.assertEqual(source_digest(self.project), orig)
        for rel in ('AndroidManifest.xml', 'res/values/strings.xml', 'proguard-rules.pro', 'libs/dexkit.jar'):
            with self.subTest(rel=rel):
                f = self.project / rel
                data = f.read_bytes()
                f.write_bytes(data + b'\n')
                self.assertNotEqual(source_digest(self.project)[0], orig[0])
                f.write_bytes(data)
                self.assertEqual(source_digest(self.project), orig)


if __name__ == '__main__':
    unittest.main(verbosity=2)

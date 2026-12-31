from io import BytesIO
from pathlib import Path
import re
import sys
import unittest
import warnings
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from check_distribution import DESCRIPTOR, RESOURCES, TEXTMATE, validate


def zipped(files):
    data = BytesIO()
    with ZipFile(data, "w") as archive:
        for name, content in files:
            archive.writestr(name, content)
    return data.getvalue()


def resources(directory):
    return {p.relative_to(directory).as_posix(): p.read_bytes() for p in directory.rglob("*") if p.is_file()}


class DistributionTest(unittest.TestCase):
    def setUp(self):
        self.files = {"dafny-plugin/textmate/" + name: data for name, data in resources(TEXTMATE).items()}
        self.jar = resources(RESOURCES)
        self.jar[DESCRIPTOR] = b"""<idea-plugin>
            <id>com.github.shuryak.dafny</id><name>Dafny Language</name><version>1.2.3</version>
            <actions><action class="com.github.shuryak.dafny.Action"/></actions>
        </idea-plugin>"""
        self.jar["com/github/shuryak/dafny/Action.class"] = b"stub"
        # The real LSP descriptor is packaged above, so stub whatever it registers.
        registered = re.findall(rb'"(com\.github\.shuryak\.dafny\.[\w.]+)"', self.jar["META-INF/dafny-lsp.xml"])
        self.assertIn(b"com.github.shuryak.dafny.lsp.DafnyLspProvider", registered)
        for name in registered:
            self.jar[name.decode().replace(".", "/") + ".class"] = b"stub"

    def archive(self, *extra):
        entries = [*self.files.items(), ("dafny-plugin/lib/plugin.jar", zipped(self.jar.items())), *extra]
        return BytesIO(zipped(entries))

    def test_complete_package(self):
        validate(self.archive(), "1.2.3")

    def test_stale_build(self):
        with self.assertRaisesRegex(ValueError, "version"):
            validate(self.archive(), "1.2.4")

    def test_wrong_public_name(self):
        self.jar[DESCRIPTOR] = self.jar[DESCRIPTOR].replace(b"Dafny Language", b"Dafny")
        with self.assertRaisesRegex(ValueError, "name"):
            validate(self.archive(), "1.2.3")

    def test_missing_registered_implementation(self):
        for name in ("Action", "lsp/DafnyLspProvider"):
            key = f"com/github/shuryak/dafny/{name}.class"
            data = self.jar.pop(key)
            with self.subTest(name=name), self.assertRaisesRegex(KeyError, name):
                validate(self.archive(), "1.2.3")
            self.jar[key] = data

    def test_tampered_grammar(self):
        self.files["dafny-plugin/textmate/syntaxes/Dafny.tmLanguage"] = b"stale"
        with self.assertRaisesRegex(ValueError, "Dafny.tmLanguage"):
            validate(self.archive(), "1.2.3")

    def test_missing_resource(self):
        for name in ("META-INF/dafny-lsp.xml", "icons/dafnyFile_dark.svg",
                     "fileTemplates/internal/Dafny Lemma.dfy.ft", "META-INF/licenses/jetbrains-toml-icon.txt"):
            data = self.jar.pop(name)
            with self.subTest(name=name), self.assertRaisesRegex(KeyError, name):
                validate(self.archive(), "1.2.3")
            self.jar[name] = data

    def test_ide_tests_cannot_ship_in_an_extra_jar(self):
        tests = zipped([("com/github/shuryak/dafny/ide/DafnyIdeSuite.class", b"stub")])
        with self.assertRaisesRegex(ValueError, "Test code"):
            validate(self.archive(("dafny-plugin/lib/ide-tests.jar", tests)), "1.2.3")

    def test_duplicate_and_unsafe_entries(self):
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with self.assertRaisesRegex(ValueError, "Duplicate"):
                validate(self.archive(next(iter(self.files.items()))), "1.2.3")
        with self.assertRaisesRegex(ValueError, "Unsafe"):
            validate(self.archive(("dafny-plugin/../extra", b"")), "1.2.3")

    def test_two_plugin_descriptors(self):
        with self.assertRaisesRegex(ValueError, "found 2"):
            validate(self.archive(("dafny-plugin/lib/old.jar", zipped(self.jar.items()))), "1.2.3")

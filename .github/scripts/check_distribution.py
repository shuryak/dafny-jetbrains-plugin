"""Check the exact ZIP that will be attached to a draft release."""
from io import BytesIO
from pathlib import Path
import re
from xml.etree import ElementTree
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
PLUGIN = "com.github.shuryak.dafny"
PLUGIN_NAME = "Dafny Language"
RESOURCES = ROOT / "src/main/resources"
TEXTMATE = ROOT / "src/main/textmate"
DESCRIPTOR = "META-INF/plugin.xml"


def check_entries(archive):
    names = archive.namelist()
    if len(set(names)) != len(names):
        raise ValueError("Duplicate archive entry")
    for name in names:
        if name.startswith("/") or "\\" in name or ".." in name.split("/"):
            raise ValueError(f"Unsafe entry {name}")
    broken = archive.testzip()
    if broken:
        raise ValueError(f"Corrupt entry {broken}")


def check_resources(archive, source, prefix=""):
    for path in source.rglob("*"):
        if path.is_file() and not path.name.startswith("."):
            name = prefix + path.relative_to(source).as_posix()
            if name != DESCRIPTOR and archive.read(name) != path.read_bytes():
                raise ValueError(f"Resource differs from source: {name}")


def check_plugin(jar, version):
    descriptor = ElementTree.fromstring(jar.read(DESCRIPTOR))
    if descriptor.findtext("id") != PLUGIN or descriptor.findtext("version") != version:
        raise ValueError("Incorrect plugin id or version")
    # Marketplace takes the public name from every uploaded descriptor.
    if descriptor.findtext("name") != PLUGIN_NAME:
        raise ValueError("Incorrect plugin name")
    check_resources(jar, RESOURCES)
    for xml in (descriptor, ElementTree.fromstring(jar.read("META-INF/dafny-lsp.xml"))):
        for element in xml.iter():
            for key in ("implementation", "instance", "implementationClass", "class", "factoryClass", "topic"):
                value = element.get(key, "")
                if value.startswith(PLUGIN + "."):
                    jar.getinfo(value.replace(".", "/") + ".class")


def validate(path, version):
    with ZipFile(path) as archive:
        check_entries(archive)
        check_resources(archive, TEXTMATE, "dafny-plugin/textmate/")
        plugins = 0
        for name in archive.namelist():
            if not name.startswith("dafny-plugin/"):
                raise ValueError(f"Unexpected top-level entry {name}")
            if not name.endswith(".jar"):
                continue
            if not name.startswith("dafny-plugin/lib/"):
                raise ValueError(f"Unexpected JAR {name}")
            with ZipFile(BytesIO(archive.read(name))) as jar:
                check_entries(jar)
                for entry in jar.namelist():
                    if entry.startswith("com/github/shuryak/dafny/") and (
                        "/ide/" in entry or entry.endswith("Test.class")
                    ):
                        raise ValueError(f"Test code in release: {entry}")
                if DESCRIPTOR in jar.namelist():
                    plugins += 1
                    check_plugin(jar, version)
        if plugins != 1:
            raise ValueError(f"Expected one plugin JAR, found {plugins}")


if __name__ == "__main__":
    properties = (ROOT / "gradle.properties").read_text()
    version, = re.findall(r"^version=(\d+\.\d+\.\d+)$", properties, re.MULTILINE)
    validate(ROOT / f"build/distributions/dafny-plugin-{version}.zip", version)
    print(f"version={version}")

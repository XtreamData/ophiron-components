"""The files of a component package of classic components (a folder per component: its _java.xml, templates, messages
and icon), as published for Talaxie or Talend Studio by their authors.

The package definition's "classic" section names where they come from, at a fixed commit, and which components:

    "classic": {"source": "https://github.com/<owner>/<repo>", "commit": "<sha>", "components": ["tSambaPut", ...],
                "licence": "LICENSE"}

The package holds components/<name>/ (every file of each folder), catalog.json and icons.json (the studio's specs and
icons, made here), and licenses/ (the source's licence). Libraries the specs import from Maven are downloaded by the
build service when a job is built; jars in a component's folder go into libs/ at their Maven coordinate. A library a
spec names at a coordinate no public repository has (Talend's org.talend.libraries ones) is carried in libs/, taken
from where the package definition says, checked by its SHA-256:

    "libraries": [{"coordinate": "mvn:org.talend.libraries/jakarta-oro-2.0.8/6.0.0/jar",
                   "from": "https://repo1.maven.org/maven2/oro/oro/2.0.8/oro-2.0.8.jar", "sha256": "..."}]

Ophiron's own classic components live in the component's folder of this repository instead ("local": true, no source
or commit); their build (below) runs in that folder.

Components whose folders are made by their project's build (their jars, and specs naming them) say how:

    "build": {"command": ["mvn", "-B", "install", "-DskipTests", "-Dcustom_component_folder={out}"]}

run in the source; {out} is an empty folder the build writes the components' folders in, taken instead of the source's.

Components can be given their place in the palette ("families"): "Ophiron/<group>/<folder>" names it (Ophiron Web Studio
0.54.2 and later), and a Talaxie Studio family after it is where older studios put them
("families": ["Ophiron/Processing/JSON", "Processing/JSON"]); the components keep theirs in their own folders.

Fixes Ophiron makes to them are patches in the component's folder ("patches": ["patches/x.patch"]), applied to the
source in that order; each says what it fixes.
"""
import hashlib
import urllib.request
import os
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import classic_catalog  # noqa: E402

COMPONENTS = "components/"
DEFAULT_GROUP, DEFAULT_VERSION = "org.talend.libraries", "6.0.0-SNAPSHOT"


def fetch(source, commit, into):
    """The source at the commit, without history."""
    subprocess.run(["git", "init", "-q", into], check=True)
    subprocess.run(["git", "-C", into, "remote", "add", "origin", source], check=True)
    subprocess.run(["git", "-C", into, "fetch", "-q", "--depth", "1", "origin", commit], check=True)
    subprocess.run(["git", "-C", into, "checkout", "-q", "FETCH_HEAD"], check=True)


def coordinate(mvn, module):
    """Where a jar goes: its MVN coordinate, or the one Studio gives a jar named only by file."""
    if mvn and mvn.startswith("mvn:"):
        p = mvn[4:].split("!")[-1].split("/")
        return p[0], p[1], p[2], (p[3] if len(p) > 3 and p[3] else "jar"), (p[4] if len(p) > 4 else None)
    if module and module.endswith(".jar"):
        return DEFAULT_GROUP, module[:-4], DEFAULT_VERSION, "jar", None
    return None


def package_files(batch, folder):
    """{path in the zip: bytes}, the specs and the icons."""
    c = batch["classic"]
    files, specs, icons = {}, {}, {}
    with tempfile.TemporaryDirectory() as tmp:
        src = os.path.join(tmp, "src")
        if c.get("local"):
            shutil.copytree(folder, src, ignore=shutil.ignore_patterns("target"))
        else:
            fetch(c["source"], c["commit"], src)
        for patch in c.get("patches", []):
            subprocess.run(["git", "-C", src, "apply", "--whitespace=nowarn", os.path.join(folder, patch)], check=True)
        lic_src = src
        if c.get("build"):
            out = os.path.join(tmp, "out")
            os.makedirs(out)
            subprocess.run([a.replace("{out}", out) for a in c["build"]["command"]], cwd=src, check=True)
            src = out
        for name in c["components"]:
            cdir = os.path.join(src, name)
            spec_file = os.path.join(cdir, name + "_java.xml")
            if not os.path.isfile(spec_file):
                sys.exit(f"{name}: no {name}_java.xml in {c.get('source', folder)} at {c.get('commit', 'this checkout')}")
            jars = {}
            for imp in ET.parse(spec_file).getroot().iter("IMPORT"):
                module = imp.get("MODULE") or ""
                if module and os.path.isfile(os.path.join(cdir, module)):
                    jars[module] = coordinate(imp.get("MVN"), module)
            for root, _, names in os.walk(cdir):
                for n in names:
                    full = os.path.join(root, n)
                    rel = os.path.relpath(full, cdir).replace(os.sep, "/")
                    if rel in jars and jars[rel]:
                        g, a, v, t, cl = jars[rel]
                        files[f"libs/{g.replace('.', '/')}/{a}/{v}/{a}-{v}{'-' + cl if cl else ''}.{t}"] = open(full, "rb").read()
                    else:
                        files[f"{COMPONENTS}{name}/{rel}"] = open(full, "rb").read()
            spec, icon = classic_catalog.parse_component(cdir)
            if c.get("families"):
                spec["families"] = c["families"]
            if name in c.get("schemaPerLink", []):
                # each output link has its own columns (Ophiron Web Studio 0.71.0 and later)
                spec["schemaPerLink"] = True
            if name in c.get("cdc", {}):
                # a change data capture component: what the studio shows for it (notes, Check CDC setup, bookmark);
                # see the README's "A CDC component for another database"
                spec["cdc"] = c["cdc"][name]
            specs[name] = spec
            if icon:
                icons[name] = icon
        for lib in c.get("libraries", []):
            data = urllib.request.urlopen(lib["from"], timeout=60).read()
            if hashlib.sha256(data).hexdigest() != lib["sha256"]:
                sys.exit(f"{lib['from']} is not the file expected (SHA-256)")
            g, a, v, t, cl = coordinate(lib["coordinate"], None)
            files[f"libs/{g.replace('.', '/')}/{a}/{v}/{a}-{v}{'-' + cl if cl else ''}.{t}"] = data
        lic = c.get("licence")
        if lic:
            files["licenses/" + re.sub(r"[^A-Za-z0-9._-]", "_", batch["id"] + "-" + os.path.basename(lic))] = open(os.path.join(lic_src, lic), "rb").read()
    return files, specs, icons

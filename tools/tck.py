"""The files of a component package of Talend Component Kit components (taken from Ophiron Web Studio's
builder/studio/tck.py, which does the same for the Kit components of the Talaxie sources).

The component's Maven project (the package definition's "build": its folder) is built, its catalog made from the .car
just built (tools/tck-catalog). The package holds:

  tck/<plugin>.json                        the catalog: what the build service builds the components from
  libs/                                    the .car's Maven repository (the component and the libraries it brings)
  plugins/org.talend.sdk.component.studio-integration/tacokit/jet_stub/
                                           Talaxie's generic Component Kit templates
  catalog.json, icons.json                 the studio's specs and icons for the components

The studio's spec of a Component Kit component has the usual fields (name, families, connectors, a schema setting)
and a "tck" section the settings panel reads: the settings by path (label, kind, list items, default, checks, the
rule that shows them) and the layout of the Basic and Advanced tabs as groups of rows.
"""
import base64
import glob
import json
import os
import re
import subprocess
import sys
import tempfile
import zipfile

INTEGRATION = "org.talend.sdk.component.studio-integration"
JET_STUB = "tdi-studio-se/main/plugins/" + INTEGRATION + "/jet_stub"
SCOPE = "studio.component"  # where the studio uses the components, as Talaxie Studio says it to their rules
TRIGGERS = [{"t": "SUBJOB_OK", "mi": "1"}, {"t": "SUBJOB_ERROR", "mi": "1"}, {"t": "COMPONENT_OK"}, {"t": "COMPONENT_ERROR"}, {"t": "RUN_IF"}]


REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))


def package_files(studio, batch, here):
    """The package's files besides package.json: {path in the zip: bytes}, and the studio specs and icons."""
    t = batch["tck"]
    car_path, catalog = build_own(t, here)
    car_bytes = open(car_path, "rb").read()
    files = {}
    # Read columns from file: the class of the plugin that lists a file's columns, per component (the build service calls it)
    columns = {n: info["columns"] for n, info in t["components"].items() if info.get("columns")}
    extra = {"connection": t.get("connection", False)}
    if columns:
        extra["columns"] = columns
    files["tck/" + t["catalog"]] = json.dumps(dict(catalog, **extra), indent=1).encode()
    car = zipfile.ZipFile(car_path)
    jars = {}
    for n in car.namelist():
        if n.startswith("MAVEN-INF/repository/") and n.endswith(".jar"):
            files["libs/" + n[len("MAVEN-INF/repository/"):]] = car.read(n)
            jars[n] = car.read(n)
    stub = os.path.join(studio, JET_STUB)
    if not os.path.isdir(stub):
        sys.exit(f"tck: {JET_STUB} is not in the Talaxie Studio checkout")
    for root, _, names in os.walk(stub):
        for n in names:
            full = os.path.join(root, n)
            rel = os.path.relpath(full, stub).replace(os.sep, "/")
            files[f"plugins/{INTEGRATION}/tacokit/jet_stub/{rel}"] = open(full, "rb").read()
    plugin = catalog["plugin"].split(":")
    jar = jars.get(f"MAVEN-INF/repository/{plugin[0].replace('.', '/')}/{plugin[1]}/{plugin[2]}/{plugin[1]}-{plugin[2]}.jar")
    specs, icons = studio_specs(catalog, t, zipfile.ZipFile(__import__("io").BytesIO(jar)) if jar else None)
    return files, specs, icons


def build_own(t, here):
    """A plugin of Ophiron's own: built with Maven (its tests run), and its catalog made from the .car (tools/tck-catalog)."""
    project = os.path.join(REPO, t["build"])
    subprocess.run(["mvn", "-B", "-q", "-f", os.path.join(project, "pom.xml"), "clean", "package"], check=True)
    cars = glob.glob(os.path.join(project, "target", "*.car"))
    if len(cars) != 1:
        sys.exit(f"tck: {t['build']} made {len(cars)} .car files")
    tool = os.path.join(REPO, "tools", "tck-catalog")
    cp_file = os.path.join(tool, "target", "classpath.txt")
    subprocess.run(["mvn", "-B", "-q", "-f", os.path.join(tool, "pom.xml"), "compile", "dependency:build-classpath",
                    "-Dmdep.outputFile=" + cp_file], check=True)
    with tempfile.TemporaryDirectory() as tmp:
        with zipfile.ZipFile(cars[0]) as z:
            for n in z.namelist():
                if n.startswith("MAVEN-INF/repository/") and not n.endswith("/"):
                    dest = os.path.join(tmp, "repo", n[len("MAVEN-INF/repository/"):])
                    os.makedirs(os.path.dirname(dest), exist_ok=True)
                    with open(dest, "wb") as f:
                        f.write(z.read(n))
        out = os.path.join(tmp, "catalog.json")
        cp = os.path.join(tool, "target", "classes") + os.pathsep + open(cp_file).read().strip()
        subprocess.run(["java", "-cp", cp, "com.pantondata.ophiron.tck.TckCatalog", cars[0], os.path.join(tmp, "repo"),
                        os.path.join(here, "runtime.txt"), out], check=True)
        catalog = json.load(open(out))
    return cars[0], catalog


# ---------------------------------------------------------------- the studio's specs

def studio_specs(catalog, t, jar):
    """The studio's specs of the package's components, and their icons."""
    specs, icons = {}, {}
    by_name = {c["name"]: c for c in catalog["components"]}
    for studio_name, info in t["components"].items():
        if info.get("virtual") == "connection":
            spec = virtual(studio_name, by_name, info, t, "connection")
        elif info.get("virtual") == "close":
            spec = virtual(studio_name, by_name, info, t, "close")
        else:
            c = by_name[info["name"]]
            spec = component_spec(studio_name, c, info, t)
        specs[studio_name] = spec
        icon = info.get("icon")
        if jar and icon:
            data = svg_fixed(jar.read(f"icons/{icon}.svg"))
            icons[studio_name] = "data:image/svg+xml;base64," + base64.b64encode(data).decode()
    return specs, icons


def svg_fixed(data):
    """The icon without its empty clip paths. A clip path with no shape hides everything it clips: newjdbc's JDBCSP.svg
    (tJDBCSP) has two around its whole drawing, so it showed blank."""
    s = data.decode("utf-8")
    empty = re.findall(r'<clipPath id="([^"]+)"[^>]*>\s*</clipPath>', s)
    if not empty:
        return data
    for i in empty:
        s = s.replace(f' clip-path="url(#{i})"', "")
    s = re.sub(r'<clipPath id="[^"]+"[^>]*>\s*</clipPath>\s*', "", s)
    return s.encode("utf-8")


def component_spec(studio_name, c, info, t):
    params, main, advanced = settings(c["parameters"], SCOPE)
    flows = connectors(c, info)
    spec = {
        "name": studio_name,
        "version": str(c["version"]),
        "status": "",
        "startable": "true" if info.get("startable", c["kind"] != "processor") else "false",
        "author": t.get("author", "Talaxie"),
        "families": [t["family"]],
        "longName": info["longName"],
        "connectors": flows,
        "basic": schema_params(c, flows),
        "advanced": [],
        "tck": {"family": c["family"], "name": c["name"], "kind": c["kind"], "scope": SCOPE, "params": params, "main": main, "advanced": advanced,
                "connection": t.get("connection", False)},
    }
    if info.get("columns"):
        # Read columns from file, next to this setting
        spec["tck"]["columns"] = info["columns"]["setting"]
    if info.get("returns"):
        spec["ret"] = info["returns"]
    return spec


def virtual(studio_name, by_name, info, t, kind):
    """tJDBCConnection, tJDBCClose: made from the plugin's connection service, its settings those of the datastore."""
    connection_scope = SCOPE + ".connection"
    if kind == "connection":
        # the datastore as the connection component has it: configuration.<field>
        source = by_name[info["from"]]
        store = find_store(source["parameters"])
        rebased = rebase(store, store["path"], "configuration")
        params, main, advanced = settings([rebased], connection_scope)
    else:
        params, main, advanced = {}, [], []
    return {
        "name": studio_name,
        "version": "1",
        "status": "",
        "startable": "true",
        "author": "Talaxie",
        "families": [t["family"]],
        "longName": info["longName"],
        "connectors": [{"t": "FLOW", "mi": "0", "mo": "0"}] + TRIGGERS,
        "basic": [],
        "advanced": [],
        "tck": {"family": t["tckFamily"], "name": kind.capitalize(), "kind": kind, "scope": connection_scope, "params": params, "main": main, "advanced": advanced},
    }


def find_store(ps):
    for p in ps:
        if p["metadata"].get("tcomp::configurationtype::type") == "datastore":
            return p
        r = find_store(p.get("nested", []))
        if r:
            return r
    return None


def rebase(p, old, new):
    """The datastore's settings under another root (configuration.dataSet.dataStore.x becomes configuration.x)."""
    q = dict(p)
    q["path"] = new + p["path"][len(old):]
    if "nested" in p:
        q["nested"] = [rebase(n, old, new) for n in p["nested"]]
    return q


def connectors(c, info):
    """The links a component takes and gives, as Talaxie Studio makes them: Main in and out, a reject output, triggers."""
    out = []
    ins = 1 if c["inputs"] else 0
    main_out = 1 if "__default__" in c["outputs"] else 0
    out.append({"t": "FLOW", "mi": str(ins), "mo": str(main_out)})
    if "reject" in c["outputs"]:
        out.append({"t": "FLOW", "n": "reject", "mi": "0", "mo": "1", "color": "FF0000", "l": "Rejects"})
    out.append({"t": "ITERATE", "mi": "1", "mo": "1"} if c["kind"] == "input" else {"t": "ITERATE", "mi": "0", "mo": "0"})
    return out + TRIGGERS


def schema_params(c, flows):
    """The Schema tab: the main schema, and the reject one (the main columns with errorCode and errorMessage)."""
    if not any(f["t"] == "FLOW" and (f.get("mi") != "0" or f.get("mo") != "0") for f in flows):
        return []
    out = [{"n": "SCHEMA", "f": "SCHEMA_TYPE", "l": "Schema"}]
    if any(f.get("n") == "reject" for f in flows):
        out.append({"n": "SCHEMA_REJECT", "f": "SCHEMA_TYPE", "ctx": "reject", "l": "Reject schema",
                    "cols": [{"n": "errorCode", "t": "String", "len": 255}, {"n": "errorMessage", "t": "String", "len": 255}]})
    return out


# ---------------------------------------------------------------- settings and layout

def settings(roots, scope):
    """The settings by path, and the Basic (Main) and Advanced layouts as groups of rows of paths."""
    params = {}
    for r in roots:
        collect(r, params, None)
    main = layout(roots, "Main")
    advanced = layout(roots, "Advanced")
    return params, main, advanced


def is_schema(p):
    return p["type"] == "ARRAY" and any(n["name"] == "talendType" for n in p.get("nested", []))


def collect(p, params, parent):
    md = p["metadata"]
    if p["type"] == "OBJECT":
        for n in p.get("nested", []):
            collect(n, params, p)
        return
    if is_schema(p):
        return
    s = {"t": p["type"], "l": p.get("displayName") or p["name"]}
    for k_in, k_out in (("placeholder", "ph"), ("documentation", "doc")):
        if p.get(k_in):
            s[k_out] = p[k_in]
    if p.get("proposals"):
        s["items"] = [[v, l] for v, l in p["proposals"].items()]
    default = md.get("tcomp::ui::defaultvalue::value", p.get("default"))
    if default is not None:
        s["def"] = default
    if md.get("tcomp::validation::required") == "true":
        s["req"] = True
    for k in ("min", "max"):
        if f"tcomp::validation::{k}" in md:
            s[k] = md[f"tcomp::validation::{k}"]
    if md.get("tcomp::ui::credential") == "true":
        s["cred"] = True
    if md.get("tcomp::ui::code::value"):
        s["code"] = md["tcomp::ui::code::value"]
    if md.get("tcomp::action::suggestions"):
        s["sugg"] = md["tcomp::action::suggestions"]
    cond = condition(p)
    if cond:
        s["if"] = cond
    if p["type"] == "ARRAY":
        nested = p.get("nested", [])
        item_prefix = p["path"] + "[${index}]"
        if len(nested) == 1 and nested[0]["path"] == item_prefix and nested[0]["type"] != "OBJECT":
            s["cols"] = [column(nested[0], "")]
        else:
            fields = nested
            if len(nested) == 1 and nested[0]["type"] == "OBJECT":
                fields = nested[0].get("nested", [])
            s["cols"] = [column(f, f["name"]) for f in fields if f["type"] != "OBJECT"]
    params[p["path"]] = s


def column(f, key):
    c = {"k": key, "t": f["type"], "l": f.get("displayName") or f["name"] or "Value"}
    if f.get("proposals"):
        c["items"] = [[v, l] for v, l in f["proposals"].items()]
    if f.get("default") is not None:
        c["def"] = f["default"]
    return c


def condition(p):
    """The component's rule for showing the setting: {op, terms: [{target, values, negate, strategy}]}, targets as paths."""
    md = p["metadata"]
    terms = []
    i = 0
    while True:
        suffix = "" if i == 0 and "tcomp::condition::if::target" in md else f"::{i}"
        target = md.get("tcomp::condition::if::target" + suffix)
        if target is None:
            break
        terms.append({
            "target": target if target == "ui.scope" else resolve(p["path"], target),
            "values": md.get("tcomp::condition::if::value" + suffix, "").split(","),
            "negate": md.get("tcomp::condition::if::negate" + suffix) == "true",
            "strategy": md.get("tcomp::condition::if::evaluationStrategy" + suffix, "DEFAULT"),
        })
        if suffix == "":
            break
        i += 1
    if not terms:
        return None
    return {"op": md.get("tcomp::condition::ifs::operator", "AND"), "terms": terms}


def resolve(path, target):
    """A rule's target as a path: a name is a sibling; ../ goes up from the setting itself (../x = a sibling too)."""
    base = path.split(".")
    if target.startswith("../"):
        while target.startswith("../"):
            base = base[:-1]
            target = target[3:]
        return ".".join(base + [target])
    return ".".join(base[:-1] + [target])


def layout(roots, tab):
    """The tab's groups: Connection (the datastore), Table / Query (the dataset), Options (the rest), in that order."""
    groups = {}
    order = []

    def group(key, title):
        if key not in groups:
            groups[key] = {"g": title, "rows": []}
            order.append(key)
        return groups[key]

    def render(obj, current):
        md = obj["metadata"]
        lay = md.get(f"tcomp::ui::gridlayout::{tab}::value")
        children = {n["name"]: n for n in obj.get("nested", [])}
        if lay is None:
            if tab != "Main":
                return
            rows = [[n] for n in children]
        else:
            rows = [r.split(",") for r in lay.split("|") if r]
        for row in rows:
            line = []
            for name in row:
                ch = children.get(name)
                if ch is None or is_schema(ch):
                    continue
                if ch["type"] == "OBJECT":
                    kind = ch["metadata"].get("tcomp::configurationtype::type")
                    if kind == "datastore":
                        render(ch, group("connection", "Connection"))
                    elif kind == "dataset":
                        names = {n["name"] for n in ch.get("nested", [])}
                        title = "Table and query" if {"tableName", "sqlQuery"} <= names else "Query" if "sqlQuery" in names else "Table"
                        render(ch, group("dataset", title))
                    else:
                        render(ch, current)
                    continue
                line.append(ch["path"])
            if line:
                current["rows"].append(line)

    for r in roots:
        # the connection component's own settings are the datastore's
        if r["metadata"].get("tcomp::configurationtype::type") == "datastore":
            render(r, group("connection", "Connection"))
        else:
            render(r, group("options", "Options"))
    keys = [k for k in ("connection", "dataset", "options") if k in groups and groups[k]["rows"]] + \
        [k for k in order if k not in ("connection", "dataset", "options") and groups[k]["rows"]]
    return [groups[k] for k in keys]

#!/usr/bin/env python3
"""The studio's specs of classic components (a _java.xml, its messages and icon), as Ophiron Web Studio's catalog has
them (taken from its tools/build_catalog.py): the settings panel, the connectors, the global variables and the icon."""
import base64
import json
import os
import re
import sys
import xml.etree.ElementTree as ET


def returns_of(root):
    """The component's global variables (RETURNS): [name, Java type, when set (AFTER, FLOW...)]."""
    out = []
    for r in root.findall("RETURNS/RETURN"):
        n = r.get("NAME")
        if n:
            out.append([n, (r.get("TYPE") or "id_Object").replace("id_", ""), r.get("AVAILABILITY") or "AFTER"])
    return out


def read_properties(path):
    """Minimal Java .properties reader (handles escapes and line continuations)."""
    props = {}
    if not os.path.exists(path):
        return props
    with open(path, encoding="latin-1") as fh:
        raw = fh.read()
    lines = raw.splitlines()
    buf = ""
    for line in lines:
        line = line.lstrip() if not buf else line.lstrip()
        if not buf and (not line or line[0] in "#!"):
            continue
        # continuation: odd number of trailing backslashes
        stripped = line.rstrip("\r")
        trailing = len(stripped) - len(stripped.rstrip("\\"))
        if trailing % 2 == 1:
            buf += stripped[:-1]
            continue
        buf += stripped
        m = re.match(r"((?:\\.|[^=:\s\\])+)\s*[=:\s]\s*(.*)$", buf, re.S)
        if m:
            k, v = m.group(1), m.group(2)
            props[unescape(k)] = unescape(v)
        buf = ""
    return props


def unescape(s):
    def rep(m):
        c = m.group(1)
        if c.startswith("u"):
            try:
                return chr(int(c[1:], 16))
            except ValueError:
                return c
        return {"n": "\n", "t": "\t", "r": "\r", "f": "\f"}.get(c, c)

    return re.sub(r"\\(u[0-9a-fA-F]{4}|.)", rep, s)


def attrs(el, mapping):
    out = {}
    for src, dst in mapping.items():
        v = el.get(src)
        if v is not None and v != "":
            out[dst] = v
    return out


def parse_items(items_el, pname, msgs):
    res = []
    for it in items_el.findall("ITEM"):
        name = it.get("NAME")
        d = {"n": name}
        d.update(attrs(it, {"VALUE": "v", "FIELD": "f", "SHOW_IF": "sif",
                            "NOT_SHOW_IF": "nsif", "DEFAULT": "d"}))
        label = msgs.get(f"{pname}.ITEM.{name}")
        if label and label != name:
            d["l"] = label
        sub = it.find("ITEMS")
        if sub is not None:
            d["items"] = parse_items(sub, f"{pname}.ITEM.{name}", msgs)
        res.append(d)
    return res


def parse_param(p, msgs):
    name = p.get("NAME")
    d = {"n": name, "f": p.get("FIELD", "")}
    d.update(attrs(p, {
        "NUM_ROW": "r", "SHOW_IF": "sif", "NOT_SHOW_IF": "nsif", "GROUP": "g",
        "REQUIRED": "req", "READONLY": "ro", "NB_LINES": "nb",
        "REPOSITORY_VALUE": "repo", "FILTER": "filter", "CONTEXT": "ctx",
    }))
    if p.get("SHOW") == "false":
        d["hidden"] = True
    label = msgs.get(f"{name}.NAME")
    if label:
        d["l"] = label
    defs = []
    for de in p.findall("DEFAULT"):
        txt = (de.text or "").strip()
        dd = {"v": txt}
        if de.get("IF"):
            dd["if"] = de.get("IF")
        if txt or de.get("IF"):
            defs.append(dd)
    if defs:
        d["def"] = defs
    # a schema of another connector (REJECT...) is the main schema plus these columns (errorCode, errorMessage)
    # a fixed schema (tLogCatcher) is these columns; one with several tables (TABLE IF=...) is the first whose condition holds
    if d["f"] == "SCHEMA_TYPE":
        def columns(table):
            cols = []
            for col in table.findall("COLUMN"):
                c = {"n": col.get("NAME"), "t": (col.get("TYPE") or "id_String").replace("id_", "", 1)}
                if col.get("LENGTH"):
                    c["len"] = int(col.get("LENGTH"))
                cols.append(c)
            return cols
        tables = p.findall("TABLE")
        if len(tables) > 1 and any(t.get("IF") for t in tables):
            d["tables"] = [{**({"if": t.get("IF")} if t.get("IF") else {}), "cols": columns(t)} for t in tables]
            plain = [t for t in tables if not t.get("IF")]
            cols = columns(plain[0] if plain else tables[0])
        else:
            cols = [c for t in tables for c in columns(t)]
        if cols:
            d["cols"] = cols
    items = p.find("ITEMS")
    if items is not None:
        d["items"] = parse_items(items, name, msgs)
        if items.get("DEFAULT"):
            d["idef"] = items.get("DEFAULT")
        if items.get("BASED_ON_SCHEMA") == "true":
            d["schemaBased"] = True
    return d


def parse_component(cdir):
    name = os.path.basename(cdir)
    xml_path = os.path.join(cdir, f"{name}_java.xml")
    if not os.path.exists(xml_path):
        return None, None
    try:
        root = ET.parse(xml_path).getroot()
    except ET.ParseError as e:
        print(f"skip {name}: {e}", file=sys.stderr)
        return None, None
    msgs = read_properties(os.path.join(cdir, f"{name}_messages.properties"))
    hdr = root.find("HEADER")
    spec = {"name": name}
    if hdr is not None:
        spec.update(attrs(hdr, {"VERSION": "version", "STATUS": "status",
                                "STARTABLE": "startable", "AUTHOR": "author"}))
    spec["families"] = [f.text.strip() for f in root.findall("FAMILIES/FAMILY") if f.text]
    if msgs.get("LONG_NAME"):
        spec["longName"] = msgs["LONG_NAME"]
    conns = []
    for c in root.findall("CONNECTORS/CONNECTOR"):
        cd = attrs(c, {"CTYPE": "t", "NAME": "n", "MAX_INPUT": "mi", "MAX_OUTPUT": "mo",
                       "MIN_INPUT": "mni", "MIN_OUTPUT": "mno", "COLOR": "color",
                       "LINE_STYLE": "ls", "SHOW_IF": "sif", "NOT_SHOW_IF": "nsif"})
        lab = msgs.get(f"{c.get('NAME')}.LINK") if c.get("NAME") else None
        if lab:
            cd["l"] = lab
        conns.append(cd)
    spec["connectors"] = conns
    rets = returns_of(root)
    if rets:
        spec["ret"] = rets
    spec["basic"] = [parse_param(p, msgs) for p in root.findall("PARAMETERS/PARAMETER")]
    spec["advanced"] = [parse_param(p, msgs) for p in root.findall("ADVANCED_PARAMETERS/PARAMETER")]
    # group labels, if the component defines any
    groups = {}
    for p in spec["basic"] + spec["advanced"]:
        g = p.get("g")
        if g and g not in groups:
            groups[g] = msgs.get(f"{g}.NAME") or g.replace("_", " ").title()
    if groups:
        spec["groups"] = groups

    icon = None
    svg = os.path.join(cdir, f"{name}_icon32.svg")
    png = os.path.join(cdir, f"{name}_icon32.png")
    if os.path.exists(svg):
        with open(svg, "rb") as fh:
            data = fh.read()
        data = re.sub(rb"&#xD;", b"", data)
        data = re.sub(rb">\s+<", b"><", data)
        icon = "data:image/svg+xml;base64," + base64.b64encode(data).decode()
    elif os.path.exists(png):
        with open(png, "rb") as fh:
            icon = "data:image/png;base64," + base64.b64encode(fh.read()).decode()
    return spec, icon


def main():
    out_dir, dirs = sys.argv[1], sys.argv[2:]
    os.makedirs(out_dir, exist_ok=True)
    specs, icons = {}, {}
    for d in dirs:
        for name in sorted(os.listdir(d)):
            cdir = os.path.join(d, name)
            if not os.path.isdir(cdir) or name in specs:
                continue
            spec, icon = parse_component(cdir)
            if spec:
                specs[name] = spec
                if icon:
                    icons[name] = icon
    with open(os.path.join(out_dir, "components.json"), "w") as fh:
        json.dump(specs, fh, separators=(",", ":"), ensure_ascii=False)
    with open(os.path.join(out_dir, "icons.json"), "w") as fh:
        json.dump(icons, fh, separators=(",", ":"))
    print(f"{len(specs)} components, {len(icons)} icons")


if __name__ == "__main__":
    main()

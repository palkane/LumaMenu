#!/usr/bin/env python3
"""One-shot conversion of LumaMenu layout files to format 4.

Usage: convert_format4.py [--check] FILE...   (needs ruamel.yaml; rewrites each file in place)

Format 4: kind as the element key, at/layer, size, elements, area, on-open/on-close, session/data,
click/double-click/hint/passive, and the renamed actions (page:, home, run:, run-here:, say:, play:, stop:).
Positions of schema 1/2 files are moved to the canvas top-left origin. Variable y offsets of schema 1 files
count downwards afterwards; the names of those variables are printed so their producers can be changed.
"""
import sys
from ruamel.yaml import YAML
from ruamel.yaml.comments import CommentedMap, CommentedSeq

yaml = YAML()
yaml.preserve_quotes = True
yaml.width = 4096
yaml.indent(mapping=2, sequence=4, offset=2)

ACTIONS = [("command-in-place:", "run-here:"), ("command:", "run:"), ("open:", "page:"), ("tell:", "say:"),
           ("animate:", "play:"), ("stop-animation:", "stop:")]
TEXTUAL = {"text", "button", "tab"}
COLORED = {"rectangle": "rect", "frame": "frame", "line": "line"}
THEMED = {"panel", "card", "badge"}
RENAMED = {"scale": "zoom", "rotation": "turn", "visible-if": "show-if", "tooltip": "hint", "alignment": "align",
           "line-width": "wrap", "max-lines": "lines", "opacity": "alpha", "item-model": "model", "style": "look",
           "variant": "tone"}
KEPT = {"thickness", "header", "selected", "icon", "icon-size", "profile", "tints", "font", "dim", "tintable",
        "permission", "color"}


class Problem(Exception):
    pass


def num(value):
    value = float(value)
    if value.is_integer():
        return int(value)
    return value


def flow(items):
    seq = CommentedSeq(items)
    seq.fa.set_flow_style()
    return seq


def action(text):
    stripped = str(text).strip()
    if stripped == "return":
        return "home"
    for old, new in ACTIONS:
        if stripped.startswith(old):
            return new + stripped[len(old):]
    return text


def actions(value):
    if value is None:
        return None
    if isinstance(value, list):
        for i, item in enumerate(value):
            value[i] = type(item)(action(item)) if isinstance(item, str) and action(item) != item else item
        return value
    converted = action(value)
    return type(value)(converted) if converted != value and isinstance(value, str) else value


def gestures(value):
    """Old actions (string, list or {all, left, single, double}) to (click, double-click)."""
    if not isinstance(value, dict):
        return actions(value), None
    if {"single", "double"} & set(value):
        return actions(value.get("single")), actions(value.get("double"))
    merged = []
    for key in ("all", "left"):
        part = value.get(key)
        if part is None:
            continue
        merged.extend(part if isinstance(part, list) else [part])
    return actions(CommentedSeq(merged) if len(merged) != 1 else merged[0]), None


def comment_of(mapping, key):
    return mapping.ca.items.get(key) if hasattr(mapping, "ca") else None


class Moved:
    """A comment taken from inside a nested mapping that the conversion folds away."""
    def __init__(self, token):
        self.token = token


def inner(mapping, key=None):
    """The comment on {@code key} (default: the last key) of a nested mapping, as a Moved, or None."""
    if not hasattr(mapping, "ca") or not mapping:
        return None
    key = key if key is not None else list(mapping)[-1]
    token = mapping.ca.items.get(key)
    return Moved(token) if token else None


def rebuild(mapping, entries):
    """Replaces the mapping's content in place (aliases stay shared); entries: (key, value, old key, Moved or None)."""
    comments = dict(mapping.ca.items)
    mapping.clear()
    mapping.ca.items.clear()
    for key, value, old in entries:
        mapping[key] = value
        if isinstance(old, Moved):
            mapping.ca.items[key] = old.token
        elif old is not None and old in comments:
            mapping.ca.items[key] = comments[old]


class Converter:
    def __init__(self, path):
        self.path = path
        self.seen = {}
        self.flipped = set()
        self.notes = []

    def coordinates(self, x, y, top):
        """Offset in the file's schema to the canvas top-left origin (top: a direct child of the elements)."""
        if self.schema == 3:
            return x, y
        if self.schema == 1:
            if top:
                return (x + self.cw / 2 if not isinstance(x, str) else self.bad("x"),
                        self.ch / 2 - y if not isinstance(y, str) else self.bad("y"))
            return x, -y if not isinstance(y, str) else self.flip(y)
        if top:
            return (x + self.cw / 2 if not isinstance(x, str) else self.bad("x")), y
        return x, y

    def bad(self, axis):
        raise Problem(f"{self.path}: variable {axis} offset on a top-level element of schema {self.schema}")

    def flip(self, template):
        import re
        self.flipped.update(re.findall(r"\{([^{}]+)\}", template))
        return template

    def element(self, node, top, name):
        key = id(node)
        if key in self.seen:
            if self.seen[key] != top and self.schema != 3:
                raise Problem(f"{self.path}: {name} is shared at different depths")
            return
        self.seen[key] = top
        if not isinstance(node, dict):
            raise Problem(f"{self.path}: element {name} is not a mapping")
        kind = node.get("type")
        source = node.get("source", "")
        model = kind == "model" or (kind == "image" and str(source).startswith("model:"))
        if kind == "image" and model:
            source = str(source)[len("model:"):]
        entries = []
        if kind in TEXTUAL:
            entries.append((kind, node.get("content", ""), "type"))
        elif kind in ("item", "block", "image"):
            entries.append(("item" if model else kind, source, "type"))
        elif kind == "model":
            entries.append(("item", source, "type"))
        elif kind in COLORED:
            entries.append((COLORED[kind], node.get("color", "#FFFFFF"), "type"))
        elif kind in THEMED:
            entries.append((kind, "theme", "type"))
        elif kind == "bar":
            entries.append(("bar", node.get("value"), "type"))
        elif kind == "group":
            children = node.get("children")
            for child_name, child in children.items():
                self.element(child, False, f"{name}/{child_name}")
            entries.append(("group", children, "type"))
        elif kind == "grid":
            entries.append(("grid", node.get("step", 10), "type"))
        else:
            raise Problem(f"{self.path}: element {name} has unknown type {kind}")
        consumed = {"type", "content", "source", "children", "value", "step"}
        if kind in COLORED:
            consumed.add("color")
        offset = node.get("offset") or {}
        x, y = self.coordinates(offset.get("x", 0), offset.get("y", 0), top)
        click, double = gestures(node.get("actions"))
        for old, value in node.items():
            if old in consumed:
                continue
            if old == "offset":
                at = [num(x) if not isinstance(x, str) else x, num(y) if not isinstance(y, str) else y]
                if at != [0, 0]:
                    entries.append(("at", flow(at), "offset"))
                if "z" in offset and float(offset["z"]) != 0:
                    entries.append(("layer", offset["z"], None))
                moved = inner(offset)
                if moved:
                    last = entries[-1][0] if entries and entries[-1][0] in ("at", "layer") else None
                    if last:
                        entries[-1] = (last, entries[-1][1], moved)
                    else:
                        self.notes.append(f"{name}: comment on an empty offset dropped")
            elif old in ("width", "height"):
                if any(k == "size" for k, _, _ in entries):
                    continue
                w, h = node.get("width", "auto"), node.get("height", "auto")
                entries.append(("size", flow([w, h]), old))
            elif old == "size":
                if model:
                    entries.append(("size", flow([value, value]), "size"))
                else:
                    entries.append(("font-size", value, "size"))
            elif old in ("rotation", "stretch", "bounds"):
                fallback = 0 if old == "rotation" else 1
                entries.append((RENAMED.get(old, old), flow([value.get(a, fallback) for a in "xyz"]), inner(value) or old))
            elif old == "visible":
                if value is False:
                    entries.append(("hidden", True, old))
            elif old == "actions":
                if click is not None:
                    entries.append(("click", click, old))
                if double is not None:
                    entries.append(("double-click", double, None))
            elif old == "clickable":
                if value is False:
                    entries.append(("passive", True, old))
            elif old in RENAMED:
                entries.append((RENAMED[old], value, old))
            elif old in KEPT:
                entries.append((old, value, old))
            elif old in ("reuse-texture", "atlas"):
                self.notes.append(f"{name}: dropped {old}")
            else:
                raise Problem(f"{self.path}: element {name} has unknown key {old}")
        if top and self.schema != 3 and "offset" not in node:
            at = [num(x), num(y)]
            if at != [0, 0]:
                entries.insert(1, ("at", flow(at), None))
        if kind == "group":
            entries.append(entries.pop(0))
        rebuild(node, entries)

    def grid(self, grid, name):
        x, y = self.coordinates(grid.get("x", 0), grid.get("y", 0), True)
        entries = []
        for old, value in grid.items():
            if old == "x":
                entries.append(("at", flow([num(x), num(y)]), old))
            elif old == "y":
                continue
            elif old in ("width", "height"):
                if any(k == "size" for k, _, _ in entries):
                    continue
                entries.append(("size", flow([grid.get("width"), grid.get("height")]), old))
            elif old in ("step-x", "step-y"):
                if any(k == "step" for k, _, _ in entries):
                    continue
                entries.append(("step", flow([grid.get("step-x", 0), grid.get("step-y", 0)]), old))
            elif old in ("icon-x", "icon-y"):
                if any(k == "icon-at" for k, _, _ in entries):
                    continue
                iy = grid.get("icon-y", 0)
                entries.append(("icon-at", flow([grid.get("icon-x", 0), num(-iy) if self.schema == 1 else iy]), old))
            elif old == "empty-actions":
                entries.append(("empty-click", actions(value), old))
            else:
                entries.append((old, value, old))
        if "x" not in grid:
            entries.insert(0, ("at", flow([num(x), num(y)]), None))
        rebuild(grid, entries)

    def page(self, page, name):
        entries = []
        for old, value in page.items():
            if old == "frontend":
                for element_name, element in value.items():
                    self.element(element, True, f"{name}/{element_name}")
                entries.append(("elements", value, old))
            elif old == "canvas":
                entries.append(("area", flow([value.get("width", 452), value.get("height", self.full_height)]),
                                inner(value) or old))
            elif old == "events":
                self.events(value, entries, old)
            elif old == "grids":
                for grid_name, grid in value.items():
                    self.grid(grid, f"{name}/{grid_name}")
                entries.append((old, value, old))
            elif old in ("scale-text-with-canvas",):
                self.notes.append(f"{name}: dropped {old}")
            else:
                entries.append((old, value, old))
        rebuild(page, entries)

    def events(self, value, entries, old):
        for event in ("open", "close"):
            if event in value:
                entries.append(("on-" + event, actions(value[event]), inner(value, event) or
                                (old if event == "open" else None)))

    def negate(self, specs):
        """Negates the numeric fallback/preview of every flipped variable, unsharing aliased specs first."""
        import copy
        for spec_name in list(specs):
            if spec_name not in self.flipped:
                continue
            spec = copy.deepcopy(specs[spec_name])
            for field in ("fallback", "preview"):
                if field in spec and str(spec[field]).lstrip("-").replace(".", "", 1).isdigit():
                    spec[field] = type(spec[field])(str(num(-float(spec[field])))) if isinstance(spec[field], str) \
                        else num(-float(spec[field]))
            specs[spec_name] = spec

    def convert(self, root):
        if "format" in root:
            raise Problem(f"{self.path}: already format {root['format']}")
        self.schema = int(root.get("schema-version", 1))
        self.full_height = 180
        canvas = root.get("canvas") or {}
        file_id = root.get("id") or self.path.rsplit("/", 1)[-1][:-4]
        pages = root.get("pages")
        single = pages is None
        if single:
            pages = CommentedMap()
            page = CommentedMap()
            for key in ("frontend", "grids"):
                if key in root:
                    page[key] = root[key]
            pages[file_id] = page
        for page_id, page in pages.items():
            area = page.get("canvas") or canvas
            self.cw = float(area.get("width", 452))
            self.ch = float(area.get("height", self.full_height))
            self.page(page, page_id)
        entries = [("format", 4, None)]
        for old, value in root.items():
            if old == "schema-version":
                continue
            if old == "frontend" or (old == "grids" and single):
                if old == "frontend":
                    entries.append(("pages", pages, old))
                continue
            if old == "pages":
                entries.append(("pages", pages, old))
            elif old == "canvas":
                entries.append(("area", flow([value.get("width", 452), value.get("height", self.full_height)]),
                                inner(value) or old))
            elif old == "events":
                self.events(value, entries, old)
            elif old == "state":
                entries.append(("session", value, old))
            elif old == "variables":
                self.negate(value)
                for spec in value.values():
                    if spec.get("type") == "state":
                        spec["type"] = "session"
                entries.append(("data", value, old))
            elif old == "entries":
                for entry in value.values():
                    if id(entry) in self.seen:
                        continue
                    self.seen[id(entry)] = True
                    rebuild(entry, [({"actions": "click", "tooltip": "hint"}.get(k, k),
                                     actions(v) if k == "actions" else v, k) for k, v in entry.items()])
                entries.append((old, value, old))
            elif old == "collections":
                for spec in value.values():
                    if "saved" in spec:
                        spec["saved"] = actions(spec["saved"])
                    if "edit-state" in spec:
                        rebuild(spec, [("edit-session" if k == "edit-state" else k, v, k) for k, v in spec.items()])
                entries.append((old, value, old))
            elif old in ("scale-text-with-canvas",):
                self.notes.append(f"dropped {old}")
            else:
                entries.append((old, value, old))
        rebuild(root, entries)
        if self.flipped:
            self.notes.append("y offsets now count downwards; negate the producers of: " + ", ".join(sorted(self.flipped)))


def main(argv):
    check = "--check" in argv
    failed = False
    for path in [a for a in argv if a != "--check"]:
        with open(path, encoding="utf-8") as handle:
            root = yaml.load(handle)
        converter = Converter(path)
        try:
            converter.convert(root)
        except Problem as problem:
            print("FAIL", problem)
            failed = True
            continue
        if not check:
            with open(path, "w", encoding="utf-8") as handle:
                yaml.dump(root, handle)
        print("ok", path, *("\n  - " + note for note in converter.notes))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

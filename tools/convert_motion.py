#!/usr/bin/env python3
"""One-shot conversion of LumaMenu animations/*.yml and effects/*.yml to page motion and timelines.

Usage: convert_motion.py [--check] --layouts DIR [--animations DIR] [--effects DIR] [--timelines DIR]
(needs ruamel.yaml; the layouts must already be format 4)

Every page bound in animations `menus`, or naming a track in a play:/stop: action, gets a `motion:` with its
transition (enter/leave) and its tracks as loops (start: open for bound open tracks, start: play otherwise).
Every effect becomes timelines/<id>.yml (format: 1). The old folders are left in place; remove them after checking.
"""
import os
import re
import sys
from ruamel.yaml import YAML
from ruamel.yaml.comments import CommentedMap, CommentedSeq

yaml = YAML()
yaml.preserve_quotes = True
yaml.width = 4096
yaml.indent(mapping=2, sequence=4, offset=2)

CURVES = {"hold": "step"}
REPEATS = {"once": "once", "repeat": "forever", "ping-pong": "bounce"}
PLAY = re.compile(r"\b(?:play|stop):\s*([A-Za-z0-9_.-]+)")


class Problem(Exception):
    pass


def num(value):
    value = round(float(value), 6)
    return int(value) if value.is_integer() else value


def flow_seq(items):
    seq = CommentedSeq(items)
    seq.fa.set_flow_style()
    return seq


def flow_map(pairs):
    mapping = CommentedMap(pairs)
    mapping.fa.set_flow_style()
    return mapping


def curve(raw, default="linear"):
    if raw is None:
        return default
    if isinstance(raw, list):
        return flow_seq([num(v) for v in raw])
    return CURVES.get(str(raw), str(raw))


def same_curve(a, b):
    return (list(a) if isinstance(a, list) else a) == (list(b) if isinstance(b, list) else b)


def axes(value, names, fallback):
    value = value or {}
    return [num(value.get(n, fallback)) for n in names]


def anim_value(prop, value):
    if prop == "offset":
        return "at", flow_seq(axes(value, "xy", 0))
    if prop == "scale":
        x, y, z = axes(value, "xyz", 1)
        if x == y == z:
            return "zoom", x
        return "zoom", flow_seq([x, y] if z == 1 else [x, y, z])
    if prop == "rotation":
        return "turn", flow_seq(axes(value, "xyz", 0))
    if prop == "opacity":
        return "alpha", num(float(value) * 255)
    if prop == "color":
        return "color", value
    if prop == "content":
        return "text", value
    raise Problem("unknown property " + prop)


def loop(track, start, notes, name):
    duration = int(track.get("duration", 10))
    prop = None
    keys = CommentedMap()
    for frame in track["keyframes"]:
        prop, value = anim_value(track["property"], frame["value"])
        exact = float(frame["at"]) * duration
        tick = round(exact)
        if abs(exact - tick) > 1e-9:
            notes.append(f"{name}: key at {frame['at']} of {duration} ticks rounded to tick {tick}")
        if tick in keys:
            if keys[tick] != value:
                raise Problem(f"{name}: two different keys at tick {tick}")
            notes.append(f"{name}: repeated key at tick {tick} dropped")
            continue
        keys[tick] = value
    if not keys:
        raise Problem(f"{name}: no keys")
    if max(keys) != duration:
        keys[duration] = keys[max(keys)]
    keys.fa.set_flow_style()
    out = CommentedMap()
    out["element"] = track["target"]
    out[prop] = keys
    shape = curve(track.get("easing"), "ease-out")
    if not same_curve(shape, "linear"):
        out["curve"] = shape
    repeat = REPEATS[str(track.get("loop", "once"))]
    if repeat != "once":
        out["repeat"] = repeat
    if start != "open":
        out["start"] = start
    out.fa.set_flow_style()
    return out


def phase(old, key):
    out = CommentedMap()
    out["ticks"] = int(old.get("duration", 8))
    out["curve"] = curve(old.get("easing"), "ease-out")
    shape = CommentedMap()
    offset = axes(old.get("offset"), "xy", 0)
    if offset != [0, 0]:
        shape["at"] = flow_seq(offset)
    scale = axes(old.get("scale"), "xy", 1)
    if scale != [1, 1]:
        shape["zoom"] = scale[0] if scale[0] == scale[1] else flow_seq(scale)
    if "opacity" in old and float(old["opacity"]) != 1:
        shape["alpha"] = num(float(old["opacity"]) * 255)
    if shape:
        shape.fa.set_flow_style()
        out[key] = shape
    out.fa.set_flow_style()
    return out


def load_dir(directory):
    if not directory or not os.path.isdir(directory):
        return []
    return [os.path.join(directory, f) for f in sorted(os.listdir(directory)) if f.endswith(".yml")]


def strings(node):
    if isinstance(node, dict):
        for value in node.values():
            yield from strings(value)
    elif isinstance(node, list):
        for value in node:
            yield from strings(value)
    elif isinstance(node, str):
        yield node


def convert_layouts(layouts, animations, check, notes):
    tracks, transitions, menus = {}, {}, {}
    for path in load_dir(animations):
        with open(path, encoding="utf-8") as handle:
            root = yaml.load(handle) or {}
        tracks.update(root.get("tracks") or {})
        transitions.update(root.get("transitions") or {})
        menus.update(root.get("menus") or {})
    used = set()
    for path in load_dir(layouts):
        with open(path, encoding="utf-8") as handle:
            root = yaml.load(handle)
        if root.get("format") != 4:
            raise Problem(path + ": not format 4")
        shared = [s for key in ("entries", "collections") for s in strings(root.get(key))]
        changed = False
        for page_id, page in (root.get("pages") or {}).items():
            binding = menus.get(page_id) or {}
            opening = [n for n in binding.get("tracks", []) if tracks.get(n, {}).get("trigger", "api") == "open"]
            playing = [n for n in binding.get("tracks", []) if n not in opening]
            for text in list(strings(page)) + shared:
                for match in PLAY.finditer(text):
                    if match.group(1) not in opening and match.group(1) not in playing and "{" not in match.group(1):
                        playing.append(match.group(1))
            if not binding and not playing:
                continue
            if "motion" in page:
                raise Problem(f"{path}: page {page_id} already has motion")
            motion = CommentedMap()
            name = binding.get("transition")
            if name:
                transition = transitions[name]
                if transition.get("enter") is not None:
                    motion["enter"] = phase(transition["enter"], "from")
                if transition.get("exit") is not None:
                    motion["leave"] = phase(transition["exit"], "to")
            loops = CommentedMap()
            for track_name in opening + playing:
                if track_name not in tracks:
                    raise Problem(f"{path}: page {page_id} names unknown track {track_name}")
                loops[track_name] = loop(tracks[track_name], "open" if track_name in opening else "play", notes, track_name)
                used.add(track_name)
            if loops:
                motion["loops"] = loops
            page["motion"] = motion
            changed = True
        if changed and not check:
            with open(path, "w", encoding="utf-8") as handle:
                yaml.dump(root, handle)
        with open(path, encoding="utf-8") as handle:
            text = handle.read()
        renamed = re.sub(r"\blumamenu effect ", "lumamenu timeline ", text).replace("effects/", "timelines/")
        if renamed != text:
            changed = True
            if not check:
                with open(path, "w", encoding="utf-8") as handle:
                    handle.write(renamed)
        if changed:
            print("ok", path)
    unused = sorted(set(tracks) - used)
    if unused:
        notes.append("tracks on no page (dropped): " + ", ".join(unused))


EFFECT_PROPS = {
    "offset.x": ("at", lambda v: flow_seq([num(v), 0])),
    "offset.y": ("at", lambda v: flow_seq([0, num(v)])),
    "scale.x": ("zoom", lambda v: flow_seq([num(v), 1])),
    "scale.y": ("zoom", lambda v: flow_seq([1, num(v)])),
    "width": ("size", lambda v: flow_seq([num(v), "auto"])),
    "height": ("size", lambda v: flow_seq(["auto", num(v)])),
    "opacity": ("alpha", num),
    "color": ("color", str),
    "visible": ("shown", lambda v: str(v).strip() in ("true", "True", "1")),
}


def key_curve(key):
    name = str(key.get("interpolation", "linear"))
    if name == "bezier":
        return flow_seq([num(v) for v in key["curve"]])
    return CURVES.get(name, name)


NEUTRAL = {"at": 0, "zoom": 1, "size": "auto"}


def merge_axes(channels):
    """Joins an x-only and a y-only channel of one element with the same keys and curves into one [x, y] channel."""
    def only(channel, axis):
        neutral = NEUTRAL.get(channel["set"])
        return neutral is not None and all(value[1 - axis] == neutral for value in channel["keys"].values())

    def shape(channel):
        return list(channel["keys"]), repr(channel.get("curve")), repr(dict(channel.get("curves") or {}))

    merged, used = CommentedSeq(), set()
    for i, first in enumerate(channels):
        if i in used:
            continue
        for j in range(i + 1, len(channels)):
            other = channels[j]
            if j in used or other["element"] != first["element"] or other["set"] != first["set"] or shape(other) != shape(first):
                continue
            pair = (first, other) if only(first, 0) and only(other, 1) else (other, first) if only(other, 0) and only(first, 1) else None
            if pair is None:
                continue
            for tick in first["keys"]:
                first["keys"][tick] = flow_seq([pair[0]["keys"][tick][0], pair[1]["keys"][tick][1]])
            used.add(j)
            break
        merged.append(first)
    return merged


def convert_effect(path, timelines, check, notes):
    with open(path, encoding="utf-8") as handle:
        old = yaml.load(handle)
    effect_id = os.path.basename(path)[:-4]
    fps = float(old.get("fps", 20))
    scale = 20 / fps

    def tick_of(frame, what):
        exact = float(frame) * scale
        if abs(exact - round(exact)) > 1e-9:
            raise Problem(f"{effect_id}: {what} at frame {frame} is not a whole tick")
        return int(round(exact))

    out = CommentedMap()
    out["format"] = 1
    out["page"] = old["scene"]
    out["ticks"] = max(1, tick_of(old["duration"], "duration"))
    repeat = bool(old.get("loop", False))
    if repeat:
        out["repeat"] = True
    end = str(old.get("end", "hold" if repeat else "close"))
    if (end == "hold") != repeat:
        out["after"] = "stay" if end == "hold" else "close"
    if old.get("permission"):
        out["permission"] = old["permission"]
    channels = CommentedSeq()
    for track in old.get("tracks") or []:
        if track.get("enabled") is False:
            continue
        prop, convert = EFFECT_PROPS[track["property"]]
        channel = CommentedMap()
        channel["element"] = track["target"]
        channel["set"] = prop
        keys = CommentedMap()
        shapes = []
        for key in track["keys"]:
            tick = tick_of(key["frame"], "key")
            if tick in keys:
                raise Problem(f"{effect_id}: two keys at tick {tick}")
            keys[tick] = convert(key["value"])
            shapes.append((tick, key_curve(key)))
        keys.fa.set_flow_style()
        channel["keys"] = keys
        if prop != "shown":
            segment = shapes[:-1] if len(shapes) > 1 else shapes
            counts = {}
            for _, shape in segment:
                counts[repr(shape)] = counts.get(repr(shape), 0) + 1
            common = max(counts, key=lambda k: (counts[k], k == "'linear'")) if counts else "'linear'"
            main = next(shape for _, shape in segment if repr(shape) == common) if segment else "linear"
            if not same_curve(main, "linear"):
                channel["curve"] = main
            overrides = CommentedMap((tick, shape) for tick, shape in segment if repr(shape) != common)
            if overrides:
                overrides.fa.set_flow_style()
                channel["curves"] = overrides
        channel.fa.set_flow_style()
        channels.append(channel)
    out["channels"] = merge_axes(channels)
    signals = CommentedMap()
    for cue in old.get("cues") or []:
        if cue.get("enabled") is False:
            continue
        tick = tick_of(cue.get("frame", 0), "cue")
        if cue["kind"] == "sound":
            text = f"sound: {cue['source']}-{num(cue.get('volume', 1))}-{num(cue.get('pitch', 1))}"
        else:
            text = f"console: {cue['source']}"
        signals.setdefault(tick, CommentedSeq()).append(text)
    if signals:
        for value in signals.values():
            value.fa.set_flow_style()
        out["signals"] = signals
    target = os.path.join(timelines, effect_id + ".yml")
    if not check:
        os.makedirs(timelines, exist_ok=True)
        with open(target, "w", encoding="utf-8") as handle:
            yaml.dump(out, handle)
    print("ok", target)


def main(argv):
    check = "--check" in argv
    args = [a for a in argv if a != "--check"]
    options = dict(zip(args[0::2], args[1::2]))
    notes = []
    try:
        convert_layouts(options["--layouts"], options.get("--animations"), check, notes)
        for path in load_dir(options.get("--effects")):
            convert_effect(path, options["--timelines"], check, notes)
    except Problem as problem:
        print("FAIL", problem)
        return 1
    for note in dict.fromkeys(notes):
        print("  -", note)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

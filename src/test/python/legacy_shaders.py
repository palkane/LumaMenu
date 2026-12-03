"""Older clients' overlays on a real GPU driver: every core shader an overlay of the exported pack carries is compiled
with the #moj_import includes of that generation's own client jar, and the GUI ports are run with transform feedback:
the menu body focus outline (4 outside an unpadded body before 1.21.11, as FocusableTextWidget draws it), the hidden
footer button, the action-bar crosshair and the screen-change notice. Needs the exported pack (build/native-evidence)
and, per generation, a client jar: --client <overlay>=<jar> (assets only are read). No Minecraft client control."""
from array import array
import argparse
import json
import re
from pathlib import Path
from zipfile import ZipFile

import moderngl

ROOT = Path(__file__).resolve().parents[3]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--pack", type=Path, default=ROOT / "build/native-evidence/crosshair-pack",
                    help="Export directory or merged ZIP.")
parser.add_argument("--client", action="append", default=[], help="<overlay directory>=<client jar>")
args = parser.parse_args()
PACK_ZIP = ZipFile(args.pack) if args.pack.is_file() else None
CLIENTS = dict(item.split("=", 1) for item in args.client)
CTX = moderngl.create_standalone_context(backend="egl", require=430)
CTX.simple_framebuffer((1, 1)).use()
IDENTITY = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]
CORE = "assets/minecraft/shaders/core/"


def pack_read(name):
    if PACK_ZIP:
        return PACK_ZIP.read(name).decode()
    return (args.pack / name).read_text()


def pack_names():
    if PACK_ZIP:
        return PACK_ZIP.namelist()
    return [p.relative_to(args.pack).as_posix() for p in args.pack.rglob("*") if p.is_file()]


def resolve(text, jar, defines):
    def include(match):
        namespace, path = match.group(1), match.group(2)
        included = jar.read(f"assets/{namespace}/shaders/include/{path}").decode()
        return resolve(re.sub(r"(?m)^#version.*$", "", included), jar, ())
    text = re.sub(r"#moj_import <([a-z0-9_.-]+):([a-z0-9_./-]+)>", include, text)
    lines = text.split("\n")
    head = 1 if lines[0].startswith("#version") else 0
    return "\n".join(lines[:head] + [f"#define {d}" for d in defines] + lines[head:])


def program(text, varyings):
    text = text.replace("void main() {", "out vec4 lumaProbe;\nvoid main() {", 1)
    end = text.rfind("}")
    text = text[:end] + "\n    lumaProbe = gl_Position;\n" + text[end:]
    return CTX.program(vertex_shader=text, varyings=["lumaProbe"] + varyings)


def ortho(width, height, near=1000.0, far=21000.0):
    return [2 / width, 0, 0, 0, 0, -2 / height, 0, 0, 0, 0, 2 / (near - far), 0,
            -1, 1, (far + near) / (near - far), 1]


def run(shader, gw, gh, vertices, color, line_width, out_floats, extra=()):
    # DynamicTransforms before 26.3: ModelViewMat, ColorModulator, ModelOffset, TextureMat[, LineWidth].
    dynamic = CTX.buffer(array("f", IDENTITY + [1] * 4 + [0] * 4 + IDENTITY + ([1, 0, 0, 0] if line_width else [])))
    projection = CTX.buffer(array("f", ortho(gw, gh)))
    for binding, (key, buffer) in enumerate((("DynamicTransforms", dynamic), ("Projection", projection))):
        if key in shader:
            shader[key].binding = binding
            buffer.bind_to_uniform_block(binding)
    count = len(vertices)
    position = CTX.buffer(array("f", (v for x, y in vertices for v in (x, y, 0.0))))
    colors = CTX.buffer(array("f", list(color) * count))
    formats = [(position, "3f", "Position"), (colors, "4f", "Color")]
    buffers = [position, colors]
    for fmt, name, values in extra:
        if name not in shader:
            continue
        buffer = CTX.buffer(array("i" if "i" in fmt else "f", values * count))
        formats.append((buffer, fmt, name))
        buffers.append(buffer)
    vao = CTX.vertex_array(shader, formats)
    target = CTX.buffer(reserve=count * out_floats * 4)
    vao.transform(target, mode=moderngl.POINTS, vertices=count)
    floats = array("f", target.read())
    for item in [target, vao, dynamic, projection] + buffers:
        item.release()
    return [tuple(floats[i:i + out_floats]) for i in range(0, len(floats), out_floats)]


def rect(x0, y0, x1, y1):
    return [(x0, y0), (x0, y1), (x1, y1), (x1, y0)]


def outline(x, y, w, h):
    return [p for q in ((x, y, x + w, y + 1), (x, y + h - 1, x + w, y + h), (x, y + 1, x + 1, y + h - 1),
                        (x + w - 1, y + 1, x + w, y + h - 1)) for p in rect(*q)]


meta = json.loads(pack_read("pack.mcmeta"))
assert meta["pack"]["pack_format"] == 63 and meta["pack"]["supported_formats"] == {"min_inclusive": 63, "max_inclusive": 97}
assert meta["pack"]["min_format"] == [63, 0] and meta["pack"]["max_format"] == [97, 1]
entries = meta["overlays"]["entries"]
covered = sorted(f for e in entries for f in range(e["formats"]["min_inclusive"], e["formats"]["max_inclusive"] + 1))
assert covered == list(range(63, 97)), "overlays cover formats 63..96 once each; 97 (26.3) is the base"
names = pack_names()
checks = 4
WHITE = (1.0, 1.0, 1.0, 1.0)
for entry in entries:
    directory = entry["directory"]
    if directory not in CLIENTS:
        print(f"skipped {directory}: no --client jar")
        continue
    jar = ZipFile(CLIENTS[directory])
    pad = 0 if entry["formats"]["max_inclusive"] < 75 else 4
    line_width = entry["formats"]["max_inclusive"] < 75
    shaders = sorted(n for n in names if n.startswith(f"{directory}/{CORE}") and n.endswith(".vsh"))
    for name in shaders:
        core = name.split("/")[-1]
        sets = [()] if core != "text.vsh" else [(), ("IS_GUI",), ("IS_SEE_THROUGH",)]
        for defines in sets:
            text = resolve(pack_read(name), jar, defines)
            text = re.sub(r"#version \d+", "#version 430", text, count=1)
            CTX.program(vertex_shader=text, fragment_shader=resolve(jar.read(CORE + core[:-4] + ".fsh").decode(), jar, defines)
                        .replace("#version 150", "#version 430").replace("#version 330", "#version 430"))
            checks += 1
        if core == "entity.vsh":
            assert pack_read(name) == jar.read(CORE + core).decode(), f"{name} is that generation's vanilla copy"
            checks += 1
    gui = f"{directory}/{CORE}gui.vsh"
    if gui in names:
        shader = program(resolve(pack_read(gui), jar, ()).replace("#version 150", "#version 430")
                         .replace("#version 330", "#version 430"), ["vertexColor"])
        for gw in range(320, 700, 37):
            for gh in range(240, 520, 23):
                rows = max(20, (gh - 50 - 2 * pad) // 9)
                for footer, bottom in ((False, 15), (True, 33)):
                    body_rows = rows - 2 if footer else rows
                    height = 9 * body_rows + 2 * pad
                    width = 454 + 2 * pad
                    x = max(10, (gw - width) // 2)
                    y = gh - bottom - height
                    # 1.21.11+: the outline is the widget; before, FocusableTextWidget draws it 4 outside.
                    grow = 4 - pad
                    vertices = outline(x - grow, y - grow, width + 2 * grow, height + 2 * grow)
                    result = run(shader, gw, gh, vertices, WHITE, line_width, 8)
                    assert all(r[7] == 0.0 for r in result), f"{directory}: outline hidden at {gw}x{gh} footer={footer}"
                    shifted = run(shader, gw, gh, outline(x - grow + 1, y - grow, width + 2 * grow, height + 2 * grow),
                                  WHITE, line_width, 8)
                    assert any(r[7] == 1.0 for r in shifted), f"{directory}: a shifted outline stays at {gw}x{gh}"
                    checks += 2
    sprite = f"{directory}/{CORE}position_tex_color.vsh"
    if sprite in names:
        shader = program(resolve(pack_read(sprite), jar, ()).replace("#version 150", "#version 430")
                         .replace("#version 330", "#version 430"), ["texCoord0", "vertexColor"])
        for gw, gh in ((320, 240), (427, 240), (640, 360), (683, 384)):
            left, top = (gw - 1) // 2, gh - 26
            result = run(shader, gw, gh, rect(left, top, left + 1, top + 20), WHITE, line_width, 10,
                         [("2f", "UV0", [0.0, 0.0])])
            assert all(r[9] == 0.0 for r in result), f"{directory}: hidden footer button at {gw}x{gh}"
            other = run(shader, gw, gh, rect(left, top, left + 60, top + 20), WHITE, line_width, 10,
                        [("2f", "UV0", [0.0, 0.0])])
            assert any(r[9] == 1.0 for r in other), f"{directory}: a real button stays at {gw}x{gh}"
            checks += 2
    text_name = next((f"{directory}/{CORE}{n}" for n in ("rendertype_text.vsh", "text.vsh")
                      if f"{directory}/{CORE}{n}" in names), None)
    assert text_name, f"{directory} carries the text shader port"
    defines = ("IS_GUI",) if text_name.endswith("/text.vsh") else ()
    source = resolve(pack_read(text_name), jar, defines).replace("#version 150", "#version 430") \
        .replace("#version 330", "#version 430")
    # Sampler2 (lightmap) is never bound here: texelFetch returns 0, so lightmapped colors read as transparent black.
    varyings = ["vertexColor"]
    shader = program(source, varyings)
    extra = [("2f", "UV0", [0.0, 0.0])] + ([("2i", "UV2", [240, 240])] if "in ivec2 UV2" in source else [])
    gw, gh = 427, 240
    glyph = rect(3, 200, 18, 215)
    result = run(shader, gw, gh, glyph, (252 / 255, 4 / 255, 248 / 255, 1.0), False, 8, extra)
    for (cx, cy), r in zip(rect(206, 112, 221, 127), result):
        x = (r[0] / r[3] + 1) / 2 * gw
        y = (1 - r[1] / r[3]) / 2 * gh
        assert abs(x - cx) < 1e-3 and abs(y - cy) < 1e-3 and r[4:8] == (1.0, 1.0, 1.0, 1.0), \
            f"{directory}: crosshair moved to the centre ({x}, {y}) vs ({cx}, {cy}), {r[4:]}"
    shadow = run(shader, gw, gh, glyph, (63 / 255, 1 / 255, 62 / 255, 1.0), False, 8, extra)
    assert all(r[7] == 0.0 for r in shadow), f"{directory}: crosshair shadow hidden"
    for calibrated, visible in ((240, False), (241, False), (242, False), (243, True), (200, True)):
        g = 0x80 | (calibrated >> 8)
        notice = run(shader, gw, gh, glyph, (7 / 255, g / 255, (calibrated & 255) / 255, 1.0), False, 8, extra)
        assert all((r[7] == 1.0) == visible for r in notice), f"{directory}: notice for {calibrated} at {gh}"
        checks += 1
    checks += 2
    print(f"{directory}: {len(shaders)} shaders compiled, GUI ports run (pad {pad})")
print(f"Legacy overlay shaders: {checks} GPU checks ({CTX.info['GL_RENDERER']})")

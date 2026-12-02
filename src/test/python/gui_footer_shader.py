"""escape-footer on a real GPU driver: runs the exported position_tex_color.vsh (and vanilla's as control) with transform
feedback over the hidden close footer buttons that NativeFrameChecks measured in real 26.3 Dialog screens. Only that
1x20 button turns transparent; shifted, wider and non-white quads keep their alpha. Needs LUMAMENU_CLIENT_JAR and the
build/native-evidence output of nativeHitChecks. No Minecraft client control."""
from array import array
import argparse
import json
import os
from pathlib import Path
from zipfile import ZipFile

import moderngl

ROOT = Path(__file__).resolve().parents[3]
OUTPUT = ROOT / "build/native-evidence"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--pack", type=Path, default=OUTPUT / "pack", help="Export directory or merged ZIP.")
parser.add_argument("--cases", type=Path, default=OUTPUT / "focus-outlines.json")
args = parser.parse_args()
PACK_ZIP = ZipFile(args.pack) if args.pack.is_file() else None
CLIENT = ZipFile(os.environ["LUMAMENU_CLIENT_JAR"])
CTX = moderngl.create_standalone_context(backend="egl", require=430)
CTX.simple_framebuffer((1, 1)).use()
IDENTITY = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]
SPRITE = "assets/minecraft/shaders/core/position_tex_color.vsh"


def source(vanilla):
    if vanilla:
        return CLIENT.read(SPRITE).decode()
    if PACK_ZIP:
        return PACK_ZIP.read(SPRITE).decode()
    return (args.pack / SPRITE).read_text()


def program(vanilla):
    text = source(vanilla).replace("#version 330", "#version 430")
    text = text.replace("void main() {", "out vec4 lumaProbe;\nvoid main() {")
    end = text.rfind("}")
    text = text[:end] + "\n    lumaProbe = gl_Position;\n" + text[end:]
    return CTX.program(vertex_shader=text, varyings=["lumaProbe", "vertexColor"])


def ortho(width, height, near=1000.0, far=21000.0):
    return [2 / width, 0, 0, 0, 0, -2 / height, 0, 0, 0, 0, 2 / (near - far), 0,
            -1, 1, (far + near) / (near - far), 1]


def run(shader, gui_width, gui_height, vertices, color, model_view=IDENTITY):
    dynamic = CTX.buffer(array("f", model_view + IDENTITY + [1] * 4 + [0] * 4))
    projection = CTX.buffer(array("f", ortho(gui_width, gui_height)))
    for binding, (key, buffer) in enumerate((("DynamicTransforms", dynamic), ("Projection", projection))):
        if key in shader:
            shader[key].binding = binding
            buffer.bind_to_uniform_block(binding)
    count = len(vertices)
    position = CTX.buffer(array("f", (v for x, y in vertices for v in (x, y, 0.0))))
    uv = CTX.buffer(array("f", [0.25, 0.5] * count))
    colors = CTX.buffer(array("f", list(color) * count))
    content = [(position, "3f", "Position"), (colors, "4f", "Color")]
    if "UV0" in shader:
        content.append((uv, "2f", "UV0"))
    vao = CTX.vertex_array(shader, content)
    target = CTX.buffer(reserve=count * 8 * 4)
    vao.transform(target, mode=moderngl.POINTS, vertices=count)
    floats = array("f", target.read())
    for item in (target, vao, position, uv, colors, dynamic, projection):
        item.release()
    return [tuple(floats[i:i + 8]) for i in range(0, len(floats), 8)]


def nine_slice(x, y, w, h):
    """GuiGraphicsExtractor.blitNineSlicedSprite of a 1-wide, sprite-high button: empty left/right pieces, one column."""
    quads = [(x, y, x, y + h), (x, y, x + w, y + h), (x + w, y, x + w, y + h)]
    return [(a, b) for x0, y0, x1, y1 in quads for a, b in ((x0, y0), (x0, y1), (x1, y1), (x1, y0))]


def quad(x0, y0, x1, y1):
    return [(x0, y0), (x0, y1), (x1, y1), (x1, y0)]


def hidden(result):
    return [all(row[7] == 0.0 for row in result[i:i + 4]) for i in range(0, len(result), 4)]


ours, vanilla = program(False), program(True)
cases = [case for case in json.loads(args.cases.read_text())["cases"] if "footer" in case]
assert cases, "no measured footer buttons: run nativeHitChecks first"
checks = 0
WHITE, GREY = (1.0, 1.0, 1.0, 1.0), (0.99, 0.99, 0.99, 1.0)
DEPTH = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, -11000, 1]
for case in cases:
    gw, gh = case["guiWidth"], case["guiHeight"]
    x, y, w, h = case["footer"]
    where = f'{case["width"]}x{case["height"]} (GUI {gw:.2f}x{gh:.2f}) button {x},{y} {w}x{h}'
    assert (w, h) == (1, 20), f"measured footer button is 1x20 at {where}"
    vertices = nine_slice(x, y, w, h)
    for model_view in (IDENTITY, DEPTH):
        result = run(ours, gw, gh, vertices, WHITE, model_view)
        control = run(vanilla, gw, gh, vertices, WHITE, model_view)
        assert all(hidden(result)), f"hidden footer button transparent at {where}"
        assert all(abs(a - b) < 1e-5 for r, c in zip(result, control) for a, b in zip(r[:4], c[:4])), \
            f"positions equal vanilla at {where}"
        assert all(row[7] == 1.0 for row in control), f"control: vanilla draws the button at {where}"
        checks += 3
    others = [quad(x + 1, y, x + 2, y + 20), quad(x - 1, y, x, y + 20), quad(x, y - 1, x + 1, y + 19),
              quad(x, y + 1, x + 1, y + 21), quad(x - 99, y, x + 101, y + 20), quad(x - 29, y, x + 31, y + 20),
              quad(x, y, x + 1, y + 21), quad(x, 0, x + 1, 20), quad(0, y, 1, y + 20)]
    for vertices in others:
        assert not any(hidden(run(ours, gw, gh, vertices, WHITE))), f"another quad {vertices[0]} stays visible at {where}"
        checks += 1
    grey = run(ours, gw, gh, nine_slice(x, y, w, h), GREY)
    assert all(row[7] == 1.0 for row in grey), f"a non-white sprite at the same place keeps its alpha at {where}"
    checks += 1
print(f"GUI footer shader: {checks} GPU checks over {len(cases)} measured footer buttons "
      f"({CTX.info['GL_RENDERER']}); shifted, wider, grey and vanilla controls kept visible")

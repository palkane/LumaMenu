"""screen-change-notice on a real GPU driver: runs the exported text.vsh (IS_GUI) and vanilla's as control with transform
feedback over notice colors (HitSurface.notice) for many calibrated heights and actual GUI sizes. Needs
LUMAMENU_CLIENT_JAR and the build/native-evidence pack. No Minecraft client control."""
from array import array
import argparse
import math
import os
from pathlib import Path
import re
from zipfile import ZipFile

import moderngl

ROOT = Path(__file__).resolve().parents[3]
OUTPUT = ROOT / "build/native-evidence"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--pack", type=Path, default=OUTPUT / "pack", help="Export directory or merged ZIP.")
args = parser.parse_args()
PACK_ZIP = ZipFile(args.pack) if args.pack.is_file() else None
CLIENT = ZipFile(os.environ["LUMAMENU_CLIENT_JAR"])
CTX = moderngl.create_standalone_context(backend="egl", require=430)
CTX.simple_framebuffer((1, 1)).use()
IDENTITY = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]
INCLUDE = re.compile(r"^\s*#(?:include|moj_import) <([^>]+)>", re.MULTILINE)
TEXT = "assets/minecraft/shaders/core/text.vsh"
GOLD = (1.0, 0.851, 0.4)


def source(path, vanilla):
    if not vanilla and PACK_ZIP and path in PACK_ZIP.namelist():
        return PACK_ZIP.read(path).decode()
    if not vanilla and not PACK_ZIP and (args.pack / path).is_file():
        return (args.pack / path).read_text()
    return CLIENT.read(path).decode()


def expand(text, vanilla):
    def imported(match):
        namespace, name = match[1].split(":", 1)
        return expand(source(f"assets/{namespace}/shaders/include/{name}", vanilla), vanilla)
    return INCLUDE.sub(imported, text)


def program(vanilla):
    text = expand(source(TEXT, vanilla), vanilla).replace("#version 330", "#version 430")
    text = text.replace("gl_VertexIndex", "gl_VertexID")
    offset = text.index("\n") + 1
    while text[offset:].startswith("#extension"):
        offset = text.index("\n", offset) + 1
    text = text[:offset] + "#define IS_GUI\n" + text[offset:]
    return CTX.program(vertex_shader=text, varyings=["vertexColor"])


def ortho(width, height, near=1000.0, far=21000.0):
    return [2 / width, 0, 0, 0, 0, -2 / height, 0, 0, 0, 0, 2 / (near - far), 0,
            -1, 1, (far + near) / (near - far), 1]


def run(shader, gui_width, gui_height, colors):
    dynamic = CTX.buffer(array("f", IDENTITY + IDENTITY + [1] * 4 + [0] * 4))
    projection = CTX.buffer(array("f", ortho(gui_width, gui_height)))
    for binding, (key, buffer) in enumerate((("DynamicTransforms", dynamic), ("Projection", projection))):
        if key in shader:
            shader[key].binding = binding
            buffer.bind_to_uniform_block(binding)
    count = len(colors)
    position = CTX.buffer(array("f", [10.0, 10.0, 0.0] * count))
    color = CTX.buffer(array("f", (c for rgba in colors for c in rgba)))
    uv = CTX.buffer(array("f", [0.0, 0.0] * count))
    vao = CTX.vertex_array(shader, [(position, "3f", "Position"), (color, "4f", "Color"), (uv, "2f", "UV0")])
    target = CTX.buffer(reserve=count * 4 * 4)
    vao.transform(target, mode=moderngl.POINTS, vertices=count)
    floats = array("f", target.read())
    for item in (target, vao, position, color, uv, dynamic, projection):
        item.release()
    return [tuple(floats[i:i + 4]) for i in range(0, len(floats), 4)]


def notice(tag, height, coarse, alpha=1.0):
    g = 0x80 | (0x40 if coarse else 0) | height >> 8
    return (tag / 255, g / 255, (height & 0xFF) / 255, alpha)


ours, vanilla = program(False), program(True)
# Actual windows (pixels) at every GUI scale that leaves at least a 238-high GUI; fractional sizes included.
windows = [(1920, 1009), (1920, 1080), (2560, 1369), (1366, 705), (1280, 689), (1600, 837), (3840, 2160), (854, 480)]
guis = [(w / s, h / s) for w, h in windows for s in range(1, 7) if h / s >= 238]
checks = shown = hidden = 0
for gw, gh in guis:
    height = math.ceil(gh - 0.001)
    cases, colors = [], []
    for calibrated in sorted({238, 252, 270, 330, 551, 1080, 2160, 3800, height - 6, height - 5, height - 3,
                              height - 2, height - 1, height, height + 1, height + 2, height + 3, height + 5, height + 6}):
        if not 200 <= calibrated <= 4000:
            continue
        for coarse in (False, True):
            for tag in (7, 6):
                cases.append((calibrated, coarse, tag))
                colors.append(notice(tag, calibrated, coarse, .75))
    result = run(ours, gw, gh, colors)
    for (calibrated, coarse, tag), row in zip(cases, result):
        margin = 5 if coarse else 2
        where = f"GUI {gw:.2f}x{gh:.2f} calibrated {calibrated} margin {margin} tag {tag}"
        if abs(height - calibrated) <= margin:
            assert row[3] == 0.0, f"notice hidden at {where}: {row}"
            hidden += 1
        else:
            expected = GOLD if tag == 7 else (0.0, 0.0, 0.0)
            assert all(abs(a - b) < 1e-5 for a, b in zip(row[:3], expected)) and abs(row[3] - .75) < 1e-6, \
                f"notice drawn at {where}: {row}"
            shown += 1
        checks += 1
    # Controls: every other GUI text color, including the reserved red bytes with other green bits and the
    # crosshair, matches vanilla except the crosshair's own recoloring.
    controls = [(r / 255, g / 255, b / 255, 1.0) for r in (0, 6, 7, 8, 63, 252, 255)
                for g in (0x00, 0x7F, 0x90, 0xA0, 0xB1, 0xFF) for b in (0x00, 0x0E, 0xF8)]
    mine, theirs = run(ours, gw, gh, controls), run(vanilla, gw, gh, controls)
    for color, a, b in zip(controls, mine, theirs):
        rgb = tuple(round(c * 255) for c in color[:3])
        if rgb in ((252, 4, 248), (63, 1, 62)):
            continue
        assert all(abs(x - y) < 1e-6 for x, y in zip(a, b)), f"{rgb} unchanged at GUI {gw:.2f}x{gh:.2f}: {a} vs {b}"
        checks += 1
# Fault control: vanilla draws the notice's raw near-black color whatever the GUI height.
raw = run(vanilla, 480, 270.25, [notice(7, 330, False)])[0]
assert raw[3] == 1.0 and raw[0] < .03, "vanilla text.vsh does not know the notice"
assert hidden > 0 and shown > 0
print(f"GUI notice shader: {checks} GPU checks over {len(guis)} GUI sizes ({CTX.info['GL_RENDERER']}); "
      f"{hidden} hidden within the margin, {shown} drawn gold/black outside it; other colors equal vanilla")

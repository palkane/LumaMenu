"""Item icons (BlockIcons) on a real GPU driver: draws icons the way the client gets them, through the exported
text.vsh (IS_GUI) and the generated item_faces.glsl. Each face is the shadow quad of an object sprite glyph moved
(face + 33)*2000 pixels left, carrying the payload colour; the sprites come from the client jar and CraftEngine packs,
packed into a test atlas. Checks that every sampled icon covers pixels, and
writes a preview sheet. Needs LUMAMENU_CLIENT_JAR and a cache/pack produced by BlockIconsPreview."""
from array import array
import argparse
import io
import json
import math
import os
from pathlib import Path
import re
from zipfile import ZipFile

import moderngl
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[3]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--pack", type=Path, required=True, help="Export directory holding item_faces.glsl.")
parser.add_argument("--index", type=Path, required=True, help="cache/block-icons/index.json.")
parser.add_argument("--craftengine", type=Path, help="plugins/CraftEngine/resources.")
parser.add_argument("--out", type=Path, required=True, help="Preview PNG.")
parser.add_argument("--size", type=int, default=16)
parser.add_argument("--scale", type=int, default=4, help="GUI scale of the preview.")
parser.add_argument("items", nargs="*")
args = parser.parse_args()
CLIENT = ZipFile(os.environ["LUMAMENU_CLIENT_JAR"])
RESOURCES = ROOT / "src/main/resources/resourcepack"
INCLUDE = re.compile(r"^\s*#(?:include|moj_import) <([^>]+)>", re.MULTILINE)
CTX = moderngl.create_standalone_context(backend="egl", require=430)
HIDDEN = (0x3E, 0xEF, 0x02)


def source(path):
    for root in (RESOURCES, args.pack):
        if (root / path).is_file():
            return (root / path).read_text()
    return CLIENT.read(path).decode()


def expand(text):
    def imported(match):
        namespace, name = match[1].split(":", 1)
        return expand(source(f"assets/{namespace}/shaders/include/{name}"))
    return INCLUDE.sub(imported, text)


def shader(path, gui=True):
    text = expand(source(path)).replace("#version 330", "#version 430")
    text = text.replace("gl_VertexIndex", "gl_VertexID")
    offset = text.index("\n") + 1
    while text[offset:].startswith("#extension"):
        offset = text.index("\n", offset) + 1
    return text[:offset] + ("#define IS_GUI\n" if gui else "") + text[offset:]


PROGRAM = CTX.program(vertex_shader=shader("assets/minecraft/shaders/core/text.vsh"),
                      fragment_shader=shader("assets/minecraft/shaders/core/text.fsh"))
CE_PACKS = sorted(p for p in args.craftengine.glob("*/resourcepack") if p.is_dir()) if args.craftengine else []


def texture(sprite):
    namespace, path = sprite.split(":", 1)
    name = f"assets/{namespace}/textures/{path}.png"
    data = None
    for pack in reversed(CE_PACKS):
        if (pack / name).is_file():
            data = (pack / name).read_bytes()
            break
    if data is None and name in CLIENT.namelist():
        data = CLIENT.read(name)
    if data is None:
        image = Image.new("RGBA", (16, 16), (248, 0, 248, 255))
        ImageDraw.Draw(image).rectangle((0, 0, 7, 7), fill=(0, 0, 0, 255))
        ImageDraw.Draw(image).rectangle((8, 8, 15, 15), fill=(0, 0, 0, 255))
        return image
    image = Image.open(io.BytesIO(data)).convert("RGBA")
    meta = name + ".mcmeta"
    if image.height > image.width and (meta in CLIENT.namelist() or any((p / meta).is_file() for p in CE_PACKS)):
        image = image.crop((0, 0, image.width, image.width))
    return image


index = json.loads(args.index.read_text())
names = args.items or ["minecraft:stone", "minecraft:grass_block", "minecraft:oak_stairs", "minecraft:chest",
                       "minecraft:oak_fence", "minecraft:oak_log", "minecraft:glass", "minecraft:hopper",
                       "minecraft:anvil", "minecraft:white_bed", "minecraft:oak_sign", "minecraft:lantern",
                       "minecraft:cobblestone_wall", "minecraft:oak_slab", "minecraft:crafting_table",
                       "minecraft:furnace", "minecraft:oak_leaves", "minecraft:enchanting_table",
                       "minecraft:brewing_stand", "minecraft:player_head", "minecraft:shulker_box", "minecraft:torch",
                       "minecraft:redstone_lamp", "minecraft:sculk_sensor"]
icons = []
for name in names:
    key = name if ":" in name else "minecraft:" + name
    key = index["aliases"].get(key, key)
    if key in index["items"]:
        icons.append((name, index["items"][key]["parts"]))
    else:
        print("no icon:", name)
sprites = sorted({part[1] for _, parts in icons for part in parts})
images = {sprite: texture(sprite) for sprite in sprites}
width = 1024
data = Image.open(args.pack / "assets/lumamenu/textures/face_data.png").convert("RGBA")
x, y = 145, 133
row = data.height + 2
x += data.width + 2
places = {}
for sprite in sorted(sprites, key=lambda s: -images[s].height):
    w, h = images[sprite].size
    if x + w > width:
        x, y, row = 0, y + row, 0
    places[sprite] = (x, y)
    x += w
    row = max(row, h)
height = 1 << max(4, math.ceil(math.log2(y + row)))
atlas = Image.new("RGBA", (width, height))
atlas.paste(data, (145, 133))
for sprite, (px, py) in places.items():
    atlas.paste(images[sprite], (px, py))
ATLAS = CTX.texture(atlas.size, 4, atlas.tobytes())
ATLAS.filter = (moderngl.NEAREST, moderngl.NEAREST)

columns = 5
cell = args.size + 14
gui_w, gui_h = columns * cell + 8, math.ceil(len(icons) / columns) * (cell + 10) + 8
fbo = CTX.simple_framebuffer((gui_w * args.scale, gui_h * args.scale), components=4)
fbo.use()
fbo.clear(0.18, 0.16, 0.22, 1.0)
CTX.enable(moderngl.BLEND)
CTX.blend_func = moderngl.SRC_ALPHA, moderngl.ONE_MINUS_SRC_ALPHA


def ortho(w, h, near=1000.0, far=21000.0):
    return [2 / w, 0, 0, 0, 0, -2 / h, 0, 0, 0, 0, 2 / (near - far), 0, -1, 1, (far + near) / (near - far), 1]


IDENTITY = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]
dynamic = CTX.buffer(array("f", IDENTITY + IDENTITY + [1] * 4 + [0] * 4))
projection = CTX.buffer(array("f", ortho(gui_w, gui_h)))
for binding, (key, buffer) in enumerate((("DynamicTransforms", dynamic), ("Projection", projection))):
    if key in PROGRAM:
        PROGRAM[key].binding = binding
        buffer.bind_to_uniform_block(binding)
ATLAS.use(0)
if "Sampler0" in PROGRAM:
    PROGRAM["Sampler0"].value = 0
CORNERS = [(0, 0), (0, 1), (1, 1), (1, 0)]
payload = 0xFF000000 | 1 << 23 | (args.size - 1) << 10 | (0 + 512)
shadow = tuple(((payload >> s) & 255) / 255 for s in (16, 8, 0, 24))
positions, colors, uvs = [], [], []
for number, (name, parts) in enumerate(icons):
    pen_x, pen_y = 4 + (number % columns) * cell, 4 + (number // columns) * (cell + 10)
    for atlas_id, sprite, face in parts:
        tagged = payload | (face // 2048) << 17
        shadow = tuple(((tagged >> s) & 255) / 255 for s in (16, 8, 0, 24))
        px, py = places[sprite]
        w, h = images[sprite].size
        for glyph, color in (("main", HIDDEN + (255,)), ("shadow", None)):
            offset = 0 if glyph == "main" else 1
            for cx, cy in CORNERS:
                positions += [pen_x - (face % 2048 + 33) * 2000 + offset + cx * 8, pen_y + offset + cy * 8, -11000.0]
                colors += [c / 255 for c in color] if color else shadow
                uvs += [(px + cx * w) / width, (py + cy * h) / height]
count = len(positions) // 3
indices = array("i", (q * 4 + k for q in range(count // 4) for k in (0, 1, 2, 0, 2, 3)))
vbo = [CTX.buffer(array("f", data)) for data in (positions, colors, uvs)]
vao = CTX.vertex_array(PROGRAM, [(vbo[0], "3f", "Position"), (vbo[1], "4f", "Color"), (vbo[2], "2f", "UV0")],
                       index_buffer=CTX.buffer(indices))
vao.render(moderngl.TRIANGLES)
image = Image.frombytes("RGBA", fbo.size, fbo.read(components=4)).transpose(Image.FLIP_TOP_BOTTOM)
background = (round(.18 * 255), round(.16 * 255), round(.22 * 255))
empty = []
for number, (name, _) in enumerate(icons):
    pen_x, pen_y = 4 + (number % columns) * cell, 4 + (number // columns) * (cell + 10)
    box = [v * args.scale for v in (pen_x, pen_y, pen_x + args.size, pen_y + args.size)]
    region = image.crop(box)
    if all(abs(p[0] - background[0]) + abs(p[1] - background[1]) + abs(p[2] - background[2]) < 4 for p in region.get_flattened_data()):
        empty.append(name)
draw = ImageDraw.Draw(image)
for number, (name, _) in enumerate(icons):
    pen_x, pen_y = 4 + (number % columns) * cell, 4 + (number // columns) * (cell + 10)
    draw.text((pen_x * args.scale, (pen_y + args.size + 1) * args.scale), name.split(":")[-1][:18], fill=(230, 230, 230))
args.out.parent.mkdir(parents=True, exist_ok=True)
image.save(args.out)
assert not empty, f"icons drawing nothing: {empty}"
print(f"item faces: {len(icons)} icons, {sum(len(p) for _, p in icons)} faces at {args.size}px on "
      f"{CTX.info['GL_RENDERER']}; preview {args.out}")

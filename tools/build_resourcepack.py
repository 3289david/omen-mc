"""Builds the Omen resource pack from the Meshy FBX gauntlet model.

Usage:  python tools/build_resourcepack.py [--res 44] [--preview DIR]

Needs numpy and Pillow. Vanilla item models can only hold axis-aligned boxes,
so the mesh is voxelised. Every voxel layer becomes one flat face whose holes
are transparent pixels, which keeps the element count low.
"""
import argparse
import json
import struct
import zipfile
import zlib
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
PACK = ROOT / 'resourcepack'
DIST = ROOT / 'dist'


# ---------------------------------------------------------------- FBX reading
def read_fbx(path):
    data = Path(path).read_bytes()
    if not data.startswith(b'Kaydara FBX Binary'):
        raise SystemExit('Only binary FBX files are supported')
    wide = struct.unpack_from('<I', data, 23)[0] >= 7500

    def node(off):
        if wide:
            end, count, _ = struct.unpack_from('<QQQ', data, off)
            off += 24
        else:
            end, count, _ = struct.unpack_from('<III', data, off)
            off += 12
        length = data[off]
        off += 1
        if end == 0:
            return None, off
        name = data[off:off + length].decode('latin1')
        off += length
        props = []
        for _ in range(count):
            t = chr(data[off])
            off += 1
            if t in 'YCIFDL':
                fmt = {'Y': '<h', 'C': '<B', 'I': '<i', 'F': '<f', 'D': '<d', 'L': '<q'}[t]
                props.append(struct.unpack_from(fmt, data, off)[0])
                off += struct.calcsize(fmt)
            elif t in 'SR':
                size = struct.unpack_from('<I', data, off)[0]
                off += 4
                props.append(data[off:off + size])
                off += size
            else:
                n, encoded, size = struct.unpack_from('<III', data, off)
                off += 12
                raw = data[off:off + size]
                off += size
                if encoded:
                    raw = zlib.decompress(raw)
                dtype = {'f': '<f4', 'd': '<f8', 'l': '<i8', 'i': '<i4', 'b': '<u1'}[t]
                props.append(np.frombuffer(raw, dtype=dtype, count=n))
        children = []
        while off < end:
            child, off = node(off)
            if child is None:
                break
            children.append(child)
        return (name, props, children), end

    off, roots = 27, []
    while True:
        n, off = node(off)
        if n is None:
            return roots
        roots.append(n)


def child(node, name):
    for c in node[2]:
        if c[0] == name:
            return c
    raise KeyError(name)


def load_mesh(path, straighten=True):
    """Returns (triangles[n,3,3], uvs[n,3,2]) in a Y-up coordinate system."""
    objects = next(r for r in read_fbx(path) if r[0] == 'Objects')
    geometry = child(objects, 'Geometry')
    verts = child(geometry, 'Vertices')[1][0].reshape(-1, 3)
    index = child(geometry, 'PolygonVertexIndex')[1][0]
    uv_layer = child(geometry, 'LayerElementUV')
    uv = child(uv_layer, 'UV')[1][0].reshape(-1, 2)
    uv_index = child(uv_layer, 'UVIndex')[1][0]

    tris, tri_uvs, polygon = [], [], []
    for corner, raw in enumerate(index):
        last = raw < 0
        polygon.append((~raw if last else raw, uv_index[corner]))
        if last:
            for i in range(1, len(polygon) - 1):
                fan = (polygon[0], polygon[i], polygon[i + 1])
                tris.append([verts[v] for v, _ in fan])
                tri_uvs.append([uv[t] for _, t in fan])
            polygon = []
    tris = np.array(tris, dtype=float)
    # The node carries "Lcl Rotation -90 0 0": (x, y, z) -> (x, z, -y)
    tris = np.stack([tris[..., 0], tris[..., 2], -tris[..., 1]], axis=-1)
    return (upright(tris) if straighten else tris), np.array(tri_uvs, dtype=float)


def upright(tris):
    """Rotates around Z so the arm-to-fingers axis points along +Y."""
    a, b, c = tris[:, 0], tris[:, 1], tris[:, 2]
    area = np.linalg.norm(np.cross(b - a, c - a), axis=1)
    xy = tris.mean(1)[:, :2]
    xy = xy - np.average(xy, axis=0, weights=area)
    _, vectors = np.linalg.eigh((xy * area[:, None]).T @ xy)
    axis = vectors[:, -1] * np.sign(vectors[1, -1])
    angle = np.arctan2(axis[0], axis[1])
    cos, sin = np.cos(angle), np.sin(angle)
    return tris @ np.array([[cos, -sin, 0], [sin, cos, 0], [0, 0, 1]]).T


# ---------------------------------------------------------------- voxelising
def voxelize(tris, uvs, texture, res, longest=44.0):
    """Surface voxelisation inside the 0..res grid. Returns colour and glow grids."""
    lo, hi = tris.reshape(-1, 3).min(0), tris.reshape(-1, 3).max(0)
    scale = (res - 0.001) / (hi - lo).max()
    pts = (tris - lo) * scale
    pad = (res - (hi - lo) * scale) / 2
    pts += pad

    colour = np.zeros((res, res, res, 3))
    glow_sum = np.zeros((res, res, res, 3))
    count = np.zeros((res, res, res))
    glow_count = np.zeros((res, res, res))
    th, tw = texture.shape[:2]
    rng = np.random.default_rng(7)
    for tri, t_uv in zip(pts, uvs):
        a, b, c = tri
        area = np.linalg.norm(np.cross(b - a, c - a)) / 2
        n = int(area * 40) + 12
        r1, r2 = np.sqrt(rng.random(n)), rng.random(n)
        w = np.stack([1 - r1, r1 * (1 - r2), r1 * r2], axis=1)
        w = np.vstack([w, np.eye(3)])
        p = w @ tri
        q = w @ t_uv
        tx = np.clip((q[:, 0] % 1.0 * tw).astype(int), 0, tw - 1)
        ty = np.clip(((1.0 - q[:, 1] % 1.0) * th).astype(int), 0, th - 1)
        c_s = texture[ty, tx]
        v = np.clip(p.astype(int), 0, res - 1)
        key = (v[:, 0], v[:, 1], v[:, 2])
        np.add.at(colour, key, c_s)
        np.add.at(count, key, 1)
        bright = (c_s[:, 2] > 165) & (c_s[:, 2] > c_s[:, 1] * 1.5)
        gkey = (v[bright, 0], v[bright, 1], v[bright, 2])
        np.add.at(glow_sum, gkey, c_s[bright])
        np.add.at(glow_count, gkey, 1)

    solid = count > 0
    colour[solid] /= count[solid][:, None]
    # lift the very dark base texture a little so details read in game
    colour = 255 * (np.clip(colour / 255, 0, 1) ** 0.85)
    glow = solid & (glow_count > count * 0.22)
    colour[glow] = glow_sum[glow] / glow_count[glow][:, None]
    return colour.astype(np.uint8), solid, glow


def exterior_air(solid):
    """Empty cells connected to the outside (grid padded by one cell)."""
    padded = np.pad(solid, 1)
    air = np.zeros_like(padded)
    air[0, :, :] = True
    while True:
        grown = air.copy()
        for axis in range(3):
            for shift in (1, -1):
                grown |= np.roll(air, shift, axis)
        grown &= ~padded
        if np.array_equal(grown, air):
            return air
        air = grown


# face name -> (axis, direction, image u axis, u sign, image v axis, v sign)
FACES = {
    'east': (0, 1, 2, -1, 1, -1),
    'west': (0, -1, 2, 1, 1, -1),
    'up': (1, 1, 0, 1, 2, 1),
    'down': (1, -1, 0, 1, 2, -1),
    'south': (2, 1, 0, 1, 1, -1),
    'north': (2, -1, 0, -1, 1, -1),
}


def layer_faces(colour, solid, glow, air):
    """Yields (face, layer, bounds, rgba image, is_glow)."""
    res = solid.shape[0]
    for face, (axis, direction, ua, us, va, vs) in FACES.items():
        shift = [1, 1, 1]
        shift[axis] += direction
        neighbour = air[shift[0]:shift[0] + res, shift[1]:shift[1] + res, shift[2]:shift[2] + res]
        exposed = solid & neighbour
        for is_glow in (False, True):
            mask = exposed & (glow == is_glow)
            for layer in range(res):
                cells = np.argwhere(np.take(mask, layer, axis=axis))
                if not len(cells):
                    continue
                others = [a for a in range(3) if a != axis]
                ui, vi = others.index(ua), others.index(va)
                u0, u1 = cells[:, ui].min(), cells[:, ui].max() + 1
                v0, v1 = cells[:, vi].min(), cells[:, vi].max() + 1
                image = np.zeros((v1 - v0, u1 - u0, 4), np.uint8)
                for cell in cells:
                    pos = [0, 0, 0]
                    pos[axis] = layer
                    pos[others[0]], pos[others[1]] = cell
                    px = cell[ui] - u0 if us > 0 else u1 - 1 - cell[ui]
                    py = cell[vi] - v0 if vs > 0 else v1 - 1 - cell[vi]
                    texel = colour[tuple(pos)]
                    image[py, px] = texel if len(texel) == 4 else [*texel, 255]
                yield face, layer, {ua: (u0, u1), va: (v0, v1)}, image, is_glow


def pack_atlas(images, texel):
    """Shelf-packs the layer images into the smallest square power-of-two atlas."""
    order = sorted(range(len(images)), key=lambda i: -images[i].shape[0])
    size = 128
    while size <= 4096:
        places, x, y, row = {}, 0, 0, 0
        for i in order:
            h, w = (d * texel for d in images[i].shape[:2])
            if x + w > size:
                x, y, row = 0, y + row + texel, 0
            if y + h > size or w > size:
                break
            places[i] = (x, y)
            x += w + texel
            row = max(row, h)
        else:
            atlas = Image.new('RGBA', (size, size), (0, 0, 0, 0))
            for i, (px, py) in places.items():
                img = Image.fromarray(images[i])
                atlas.paste(img.resize((img.width * texel, img.height * texel), Image.NEAREST), (px, py))
            return atlas, places, size
        size *= 2
    raise SystemExit('Texture atlas too large; lower --res')


def build_model(name, colour, solid, glow, display, texel=4, extent=(-16.0, 32.0)):
    res = solid.shape[0]
    unit = (extent[1] - extent[0]) / res
    faces = list(layer_faces(colour, solid, glow, ~np.pad(solid, 1) if name in HOLLOW else exterior_air(solid)))
    atlas, places, size = pack_atlas([f[3] for f in faces], texel)
    elements = []
    for i, (face, layer, bounds, image, is_glow) in enumerate(faces):
        axis, direction = FACES[face][:2]
        start, stop = [0.0] * 3, [0.0] * 3
        for a, (b0, b1) in bounds.items():
            start[a], stop[a] = extent[0] + b0 * unit, extent[0] + b1 * unit
        plane = extent[0] + (layer + (1 if direction > 0 else 0)) * unit
        start[axis] = stop[axis] = plane
        px, py = places[i]
        h, w = image.shape[:2]
        k = 16 / size
        element = {
            'from': [round(float(v), 4) for v in start],
            'to': [round(float(v), 4) for v in stop],
            'faces': {face: {'uv': [px * k, py * k, (px + w * texel) * k, (py + h * texel) * k],
                             'texture': '#0'}},
        }
        if is_glow:
            element['light_emission'] = 15
            element['shade'] = False
        elements.append(element)

    write_json(PACK / f'assets/omen/models/item/{name}.json', {
        'textures': {'0': f'omen:item/{name}', 'particle': f'omen:item/{name}'},
        'gui_light': 'front',
        'elements': elements,
        'display': display,
    })
    target = PACK / f'assets/omen/textures/item/{name}.png'
    target.parent.mkdir(parents=True, exist_ok=True)
    atlas.save(target)
    write_json(PACK / f'assets/omen/items/{name}.json',
               {'model': {'type': 'minecraft:model', 'model': f'omen:item/{name}'}})
    print(f'{name}: {int(solid.sum())} voxels, {len(elements)} elements, atlas {size}px')


# ---------------------------------------------------------------- other assets
# Shells seen from inside and outside alike
HOLLOW = ('smoke', 'cover_preview')


def cover_preview(res=32):
    """See-through violet globe with brighter grid lines: the size of the smoke being aimed."""
    centre = (res - 1) / 2
    grid = np.indices((res, res, res)).transpose(1, 2, 3, 0) - centre
    dist = np.linalg.norm(grid, axis=-1)
    outer = res / 2
    solid = (dist <= outer) & (dist > outer - 1.3)
    x, y, z = grid[..., 0], grid[..., 1], grid[..., 2]
    latitude = np.degrees(np.arcsin(np.clip(y / np.maximum(dist, 1e-6), -1, 1)))
    longitude = np.degrees(np.arctan2(z, x))
    lines = (np.abs((latitude + 90) % 30 - 15) > 12.5) | (np.abs(longitude % 45 - 22.5) > 20)
    rim = np.abs(latitude) < 4  # the band at ground level when the smoke sits on the floor
    colour = np.zeros((res, res, res, 4), np.uint8)
    colour[solid] = [120, 55, 230, 50]
    colour[solid & lines] = [165, 100, 255, 160]
    colour[solid & rim] = [215, 175, 255, 225]
    return colour, solid, solid.copy()


def smoke_sphere(res=32):
    centre = (res - 1) / 2
    grid = np.indices((res, res, res)).transpose(1, 2, 3, 0) - centre
    dist = np.linalg.norm(grid, axis=-1)
    outer = res / 2
    solid = (dist <= outer) & (dist > outer - 1.8)

    rng = np.random.default_rng(3)
    coarse = rng.random((9, 9, 9))
    xs = np.linspace(0, 7.999, res)
    i = xs.astype(int)
    f = xs - i
    noise = coarse
    for axis in range(3):
        shape = [1, 1, 1]
        shape[axis] = res
        weight = f.reshape(shape)
        noise = np.take(noise, i, axis) * (1 - weight) + np.take(noise, i + 1, axis) * weight
    dark, light = np.array([14, 9, 28]), np.array([62, 38, 112])
    colour = (dark + (light - dark) * noise[..., None] ** 1.5).astype(np.uint8)
    return colour, solid, np.zeros_like(solid)


def ring_model():
    """A flat circle on the ground that marks a teleport destination."""
    size = 64
    y, x = np.mgrid[0:size, 0:size]
    dist = np.hypot(x - 31.5, y - 31.5)
    shown = ((dist <= 31.5) & (dist >= 25)) | ((dist <= 17) & (dist >= 14)) | (dist <= 4)
    image = np.zeros((size, size, 4), np.uint8)
    image[shown] = [150, 80, 255, 255]
    image[shown & (dist >= 29)] = [215, 180, 255, 255]
    Image.fromarray(image).save(PACK / 'assets/omen/textures/item/ring.png')
    face = {'uv': [0, 0, 16, 16], 'texture': '#0'}
    write_json(PACK / 'assets/omen/models/item/ring.json', {
        'textures': {'0': 'omen:item/ring', 'particle': 'omen:item/ring'},
        'elements': [{'from': [-16, 8, -16], 'to': [32, 8, 32], 'faces': {'up': face, 'down': face},
                      'light_emission': 15, 'shade': False}],
    })
    write_json(PACK / 'assets/omen/items/ring.json',
               {'model': {'type': 'minecraft:model', 'model': 'omen:item/ring'}})


def overlay_textures():
    """Full screen darkness for Paranoia, drawn through a custom font glyph."""
    size = 256
    y, x = np.mgrid[0:size, 0:size]
    rng = np.random.default_rng(11)
    noise = np.array(Image.fromarray((rng.random((16, 16)) * 255).astype(np.uint8))
                     .resize((size, size), Image.BICUBIC), float) / 255
    dist = np.hypot(x - 127.5, (y - 127.5) * 1.35)
    ramp = np.clip((dist - 10) / 55, 0, 1)
    alpha = 165 + 88 * ramp
    centre = np.dstack([6 + 26 * noise * (1 - 0.5 * ramp), 3 + 8 * noise, 14 + 46 * noise, alpha])
    edge = np.dstack([6 + 13 * noise, 3 + 8 * noise, 14 + 23 * noise, np.full_like(noise, 253)])
    folder = PACK / 'assets/omen/textures/font'
    folder.mkdir(parents=True, exist_ok=True)
    Image.fromarray(centre.astype(np.uint8)).save(folder / 'veil_center.png')
    Image.fromarray(edge.astype(np.uint8)).save(folder / 'veil_edge.png')

    # faint violet edges for the phased view while placing Dark Cover
    haze = np.clip((dist - 35) / 90, 0, 1)
    phase = np.dstack([70 + 40 * noise, 30 + 20 * noise, 150 + 60 * noise, 28 + 90 * haze])
    Image.fromarray(phase.astype(np.uint8)).save(folder / 'veil_phase.png')

    def bitmap(file, char):
        return {'type': 'bitmap', 'file': f'omen:font/{file}.png', 'height': 256, 'ascent': 125, 'chars': [char]}

    write_json(PACK / 'assets/omen/font/overlay.json', {'providers': [
        bitmap('veil_edge', ''),
        bitmap('veil_center', ''),
        bitmap('veil_phase', ''),
        # a bitmap glyph advances by width + 1; this removes the 1px gap
        {'type': 'space', 'advances': {'': -1}},
    ]})


def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, separators=(',', ':')), encoding='utf-8')


# Left-hand slots are left out on purpose: the game mirrors the right-hand ones.
GAUNTLET_DISPLAY = {
    'gui': {'rotation': [10, -25, -35], 'translation': [0, 0, 0], 'scale': [0.36, 0.36, 0.36]},
    'ground': {'rotation': [0, 0, 0], 'translation': [0, 3, 0], 'scale': [0.25, 0.25, 0.25]},
    'fixed': {'rotation': [0, 180, -35], 'translation': [0, 0, 0], 'scale': [0.42, 0.42, 0.42]},
    'head': {'rotation': [0, 180, 0], 'translation': [0, 14, 0], 'scale': [0.4, 0.4, 0.4]},
    # fingers continue down the arm, glowing side faces outward
    'thirdperson_righthand': {'rotation': [-90, 90, 0], 'translation': [0, 0, 0], 'scale': [0.32, 0.32, 0.32]},
    'firstperson_righthand': {'rotation': [-45, 10, 10], 'translation': [0, 3, 0], 'scale': [0.28, 0.28, 0.28]},
}


# Floats in the air, front (+Z) facing the flight direction; the plugin turns it.
PROJECTILE_DISPLAY = {
    'gui': {'rotation': [20, 225, 0], 'translation': [0, 0, 0], 'scale': [0.36, 0.36, 0.36]},
}


def fbx_model(name, folder, res, display):
    fbx = next((ROOT / folder).glob('**/*.fbx'))
    texture = np.array(Image.open(fbx.with_suffix('.png')).convert('RGB').resize((1024, 1024), Image.LANCZOS), float)
    tris, uvs = load_mesh(fbx, straighten=name == 'gauntlet')
    size = np.ptp(tris.reshape(-1, 3), axis=0)
    print(f'{name} mesh: {len(tris)} triangles, size x/y/z = {size.round(3)}')
    build_model(name, *voxelize(tris, uvs, texture, res), display)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--res', type=int, default=44, help='voxel resolution of the gauntlet (16-64)')
    args = parser.parse_args()

    fbx_model('gauntlet', 'Omen_Shadow_Gauntlet_', args.res, GAUNTLET_DISPLAY)
    fbx_model('paranoia', 'Paranoia_Projectile', 40, PROJECTILE_DISPLAY)
    build_model('smoke', *smoke_sphere(), {}, texel=2)
    build_model('cover_preview', *cover_preview(), {}, texel=2)
    ring_model()
    overlay_textures()
    write_json(PACK / 'pack.mcmeta', {'pack': {
        'description': 'Omen Shadow Gauntlet (omen-mc)',
        'pack_format': 64,
        'supported_formats': [46, 999],
        'min_format': 46,
        'max_format': 999,
    }})

    DIST.mkdir(exist_ok=True)
    with zipfile.ZipFile(DIST / 'OmenPack.zip', 'w', zipfile.ZIP_DEFLATED) as z:
        for f in sorted(PACK.rglob('*')):
            if f.is_file():
                z.write(f, f.relative_to(PACK).as_posix())
    print('wrote', DIST / 'OmenPack.zip')


if __name__ == '__main__':
    main()

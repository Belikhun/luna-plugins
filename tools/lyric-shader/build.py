#!/usr/bin/env python3
"""Builds the Luna Lyrics FX resource pack.

Everything the server and the shader must agree on lives in this file: the
marker colours, the pill glyphs and their geometry. It writes the generated
parts of the pack (the marker lookup the shaders import, the pill textures,
the font) and zips the pack. The hand-written shaders are left alone.

	python3 build.py            # regenerate, check, zip
	python3 build.py --check    # regenerate and check only

Standard library only.
"""

import json
import struct
import sys
import zipfile
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
PACK = HERE / "pack"
ZIP = HERE / "luna-lyrics-fx.zip"

# ── markers ──────────────────────────────────────────────────────────────────
# A text colour the shader recognises. Every channel is 2 mod 4, so the game's
# shadow colour (a quarter, in float, truncated) never sits on a rounding edge.
ROLES = {"sung": 1, "current": 2, "pending": 3, "halo": 4, "pill": 5, "aura": 6}
KIAI = 8
SHADOW = 16
BEAT = 32
PHASE_SHIFT = 6	# the beat phase, 0..15, sits in bits 6 to 9

# A kiai marker has 16 beat variants, one per phase (the beat's world tick & 15).
# Variant p is the rest colour with red one step down (which is what says "beat"),
# green (p & 3) steps down and blue (p >> 2) steps down, a step being 4: the
# smallest change that moves the shadow's quarter bucket too.
BEAT_PHASES = 16
BEAT_STEP = 4
# The server goes back to the rest marker once a beat is this many ticks old. It
# has to be under BEAT_PHASES, where the age wraps and the pulse would fire again.
BEAT_REST_AFTER_TICKS = 12

MARKERS = [
	# role, kiai, colour
	("sung", False, 0xE6D2FE),
	("current", False, 0xFEFAFE),
	("pending", False, 0x6E5E8E),
	("halo", False, 0xC286FA),
	("pill", False, 0x9A6EF6),
	("aura", False, 0xB28AF6),
	("sung", True, 0xFEE68A),
	("current", True, 0xFEFAEA),
	("pending", True, 0x8E6E5E),
	("halo", True, 0xFA923E),
	("pill", True, 0xF6762A),
	("aura", True, 0xF6A23E),
]

# The chat colours and their shadows: text the game draws all the time.
ORDINARY = [
	0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
	0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF,
]

# ── pill glyphs ──────────────────────────────────────────────────────────────
FONT = "luna:lyric_fx"
CELL_HEIGHT = 32	# font pixels; the cell's top is 12 px above the line's top
ASCENT = 19
CAP_WIDTH = 16
BAR_BITS = 8	# bars of 1, 2, 4 … 128 px

CP_CAP_LEFT = 0xF500
CP_CAP_RIGHT = 0xF501
CP_BAR = 0xF510	# + bit
CP_BACK = 0xF520	# + bit: a space of -(1 << bit)
CP_ENTER = 0xF530	# a space of -CAP_WIDTH
CP_ALIGN = 0xF531	# a space of CAP_WIDTH - 1

KIND_CAP_LEFT = 1
KIND_BAR = 2
KIND_CAP_RIGHT = 3

# What a bar shows without the shader: a flat translucent band, rows of the cell.
BAND_TOP = 10
BAND_BOTTOM = 22	# exclusive
BAND_ALPHA = 96
BAND_EDGE_ALPHA = 44


def f32(value: float) -> float:
	"""Round a double to the nearest float, as Java's float arithmetic does."""
	return struct.unpack("f", struct.pack("f", value))[0]


def vertex_byte(channel: int, dim: float) -> int:
	"""The colour byte Font.StringRenderOutput hands the vertex buffer.

	Mirrors `(float) c / 255.0F * dimFactor`, then VertexConsumer.color's
	`(int) (f * 255.0F)`.
	"""
	scaled = f32(f32(channel / 255.0) * dim)
	return int(f32(scaled * 255.0))


def vertex_colour(colour: int, shadow: bool) -> int:
	dim = 0.25 if shadow else 1.0
	red = vertex_byte(colour >> 16 & 255, dim)
	green = vertex_byte(colour >> 8 & 255, dim)
	blue = vertex_byte(colour & 255, dim)
	return red << 16 | green << 8 | blue


def beat_colour(colour: int, phase: int) -> int:
	"""The beat variant of a kiai marker for one phase."""
	red = (colour >> 16 & 255) - BEAT_STEP
	green = (colour >> 8 & 255) - BEAT_STEP * (phase & 3)
	blue = (colour & 255) - BEAT_STEP * (phase >> 2)

	if min(red, green, blue) < 0:
		raise SystemExit(f"marker {colour:06X} has no room for its beat variants")

	return red << 16 | green << 8 | blue


def marker_table() -> list[dict]:
	"""Every vertex colour the shader reacts to: rest markers, beat variants, and the shadow of each."""
	rows = []

	for role, kiai, colour in MARKERS:
		variants = [(None, colour)]

		if kiai:
			variants += [(phase, beat_colour(colour, phase)) for phase in range(BEAT_PHASES)]

		for phase, text in variants:
			for shadow in (False, True):
				fx = ROLES[role] | (KIAI if kiai else 0) | (SHADOW if shadow else 0)

				if phase is not None:
					fx |= BEAT | phase << PHASE_SHIFT

				rows.append({
					"role": role,
					"kiai": kiai,
					"shadow": shadow,
					"phase": phase,
					"text": text,
					"vertex": vertex_colour(text, shadow),
					"fx": fx,
				})

	return rows


def check_markers(rows: list[dict]) -> None:
	seen = {}
	ordinary = set(ORDINARY) | {vertex_colour(colour, True) for colour in ORDINARY}

	for row in rows:
		if not row["shadow"] and row["vertex"] != row["text"]:
			raise SystemExit(f"marker {row['text']:06X} does not survive the float round trip")

		if row["vertex"] in seen:
			raise SystemExit(f"vertex colour {row['vertex']:06X} is claimed twice")

		if row["vertex"] in ordinary:
			raise SystemExit(f"vertex colour {row['vertex']:06X} is ordinary text")

		seen[row["vertex"]] = row

		for shift in (16, 8, 0):
			if (row["text"] >> shift & 255) % 4 != 2:
				raise SystemExit(f"marker {row['text']:06X} has a channel that is not 2 mod 4")

	# The shader does not list the beat variants: it measures how far a colour is
	# below the family's first one (beat_family). That holds only if every variant
	# lands exactly where the arithmetic says, shadows included.
	for row in rows:
		if row["phase"] is None:
			continue

		base, step = beat_family(rows, row["role"], row["shadow"])
		expected = base - (step * (row["phase"] & 3) << 8) - step * (row["phase"] >> 2)

		if row["vertex"] != expected:
			raise SystemExit(f"beat variant {row['text']:06X} lands on {row['vertex']:06X}, not {expected:06X}")


def beat_family(rows: list[dict], role: str, shadow: bool) -> tuple[int, int]:
	"""The vertex colour of a role's phase 0 variant, and what one step is in vertex bytes."""
	first = next(row for row in rows if row["role"] == role and row["shadow"] == shadow and row["phase"] == 0)
	return first["vertex"], 1 if shadow else BEAT_STEP


def write_marker_glsl(rows: list[dict]) -> None:
	lines = [
		"#version 150",
		"",
		"// Generated by tools/lyric-shader/build.py; edit the table there.",
		"//",
		"// The text colours Luna Lyrics FX reacts to. A vertex colour arrives as",
		"// normalised floats, so it is rounded back to bytes and compared whole.",
		"// Alpha is never part of the key: text_opacity moves it every frame.",
		"//",
		"// The result is role | 8 (kiai) | 16 (shadow pass) | 32 (beat) | phase << 6,",
		"// 0 for any other text.",
		"",
		"// How far `c` sits below a beat family's first colour: green counts the low",
		"// two bits of the phase and blue the high two, `step` bytes each. -1 when it",
		"// is not one of the family's 16.",
		"int luna_phase(ivec3 c, ivec3 first, int step) {",
		"\tivec3 d = first - c;",
		"",
		"\tif (d.r != 0 || d.g < 0 || d.b < 0 || d.g > 3 * step || d.b > 3 * step) {",
		"\t\treturn -1;",
		"\t}",
		"",
		"\tif (d.g % step != 0 || d.b % step != 0) {",
		"\t\treturn -1;",
		"\t}",
		"",
		"\treturn d.g / step + 4 * (d.b / step);",
		"}",
		"",
		"int luna_marker(vec3 rgb) {",
		"\tivec3 c = ivec3(round(rgb * 255.0));",
		"\tint key = c.r * 65536 + c.g * 256 + c.b;",
		"",
	]

	for row in rows:
		if row["phase"] is not None:
			continue

		note = row["role"] + (", kiai" if row["kiai"] else "") + (", shadow" if row["shadow"] else "")
		lines.append(f"\tif (key == 0x{row['vertex']:06X}) {{ return {row['fx']}; }} // {note}")

	lines += ["", "\tint phase;"]

	for role, kiai, colour in MARKERS:
		if not kiai:
			continue

		for shadow in (False, True):
			first, step = beat_family(rows, role, shadow)
			fx = ROLES[role] | KIAI | BEAT | (SHADOW if shadow else 0)
			vector = f"ivec3({first >> 16 & 255}, {first >> 8 & 255}, {first & 255})"
			note = role + ", kiai, beat" + (", shadow" if shadow else "")
			lines += [
				"",
				f"\tphase = luna_phase(c, {vector}, {step}); // {note}",
				"",
				"\tif (phase >= 0) {",
				f"\t\treturn {fx} + phase * {1 << PHASE_SHIFT};",
				"\t}",
			]

	lines += ["", "\treturn 0;", "}", ""]
	target = PACK / "assets/minecraft/shaders/include/luna_lyrics_markers.glsl"
	target.write_text("\n".join(lines), encoding="utf-8", newline="\n")


def png(width: int, height: int, pixels: list[tuple[int, int, int, int]]) -> bytes:
	"""An 8-bit RGBA PNG. Colour under zero alpha is kept: the shader reads it."""

	def chunk(kind: bytes, body: bytes) -> bytes:
		return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

	raw = bytearray()

	for y in range(height):
		raw.append(0)

		for x in range(width):
			raw.extend(pixels[y * width + x])

	header = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
	return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + chunk(b"IEND", b"")


def cell(width: int, kind: int) -> list[list[tuple[int, int, int, int]]]:
	"""One glyph cell. Colour is data for the shader, alpha is the fallback look.

	red   0xE0 | column (caps only; a bar is the same in every column)
	green 0xE0 | row
	blue  0xFC | kind
	The high bits keep the colour near white, since without the shader it
	multiplies the text colour.
	"""
	rows = []

	for y in range(CELL_HEIGHT):
		row = []

		for x in range(width):
			alpha = 0

			if kind == KIND_BAR:
				if BAND_TOP <= y < BAND_BOTTOM:
					alpha = BAND_ALPHA
				elif y in (BAND_TOP - 1, BAND_BOTTOM):
					alpha = BAND_EDGE_ALPHA

			column = x if kind != KIND_BAR else 31
			row.append((0xE0 | column, 0xE0 | y, 0xFC | kind, alpha))

		rows.append(row)

	return rows


def write_textures() -> dict[int, int]:
	"""Write the glyph sheets; returns each glyph's advance as the game computes it."""
	textures = PACK / "assets/luna/textures/font"
	advances = {}

	left = cell(CAP_WIDTH, KIND_CAP_LEFT)
	right = cell(CAP_WIDTH, KIND_CAP_RIGHT)
	caps = [pixel for y in range(CELL_HEIGHT) for pixel in left[y] + right[y]]
	(textures / "lyric_fx_caps.png").write_bytes(png(CAP_WIDTH * 2, CELL_HEIGHT, caps))
	advances[CP_CAP_LEFT] = bitmap_advance(left)
	advances[CP_CAP_RIGHT] = bitmap_advance(right)

	for bit in range(BAR_BITS):
		width = 1 << bit
		bar = cell(width, KIND_BAR)
		flat = [pixel for row in bar for pixel in row]
		(textures / f"lyric_fx_bar_{width}.png").write_bytes(png(width, CELL_HEIGHT, flat))
		advances[CP_BAR + bit] = bitmap_advance(bar)

	return advances


def bitmap_advance(rows: list[list[tuple[int, int, int, int]]]) -> int:
	"""BitmapProvider: the last column holding any alpha, plus one, plus the gap."""
	width = len(rows[0])
	actual = 0

	for x in range(width - 1, -1, -1):
		if any(row[x][3] != 0 for row in rows):
			actual = x + 1
			break

	# scale is 1: the provider's height equals the cell's
	return int(0.5 + actual) + 1


def write_font(advances: dict[int, int]) -> dict[int, float]:
	spaces = {CP_ENTER: -CAP_WIDTH, CP_ALIGN: CAP_WIDTH - advances[CP_CAP_LEFT]}

	for bit in range(BAR_BITS):
		spaces[CP_BACK + bit] = -(1 << bit)

	providers = [
		{"type": "space", "advances": {chr(cp): value for cp, value in sorted(spaces.items())}},
		{
			"type": "bitmap",
			"file": "luna:font/lyric_fx_caps.png",
			"height": CELL_HEIGHT,
			"ascent": ASCENT,
			"chars": [chr(CP_CAP_LEFT) + chr(CP_CAP_RIGHT)],
		},
	]

	for bit in range(BAR_BITS):
		providers.append({
			"type": "bitmap",
			"file": f"luna:font/lyric_fx_bar_{1 << bit}.png",
			"height": CELL_HEIGHT,
			"ascent": ASCENT,
			"chars": [chr(CP_BAR + bit)],
		})

	# The word in the pill is drawn from this font too, so that it shares the
	# pill's glyph sheet and therefore its draw call: glyphs on one sheet are
	# drawn in string order, pill first. On separate sheets the order of the two
	# batches is the renderer's choice (ImmediatelyFast keeps one buffer per sheet
	# and draws the word first). The default font's own includes give the word
	# exactly the widths it has there.
	for include in ("minecraft:include/space", "minecraft:include/default", "minecraft:include/unifont"):
		providers.append({"type": "reference", "id": include})

	target = PACK / "assets/luna/font/lyric_fx.json"
	target.write_text(json.dumps({"providers": providers}, indent="\t") + "\n", encoding="utf-8", newline="\n")

	merged = dict(advances)
	merged.update(spaces)
	return merged


def pill(word_advance: int) -> list[int]:
	"""The code points to emit before a word whose glyph advances sum to `word_advance`.

	This is the reference for the server's emitter (SPEC.md, "Emitting a pill").
	"""
	if not 2 <= word_advance <= 255:
		raise ValueError("a pill spans a word of 2 to 255 px")

	ink = word_advance - 1
	out = [CP_ENTER, CP_CAP_LEFT, CP_ALIGN]

	for bit in range(BAR_BITS - 1, -1, -1):
		if ink >> bit & 1:
			out += [CP_BAR + bit, CP_BACK]

	out.append(CP_CAP_RIGHT)

	for bit in range(BAR_BITS - 1, -1, -1):
		if word_advance >> bit & 1:
			out.append(CP_BACK + bit)

	return out


def check_pills(advances: dict[int, float]) -> None:
	"""Every width: zero net advance, never past the word's own end, gap-free cover."""
	for word_advance in range(2, 256):
		pen = 0.0
		reach = 0.0
		covered = []

		for cp in pill(word_advance):
			if cp == CP_CAP_LEFT:
				covered.append((pen, pen + CAP_WIDTH))
			elif cp == CP_CAP_RIGHT:
				covered.append((pen, pen + CAP_WIDTH))
			elif CP_BAR <= cp < CP_BAR + BAR_BITS:
				covered.append((pen, pen + (1 << (cp - CP_BAR))))

			pen += advances[cp]
			reach = max(reach, pen)

		if pen != 0:
			raise SystemExit(f"W={word_advance}: net advance {pen}")

		if reach > word_advance:
			raise SystemExit(f"W={word_advance}: pen reaches {reach}, past the word")

		covered.sort()

		if covered[0][0] != -CAP_WIDTH or covered[-1][1] != word_advance - 1 + CAP_WIDTH:
			raise SystemExit(f"W={word_advance}: pill spans {covered[0][0]}..{covered[-1][1]}")

		for before, after in zip(covered, covered[1:]):
			if before[1] != after[0]:
				raise SystemExit(f"W={word_advance}: pieces do not abut at {before[1]} / {after[0]}")


def write_zip() -> None:
	files = sorted(path for path in PACK.rglob("*") if path.is_file())

	with zipfile.ZipFile(ZIP, "w", zipfile.ZIP_DEFLATED) as archive:
		for path in files:
			info = zipfile.ZipInfo(path.relative_to(PACK).as_posix(), date_time=(2026, 1, 1, 0, 0, 0))
			info.compress_type = zipfile.ZIP_DEFLATED
			info.external_attr = 0o644 << 16
			archive.writestr(info, path.read_bytes())


def main() -> None:
	rows = marker_table()
	check_markers(rows)
	write_marker_glsl(rows)
	advances = write_font(write_textures())
	check_pills(advances)

	contract = {
		"font": FONT,
		"markers": [
			{
				"role": row["role"],
				"kiai": row["kiai"],
				"text": f"#{row['text']:06X}",
				"shadowVertex": f"#{vertex_colour(row['text'], True):06X}",
			}
			for row in rows if not row["shadow"] and row["phase"] is None
		],
		"beat": {
			"phases": BEAT_PHASES,
			"restAfterTicks": BEAT_REST_AFTER_TICKS,
			**{
				role: [f"#{beat_colour(colour, phase):06X}" for phase in range(BEAT_PHASES)]
				for role, kiai, colour in MARKERS if kiai
			},
		},
		"advances": {f"U+{cp:04X}": value for cp, value in sorted(advances.items())},
		"example": {"W": 23, "pill": " ".join(f"U+{cp:04X}" for cp in pill(23))},
	}
	(HERE / "contract.json").write_text(json.dumps(contract, indent="\t") + "\n", encoding="utf-8", newline="\n")

	if "--check" not in sys.argv:
		write_zip()
		print(f"wrote {ZIP}")

	print(json.dumps(contract, indent=2))


if __name__ == "__main__":
	main()

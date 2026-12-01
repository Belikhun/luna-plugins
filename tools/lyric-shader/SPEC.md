# Luna Lyrics FX: the contract

A Minecraft 1.20.1 resource pack (`pack_format` 15) that restyles lyric text and draws a glowing
pill behind the word being sung. The server opts text in by colour and draws the pill with glyphs
from one font. Nothing else in the game changes.

`build.py` is the source of truth for every number here and writes them to `contract.json`.
`preview.png` is the pack's real shaders drawn on a GPU (rows 1 to 9), then the same text through
vanilla's programs (rows 10, 11), then today's look (row 12).

## 1. Marker colours

Colour a run of text with one of these and the shader takes it over. Use the hex exactly.

| Role | Normal | Kiai | With the shader |
| --- | --- | --- | --- |
| sung | `#E6D2FE` | `#FEE68A` | lavender / gold gradient drifting along the line, a sheen passing over it |
| current | `#FEFAFE` | `#FEFAEA` | near white, faintly iridescent / warm |
| pending | `#6E5E8E` | `#8E6E5E` | dim, a trace of the sheen |
| halo | `#C286FA` | `#FA923E` | flowing violet / orange tint that pulses (2 s / 1 s) |
| pill | `#9A6EF6` | `#F6762A` | only for `luna:lyric_fx` glyphs, section 2 |

These map onto `lyrics.style.sung|current|pending|glow` and their `kiai-` forms. The pill colour is
new. Without the shader a marker is simply that colour, and they were picked to sit next to today's
palette.

- The shader keys on RGB only, so `text_opacity` fades work as before. Below 10 % opacity marked
  text and the pill vanish together, as vanilla text does.
- No effect moves a vertex. Advances are untouched; keep bold off as now.
- Italic, underline and strikethrough are not styled; do not use them on marked text.

### Shadows

The brief's formula is not what 1.20.1 does. `Font.StringRenderOutput` multiplies each channel by
`0.25F` in float and `VertexConsumer.color` truncates, so a shadow's byte is `floor(c / 4)`. Every
marker channel is 2 mod 4, which keeps that off a rounding edge. The shader recognises these shadow
colours (`shadowVertex` in `contract.json`):

- sung, current, pending: drawn as a deep tinted ink (`#150B2E`, kiai `#2A0F05`) at 65 % alpha.
- halo and pill: not drawn.

Keep `shadow: true`.

## 2. The pill

Font `luna:lyric_fx`. All of it sits in U+F500 to U+F5FF.

| Code point | What | Advance |
| --- | --- | --- |
| U+F500 | left cap, 8 px wide | 1 |
| U+F501 | right cap, 8 px wide | 1 |
| U+F510 + k, k = 0..7 | bar, 2^k px wide (1, 2, 4 … 128) | 2^k + 1 |
| U+F520 + k, k = 0..7 | space | −2^k |
| U+F530 | space | −8 |
| U+F531 | space | +7 |

A bitmap glyph advances by its drawn width plus 1, so each bar is followed by U+F520 (−1). The caps
are fully transparent in the texture, which is why they advance by 1 and why they cost the line no
width.

### Emitting a pill

`W` is the sum of the word's glyph advances in the default font (`FontWidths.width(word) + 1`).
With the pen at the word's start, emit in font `luna:lyric_fx`, coloured with the pill marker:

1. U+F530, U+F500, U+F531
2. for each set bit k of `W − 1`, highest first: U+F510 + k, U+F520
3. U+F501
4. for each set bit k of `W`, highest first: U+F520 + k

then the word itself in the default font with the `current` marker. `pill()` in `build.py` is the
reference.

Example, `W = 23` (`W − 1 = 22 = 16 + 4 + 2`, `W = 16 + 4 + 2 + 1`):

```
F530 F500 F531  F514 F520  F512 F520  F511 F520  F501  F524 F522 F521 F520
```

In MiniMessage: `<font:luna:lyric_fx><#9A6EF6>…</#9A6EF6></font><#FEFAFE>word`.

The net advance is 0 and the pen never goes further right than the word's own end, so the client's
line breaker sees nothing new. Two conditions keep that true:

- **Emit a pill only when `2 ≤ W ≤ 255` and the word's whole unbroken run fits the line.** The run
  is the word plus the syllables joined to it without a space (`oh-oh-oh`); its advance must be
  ≤ `line_width`. A run wider than the line is broken mid-word by the client, and a pill inside it
  moves that break.
- The pill goes immediately before its word, after the space, never before the space.

The pill is horizontally `[x − 4, x + W + 3)` around a word starting at `x`: 4 px beyond the ink on
each side, where the gap between two words' ink is 5 px. Vertically it spans 2 px above the line's
top to 10 px below it (accents and descenders included), with a 3.5 px glow past that. On a wrapped
lyric its glow reaches the neighbouring rows.

The halo copy takes no pill.

## 3. Text display flags

No change is needed. Keep `see_through: true`: that program does no depth test and writes no depth,
so the pill, its glow and the word blend in the order they are drawn (pill first, verified from
`MultiBufferSource.BufferSource`: the pill's font has its own glyph sheet, so its buffer is flushed
when the word's first glyph arrives).

`rendertype_text` (see-through off) is overridden too and adds fog, but it is the weaker choice: the
glow is cut at 10 % alpha because fainter fragments would still write depth, and the word and the
pill are coplanar quads under a `LEQUAL` test, which I could not prove free of z-fighting.

`rendertype_text_intensity*` is not overridden: 1.20.1 uses it for TTF fonts only (bitmap and
unifont glyphs are "coloured" sheets).

## 4. Who sees what

| Client | Result |
| --- | --- |
| pack on | the effects |
| pack on, Iris/Oculus shader pack active | marker colours as plain colours; a flat translucent band exactly as wide as the word's ink, in the pill colour (rows 10, 11 of `preview.png`) |
| **pack absent** | marker colours are fine, but **every pill code point is a missing-glyph box** and the line's width and wrapping change |

So the pill needs the pack to be required, or a per-player switch. Markers alone are safe for anyone.

## 5. Side effects on other text

- Any text in the game coloured exactly a marker gets the effect. That is the opt-in.
- A shadow colour is shared by the 64 text colours in the same quarter bucket (for `#E6D2FE`: red
  E4 to E7, green D0 to D3, blue FC to FF). Unrelated text in one of those buckets keeps its own
  colour but gets the tinted lyric shadow, or none in the halo and pill buckets.
- Everything else is bit-identical to vanilla (section 6).

## 6. Rebuilding

```
python3 build.py          # regenerates the marker lookup, textures, font, contract.json and the zip
python3 build.py --check  # the same without the zip
```

It refuses to finish if a marker does not survive the game's float conversion, if two vertex colours
collide, or if any `W` from 2 to 255 has a non-zero net advance, a pen past the word's end, or a
gap between pieces. Effect colours, speeds and pill geometry are constants at the top of
`pack/assets/minecraft/shaders/include/luna_lyrics_fx.glsl`; the pill's height and band rows also
live in `build.py` (`CELL_HEIGHT`, `ASCENT`, `BAND_*`) and must move together.

Animation runs on `GameTime`, which wraps every 20 minutes, so every speed is a whole number of
cycles per 20 minutes (`luna_cycle(n)`: one cycle takes `1200 / n` seconds).

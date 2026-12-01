# Luna Lyrics FX: the contract

A Minecraft 1.20.1 resource pack (`pack_format` 15) that restyles lyric text and draws a glowing
pill behind the word being sung. The server opts text in by colour and draws the pill with glyphs
from one font. Nothing else in the game changes.

`build.py` is the source of truth for every number here and writes them to `contract.json`.
`preview.png` is the pack's real shaders drawn on a GPU, each row labelled: the normal and kiai
looks over a dark, a grey and a bright background, the beat pulse at 0, 2, 5 and 9 ticks, the aura,
then the same text through vanilla's programs.

## 1. Marker colours

Colour a run of text with one of these and the shader takes it over. Use the hex exactly.

| Role | Normal | Kiai (rest) | With the shader |
| --- | --- | --- | --- |
| sung | `#E6D2FE` | `#FEE68A` | white at the top of the line running down to a moving pink, violet and blue; in kiai a flame, white hot over gold over a flickering ember foot. A band of light crosses it now and then |
| current | `#FEFAFE` | `#FEFAEA` | white, a trace of tint at its foot |
| pending | `#6E5E8E` | `#8E6E5E` | unlit: a dim two-tone, a trace of the passing light |
| halo | `#C286FA` | `#FA923E` | flowing violet / orange light that breathes |
| pill | `#9A6EF6` | `#F6762A` | only for `luna:lyric_fx` glyphs, section 2 |
| aura | `#B28AF6` | `#F6A23E` | only for `luna:lyric_fx` glyphs, optional, section 3 |

These map onto `lyrics.style.sung|current|pending|glow` and their `kiai-` forms; pill and aura have
no counterpart there. Without the shader a marker is simply that colour, and they were picked to sit
next to today's palette. A marker is a key, not the colour drawn: the look lives in
`luna_lyrics_fx.glsl`.

- The shader keys on RGB only, so `text_opacity` fades work as before. Below 10 % opacity marked
  text and the pill vanish together, as vanilla text does.
- No effect moves a vertex. Advances are untouched; keep bold off as now.
- Italic, underline and strikethrough are not styled; do not use them on marked text.
- The gradient down a glyph is placed by its sheet: the default font's 8 px cells, the accented
  sheet's 12 px cells, unifont. A custom font's glyphs get a gradient over their own height.

### Shadows

The brief's formula is not what 1.20.1 does. `Font.StringRenderOutput` multiplies each channel by
`0.25F` in float and `VertexConsumer.color` truncates, so a shadow's byte is `floor(c / 4)`. Every
marker channel is 2 mod 4, which keeps that off a rounding edge. The shader recognises these shadow
colours (`shadowVertex` in `contract.json`):

- sung, current, halo: drawn as a saturated fringe of light (violet, in kiai ember orange) in place
  of a dark shadow. A glyph's shadow is the only room it has for light of its own. The fringe is
  still darker than the word, so it keeps the word readable over a bright sky.
- pending: a deep tinted ink at about 60 % alpha.
- pill and aura: not drawn.

Keep `shadow: true`.

### The beat (kiai only)

The shader cannot hear the song, so the server tells it when a beat landed, in the colour.

Every kiai marker has 16 **beat variants**, one per phase. `contract.json` lists them as
`beat.<role>[phase]`. Variant `p` is the rest colour with red lowered by 4, green lowered by
`4 * (p & 3)` and blue lowered by `4 * (p >> 2)` (`beat_colour()` in `build.py`), so without the
shader a beat variant is the rest colour to the eye.

**The phase is `beatTick & 15`**, where `beatTick` is `level.getGameTime()` on the tick the beat is
heard. The client's `GameTime` uniform is that same world clock at frame rate, so the shader works
out the beat's age as `mod(GameTime * 24000 - phase, 16)` ticks and draws a flare that is full as
the beat lands, a third after 4 ticks, a sixteenth after 8 and nothing at 16.

What the server does for the line being sung, while it is in kiai:

1. **On a beat**: recolour the line with the beat variants of that phase. Every role of the line
   takes the same phase: sung, current, pending, the pill, and the halo copy (and its aura).
   Send it on the beat's own tick. Up to 2 ticks early is fine and makes the flare land exactly:
   the age then reads 14 or 15, where the flare is nothing, and wraps to 0 on the beat.
2. **Between beats** nothing needs sending. A new beat simply replaces the phase.
3. **Rest**: once the last beat is 12 ticks old (`beat.restAfterTicks`) and no newer one has been
   sent, go back to the plain kiai markers. This has to happen before the beat is 16 ticks old:
   the age wraps there and the flare would fire again by itself. At 150 bpm a beat is 8 ticks, so
   the line never rests; under 100 bpm it rests between beats.
4. Leaving kiai, or the line ending, switches to the normal markers as today. Lines that are not
   being sung keep the rest markers.

What a beat does: sung text flashes white hot and its fringe flares yellow, the current word goes
pure white, the pill's rim and its light flare and widen and it throws a ring of light outwards,
pending text and the halo warm up briefly, the aura brightens.

The 24000-tick wrap of `GameTime` is harmless: 24000 is a multiple of 16. There are no beat
variants for the normal palette.

## 2. The pill

Font `luna:lyric_fx`. All of it sits in U+F500 to U+F5FF.

| Code point | What | Advance |
| --- | --- | --- |
| U+F500 | left cap, 16 px wide | 1 |
| U+F501 | right cap, 16 px wide | 1 |
| U+F510 + k, k = 0..7 | bar, 2^k px wide (1, 2, 4 … 128) | 2^k + 1 |
| U+F520 + k, k = 0..7 | space | −2^k |
| U+F530 | space | −16 |
| U+F531 | space | +15 |

The code points and the emitting rule are unchanged from the first version of the pack; only the
size of the glyphs grew (caps from 8 to 16 px, the cell from 20 to 32 px tall), to give the light
room. A server that emits by code point needs no change.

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

then the word itself with the `current` marker, **also in font `luna:lyric_fx`**, which includes the
default font's glyphs (the same three includes vanilla's `default.json` lists), so it measures the
same. `pill()` in `build.py` is the
reference.

Example, `W = 23` (`W − 1 = 22 = 16 + 4 + 2`, `W = 16 + 4 + 2 + 1`):

```
F530 F500 F531  F514 F520  F512 F520  F511 F520  F501  F524 F522 F521 F520
```

In MiniMessage: `<font:luna:lyric_fx><#9A6EF6>…</#9A6EF6><#FEFAFE>word</#FEFAFE></font>`.

The net advance is 0 and the pen never goes further right than the word's own end, so the client's
line breaker sees nothing new. Two conditions keep that true:

- **Emit a pill only when `2 ≤ W ≤ 255` and the word's whole unbroken run fits the line.** The run
  is the word plus the syllables joined to it without a space (`oh-oh-oh`); its advance must be
  ≤ `line_width`. A run wider than the line is broken mid-word by the client, and a pill inside it
  moves that break.
- The pill goes immediately before its word, after the space, never before the space.

The pill's body is horizontally `[x − 4, x + W + 3)` around a word starting at `x`: 4 px beyond the
ink on each side, where the gap between two words' ink is 5 px. Vertically it spans 2 px above the
line's top to 10 px below it (accents and descenders included). Its light reaches 10 px past the
body on every side, so it falls on the neighbouring words and, on a wrapped lyric, on the rows above
and below. Text drawn before the pill (the sung words) sits under that light, text drawn after it on
top.

The body is a gradient lit from above with a gloss over its top rows, a bright rim, light gathered
inside the edge and a band of light crossing it. Outside it a tight bright line of light and a wide
soft one, which breathes (in kiai it flickers).

The halo copy takes no pill.

## 3. The aura (optional)

The glow of a word can only be drawn where a quad is, and a glyph's quad is the glyph. The aura is
how a whole line gets light around it: the pill's glyphs, emitted exactly as a pill, coloured with
the **aura** marker. The shader draws them as a soft haze with no body.

It is meant for the halo copy: put an aura before every word of it that passes the pill's two
conditions (section 2), each followed by its word in the halo marker. An aura has zero net advance
like a pill, so the halo copy still wraps as the line does. In kiai it has beat variants and
brightens with the beat. Rows 3, 12 and 13 of `preview.png` show it.

Nothing else depends on it. Without it the line looks as rows 1 and 2 do.

## 4. Text display flags

No change is needed. Keep `see_through: true`: that program does no depth test and writes no depth,
so the pill, its glow and the word blend in the order they are drawn. That order is only certain
inside one draw call, which is why the word is emitted in the pill's font: on one glyph sheet the
quads go down in string order, pill first. A word left in the default font sits on another sheet,
and vanilla's `BufferSource` happens to flush the pill's buffer when the word's first glyph arrives,
but ImmediatelyFast keeps one buffer per sheet and drew the pill over the word (seen in game
2026-12-01).

`rendertype_text` (see-through off) is overridden too and adds fog, but it is the weaker choice: the
glow is cut at 5 % alpha because fainter fragments would still write depth, and the word and the
pill are coplanar quads under a `LEQUAL` test, which I could not prove free of z-fighting.

`rendertype_text_intensity*` is not overridden: 1.20.1 uses it for TTF fonts only (bitmap and
unifont glyphs are "coloured" sheets).

## 5. Who sees what

| Client | Result |
| --- | --- |
| pack on | the effects |
| pack on, Iris/Oculus shader pack active | marker colours as plain colours; a flat translucent band exactly as wide as the word's ink, in the pill colour (the last two rows of `preview.png`); beat variants look like the rest colours |
| **pack absent** | marker colours are fine, but **every pill code point is a missing-glyph box** and the line's width and wrapping change |

So the pill and the aura need the pack to be required, or a per-player switch. Markers alone, beat
variants included, are safe for anyone.

## 6. Side effects on other text

- Any text in the game coloured exactly a marker gets the effect. That is the opt-in.
- A shadow colour is shared by the 64 text colours in the same quarter bucket (for `#E6D2FE`: red
  E4 to E7, green D0 to D3, blue FC to FF). Unrelated text in one of those buckets keeps its own
  colour but gets the lyric fringe as its shadow, or none in the pill and aura buckets. With the
  beat variants there are 108 such buckets, all next to a marker.
- `build.py` refuses a marker or a shadow that is one of the 16 chat colours or their shadows.
- Everything else is bit-identical to vanilla.

## 7. Rebuilding

```
python3 build.py          # regenerates the marker lookup, textures, font, contract.json and the zip
python3 build.py --check  # the same without the zip
```

It refuses to finish if a marker or a beat variant does not survive the game's float conversion, has
a channel that is not 2 mod 4, collides with another vertex colour (shadows included) or with
ordinary chat text, if a beat variant does not land where the shader's arithmetic looks for it, or
if any `W` from 2 to 255 has a non-zero net advance, a pen past the word's end, or a gap between
pieces. Effect colours, speeds and pill geometry are constants at the top of
`pack/assets/minecraft/shaders/include/luna_lyrics_fx.glsl`; the pill's height and band rows also
live in `build.py` (`CELL_HEIGHT`, `ASCENT`, `BAND_*`) and must move together.

Animation runs on `GameTime`, which wraps every 20 minutes, so every speed is a whole number of
cycles per 20 minutes (`luna_cycle(n)`: one cycle takes `1200 / n` seconds). Both programs' JSON
declare `GameTime`; `ScreenSize` is no longer used.

Colours that flow along a line run on the screen's coordinate scaled to the text's size, snapped to
powers of two and cross-faded (`luna_place`), so the pattern is the same size on the text at any
distance and does not slide when a kiai line swells on the beat.

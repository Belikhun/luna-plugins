#version 150

// Luna Lyrics FX: what a marked glyph looks like. Fragment stage only.
//
// A glyph gets here when its vertex colour was one of the markers in
// luna_lyrics_markers.glsl; `fx` is that lookup's result. Nothing in this
// file moves a vertex, so no effect can change how wide a word is.
//
// Blending is the game's plain alpha blend, so "light" here is a bright
// colour at partial alpha: it lifts a dark background and tints a bright one.
//
// Time comes from GameTime, which runs 0..1 over 24000 ticks (20 minutes)
// and then starts over. Every animation therefore takes a whole number of
// cycles per 20 minutes (luna_cycle), or it would jump at the wrap. The beat
// pulse reads the same clock in ticks, 16 to a cycle, and 24000 is a
// multiple of 16.

uniform float GameTime;

const int LUNA_SUNG = 1;
const int LUNA_CURRENT = 2;
const int LUNA_PENDING = 3;
const int LUNA_HALO = 4;
const int LUNA_PILL = 5;
const int LUNA_AURA = 6;

const int LUNA_KIAI = 8;
const int LUNA_SHADOW = 16;
const int LUNA_BEAT = 32;

// Pill geometry, in font pixels inside a 32 px tall glyph cell whose top is
// 12 px above the line's top (tools/lyric-shader/build.py owns the cell).
// The body covers the rows a line of default-font text uses, accents and
// descenders included, and reaches LUNA_PILL_PAD beyond the word on each
// side. LUNA_PILL_GLOW is how far its light reaches: the cell ends 10 px
// above and below the body and 12 px beyond its sides, so the light has to
// be gone by 10.
const float LUNA_CAP_WIDTH = 16.0;
const float LUNA_PILL_CENTER = 16.0;
const float LUNA_PILL_HALF = 6.0;
const float LUNA_PILL_PAD = 4.0;
const float LUNA_PILL_RADIUS = 4.0;
const float LUNA_PILL_GLOW = 10.0;

// the aura is the same glyphs drawn 2 px slimmer and with no body
const float LUNA_AURA_INSET = 2.0;

const float LUNA_TAU = 6.2831853;

// Where this fragment is along the text, in font pixels, at two neighbouring
// octaves, and how far between them the text's real size sits. See luna_place.
vec2 lunaAlong;
float lunaOctave;

/**
 * Sets up the coordinate the flowing colours and the glints run along.
 *
 * A glyph does not know where in its line it stands, so the only coordinate
 * that crosses from glyph to glyph without a seam is the screen's. Scaled by
 * `grain` (font pixels per screen pixel) it would be the text's own, but then
 * the whole pattern would slide whenever the text changes size, as a kiai line
 * does on every beat. So the scale is snapped to powers of two and the two
 * nearest are cross-faded, the way a mipmap is: each one stands still.
 */
void luna_place(float grain) {
	float level = log2(max(grain, 0.00001));
	float lower = floor(level);
	float lean = gl_FragCoord.x + gl_FragCoord.y * 0.35;

	lunaOctave = level - lower;
	lunaAlong = lean * exp2(lower) * vec2(1.0, 2.0);
}

/** A 0..1 ramp that completes `count` whole cycles every 20 minutes: 1200 / count seconds each. */
float luna_cycle(float count) {
	return fract(GameTime * count);
}

float luna_wave(float x) {
	return 0.5 + 0.5 * sin(LUNA_TAU * x);
}

/** Three colours chasing each other round a loop. */
vec3 luna_loop(vec3 a, vec3 b, vec3 c, float x) {
	float w = fract(x) * 3.0;

	if (w < 1.0) {
		return mix(a, b, smoothstep(0.0, 1.0, w));
	}

	if (w < 2.0) {
		return mix(b, c, smoothstep(0.0, 1.0, w - 1.0));
	}

	return mix(c, a, smoothstep(0.0, 1.0, w - 2.0));
}

/** luna_loop along the text: one loop every `period` font pixels or so, moving `turns` loops per 20 minutes. */
vec3 luna_flow(vec3 a, vec3 b, vec3 c, float period, float turns) {
	vec2 x = lunaAlong / period - luna_cycle(turns);
	return mix(luna_loop(a, b, c, x.x), luna_loop(a, b, c, x.y), lunaOctave);
}

/** A soft band of light crossing the text: `width` of a period wide, one every `period` font pixels or so. */
float luna_glint(float period, float turns, float width) {
	vec2 away = abs(fract(lunaAlong / period - luna_cycle(turns)) - 0.5);
	vec2 band = smoothstep(vec2(width), vec2(0.0), away);
	return mix(band.x, band.y, lunaOctave);
}

vec3 luna_rgb(int hex) {
	return vec3(float(hex / 65536), float((hex / 256) % 256), float(hex % 256)) / 255.0;
}

/**
 * How many ticks ago the beat this marker carries landed, 0..16.
 *
 * The marker's phase is the beat's world tick modulo 16, and GameTime is that
 * same clock, so the difference is the beat's age for as long as it is under
 * 16 ticks. The server stops sending a phase before then.
 */
float luna_beat_age(int fx) {
	float phase = float((fx / 64) % 16);
	return mod(GameTime * 24000.0 - phase, 16.0);
}

/** The beat's flare: 1 as it lands, a third left after 4 ticks, a sixteenth after 8, nothing at 16. */
float luna_beat(int fx) {
	if ((fx & LUNA_BEAT) == 0) {
		return 0.0;
	}

	float left = 1.0 - luna_beat_age(fx) / 16.0;
	left *= left;
	return left * left;
}

/**
 * The pill behind the word being sung, and the aura (the same glyphs, light only).
 *
 * Its glyphs carry no picture the shader uses: a texel's colour says which
 * piece this is and where in its cell the texel sits (see cell() in build.py),
 * and the shape is computed from that, so its edge stays smooth however large
 * the text is drawn. `atlas` is the texture coordinate in texels and `grain`
 * is how many font pixels one screen pixel covers.
 */
vec4 luna_pill(int fx, vec4 texel, vec2 atlas, float grain) {
	bool kiai = (fx & LUNA_KIAI) != 0;
	bool aura = (fx & 7) == LUNA_AURA;
	float pulse = luna_beat(fx);

	ivec3 code = ivec3(round(texel.rgb * 255.0));
	int kind = code.b & 3;
	vec2 local = vec2(float(code.r & 31), float(code.g & 31)) + fract(atlas);

	// how far past the word's edge this fragment is; a bar is always inside
	float past = -64.0;

	if (kind == 1) {
		past = LUNA_CAP_WIDTH - local.x;
	} else if (kind == 3) {
		past = local.x;
	}

	// signed distance to a rounded box: negative inside
	vec2 corner = vec2(
		past - (LUNA_PILL_PAD - LUNA_PILL_RADIUS),
		abs(local.y - LUNA_PILL_CENTER) - (LUNA_PILL_HALF - LUNA_PILL_RADIUS)
	);
	float edge = length(max(corner, 0.0)) + min(max(corner.x, corner.y), 0.0) - LUNA_PILL_RADIUS;

	if (aura) {
		// a haze that is densest over the word and gone by the cell's edge
		float reach = clamp(1.0 - (edge + LUNA_AURA_INSET) / (LUNA_PILL_GLOW + LUNA_AURA_INSET), 0.0, 1.0);
		float haze = reach * reach * (3.0 - 2.0 * reach);
		haze *= haze;

		if (kiai) {
			vec3 light = luna_flow(luna_rgb(0xFDBA74), luna_rgb(0xFDA4AF), luna_rgb(0xFDE047), 64.0, 400.0);
			light = mix(light, luna_rgb(0xFFF7D6), pulse * 0.7);
			float strength = 0.30 + 0.06 * luna_wave(luna_cycle(1200.0)) + 0.50 * pulse;
			return vec4(light, min(haze * strength, 0.9));
		}

		vec3 light = luna_flow(luna_rgb(0xC4B5FD), luna_rgb(0xF0ABFC), luna_rgb(0xA5B4FC), 72.0, 150.0);
		return vec4(light, haze * (0.30 + 0.05 * luna_wave(luna_cycle(400.0))));
	}

	float inside = clamp(0.5 - edge / max(grain, 0.0001), 0.0, 1.0);
	float height = clamp((local.y - (LUNA_PILL_CENTER - LUNA_PILL_HALF)) / (2.0 * LUNA_PILL_HALF), 0.0, 1.0);

	vec3 top;
	vec3 bottom;
	vec3 rimColor;
	vec3 nearColor;
	vec3 farColor;
	float body;
	float nearGlow;
	float farGlow;
	float glint;

	if (kiai) {
		top = luna_flow(luna_rgb(0xF97316), luna_rgb(0xF43F5E), luna_rgb(0xF59E0B), 56.0, 400.0);
		bottom = luna_flow(luna_rgb(0xC2410C), luna_rgb(0xBE123C), luna_rgb(0xD9480F), 56.0, 400.0);
		rimColor = luna_rgb(0xFFF3B0);
		nearColor = luna_rgb(0xFFE08A);
		farColor = luna_flow(luna_rgb(0xFB923C), luna_rgb(0xFB7185), luna_rgb(0xFBBF24), 56.0, 400.0);
		body = 0.86;

		// embers: two waves that never line up, so the light is restless
		float flicker = 0.5 * luna_wave(luna_cycle(2400.0)) + 0.5 * luna_wave(luna_cycle(4100.0) + 0.3);
		nearGlow = 0.62 + 0.10 * flicker;
		farGlow = 0.46 + 0.12 * flicker;
		glint = luna_glint(96.0, 900.0, 0.10);
	} else {
		top = luna_flow(luna_rgb(0x8B5CF6), luna_rgb(0xC026D3), luna_rgb(0x6366F1), 72.0, 150.0);
		bottom = luna_flow(luna_rgb(0x5B21B6), luna_rgb(0x86198F), luna_rgb(0x3730A3), 72.0, 150.0);
		rimColor = luna_rgb(0xF3E8FF);
		nearColor = luna_rgb(0xE9D5FF);
		farColor = luna_flow(luna_rgb(0xA855F7), luna_rgb(0xE879F9), luna_rgb(0x818CF8), 72.0, 150.0);
		body = 0.82;
		nearGlow = 0.50;
		farGlow = 0.36 + 0.08 * luna_wave(luna_cycle(400.0));
		glint = luna_glint(128.0, 400.0, 0.08);
	}

	// lit from above: a gradient down the body, and a gloss confined to the
	// rows above the word so the word keeps its contrast
	vec3 fill = mix(top, bottom, smoothstep(0.1, 0.95, height));
	fill = mix(fill, vec3(1.0), 0.30 * smoothstep(0.30, 0.02, height));
	fill = mix(fill, vec3(1.0), glint * 0.40);

	// light gathering just inside the edge, a bright line on the edge itself;
	// a beat pushes the light further in
	float inner = smoothstep(-(2.5 + 3.0 * pulse), 0.0, edge);
	fill = mix(fill, nearColor, inner * inner * (0.45 + 0.30 * pulse));

	float rim = smoothstep(-1.4, -0.55, edge);
	fill = mix(fill, rimColor, rim * (0.70 + 0.30 * max(glint, pulse)));
	body = min(body + rim * 0.14 + pulse * 0.10, 1.0);

	// outside: a tight bright line of light, then a wide soft one
	float outside = max(edge, 0.0);
	float tight = exp(-outside / (1.1 + 1.2 * pulse));
	float reach = clamp(1.0 - outside / LUNA_PILL_GLOW, 0.0, 1.0);
	float wide = reach * reach * mix(reach, 1.0, pulse * 0.6);
	nearGlow += 0.30 * pulse;
	farGlow += 0.55 * pulse;

	// a ring of light thrown outwards by the beat, gone before the cell's edge
	float ring = 0.0;

	if (pulse > 0.0) {
		float age = luna_beat_age(fx);
		float away = abs(outside - (0.8 + age * 1.15));
		ring = smoothstep(1.6, 0.0, away) * clamp(1.0 - age / 7.0, 0.0, 1.0) * reach * 0.55;
	}

	vec3 glowColor = mix(farColor, nearColor, tight);
	glowColor = mix(glowColor, rimColor, min(ring * 1.5 + pulse * tight * 0.5, 1.0));
	float glow = min(nearGlow * tight + farGlow * wide * (1.0 - tight) + ring, 0.95);

	// the tight light never quite reaches zero by itself, and the cell has an edge
	glow *= smoothstep(0.0, 0.3, reach);

	return vec4(mix(glowColor, fill, inside), mix(glow, body, inside));
}

/**
 * How far down its line a fragment of a glyph is: 0 at the line's top row,
 * 1 at its bottom one.
 *
 * `quadY` runs 0..1 down the glyph's own quad and `tall` is that quad's
 * height in texels, which says which sheet the glyph came from: the default
 * font's are 8 tall and start at the line's top, the accented sheet's are 12
 * tall and start 3 px above it, and unifont's are 16 texels drawn half size.
 */
float luna_row(float quadY, float tall) {
	float pixels = tall > 14.0 ? 8.0 : tall;
	float above = tall > 10.0 && tall <= 14.0 ? 3.0 : 0.0;
	return clamp((quadY * pixels - above) / 8.0, 0.0, 1.0);
}

/**
 * The colour of a marked fragment. Alpha 0 means "discard".
 *
 * @param fx      luna_marker's result, never 0 here
 * @param texel   the glyph atlas at this fragment, unfiltered
 * @param atlas   the texture coordinate in texels
 * @param grain   font pixels per screen pixel
 * @param quadY   how far down its quad the fragment is, 0..1
 * @param tall    the quad's height in texels
 * @param opacity the vertex alpha: the display's text_opacity
 * @param faint   the lowest pill alpha worth drawing
 */
vec4 luna_lyric(int fx, vec4 texel, vec2 atlas, float grain, float quadY, float tall, float opacity, float faint) {
	int role = fx & 7;
	bool kiai = (fx & LUNA_KIAI) != 0;
	bool shadow = (fx & LUNA_SHADOW) != 0;

	// the game drops text below a tenth; the pill goes with its word
	if (opacity < 0.1) {
		return vec4(0.0);
	}

	luna_place(grain);

	if (role == LUNA_PILL || role == LUNA_AURA) {
		// light casts no shadow
		if (shadow) {
			return vec4(0.0);
		}

		vec4 pill = luna_pill(fx, texel, atlas, grain);
		pill.a *= opacity;
		return pill.a < faint ? vec4(0.0) : pill;
	}

	float alpha = texel.a * opacity;

	if (alpha < 0.1) {
		return vec4(0.0);
	}

	float pulse = luna_beat(fx);
	float row = luna_row(quadY, tall);
	vec3 color;

	if (shadow) {
		// A shadow is the one place a glyph has room for light of its own, so
		// a lit word's shadow is drawn as a saturated fringe, still darker than
		// the word and than a daytime sky. An unlit word keeps a dark one.
		if (kiai) {
			if (role == LUNA_PENDING) {
				color = mix(luna_rgb(0x2A0F05), luna_rgb(0xC2410C), pulse * 0.6);
				return vec4(color, alpha * (0.62 + 0.25 * pulse));
			}

			color = luna_flow(luna_rgb(0xEA580C), luna_rgb(0xE11D48), luna_rgb(0xD97706), 56.0, 400.0);
			color = mix(color * 0.85, luna_rgb(0xFDE047), pulse * 0.85);
			return vec4(color, alpha * (role == LUNA_HALO ? 0.6 + 0.4 * pulse : 0.85 + 0.15 * pulse));
		}

		if (role == LUNA_PENDING) {
			return vec4(luna_rgb(0x1A1238), alpha * 0.62);
		}

		color = luna_flow(luna_rgb(0x7C3AED), luna_rgb(0xC026D3), luna_rgb(0x4F46E5), 72.0, 150.0);
		return vec4(color * 0.9, alpha * (role == LUNA_HALO ? 0.5 : 0.82));
	}

	if (kiai) {
		if (role == LUNA_SUNG) {
			// a flame: white hot at the top, gold through the middle, a moving ember colour at the foot
			vec3 foot = luna_flow(luna_rgb(0xFB923C), luna_rgb(0xFB7185), luna_rgb(0xFBBF24), 56.0, 400.0);
			// the flame's foot licks up and down along the line
			vec2 licks = sin(LUNA_TAU * (lunaAlong / 14.0 - luna_cycle(1800.0)));
			float lick = 0.10 * mix(licks.x, licks.y, lunaOctave);
			color = mix(luna_rgb(0xFFFBEB), luna_rgb(0xFDE047), smoothstep(0.05, 0.50, row + lick));
			color = mix(color, foot, smoothstep(0.40, 1.0, row + lick));
			color = mix(color, luna_rgb(0xFFFBEB), luna_glint(96.0, 900.0, 0.10) * 0.8);
			color = mix(color, luna_rgb(0xFFFDF0), pulse * 0.9);
		} else if (role == LUNA_CURRENT) {
			color = mix(vec3(1.0), luna_rgb(0xFEF3C7), smoothstep(0.3, 1.0, row) * (1.0 - pulse));
		} else if (role == LUNA_PENDING) {
			color = mix(luna_rgb(0xB58D76), luna_rgb(0x7D5A49), row);
			color = mix(color, luna_rgb(0xFDBA74), luna_glint(96.0, 900.0, 0.10) * 0.3 + pulse * 0.4);
		} else {
			color = luna_flow(luna_rgb(0xFB923C), luna_rgb(0xFB7185), luna_rgb(0xFACC15), 56.0, 400.0);
			color = mix(color, luna_rgb(0xFFF3B0), pulse * 0.8);
			alpha = min(alpha * (0.70 + 0.30 * luna_wave(luna_cycle(1200.0)) + 1.5 * pulse), 1.0);
		}
	} else {
		if (role == LUNA_SUNG) {
			// white at the top of the line, a moving pastel at its foot
			vec3 foot = luna_flow(luna_rgb(0xE879F9), luna_rgb(0xA78BFA), luna_rgb(0x60A5FA), 72.0, 150.0);
			color = mix(vec3(1.0), foot, smoothstep(0.10, 1.0, row));
			color = mix(color, vec3(1.0), luna_glint(128.0, 400.0, 0.08) * 0.85);
		} else if (role == LUNA_CURRENT) {
			color = mix(vec3(1.0), luna_rgb(0xF3E8FF), smoothstep(0.3, 1.0, row));
		} else if (role == LUNA_PENDING) {
			color = mix(luna_rgb(0x9486BE), luna_rgb(0x5F5389), row);
			color = mix(color, luna_rgb(0xE9D5FF), luna_glint(128.0, 400.0, 0.08) * 0.25);
		} else {
			color = luna_flow(luna_rgb(0xC084FC), luna_rgb(0xF0ABFC), luna_rgb(0x818CF8), 72.0, 150.0);
			alpha *= 0.80 + 0.20 * luna_wave(luna_cycle(400.0));
		}
	}

	return vec4(color * texel.rgb, alpha);
}

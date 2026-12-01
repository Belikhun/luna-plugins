#version 150

// Luna Lyrics FX: what a marked glyph looks like. Fragment stage only.
//
// A glyph gets here when its vertex colour was one of the markers in
// luna_lyrics_markers.glsl; `fx` is that lookup's result. Nothing in this
// file moves a vertex, so no effect can change how wide a word is.
//
// The look is flat: every role is one solid colour, the pill is a two-stop
// gradient with a crisp edge, and the only shadow is a solid dark copy one
// pixel down and right. At rest nothing glows and nothing moves. The one
// thing that reads the clock is the beat in kiai: the pill and the sung text
// lift to a brighter colour and the pill throws one soft glow, and all of it
// settles back to the flat look within the beat.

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
// side. The radius cannot exceed the pad: only the caps know how far past
// the word a fragment is, so the corner has to end where the bars begin.
// LUNA_PILL_GLOW is how far the beat's glow reaches: the cell ends 10 px
// above and below the body and 12 px beyond its sides, so the glow has to be
// gone by 10.
const float LUNA_CAP_WIDTH = 16.0;
const float LUNA_PILL_CENTER = 16.0;
const float LUNA_PILL_HALF = 6.0;
const float LUNA_PILL_PAD = 4.0;
const float LUNA_PILL_RADIUS = 4.0;
const float LUNA_PILL_GLOW = 10.0;

// The palette. Text over a pill is white, so a pill colour has to stay dark
// enough to carry it: the beat's colours are the lightest that still do.
const int LUNA_INK = 0x120E22;
const int LUNA_SUNG_COLOR = 0xDDD0FF;
const int LUNA_PENDING_COLOR = 0x9F97C2;
const int LUNA_PILL_TOP = 0x8B5CF6;
const int LUNA_PILL_BOTTOM = 0x6D28D9;

const int LUNA_KIAI_INK = 0x1F1108;
const int LUNA_KIAI_SUNG_COLOR = 0xFFD873;
const int LUNA_KIAI_SUNG_BEAT = 0xFFF6D6;
const int LUNA_KIAI_PENDING_COLOR = 0xBCA595;
const int LUNA_KIAI_PILL_TOP = 0xEA580C;
const int LUNA_KIAI_PILL_BOTTOM = 0xC2410C;
const int LUNA_KIAI_PILL_BEAT_TOP = 0xF59E0B;
const int LUNA_KIAI_PILL_BEAT_BOTTOM = 0xEA580C;
const int LUNA_KIAI_GLOW_COLOR = 0xFDBA74;

const float LUNA_SHADOW_ALPHA = 0.8;

// the glow's alpha against the pill's edge as a beat lands
const float LUNA_GLOW_ALPHA = 0.75;

vec3 luna_rgb(int hex) {
	return vec3(float(hex / 65536), float((hex / 256) % 256), float(hex % 256)) / 255.0;
}

/**
 * How much of the beat's lift and glow is left: 1 as the beat lands, a third
 * after 4 ticks, a sixteenth after 8, nothing at 16.
 *
 * The marker's phase is the beat's world tick modulo 16, and GameTime is that
 * same clock (0..1 over 24000 ticks, a multiple of 16, so its wrap is not
 * seen), so the difference is the beat's age for as long as it is under 16
 * ticks. The server stops sending a phase before then.
 */
float luna_beat(int fx) {
	if ((fx & LUNA_BEAT) == 0) {
		return 0.0;
	}

	float phase = float((fx / 64) % 16);
	float age = mod(GameTime * 24000.0 - phase, 16.0);
	float left = 1.0 - age / 16.0;
	left *= left;
	return left * left;
}

/**
 * The pill behind the word being sung: a rounded box, filled top to bottom
 * with a two-stop gradient. On a beat in kiai, a glow around it as well: the
 * glow's colour at an alpha that falls off with distance and with the beat's
 * age, which blended over the world is light on a dark background and a tint
 * on a bright one.
 *
 * Its glyphs carry no picture the shader uses: a texel's colour says which
 * piece this is and where in its cell the texel sits (see cell() in build.py),
 * and the shape is computed from that, so its edge stays crisp however large
 * the text is drawn. `atlas` is the texture coordinate in texels and `grain`
 * is how many font pixels one screen pixel covers.
 */
vec4 luna_pill(int fx, vec4 texel, vec2 atlas, float grain) {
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

	// one screen pixel of antialiasing on the edge, nothing beyond it
	float inside = clamp(0.5 - edge / max(grain, 0.0001), 0.0, 1.0);

	if ((fx & LUNA_SHADOW) != 0) {
		return vec4(luna_rgb((fx & LUNA_KIAI) != 0 ? LUNA_KIAI_INK : LUNA_INK), inside * LUNA_SHADOW_ALPHA);
	}

	float height = clamp((local.y - (LUNA_PILL_CENTER - LUNA_PILL_HALF)) / (2.0 * LUNA_PILL_HALF), 0.0, 1.0);

	if ((fx & LUNA_KIAI) == 0) {
		return vec4(mix(luna_rgb(LUNA_PILL_TOP), luna_rgb(LUNA_PILL_BOTTOM), height), inside);
	}

	float pulse = luna_beat(fx);
	vec3 top = mix(luna_rgb(LUNA_KIAI_PILL_TOP), luna_rgb(LUNA_KIAI_PILL_BEAT_TOP), pulse);
	vec3 bottom = mix(luna_rgb(LUNA_KIAI_PILL_BOTTOM), luna_rgb(LUNA_KIAI_PILL_BEAT_BOTTOM), pulse);

	// squared, so the glow is densest against the edge and has no visible end
	float reach = clamp(1.0 - max(edge, 0.0) / LUNA_PILL_GLOW, 0.0, 1.0);
	float glow = LUNA_GLOW_ALPHA * pulse * reach * reach;

	return vec4(mix(luna_rgb(LUNA_KIAI_GLOW_COLOR), mix(top, bottom, height), inside), mix(glow, 1.0, inside));
}

/**
 * The colour of a marked fragment. Alpha 0 means "discard".
 *
 * @param fx      luna_marker's result, never 0 here
 * @param texel   the glyph atlas at this fragment, unfiltered
 * @param atlas   the texture coordinate in texels
 * @param grain   font pixels per screen pixel
 * @param opacity the vertex alpha: the display's text_opacity
 * @param faint   the lowest pill alpha worth drawing
 */
vec4 luna_lyric(int fx, vec4 texel, vec2 atlas, float grain, float opacity, float faint) {
	int role = fx & 7;
	bool kiai = (fx & LUNA_KIAI) != 0;

	// The halo copy and its aura were the glow of the earlier look. A server
	// that still sends them gets nothing drawn, not a second, blurred line.
	if (role == LUNA_HALO || role == LUNA_AURA) {
		return vec4(0.0);
	}

	// the game drops text below a tenth; the pill goes with its word
	if (opacity < 0.1) {
		return vec4(0.0);
	}

	if (role == LUNA_PILL) {
		vec4 pill = luna_pill(fx, texel, atlas, grain);
		pill.a *= opacity;
		return pill.a < faint ? vec4(0.0) : pill;
	}

	float alpha = texel.a * opacity;

	if (alpha < 0.1) {
		return vec4(0.0);
	}

	if ((fx & LUNA_SHADOW) != 0) {
		// one dark ink under every role, whatever its colour: it is there for
		// contrast over a bright sky, not as a darker copy of the word
		return vec4(luna_rgb(kiai ? LUNA_KIAI_INK : LUNA_INK) * texel.rgb, alpha * LUNA_SHADOW_ALPHA);
	}

	vec3 color = vec3(1.0);

	if (role == LUNA_SUNG) {
		color = kiai
			? mix(luna_rgb(LUNA_KIAI_SUNG_COLOR), luna_rgb(LUNA_KIAI_SUNG_BEAT), luna_beat(fx))
			: luna_rgb(LUNA_SUNG_COLOR);
	} else if (role == LUNA_PENDING) {
		color = luna_rgb(kiai ? LUNA_KIAI_PENDING_COLOR : LUNA_PENDING_COLOR);
	}

	return vec4(color * texel.rgb, alpha);
}

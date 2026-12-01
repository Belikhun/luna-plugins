#version 150

// Luna Lyrics FX: what a marked glyph looks like. Fragment stage only.
//
// A glyph gets here when its vertex colour was one of the markers in
// luna_lyrics_markers.glsl; `fx` is that lookup's result. Nothing in this
// file moves a vertex, so no effect can change how wide a word is.
//
// Gradients and the sheen run in screen space (gl_FragCoord), which is what
// lets them cross from glyph to glyph, and from the pill's pieces to the word
// on top of it, without a seam. Lengths are in screen heights, so the look
// does not depend on the window's resolution.
//
// Time comes from GameTime, which runs 0..1 over 24000 ticks (20 minutes)
// and then starts over. Every animation therefore takes a whole number of
// cycles per 20 minutes (luna_cycle), or it would jump at the wrap.

uniform float GameTime;
uniform vec2 ScreenSize;

const int LUNA_SUNG = 1;
const int LUNA_CURRENT = 2;
const int LUNA_PENDING = 3;
const int LUNA_HALO = 4;
const int LUNA_PILL = 5;

// Pill geometry, in font pixels inside a 20 px tall glyph cell whose top is
// 6 px above the line's top (tools/lyric-shader/build.py owns the cell).
// The body covers the rows a line of default-font text uses, accents and
// descenders included, and reaches LUNA_PILL_PAD beyond the word on each side.
const float LUNA_CAP_WIDTH = 8.0;
const float LUNA_PILL_CENTER = 10.0;
const float LUNA_PILL_HALF = 6.0;
const float LUNA_PILL_PAD = 4.0;
const float LUNA_PILL_RADIUS = 4.0;
const float LUNA_PILL_GLOW = 3.5;

const float LUNA_TAU = 6.2831853;

/** A 0..1 ramp that completes `count` whole cycles every 20 minutes: 1200 / count seconds each. */
float luna_cycle(float count) {
	return fract(GameTime * count);
}

float luna_wave(float x) {
	return 0.5 + 0.5 * sin(LUNA_TAU * x);
}

/** Three colours chasing each other round a loop. */
vec3 luna_flow(vec3 a, vec3 b, vec3 c, float x) {
	float w = fract(x) * 3.0;

	if (w < 1.0) {
		return mix(a, b, smoothstep(0.0, 1.0, w));
	}

	if (w < 2.0) {
		return mix(b, c, smoothstep(0.0, 1.0, w - 1.0));
	}

	return mix(c, a, smoothstep(0.0, 1.0, w - 2.0));
}

/** A soft band of light, `width` of a period wide, once per unit of x. */
float luna_sheen(float x, float width) {
	float away = abs(fract(x) - 0.5);
	return smoothstep(width, 0.0, away);
}

vec3 luna_rgb(int hex) {
	return vec3(float(hex / 65536), float((hex / 256) % 256), float(hex % 256)) / 255.0;
}

/**
 * The pill behind the word being sung.
 *
 * Its glyphs carry no picture the shader uses: a texel's colour says which
 * piece this is and where in its cell the texel sits (see cell() in build.py),
 * and the shape is computed from that, so its edge stays smooth however large
 * the text is drawn. `atlas` is the texture coordinate in texels and `grain`
 * is how many font pixels one screen pixel covers.
 */
vec4 luna_pill(bool kiai, vec4 texel, vec2 atlas, float grain, float lean) {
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
	float inside = clamp(0.5 - edge / max(grain, 0.0001), 0.0, 1.0);

	float height = clamp((local.y - (LUNA_PILL_CENTER - LUNA_PILL_HALF)) / (2.0 * LUNA_PILL_HALF), 0.0, 1.0);

	vec3 fill;
	vec3 rimColor;
	vec3 glowColor;
	float body;
	float glow;

	if (kiai) {
		fill = luna_flow(luna_rgb(0xEA580C), luna_rgb(0xE11D48), luna_rgb(0xF59E0B), lean * 1.3 - luna_cycle(300.0));
		rimColor = luna_rgb(0xFEF08A);
		glowColor = luna_rgb(0xFB923C);
		body = 0.80;
		glow = 0.50 + 0.25 * luna_wave(luna_cycle(1200.0));
	} else {
		fill = luna_flow(luna_rgb(0x7C3AED), luna_rgb(0xC026D3), luna_rgb(0x4F46E5), lean * 1.1 - luna_cycle(200.0));
		rimColor = luna_rgb(0xE9D5FF);
		glowColor = luna_rgb(0xC084FC);
		body = 0.72;
		glow = 0.38 + 0.12 * luna_wave(luna_cycle(600.0));
	}

	// lit from above, with a gloss over the upper half
	fill *= mix(1.12, 0.78, height);
	fill += 0.14 * smoothstep(0.5, 0.0, height);

	float sheen = luna_sheen(lean / 1.2 - luna_cycle(500.0), 0.07);
	fill = mix(fill, vec3(1.0), sheen * 0.45);

	// a bright line just inside the edge
	float rim = smoothstep(-1.5, -0.25, edge);
	fill = mix(fill, rimColor, rim * (0.55 + 0.35 * sheen));
	body += rim * 0.15;

	float halo = clamp(1.0 - edge / LUNA_PILL_GLOW, 0.0, 1.0);
	halo *= halo;

	return vec4(mix(glowColor, fill, inside), mix(halo * glow, body, inside));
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
	bool kiai = (fx & 8) != 0;
	bool shadow = (fx & 16) != 0;

	// the game drops text below a tenth; the pill goes with its word
	if (opacity < 0.1) {
		return vec4(0.0);
	}

	vec2 screen = gl_FragCoord.xy / max(ScreenSize.y, 1.0);
	float lean = screen.x - screen.y * 0.35;

	if (role == LUNA_PILL) {
		// a pill casts nothing: its glow is its own
		if (shadow) {
			return vec4(0.0);
		}

		vec4 pill = luna_pill(kiai, texel, atlas, grain, lean);
		pill.a *= opacity;
		return pill.a < faint ? vec4(0.0) : pill;
	}

	float alpha = texel.a * opacity;

	if (alpha < 0.1) {
		return vec4(0.0);
	}

	if (shadow) {
		// the halo is light, and light has no shadow
		if (role == LUNA_HALO) {
			return vec4(0.0);
		}

		vec3 ink = kiai ? luna_rgb(0x2A0F05) : luna_rgb(0x150B2E);
		return vec4(ink, alpha * 0.65);
	}

	float sheen = luna_sheen(lean / 1.2 - luna_cycle(500.0), 0.07);
	vec3 color;

	if (kiai) {
		if (role == LUNA_SUNG) {
			color = luna_flow(luna_rgb(0xFDE68A), luna_rgb(0xFDBA74), luna_rgb(0xFCD34D), lean * 1.4 - luna_cycle(300.0));
			color = mix(color, luna_rgb(0xFFFBEB), sheen * 0.75);
		} else if (role == LUNA_CURRENT) {
			color = luna_flow(luna_rgb(0xFFFFFF), luna_rgb(0xFEF3C7), luna_rgb(0xFFEDD5), lean * 2.0 - luna_cycle(600.0));
		} else if (role == LUNA_PENDING) {
			color = luna_flow(luna_rgb(0x8F6D5F), luna_rgb(0x9A625C), luna_rgb(0x8F7A5F), lean * 1.4 - luna_cycle(300.0));
			color = mix(color, luna_rgb(0xFDE68A), sheen * 0.25);
		} else {
			color = luna_flow(luna_rgb(0xFB923C), luna_rgb(0xFB7185), luna_rgb(0xFACC15), lean * 1.6 - luna_cycle(400.0));
			alpha *= 0.70 + 0.30 * luna_wave(luna_cycle(1200.0));
		}
	} else {
		if (role == LUNA_SUNG) {
			color = luna_flow(luna_rgb(0xE9D5FF), luna_rgb(0xF5D0FE), luna_rgb(0xC7D2FE), lean * 0.9 - luna_cycle(100.0));
			color = mix(color, vec3(1.0), sheen * 0.55);
		} else if (role == LUNA_CURRENT) {
			color = luna_flow(luna_rgb(0xFFFFFF), luna_rgb(0xFAE8FF), luna_rgb(0xE0F2FE), lean * 1.5 - luna_cycle(300.0));
		} else if (role == LUNA_PENDING) {
			color = luna_flow(luna_rgb(0x6D5F8F), luna_rgb(0x5F6396), luna_rgb(0x7A5F8F), lean * 0.9 - luna_cycle(100.0));
			color = mix(color, luna_rgb(0xE9D5FF), sheen * 0.2);
		} else {
			color = luna_flow(luna_rgb(0xC084FC), luna_rgb(0xF0ABFC), luna_rgb(0x818CF8), lean * 1.2 - luna_cycle(200.0));
			alpha *= 0.80 + 0.20 * luna_wave(luna_cycle(600.0));
		}
	}

	return vec4(color * texel.rgb, alpha);
}

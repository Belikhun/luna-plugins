#version 150

#moj_import <luna_lyrics_fx.glsl>

uniform sampler2D Sampler0;

uniform vec4 ColorModulator;

in vec4 vertexColor;
in vec2 texCoord0;
flat in int lunaFx;
in vec4 lunaTint;
in vec2 lunaQuad;

out vec4 fragColor;

void main() {
	// derivatives are taken out here, where every fragment runs them
	vec2 atlas = texCoord0 * vec2(textureSize(Sampler0, 0));
	float grain = length(vec2(dFdx(atlas.y), dFdy(atlas.y)));
	float tall = grain / max(length(vec2(dFdx(lunaQuad.y), dFdy(lunaQuad.y))), 0.000001);

	if (lunaFx != 0) {
		// nothing is written to depth here, so the pill's glow may fade all the way out
		vec4 fx = luna_lyric(lunaFx, texelFetch(Sampler0, ivec2(atlas), 0), atlas, grain, lunaQuad.y, tall, lunaTint.a, 0.004);

		if (fx.a <= 0.0) {
			discard;
		}

		fragColor = vec4(fx.rgb * lunaTint.rgb, fx.a) * ColorModulator;
		return;
	}

	vec4 color = texture(Sampler0, texCoord0) * vertexColor;
	if (color.a < 0.1) {
		discard;
	}
	fragColor = color * ColorModulator;
}

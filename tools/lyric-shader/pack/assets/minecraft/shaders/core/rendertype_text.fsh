#version 150

#moj_import <fog.glsl>
#moj_import <luna_lyrics_fx.glsl>

uniform sampler2D Sampler0;

uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;

in float vertexDistance;
in vec4 vertexColor;
in vec2 texCoord0;
flat in int lunaFx;
in vec4 lunaTint;

out vec4 fragColor;

void main() {
	// derivatives are taken out here, where every fragment runs them
	vec2 atlas = texCoord0 * vec2(textureSize(Sampler0, 0));
	float grain = length(vec2(dFdx(atlas.y), dFdy(atlas.y)));

	if (lunaFx != 0) {
		// this pass writes depth, so a pill fragment too faint to see is cut
		// where the game cuts text: an invisible one would still hide what is
		// drawn behind it later
		vec4 fx = luna_lyric(lunaFx, texelFetch(Sampler0, ivec2(atlas), 0), atlas, grain, lunaTint.a * ColorModulator.a, 0.1);

		if (fx.a <= 0.0) {
			discard;
		}

		fx.rgb *= lunaTint.rgb * ColorModulator.rgb;
		fragColor = linear_fog(fx, vertexDistance, FogStart, FogEnd, FogColor);
		return;
	}

	vec4 color = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
	if (color.a < 0.1) {
		discard;
	}
	fragColor = linear_fog(color, vertexDistance, FogStart, FogEnd, FogColor);
}

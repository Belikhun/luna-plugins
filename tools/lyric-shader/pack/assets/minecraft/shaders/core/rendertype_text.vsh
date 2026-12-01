#version 150

#moj_import <fog.glsl>
#moj_import <luna_lyrics_markers.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV2;

uniform sampler2D Sampler2;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform mat3 IViewRotMat;
uniform int FogShape;

out float vertexDistance;
out vec4 vertexColor;
out vec2 texCoord0;

// Luna Lyrics FX: which marker this glyph's colour is (0 for ordinary text),
// and the light and opacity to draw it with, since vertexColor still carries
// the marker itself
flat out int lunaFx;
out vec4 lunaTint;

void main() {
	gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

	vec4 light = texelFetch(Sampler2, UV2 / 16, 0);

	vertexDistance = fog_distance(ModelViewMat, IViewRotMat * Position, FogShape);
	vertexColor = Color * light;
	texCoord0 = UV0;

	lunaFx = luna_marker(Color.rgb);
	lunaTint = vec4(light.rgb, Color.a * light.a);
}

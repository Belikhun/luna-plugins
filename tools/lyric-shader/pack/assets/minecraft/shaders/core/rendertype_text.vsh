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

// where in its quad a fragment is, (0, 0) at the top left: a glyph is four
// vertices in the order top left, bottom left, bottom right, top right
out vec2 lunaQuad;

const vec2 LUNA_CORNERS[4] = vec2[4](vec2(0.0, 0.0), vec2(0.0, 1.0), vec2(1.0, 1.0), vec2(1.0, 0.0));

void main() {
	gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

	vec4 light = texelFetch(Sampler2, UV2 / 16, 0);

	vertexDistance = fog_distance(ModelViewMat, IViewRotMat * Position, FogShape);
	vertexColor = Color * light;
	texCoord0 = UV0;

	lunaFx = luna_marker(Color.rgb);
	lunaQuad = LUNA_CORNERS[gl_VertexID % 4];
	lunaTint = vec4(light.rgb, Color.a * light.a);
}

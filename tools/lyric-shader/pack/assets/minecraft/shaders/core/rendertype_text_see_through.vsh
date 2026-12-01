#version 150

#moj_import <luna_lyrics_markers.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec4 vertexColor;
out vec2 texCoord0;

// Luna Lyrics FX: which marker this glyph's colour is (0 for ordinary text),
// and the opacity to draw it with
flat out int lunaFx;
out vec4 lunaTint;

// where in its quad a fragment is, (0, 0) at the top left: a glyph is four
// vertices in the order top left, bottom left, bottom right, top right
out vec2 lunaQuad;

const vec2 LUNA_CORNERS[4] = vec2[4](vec2(0.0, 0.0), vec2(0.0, 1.0), vec2(1.0, 1.0), vec2(1.0, 0.0));

void main() {
	gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

	vertexColor = Color;
	texCoord0 = UV0;

	lunaFx = luna_marker(Color.rgb);
	lunaQuad = LUNA_CORNERS[gl_VertexID % 4];
	lunaTint = vec4(1.0, 1.0, 1.0, Color.a);
}

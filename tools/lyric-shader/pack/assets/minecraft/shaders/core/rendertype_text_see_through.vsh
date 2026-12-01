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

void main() {
	gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

	vertexColor = Color;
	texCoord0 = UV0;

	lunaFx = luna_marker(Color.rgb);
	lunaTint = vec4(1.0, 1.0, 1.0, Color.a);
}

#version 300 es

precision highp float;

in vec2 Texcoord;

out vec4 FragColor;

uniform sampler2D tex;
uniform sampler2D last_tex;
uniform int odd_frame;
uniform bool interlacing;
uniform bool frameblending;

void main()
{
	vec3 old = texture(last_tex, Texcoord).rgb;
	vec3 cur = texture(tex, Texcoord).rgb;

	if (interlacing) {
		float darken_cur = floor(mod(Texcoord.y * 160.0 + float(odd_frame), 2.0));
		cur *= darken_cur * 0.5 + 0.5;
		float darken_old = floor(mod(Texcoord.y * 160.0 + float(odd_frame) + 1.0, 2.0));
		old *= darken_old * 0.5 + 0.5;
	}
	if (frameblending) {
		FragColor = vec4(mix(cur, old, 0.5), 1.0);
	} else {
		FragColor = vec4(cur, 1.0);
	}
}

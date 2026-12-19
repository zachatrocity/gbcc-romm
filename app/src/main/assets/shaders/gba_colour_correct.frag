#version 300 es

precision highp float;

in vec2 Texcoord;

out vec4 FragColor;

uniform sampler2D tex;

// Authentic GBA (AGB-001) LCD gamma & colour correction profile
const float INPUT_GAMMA = 4.0;
const float OUTPUT_GAMMA = 2.2;
const float LUMINANCE = 0.94;

vec3 safe_pow(vec3 v, float exponent)
{
	vec3 clamped = max(v, vec3(0.0));
	return mix(vec3(0.0), pow(max(clamped, vec3(1e-7)), vec3(exponent)), greaterThan(clamped, vec3(0.0)));
}

void main()
{
	vec3 c = safe_pow(clamp(texture(tex, Texcoord).rgb, 0.0, 1.0), INPUT_GAMMA);

	// Row-normalized AGB-001 colour matrix (preserves white balance)
	vec3 corrected = vec3(
		0.820 * c.r + 0.240 * c.g - 0.060 * c.b,
		0.125 * c.r + 0.665 * c.g + 0.210 * c.b,
		0.195 * c.r + 0.075 * c.g + 0.730 * c.b
	) * LUMINANCE;

	FragColor = vec4(safe_pow(clamp(corrected, 0.0, 1.0), 1.0 / OUTPUT_GAMMA), 1.0);
}

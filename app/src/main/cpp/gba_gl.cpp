#include "gba_internal.h"

#include <algorithm>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <strings.h>
#include <string>

static bool load_and_compile_shader(GLuint shader, const char* filename) {
	FILE* fp = fopen(filename, "rb");
	if (!fp) {
		GBA_LOGE("Failed to open shader %s: %s", filename, strerror(errno));
		return false;
	}
	if (fseek(fp, 0, SEEK_END) != 0) {
		GBA_LOGE("Failed to seek shader %s: %s", filename, strerror(errno));
		fclose(fp);
		return false;
	}
	long size = ftell(fp);
	if (size <= 0) {
		GBA_LOGE("Invalid shader size for %s: %ld", filename, size);
		fclose(fp);
		return false;
	}
	std::string source(static_cast<size_t>(size), '\0');
	rewind(fp);
	if (fread(source.data(), 1, source.size(), fp) != source.size()) {
		GBA_LOGE("Failed to read shader %s: %s", filename, strerror(errno));
		fclose(fp);
		return false;
	}
	fclose(fp);

	const GLchar* src_ptr = source.c_str();
	glShaderSource(shader, 1, &src_ptr, nullptr);
	glCompileShader(shader);

	GLint status = GL_FALSE;
	glGetShaderiv(shader, GL_COMPILE_STATUS, &status);
	if (status != GL_TRUE) {
		GLint info_len = 0;
		glGetShaderiv(shader, GL_INFO_LOG_LENGTH, &info_len);
		if (info_len > 1) {
			std::string log(static_cast<size_t>(info_len), '\0');
			glGetShaderInfoLog(shader, info_len, nullptr, log.data());
			GBA_LOGE("Shader compile error (%s): %s", filename, log.c_str());
		} else {
			GBA_LOGE("Shader compile error (%s)", filename);
		}
		return false;
	}
	return true;
}

static GLuint create_shader_program(const char* vert_path, const char* frag_path) {
	GLuint vs = glCreateShader(GL_VERTEX_SHADER);
	if (!load_and_compile_shader(vs, vert_path)) {
		glDeleteShader(vs);
		return 0;
	}

	GLuint fs = glCreateShader(GL_FRAGMENT_SHADER);
	if (!load_and_compile_shader(fs, frag_path)) {
		glDeleteShader(vs);
		glDeleteShader(fs);
		return 0;
	}

	GLuint program = glCreateProgram();
	glAttachShader(program, vs);
	glAttachShader(program, fs);

	// Bind attribute locations explicitly before linking for consistent VAO bindings across GPUs
	glBindAttribLocation(program, 0, "position");
	glBindAttribLocation(program, 1, "texcoord");

	glLinkProgram(program);

	glDeleteShader(vs);
	glDeleteShader(fs);

	GLint linked = GL_FALSE;
	glGetProgramiv(program, GL_LINK_STATUS, &linked);
	if (linked != GL_TRUE) {
		GLint info_len = 0;
		glGetProgramiv(program, GL_INFO_LOG_LENGTH, &info_len);
		if (info_len > 1) {
			std::string log(static_cast<size_t>(info_len), '\0');
			glGetProgramInfoLog(program, info_len, nullptr, log.data());
			GBA_LOGE("Shader link error (%s + %s): %s", vert_path, frag_path, log.c_str());
		} else {
			GBA_LOGE("Shader link error (%s + %s)", vert_path, frag_path);
		}
		glDeleteProgram(program);
		return 0;
	}
	return program;
}

static void compute_viewport(int win_w, int win_h, int* out_x, int* out_y, int* out_w, int* out_h) {
	float scale_x = static_cast<float>(win_w) / static_cast<float>(GBA_SCREEN_WIDTH);
	float scale_y = static_cast<float>(win_h) / static_cast<float>(GBA_SCREEN_HEIGHT);
	float scale = (scale_x < scale_y) ? scale_x : scale_y;
	int vp_w = std::max(1, static_cast<int>(scale * static_cast<float>(GBA_SCREEN_WIDTH)));
	int vp_h = std::max(1, static_cast<int>(scale * static_cast<float>(GBA_SCREEN_HEIGHT)));
	*out_w = vp_w;
	*out_h = vp_h;
	*out_x = (win_w - vp_w) / 2;
	*out_y = (win_h - vp_h) / 2;
}

static void allocate_fbo_textures(gba_gl_state* gl, int width, int height) {
	if (width <= 0 || height <= 0) {
		return;
	}
	glBindTexture(GL_TEXTURE_2D, gl->fbo_texture);
	glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);

	glBindTexture(GL_TEXTURE_2D, gl->last_frame_texture);
	glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);

	glBindTexture(GL_TEXTURE_2D, 0);
	gl->fbo_width = width;
	gl->fbo_height = height;
	gl->has_prev_frame = false;
}

static constexpr const char* kShaderNames[GBA_NUM_SHADERS] = {
	"Colour Correct",
	"Subpixel",
	"Nothing"
};

static bool find_shader_index(const char* name, size_t* out_index) {
	if (!name || !name[0]) {
		return false;
	}
	for (size_t i = 0; i < GBA_NUM_SHADERS; ++i) {
		if (strcasecmp(name, kShaderNames[i]) == 0) {
			if (out_index) {
				*out_index = i;
			}
			return true;
		}
	}
	return false;
}

static void cleanup_partial_gl_init(gba_gl_state* gl) {
	if (gl->fbo) {
		glDeleteFramebuffers(1, &gl->fbo);
		gl->fbo = 0;
	}
	if (gl->fbo_texture) {
		glDeleteTextures(1, &gl->fbo_texture);
		gl->fbo_texture = 0;
	}
	if (gl->last_frame_texture) {
		glDeleteTextures(1, &gl->last_frame_texture);
		gl->last_frame_texture = 0;
	}
	if (gl->src_texture) {
		glDeleteTextures(1, &gl->src_texture);
		gl->src_texture = 0;
	}
	if (gl->vao) {
		glDeleteVertexArrays(1, &gl->vao);
		gl->vao = 0;
	}
	if (gl->vbo) {
		glDeleteBuffers(1, &gl->vbo);
		gl->vbo = 0;
	}
	if (gl->ebo) {
		glDeleteBuffers(1, &gl->ebo);
		gl->ebo = 0;
	}
	if (gl->base_shader) {
		glDeleteProgram(gl->base_shader);
		gl->base_shader = 0;
	}
	for (size_t i = 0; i < GBA_NUM_SHADERS; ++i) {
		GLuint prog = gl->shaders[i].program;
		if (prog) {
			bool already_deleted = false;
			for (size_t j = 0; j < i; ++j) {
				if (gl->shaders[j].program == prog) {
					already_deleted = true;
					break;
				}
			}
			if (!already_deleted) {
				glDeleteProgram(prog);
			}
		}
	}
	for (size_t i = 0; i < GBA_NUM_SHADERS; ++i) {
		gl->shaders[i].program = 0;
		gl->shaders[i].u_tex = -1;
	}
	gl->fbo_width = 0;
	gl->fbo_height = 0;
	gl->has_prev_frame = false;
	gl->initialised = false;
}

void gba_gl_init(gba_gl_state* gl, const char* initial_shader) {
	if (!gl) {
		return;
	}

	int saved_w = gl->win_width;
	int saved_h = gl->win_height;
	char saved_req[GBA_MAX_SHADER_LEN];
	if (initial_shader && initial_shader[0]) {
		strncpy(saved_req, initial_shader, GBA_MAX_SHADER_LEN - 1);
		saved_req[GBA_MAX_SHADER_LEN - 1] = '\0';
	} else {
		strncpy(saved_req, gl->requested_shader, GBA_MAX_SHADER_LEN - 1);
		saved_req[GBA_MAX_SHADER_LEN - 1] = '\0';
	}

	// Clear stale handles (context was newly created or lost)
	*gl = gba_gl_state{};
	gl->win_width = saved_w;
	gl->win_height = saved_h;
	strncpy(gl->requested_shader, saved_req, GBA_MAX_SHADER_LEN - 1);
	gl->requested_shader[GBA_MAX_SHADER_LEN - 1] = '\0';

	GLint prev_read_fbo = 0;
	GLint prev_draw_fbo = 0;
	glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &prev_read_fbo);
	glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &prev_draw_fbo);

	glDisable(GL_DEPTH_TEST);
	glDisable(GL_BLEND);
	glDisable(GL_SCISSOR_TEST);
	glPixelStorei(GL_UNPACK_ALIGNMENT, 4);

	// Pass 2 shader (frameblending / interlacing, reuses existing flipped.vert)
	gl->base_shader = create_shader_program(
		SHADER_PATH "flipped.vert",
		SHADER_PATH "gba_frameblend.frag");

	gl->shaders[0].name = kShaderNames[0];
	gl->shaders[0].program = create_shader_program(
		SHADER_PATH "gba_vert.vert",
		SHADER_PATH "gba_colour_correct.frag");

	gl->shaders[1].name = kShaderNames[1];
	gl->shaders[1].program = create_shader_program(
		SHADER_PATH "gba_vert.vert",
		SHADER_PATH "gba_subpixel.frag");

	gl->shaders[2].name = kShaderNames[2];
	gl->shaders[2].program = create_shader_program(
		SHADER_PATH "gba_vert.vert",
		SHADER_PATH "gba_nothing.frag");

	GLuint fallback_program = 0;
	for (size_t i = 0; i < GBA_NUM_SHADERS; ++i) {
		if (gl->shaders[i].program) {
			fallback_program = gl->shaders[i].program;
			break;
		}
	}
	if (!gl->base_shader || !fallback_program) {
		GBA_LOGE("Failed to compile required GBA shaders; renderer disabled");
		cleanup_partial_gl_init(gl);
		glBindFramebuffer(GL_READ_FRAMEBUFFER, prev_read_fbo);
		glBindFramebuffer(GL_DRAW_FRAMEBUFFER, prev_draw_fbo);
		return;
	}
	for (size_t i = 0; i < GBA_NUM_SHADERS; ++i) {
		if (!gl->shaders[i].program) {
			GBA_LOGW("Shader '%s' failed to compile; falling back to available program", gl->shaders[i].name);
			gl->shaders[i].program = fallback_program;
		}
	}

	gl->u_base_tex = glGetUniformLocation(gl->base_shader, "tex");
	gl->u_base_last_tex = glGetUniformLocation(gl->base_shader, "last_tex");
	gl->u_base_odd_frame = glGetUniformLocation(gl->base_shader, "odd_frame");
	gl->u_base_interlacing = glGetUniformLocation(gl->base_shader, "interlacing");
	gl->u_base_frameblending = glGetUniformLocation(gl->base_shader, "frameblending");

	for (size_t i = 0; i < GBA_NUM_SHADERS; ++i) {
		gl->shaders[i].u_tex = glGetUniformLocation(gl->shaders[i].program, "tex");
	}

	static const GLfloat vertices[] = {
		// Position     Texcoords
		-1.0f,  1.0f,   0.0f, 0.0f, // Top-left
		 1.0f,  1.0f,   1.0f, 0.0f, // Top-right
		 1.0f, -1.0f,   1.0f, 1.0f, // Bottom-right
		-1.0f, -1.0f,   0.0f, 1.0f  // Bottom-left
	};

	static const GLuint elements[] = {
		0, 1, 2,
		2, 3, 0
	};

	glGenVertexArrays(1, &gl->vao);
	glBindVertexArray(gl->vao);

	glGenBuffers(1, &gl->vbo);
	glBindBuffer(GL_ARRAY_BUFFER, gl->vbo);
	glBufferData(GL_ARRAY_BUFFER, sizeof(vertices), vertices, GL_STATIC_DRAW);

	glGenBuffers(1, &gl->ebo);
	glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, gl->ebo);
	glBufferData(GL_ELEMENT_ARRAY_BUFFER, sizeof(elements), elements, GL_STATIC_DRAW);

	glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(GLfloat), reinterpret_cast<const void*>(0));
	glEnableVertexAttribArray(0);

	glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(GLfloat), reinterpret_cast<const void*>(2 * sizeof(GLfloat)));
	glEnableVertexAttribArray(1);

	glBindVertexArray(0);
	glBindBuffer(GL_ARRAY_BUFFER, 0);
	glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);

	// Source 240x160 RGBA8 texture (mGBA color_t on LE is R, G, B, 0x00)
	glGenTextures(1, &gl->src_texture);
	glBindTexture(GL_TEXTURE_2D, gl->src_texture);
	glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, GBA_SCREEN_WIDTH, GBA_SCREEN_HEIGHT, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);

	// Intermediate FBO texture and previous frame texture for frame blending
	glGenTextures(1, &gl->fbo_texture);
	glBindTexture(GL_TEXTURE_2D, gl->fbo_texture);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);

	glGenTextures(1, &gl->last_frame_texture);
	glBindTexture(GL_TEXTURE_2D, gl->last_frame_texture);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);

	int init_fbo_w = GBA_SCREEN_WIDTH;
	int init_fbo_h = GBA_SCREEN_HEIGHT;
	if (gl->win_width > 0 && gl->win_height > 0) {
		int vx = 0, vy = 0;
		compute_viewport(gl->win_width, gl->win_height, &vx, &vy, &init_fbo_w, &init_fbo_h);
	}
	allocate_fbo_textures(gl, init_fbo_w, init_fbo_h);

	glGenFramebuffers(1, &gl->fbo);
	glBindFramebuffer(GL_FRAMEBUFFER, gl->fbo);
	glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, gl->fbo_texture, 0);

	GLenum fbo_status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
	if (fbo_status != GL_FRAMEBUFFER_COMPLETE) {
		GBA_LOGE("GBA FBO incomplete: 0x%x", static_cast<unsigned>(fbo_status));
		glBindFramebuffer(GL_READ_FRAMEBUFFER, prev_read_fbo);
		glBindFramebuffer(GL_DRAW_FRAMEBUFFER, prev_draw_fbo);
		cleanup_partial_gl_init(gl);
		return;
	}

	glBindFramebuffer(GL_READ_FRAMEBUFFER, prev_read_fbo);
	glBindFramebuffer(GL_DRAW_FRAMEBUFFER, prev_draw_fbo);

	size_t idx = 0;
	if (!find_shader_index(gl->requested_shader, &idx)) {
		idx = 0;
	}
	gl->cur_shader = idx;
	strncpy(gl->requested_shader, kShaderNames[idx], GBA_MAX_SHADER_LEN - 1);
	gl->requested_shader[GBA_MAX_SHADER_LEN - 1] = '\0';
	gl->initialised = true;
	GBA_LOGI("GBA GL renderer initialized (shader=%s, fbo=%dx%d)",
		gl->shaders[gl->cur_shader].name, gl->fbo_width, gl->fbo_height);
}

void gba_gl_resize(gba_gl_state* gl, int width, int height) {
	if (!gl) {
		return;
	}
	gl->win_width = width;
	gl->win_height = height;
	if (!gl->initialised || width <= 0 || height <= 0) {
		return;
	}
	int vp_x = 0, vp_y = 0, vp_w = 0, vp_h = 0;
	compute_viewport(width, height, &vp_x, &vp_y, &vp_w, &vp_h);
	if (vp_w != gl->fbo_width || vp_h != gl->fbo_height) {
		allocate_fbo_textures(gl, vp_w, vp_h);
	}
}

void gba_gl_render(
	gba_gl_state* gl,
	const color_t* pixels,
	uint32_t frame_counter,
	bool frame_blending,
	bool interlacing) {
	if (!gl || !gl->initialised || !pixels || gl->win_width <= 0 || gl->win_height <= 0) {
		return;
	}

	int vp_x = 0, vp_y = 0, vp_w = 0, vp_h = 0;
	compute_viewport(gl->win_width, gl->win_height, &vp_x, &vp_y, &vp_w, &vp_h);
	if (vp_w != gl->fbo_width || vp_h != gl->fbo_height) {
		allocate_fbo_textures(gl, vp_w, vp_h);
	}

	GLint prev_read_fbo = 0;
	GLint prev_draw_fbo = 0;
	glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &prev_read_fbo);
	glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &prev_draw_fbo);

	glBindVertexArray(gl->vao);

	// Upload raw 240x160 GBA framebuffer directly (R, G, B, X -> GL_RGBA)
	glActiveTexture(GL_TEXTURE0);
	glBindTexture(GL_TEXTURE_2D, gl->src_texture);
	glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, GBA_SCREEN_WIDTH, GBA_SCREEN_HEIGHT,
		GL_RGBA, GL_UNSIGNED_BYTE, pixels);

	// Pass 1: apply selected LCD/colour shader into FBO
	glBindFramebuffer(GL_FRAMEBUFFER, gl->fbo);
	glViewport(0, 0, vp_w, vp_h);
	glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
	glClear(GL_COLOR_BUFFER_BIT);

	const gba_shader_entry& active_shader = gl->shaders[gl->cur_shader];
	glUseProgram(active_shader.program);
	if (active_shader.u_tex >= 0) {
		glUniform1i(active_shader.u_tex, 0);
	}
	glDrawElements(GL_TRIANGLES, 6, GL_UNSIGNED_INT, nullptr);

	// Pass 2: composite to default surface with optional frame blending & interlacing
	glBindFramebuffer(GL_READ_FRAMEBUFFER, prev_read_fbo);
	glBindFramebuffer(GL_DRAW_FRAMEBUFFER, prev_draw_fbo);
	glViewport(0, 0, gl->win_width, gl->win_height);
	glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
	glClear(GL_COLOR_BUFFER_BIT);

	glViewport(vp_x, vp_y, vp_w, vp_h);
	glActiveTexture(GL_TEXTURE0);
	glBindTexture(GL_TEXTURE_2D, gl->fbo_texture);
	glActiveTexture(GL_TEXTURE1);
	glBindTexture(GL_TEXTURE_2D, gl->last_frame_texture);

	glUseProgram(gl->base_shader);
	if (gl->u_base_tex >= 0) {
		glUniform1i(gl->u_base_tex, 0);
	}
	if (gl->u_base_last_tex >= 0) {
		glUniform1i(gl->u_base_last_tex, 1);
	}
	if (gl->u_base_odd_frame >= 0) {
		glUniform1i(gl->u_base_odd_frame, static_cast<GLint>(frame_counter & 1u));
	}
	if (gl->u_base_interlacing >= 0) {
		glUniform1i(gl->u_base_interlacing, interlacing ? 1 : 0);
	}
	if (gl->u_base_frameblending >= 0) {
		glUniform1i(gl->u_base_frameblending, (frame_blending && gl->has_prev_frame) ? 1 : 0);
	}
	glDrawElements(GL_TRIANGLES, 6, GL_UNSIGNED_INT, nullptr);

	// Save current FBO image for next frame's frame blending (in-place copy, no reallocation)
	if (frame_blending) {
		glBindFramebuffer(GL_READ_FRAMEBUFFER, gl->fbo);
		glReadBuffer(GL_COLOR_ATTACHMENT0);
		glActiveTexture(GL_TEXTURE1);
		glBindTexture(GL_TEXTURE_2D, gl->last_frame_texture);
		glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 0, 0, vp_w, vp_h);
		glBindFramebuffer(GL_READ_FRAMEBUFFER, prev_read_fbo);
		gl->has_prev_frame = true;
	} else {
		gl->has_prev_frame = false;
	}

	glActiveTexture(GL_TEXTURE1);
	glBindTexture(GL_TEXTURE_2D, 0);
	glActiveTexture(GL_TEXTURE0);
	glBindTexture(GL_TEXTURE_2D, 0);
	glBindVertexArray(0);
}

void gba_gl_destroy_context_lost(gba_gl_state* gl) {
	if (!gl) {
		return;
	}
	// Do not issue GL calls here: Android GLSurfaceView may have already torn down the EGL context
	gl->initialised = false;
	gl->has_prev_frame = false;
	gl->fbo_width = 0;
	gl->fbo_height = 0;
	gl->vao = 0;
	gl->vbo = 0;
	gl->ebo = 0;
	gl->fbo = 0;
	gl->fbo_texture = 0;
	gl->last_frame_texture = 0;
	gl->src_texture = 0;
	gl->base_shader = 0;
	for (size_t i = 0; i < GBA_NUM_SHADERS; ++i) {
		gl->shaders[i].program = 0;
		gl->shaders[i].u_tex = -1;
	}
}

bool gba_gl_set_shader(gba_gl_state* gl, const char* name) {
	if (!gl || !name || !name[0]) {
		return false;
	}
	size_t idx = 0;
	if (!find_shader_index(name, &idx)) {
		GBA_LOGW("Unknown GBA shader '%s'; keeping '%s'", name, gba_gl_get_shader(gl));
		return false;
	}
	gl->cur_shader = idx;
	strncpy(gl->requested_shader, kShaderNames[idx], GBA_MAX_SHADER_LEN - 1);
	gl->requested_shader[GBA_MAX_SHADER_LEN - 1] = '\0';
	return true;
}

const char* gba_gl_get_shader(const gba_gl_state* gl) {
	if (!gl) {
		return kShaderNames[0];
	}
	size_t idx = (gl->cur_shader < GBA_NUM_SHADERS) ? gl->cur_shader : 0;
	return kShaderNames[idx];
}

const char* gba_gl_cycle_shader(gba_gl_state* gl) {
	if (!gl) {
		return kShaderNames[0];
	}
	gl->cur_shader = (gl->cur_shader + 1) % GBA_NUM_SHADERS;
	const char* next_name = kShaderNames[gl->cur_shader];
	strncpy(gl->requested_shader, next_name, GBA_MAX_SHADER_LEN - 1);
	gl->requested_shader[GBA_MAX_SHADER_LEN - 1] = '\0';
	return next_name;
}

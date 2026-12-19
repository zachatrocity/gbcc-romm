#ifndef GBCC_GBA_INTERNAL_H
#define GBCC_GBA_INTERNAL_H

#include <GLES3/gl3.h>
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include <android/log.h>
#include <pthread.h>
#include <atomic>
#include <cstddef>
#include <cstdint>

extern "C" {
#include <mgba/flags.h>
#include <mgba/core/interface.h>
}

static_assert(sizeof(color_t) == 4, "mGBA must be built with 32-bit color_t (R, G, B, X byte order on LE)");

#define GBA_LOG_TAG "GBCC-GBA"
#define GBA_LOGI(...) __android_log_print(ANDROID_LOG_INFO, GBA_LOG_TAG, __VA_ARGS__)
#define GBA_LOGW(...) __android_log_print(ANDROID_LOG_WARN, GBA_LOG_TAG, __VA_ARGS__)
#define GBA_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, GBA_LOG_TAG, __VA_ARGS__)

#ifndef SHADER_PATH
#define SHADER_PATH "shaders/"
#endif

constexpr int GBA_SCREEN_WIDTH = 240;
constexpr int GBA_SCREEN_HEIGHT = 160;
constexpr size_t GBA_SCREEN_PIXELS = static_cast<size_t>(GBA_SCREEN_WIDTH) * static_cast<size_t>(GBA_SCREEN_HEIGHT);
constexpr size_t GBA_MAX_SHADER_LEN = 32;
constexpr int64_t GBA_FRAME_PERIOD_NS = 16742706LL; // 280896 / 16777216 s (~59.7275 Hz)
constexpr uint32_t GBA_OPTIONS_MAGIC = 0x47424131u; // "GBA1"
constexpr size_t GBA_SL_NUM_BUFFERS = 4;
constexpr size_t GBA_NUM_SHADERS = 3;

struct gba_temp_options {
	uint32_t magic;
	bool initialised;
	float turbo_speed;
	bool autosave;
	bool frame_blending;
	bool interlacing;
	bool show_fps;
	bool sync_to_video;
	char shader[GBA_MAX_SHADER_LEN];
};

struct gba_audio_state {
	SLObjectItf engine_object = nullptr;
	SLEngineItf engine = nullptr;
	SLObjectItf output_mix = nullptr;
	SLObjectItf player_object = nullptr;
	SLPlayItf player = nullptr;
	SLAndroidSimpleBufferQueueItf buffer_queue = nullptr;

	int16_t* playback_buffers[GBA_SL_NUM_BUFFERS] = {nullptr, nullptr, nullptr, nullptr};
	size_t next_playback_buffer = 0;
	size_t buffer_frames = 0;
	size_t buffer_bytes = 0;
	int sample_rate = 0;

	int16_t* ring_buffer = nullptr;
	size_t ring_capacity_frames = 0;
	size_t ring_read_pos = 0;
	size_t ring_write_pos = 0;
	size_t ring_used_frames = 0;
	size_t pace_watermark_frames = 0;

	pthread_mutex_t ring_mutex = PTHREAD_MUTEX_INITIALIZER;
	pthread_cond_t space_cond = PTHREAD_COND_INITIALIZER;
	bool sync_init = false;

	std::atomic<bool> initialised{false};
	std::atomic<bool> shutting_down{false};
};

struct gba_shader_entry {
	const char* name = nullptr;
	GLuint program = 0;
	GLint u_tex = -1;
};

struct gba_gl_state {
	bool initialised = false;
	bool has_prev_frame = false;

	int win_width = 0;
	int win_height = 0;
	int fbo_width = 0;
	int fbo_height = 0;

	GLuint vao = 0;
	GLuint vbo = 0;
	GLuint ebo = 0;
	GLuint fbo = 0;
	GLuint fbo_texture = 0;
	GLuint last_frame_texture = 0;
	GLuint src_texture = 0;

	GLuint base_shader = 0;
	GLint u_base_tex = -1;
	GLint u_base_last_tex = -1;
	GLint u_base_odd_frame = -1;
	GLint u_base_interlacing = -1;
	GLint u_base_frameblending = -1;

	gba_shader_entry shaders[GBA_NUM_SHADERS];
	size_t cur_shader = 0;
	char requested_shader[GBA_MAX_SHADER_LEN] = "Colour Correct";
};

// Audio interface (gba_audio.cpp)
bool gba_audio_init(gba_audio_state* a, int sample_rate, int samples_per_buffer);
void gba_audio_destroy(gba_audio_state* a);
void gba_audio_set_paused(gba_audio_state* a, bool paused);
void gba_audio_clear(gba_audio_state* a);
void gba_audio_wake(gba_audio_state* a);
bool gba_audio_push(
	gba_audio_state* a,
	const int16_t* stereo_frames,
	size_t frame_count,
	bool block_for_space,
	const std::atomic<bool>& stop_flag,
	const std::atomic<bool>& paused_flag);

// OpenGL ES 3.0 renderer interface (gba_gl.cpp)
void gba_gl_init(gba_gl_state* gl, const char* initial_shader);
void gba_gl_resize(gba_gl_state* gl, int width, int height);
void gba_gl_render(
	gba_gl_state* gl,
	const color_t* pixels,
	uint32_t frame_counter,
	bool frame_blending,
	bool interlacing);
void gba_gl_destroy_context_lost(gba_gl_state* gl);
bool gba_gl_set_shader(gba_gl_state* gl, const char* name);
const char* gba_gl_get_shader(const gba_gl_state* gl);
const char* gba_gl_cycle_shader(gba_gl_state* gl);

#endif // GBCC_GBA_INTERNAL_H

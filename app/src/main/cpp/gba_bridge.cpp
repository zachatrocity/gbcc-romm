#include "gba_internal.h"

#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cerrno>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <fcntl.h>
#include <fstream>
#include <pthread.h>
#include <string>
#include <strings.h>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

extern "C" {
#include <mgba/core/blip_buf.h>
#include <mgba/core/config.h>
#include <mgba/core/core.h>
#include <mgba/core/interface.h>
#include <mgba/core/serialize.h>
#include <mgba/internal/gba/cart/gpio.h>
#include <mgba/internal/gba/gba.h>
#include <mgba/internal/gba/input.h>
#include <mgba/internal/gba/savedata.h>
#include <mgba-util/vfs.h>
}

static_assert(sizeof(short) == sizeof(int16_t), "blip_buf expects 16-bit short samples");

namespace {

constexpr int64_t kAutosaveIntervalNs = 2000000000LL;
constexpr int64_t kFpsWindowNs = 500000000LL;
constexpr int64_t kPauseSleepNs = 10000000LL;
constexpr size_t kAudioBufferSamples = 2048;

pthread_mutex_t g_core_mutex = PTHREAD_MUTEX_INITIALIZER;
pthread_mutex_t g_frame_mutex = PTHREAD_MUTEX_INITIALIZER;
pthread_mutex_t g_render_mutex = PTHREAD_MUTEX_INITIALIZER;
pthread_mutex_t g_error_mutex = PTHREAD_MUTEX_INITIALIZER;
pthread_mutex_t g_save_io_mutex = PTHREAD_MUTEX_INITIALIZER;

struct mCore* g_core = nullptr;
struct VFile* g_save_vf = nullptr; // Non-owning; mGBA closes in core->deinit
bool g_save_existed_on_disk = false;
std::string g_save_dir;
std::string g_rom_stem;
std::string g_save_path;
std::string g_last_error;

pthread_t g_emu_thread{};
bool g_emu_thread_running = false;

color_t g_emu_fb[GBA_SCREEN_PIXELS];
color_t g_display_fb[GBA_SCREEN_PIXELS];
color_t g_render_fb[GBA_SCREEN_PIXELS];
uint32_t g_frame_counter = 0;

gba_audio_state g_audio_state;
gba_gl_state g_gl_state;
gba_temp_options g_options{};

std::atomic<bool> g_quit_flag{false};
std::atomic<bool> g_paused_flag{false};
std::atomic<bool> g_turbo_flag{false};
std::atomic<bool> g_error_flag{false};
std::atomic<bool> g_autosave{false};
std::atomic<bool> g_frame_blending{false};
std::atomic<bool> g_interlacing{false};
std::atomic<bool> g_show_fps{false};
std::atomic<bool> g_sync_to_video{false};
std::atomic<bool> g_has_rumble{false};
std::atomic<bool> g_rumble_state{false};
std::atomic<bool> g_rumble_pending{false};
std::atomic<bool> g_save_dirty{false};
std::atomic<uint32_t> g_keys_mask{0};
std::atomic<float> g_turbo_speed{0.0f};
std::atomic<float> g_audio_volume{1.0f};
std::atomic<float> g_current_fps{0.0f};

void set_last_error(const std::string& msg) {
	pthread_mutex_lock(&g_error_mutex);
	g_last_error = msg;
	pthread_mutex_unlock(&g_error_mutex);
}

std::string jstring_to_std_string(JNIEnv* env, jstring jstr) {
	if (!jstr) {
		return {};
	}
	jsize utf_len = env->GetStringUTFLength(jstr);
	const char* chars = env->GetStringUTFChars(jstr, nullptr);
	if (!chars) {
		return {};
	}
	std::string out(chars, static_cast<size_t>(utf_len));
	env->ReleaseStringUTFChars(jstr, chars);
	return out;
}

std::string extract_rom_stem(const std::string& path) {
	size_t slash = path.find_last_of("/\\");
	std::string filename = (slash == std::string::npos) ? path : path.substr(slash + 1);
	size_t dot = filename.find_last_of('.');
	if (dot != std::string::npos && dot > 0) {
		return filename.substr(0, dot);
	}
	return filename;
}

std::string join_path(const std::string& dir, const std::string& name) {
	if (dir.empty()) {
		return name;
	}
	if (dir.back() == '/') {
		return dir + name;
	}
	return dir + "/" + name;
}

int64_t now_monotonic_ns() {
	struct timespec ts{};
	clock_gettime(CLOCK_MONOTONIC, &ts);
	return static_cast<int64_t>(ts.tv_sec) * 1000000000LL + static_cast<int64_t>(ts.tv_nsec);
}

void sleep_ns(int64_t ns) {
	if (ns <= 0) {
		return;
	}
	struct timespec req{};
	req.tv_sec = static_cast<time_t>(ns / 1000000000LL);
	req.tv_nsec = static_cast<long>(ns % 1000000000LL);
	struct timespec rem{};
	while (nanosleep(&req, &rem) == -1 && errno == EINTR) {
		if (g_quit_flag.load(std::memory_order_acquire)) {
			break;
		}
		req = rem;
	}
}

void gba_set_rumble(struct mRumble*, int enable) {
	bool on = (enable != 0);
	g_rumble_state.store(on, std::memory_order_release);
	if (on) {
		g_rumble_pending.store(true, std::memory_order_release);
	}
}

struct mRumble g_rumble_iface = {
	gba_set_rumble
};

void gba_on_savedata_updated(void*) {
	g_save_dirty.store(true, std::memory_order_release);
}

void gba_on_core_crashed(void*) {
	set_last_error("GBA core crashed");
	g_error_flag.store(true, std::memory_order_release);
}

uint32_t button_to_gba_key_bit(jint button) {
	switch (button) {
		case 0:
			return 1u << GBA_KEY_A;
		case 1:
			return 1u << GBA_KEY_B;
		case 2:
			return 1u << GBA_KEY_START;
		case 3:
			return 1u << GBA_KEY_SELECT;
		case 4:
			return 1u << GBA_KEY_UP;
		case 5:
			return 1u << GBA_KEY_DOWN;
		case 6:
			return 1u << GBA_KEY_LEFT;
		case 7:
			return 1u << GBA_KEY_RIGHT;
		case 19:
			return 1u << GBA_KEY_L;
		case 20:
			return 1u << GBA_KEY_R;
		default:
			return 0u;
	}
}

bool toggle_atomic_bool(std::atomic<bool>& flag) {
	bool prev = flag.load(std::memory_order_acquire);
	while (!flag.compare_exchange_weak(prev, !prev, std::memory_order_acq_rel)) {
	}
	return !prev;
}

bool toggle_turbo_internal() {
	bool next = toggle_atomic_bool(g_turbo_flag);
	if (next) {
		gba_audio_clear(&g_audio_state);
	}
	gba_audio_wake(&g_audio_state);
	return next;
}

void flush_save(bool force_rtc) {
	std::vector<uint8_t> data;
	std::string save_path;

	pthread_mutex_lock(&g_core_mutex);
	if (!g_core || !g_save_vf || g_save_path.empty()) {
		pthread_mutex_unlock(&g_core_mutex);
		return;
	}

	auto* gba = static_cast<struct GBA*>(g_core->board);
	GBASavedataClean(&gba->memory.savedata, gba->video.frameCounter);
	if (force_rtc && (gba->memory.hw.devices & HW_RTC) && gba->memory.savedata.vf) {
		GBASavedataRTCWrite(&gba->memory.savedata);
	}

	ssize_t raw_size = g_save_vf->size(g_save_vf);
	if (raw_size <= 0) {
		pthread_mutex_unlock(&g_core_mutex);
		return;
	}

	data.resize(static_cast<size_t>(raw_size));
	g_save_vf->seek(g_save_vf, 0, SEEK_SET);
	ssize_t bytes_read = g_save_vf->read(g_save_vf, data.data(), data.size());
	save_path = g_save_path;
	pthread_mutex_unlock(&g_core_mutex);

	if (bytes_read <= 0) {
		return;
	}
	data.resize(static_cast<size_t>(bytes_read));

	pthread_mutex_lock(&g_save_io_mutex);
	const size_t sz = data.size();
	if (!g_save_existed_on_disk) {
		const size_t chip_len = (sz > 16 && (sz % 512) == 16) ? (sz - 16) : sz;
		if (chip_len == 0) {
			pthread_mutex_unlock(&g_save_io_mutex);
			return;
		}
		bool all_ff = true;
		bool all_00 = true;
		for (size_t i = 0; i < chip_len; ++i) {
			if (data[i] != 0xFF) {
				all_ff = false;
			}
			if (data[i] != 0x00) {
				all_00 = false;
			}
			if (!all_ff && !all_00) {
				break;
			}
		}
		if (all_ff || all_00) {
			pthread_mutex_unlock(&g_save_io_mutex);
			return;
		}
	}

	std::string tmp_path = save_path + ".tmp";
	FILE* f = fopen(tmp_path.c_str(), "wb");
	if (!f) {
		GBA_LOGE("Failed to open temp save %s: %s", tmp_path.c_str(), strerror(errno));
		pthread_mutex_unlock(&g_save_io_mutex);
		return;
	}

	bool ok = (fwrite(data.data(), 1, data.size(), f) == data.size());
	if (ok && fflush(f) != 0) {
		ok = false;
	}
	if (ok && fsync(fileno(f)) != 0) {
		ok = false;
	}
	if (fclose(f) != 0) {
		ok = false;
	}

	if (!ok) {
		GBA_LOGE("Failed to write temp save %s: %s", tmp_path.c_str(), strerror(errno));
		unlink(tmp_path.c_str());
		pthread_mutex_unlock(&g_save_io_mutex);
		return;
	}

	if (rename(tmp_path.c_str(), save_path.c_str()) != 0) {
		GBA_LOGE("Failed to rename save %s -> %s: %s", tmp_path.c_str(), save_path.c_str(), strerror(errno));
		unlink(tmp_path.c_str());
		pthread_mutex_unlock(&g_save_io_mutex);
		return;
	}

	g_save_existed_on_disk = true;
	pthread_mutex_unlock(&g_save_io_mutex);
}

void shutdown_emulation(bool reset_options) {
	g_quit_flag.store(true, std::memory_order_release);
	g_paused_flag.store(false, std::memory_order_release);
	gba_audio_wake(&g_audio_state);

	if (g_emu_thread_running) {
		pthread_join(g_emu_thread, nullptr);
		g_emu_thread_running = false;
	}

	// Flush battery save + RTC synchronously before tearing down core
	flush_save(true);

	pthread_mutex_lock(&g_core_mutex);
	if (g_core) {
		g_save_vf = nullptr;
		mCoreConfigDeinit(&g_core->config);
		g_core->deinit(g_core);
		g_core = nullptr;
	} else {
		g_save_vf = nullptr;
	}
	pthread_mutex_unlock(&g_core_mutex);

	gba_audio_destroy(&g_audio_state);

	g_keys_mask.store(0, std::memory_order_release);
	g_turbo_flag.store(false, std::memory_order_release);
	g_rumble_state.store(false, std::memory_order_release);
	g_rumble_pending.store(false, std::memory_order_release);
	g_has_rumble.store(false, std::memory_order_release);
	g_save_dirty.store(false, std::memory_order_release);
	g_current_fps.store(0.0f, std::memory_order_release);

	if (reset_options) {
		g_options = gba_temp_options{};
	}
}

void read_preferences(JNIEnv* env, jobject prefs, std::string& shader_out) {
	shader_out = "Colour Correct";
	if (!prefs) {
		return;
	}

	jclass prefs_class = env->GetObjectClass(prefs);
	if (!prefs_class) {
		return;
	}

	jmethodID get_bool = env->GetMethodID(prefs_class, "getBoolean", "(Ljava/lang/String;Z)Z");
	jmethodID get_int = env->GetMethodID(prefs_class, "getInt", "(Ljava/lang/String;I)I");
	jmethodID get_string = env->GetMethodID(prefs_class, "getString", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");

	if (get_bool) {
		auto read_bool = [&](const char* key, bool def_val) -> bool {
			jstring jkey = env->NewStringUTF(key);
			jboolean val = env->CallBooleanMethod(prefs, get_bool, jkey, def_val ? JNI_TRUE : JNI_FALSE);
			env->DeleteLocalRef(jkey);
			return val != JNI_FALSE;
		};

		g_autosave.store(read_bool("auto_save", false), std::memory_order_release);
		g_frame_blending.store(read_bool("frame_blend", false), std::memory_order_release);
		g_sync_to_video.store(read_bool("vsync", false), std::memory_order_release);
		g_interlacing.store(read_bool("interlacing", false), std::memory_order_release);
		g_show_fps.store(read_bool("show_fps", false), std::memory_order_release);
	}

	if (get_int) {
		jstring jkey = env->NewStringUTF("audio_volume");
		jint vol = env->CallIntMethod(prefs, get_int, jkey, 100);
		env->DeleteLocalRef(jkey);
		float vol_f = std::clamp(static_cast<float>(vol) / 100.0f, 0.0f, 2.0f);
		g_audio_volume.store(vol_f, std::memory_order_release);
	}

	if (get_string) {
		jstring jkey = env->NewStringUTF("turbo_speed");
		auto jret = static_cast<jstring>(env->CallObjectMethod(prefs, get_string, jkey, nullptr));
		env->DeleteLocalRef(jkey);
		if (jret) {
			std::string val = jstring_to_std_string(env, jret);
			env->DeleteLocalRef(jret);
			if (!val.empty()) {
				g_turbo_speed.store(static_cast<float>(strtod(val.c_str(), nullptr)), std::memory_order_release);
			}
		}

		jkey = env->NewStringUTF("shader_gba");
		jret = static_cast<jstring>(env->CallObjectMethod(prefs, get_string, jkey, nullptr));
		env->DeleteLocalRef(jkey);
		if (jret) {
			std::string val = jstring_to_std_string(env, jret);
			env->DeleteLocalRef(jret);
			if (!val.empty()) {
				shader_out = val;
			}
		}
	}

	env->DeleteLocalRef(prefs_class);
}

std::string trim_whitespace(const std::string& s) {
	size_t start = 0;
	while (start < s.size() && std::isspace(static_cast<unsigned char>(s[start]))) {
		++start;
	}
	size_t end = s.size();
	while (end > start && std::isspace(static_cast<unsigned char>(s[end - 1]))) {
		--end;
	}
	return s.substr(start, end - start);
}

bool parse_config_bool(const std::string& value) {
	return value == "1" || strcasecmp(value.c_str(), "true") == 0;
}

void read_config_file(const std::string& path) {
	std::ifstream in(path);
	if (!in.is_open()) {
		GBA_LOGW("Could not open per-ROM config file: %s", path.c_str());
		return;
	}

	std::string line;
	while (std::getline(in, line)) {
		std::string trimmed = trim_whitespace(line);
		if (trimmed.empty() || trimmed[0] == '#' || trimmed[0] == ';' || trimmed[0] == '[') {
			continue;
		}
		size_t eq = trimmed.find('=');
		if (eq == std::string::npos) {
			continue;
		}
		std::string key = trim_whitespace(trimmed.substr(0, eq));
		std::string value = trim_whitespace(trimmed.substr(eq + 1));
		if (key.empty()) {
			continue;
		}

		if (key == "autosave") {
			g_autosave.store(parse_config_bool(value), std::memory_order_release);
		} else if (key == "frame-blending") {
			g_frame_blending.store(parse_config_bool(value), std::memory_order_release);
		} else if (key == "interlacing") {
			g_interlacing.store(parse_config_bool(value), std::memory_order_release);
		} else if (key == "vsync") {
			g_sync_to_video.store(parse_config_bool(value), std::memory_order_release);
		} else if (key == "turbo") {
			char* endptr = nullptr;
			float speed = std::strtof(value.c_str(), &endptr);
			if (endptr != value.c_str() && *endptr == '\0' && std::isfinite(speed)) {
				if (speed < 0.0f) {
					speed = 0.0f;
				}
				g_turbo_speed.store(speed, std::memory_order_release);
			}
		} else if (key == "shader") {
			if (!value.empty()) {
				pthread_mutex_lock(&g_render_mutex);
				gba_gl_set_shader(&g_gl_state, value.c_str());
				pthread_mutex_unlock(&g_render_mutex);
			}
		}
	}
}

void* emu_thread_main(void*) {
	std::vector<int16_t> pcm(kAudioBufferSamples * 4, 0);
	int64_t next_frame_ns = 0;
	int64_t fps_window_start_ns = now_monotonic_ns();
	int64_t last_save_flush_ns = fps_window_start_ns;
	uint32_t fps_frames = 0;

	while (!g_quit_flag.load(std::memory_order_acquire)) {
		if (g_paused_flag.load(std::memory_order_acquire)) {
			next_frame_ns = 0;
			fps_window_start_ns = now_monotonic_ns();
			fps_frames = 0;
			g_current_fps.store(0.0f, std::memory_order_release);
			sleep_ns(kPauseSleepNs);
			continue;
		}

		int avail = 0;
		bool dirty_now = false;

		pthread_mutex_lock(&g_core_mutex);
		if (!g_core) {
			pthread_mutex_unlock(&g_core_mutex);
			break;
		}

		g_core->setKeys(g_core, g_keys_mask.load(std::memory_order_acquire));
		g_core->runFrame(g_core);

		pthread_mutex_lock(&g_frame_mutex);
		memcpy(g_display_fb, g_emu_fb, sizeof(g_emu_fb));
		++g_frame_counter;
		pthread_mutex_unlock(&g_frame_mutex);

		struct blip_t* ch0 = g_core->getAudioChannel(g_core, 0);
		struct blip_t* ch1 = g_core->getAudioChannel(g_core, 1);
		if (ch0 && ch1) {
			int avail0 = blip_samples_avail(ch0);
			int avail1 = blip_samples_avail(ch1);
			avail = std::min(avail0, avail1);
			if (avail > 0) {
				if (static_cast<size_t>(avail) * 2 > pcm.size()) {
					pcm.resize(static_cast<size_t>(avail) * 2);
				}
				int read0 = blip_read_samples(ch0, pcm.data(), avail, 1);
				int read1 = blip_read_samples(ch1, pcm.data() + 1, avail, 1);
				avail = std::min(read0, read1);
			}
		}

		auto* gba = static_cast<struct GBA*>(g_core->board);
		if (gba->memory.savedata.dirty != 0) {
			g_save_dirty.store(true, std::memory_order_release);
		}
		dirty_now = g_save_dirty.load(std::memory_order_acquire);
		pthread_mutex_unlock(&g_core_mutex);

		// Apply volume scaling outside g_core_mutex
		if (avail > 0) {
			const float vol = g_audio_volume.load(std::memory_order_acquire);
			const size_t total_samples = static_cast<size_t>(avail) * 2;
			if (vol <= 0.0f) {
				memset(pcm.data(), 0, total_samples * sizeof(int16_t));
			} else if (vol != 1.0f) {
				for (size_t i = 0; i < total_samples; ++i) {
					int32_t scaled = static_cast<int32_t>(std::lround(static_cast<float>(pcm[i]) * vol));
					if (scaled > 32767) {
						scaled = 32767;
					} else if (scaled < -32768) {
						scaled = -32768;
					}
					pcm[i] = static_cast<int16_t>(scaled);
				}
			}
		}

		// Update rolling FPS counter
		const int64_t now_ns = now_monotonic_ns();
		++fps_frames;
		const int64_t fps_elapsed = now_ns - fps_window_start_ns;
		if (fps_elapsed >= kFpsWindowNs) {
			float fps = static_cast<float>(
				(static_cast<double>(fps_frames) * 1e9) / static_cast<double>(fps_elapsed));
			g_current_fps.store(fps, std::memory_order_release);
			fps_window_start_ns = now_ns;
			fps_frames = 0;
		}

		// Frame pacing (always executed without holding g_core_mutex)
		const bool turbo = g_turbo_flag.load(std::memory_order_acquire);
		if (!turbo) {
			if (g_audio_state.initialised.load(std::memory_order_acquire)) {
				next_frame_ns = 0;
				if (avail > 0) {
					gba_audio_push(
						&g_audio_state,
						pcm.data(),
						static_cast<size_t>(avail),
						true,
						g_quit_flag,
						g_paused_flag);
				}
			} else {
				if (next_frame_ns == 0) {
					next_frame_ns = now_ns + GBA_FRAME_PERIOD_NS;
				} else {
					next_frame_ns += GBA_FRAME_PERIOD_NS;
				}
				int64_t remaining = next_frame_ns - now_monotonic_ns();
				if (remaining > 0) {
					sleep_ns(remaining);
				} else if (remaining < -4 * GBA_FRAME_PERIOD_NS) {
					next_frame_ns = now_monotonic_ns();
				}
			}
		} else {
			const float speed = g_turbo_speed.load(std::memory_order_acquire);
			if (speed > 0.0f) {
				const int64_t target_period = static_cast<int64_t>(
					static_cast<double>(GBA_FRAME_PERIOD_NS) / static_cast<double>(speed));
				if (target_period > 0) {
					if (next_frame_ns == 0) {
						next_frame_ns = now_ns + target_period;
					} else {
						next_frame_ns += target_period;
					}
					int64_t remaining = next_frame_ns - now_monotonic_ns();
					if (remaining > 0) {
						sleep_ns(remaining);
					} else if (remaining < -4 * target_period) {
						next_frame_ns = now_monotonic_ns();
					}
				} else {
					next_frame_ns = 0;
				}
			} else {
				next_frame_ns = 0;
			}
		}

		// Periodic autosave (every >= 2 seconds when save memory was written)
		if (g_autosave.load(std::memory_order_acquire) && dirty_now) {
			const int64_t check_ns = now_monotonic_ns();
			if (check_ns - last_save_flush_ns >= kAutosaveIntervalNs) {
				g_save_dirty.store(false, std::memory_order_release);
				flush_save(false);
				last_save_flush_ns = check_ns;
			}
		}
	}

	return nullptr;
}

} // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeChdir(
	JNIEnv* env,
	jobject,
	jstring dirName) {
	std::string path = jstring_to_std_string(env, dirName);
	if (!path.empty()) {
		if (chdir(path.c_str()) != 0) {
			GBA_LOGW("chdir(%s) failed: %s", path.c_str(), strerror(errno));
		}
	}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeCheckRom(
	JNIEnv* env,
	jobject,
	jstring file) {
	std::string path = jstring_to_std_string(env, file);
	if (path.empty()) {
		set_last_error("Empty ROM path");
		return JNI_FALSE;
	}

	struct VFile* vf = VFileOpen(path.c_str(), O_RDONLY);
	if (!vf) {
		set_last_error("Could not open ROM file: " + path);
		return JNI_FALSE;
	}

	enum mPlatform platform = mCoreIsCompatible(vf);
	vf->close(vf);

	if (platform != mPLATFORM_GBA) {
		set_last_error("File is not a valid Game Boy Advance ROM");
		return JNI_FALSE;
	}
	return JNI_TRUE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetErrorMessage(
	JNIEnv* env,
	jobject) {
	pthread_mutex_lock(&g_error_mutex);
	std::string msg = g_last_error;
	pthread_mutex_unlock(&g_error_mutex);
	return env->NewStringUTF(msg.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeLoadRom(
	JNIEnv* env,
	jobject,
	jstring file,
	jint sampleRate,
	jint samplesPerBuffer,
	jstring saveDir,
	jstring configFile,
	jobject prefs) {
	if (g_core || g_emu_thread_running) {
		shutdown_emulation(false);
	}

	g_quit_flag.store(false, std::memory_order_release);
	g_paused_flag.store(false, std::memory_order_release);
	g_turbo_flag.store(false, std::memory_order_release);
	g_error_flag.store(false, std::memory_order_release);
	g_rumble_state.store(false, std::memory_order_release);
	g_rumble_pending.store(false, std::memory_order_release);
	g_has_rumble.store(false, std::memory_order_release);
	g_save_dirty.store(false, std::memory_order_release);
	g_keys_mask.store(0, std::memory_order_release);
	g_current_fps.store(0.0f, std::memory_order_release);
	set_last_error("");

	memset(g_emu_fb, 0, sizeof(g_emu_fb));
	pthread_mutex_lock(&g_frame_mutex);
	memset(g_display_fb, 0, sizeof(g_display_fb));
	g_frame_counter = 0;
	pthread_mutex_unlock(&g_frame_mutex);

	std::string rom_path = jstring_to_std_string(env, file);
	std::string save_dir = jstring_to_std_string(env, saveDir);
	if (rom_path.empty()) {
		set_last_error("Empty ROM path");
		return JNI_FALSE;
	}

	g_save_dir = save_dir;
	g_rom_stem = extract_rom_stem(rom_path);
	g_save_path = join_path(g_save_dir, g_rom_stem + ".sav");

	struct mCore* core = mCoreCreate(mPLATFORM_GBA);
	if (!core) {
		set_last_error("Failed to create mGBA core");
		return JNI_FALSE;
	}
	if (!core->init(core)) {
		set_last_error("Failed to initialize mGBA core");
		free(core);
		return JNI_FALSE;
	}

	mCoreInitConfig(core, nullptr);
	mCoreConfigSetDefaultIntValue(&core->config, "useBios", 0);
	mCoreConfigSetDefaultIntValue(&core->config, "skipBios", 1);
	mCoreConfigSetDefaultValue(&core->config, "idleOptimization", "detect");
	mCoreConfigSetDefaultUIntValue(&core->config, "audioBuffers", static_cast<unsigned>(kAudioBufferSamples));
	mCoreConfigSetDefaultIntValue(&core->config, "volume", 0x100);
	mCoreConfigSetDefaultIntValue(&core->config, "mute", 0);
	mCoreConfigMap(&core->config, &core->opts);
	core->loadConfig(core, &core->config);

	// Optional user BIOS (relative to cwd set by chdir)
	struct stat bios_st{};
	if (stat("bios/gba_bios.bin", &bios_st) == 0 && bios_st.st_size == SIZE_BIOS) {
		struct VFile* bios_vf = VFileOpen("bios/gba_bios.bin", O_RDONLY);
		if (bios_vf) {
			if (core->loadBIOS(core, bios_vf, 0)) {
				GBA_LOGI("Loaded user GBA BIOS from bios/gba_bios.bin");
			} else {
				GBA_LOGW("bios/gba_bios.bin is invalid; using built-in HLE BIOS");
				bios_vf->close(bios_vf);
			}
		}
	}

	struct VFile* rom_vf = VFileOpen(rom_path.c_str(), O_RDONLY);
	if (!rom_vf) {
		set_last_error("Could not open ROM file: " + rom_path);
		mCoreConfigDeinit(&core->config);
		core->deinit(core);
		return JNI_FALSE;
	}
	if (!core->loadROM(core, rom_vf)) {
		rom_vf->close(rom_vf);
		set_last_error("Failed to load GBA ROM");
		mCoreConfigDeinit(&core->config);
		core->deinit(core);
		return JNI_FALSE;
	}

	core->setVideoBuffer(core, g_emu_fb, GBA_SCREEN_WIDTH);

	const int effective_rate = (sampleRate > 0) ? static_cast<int>(sampleRate) : 48000;
	const int effective_buf = (samplesPerBuffer > 0) ? static_cast<int>(samplesPerBuffer) : 256;
	core->setAudioBufferSize(core, kAudioBufferSamples);
	const double clock_rate = static_cast<double>(core->frequency(core));
	if (struct blip_t* ch0 = core->getAudioChannel(core, 0)) {
		blip_set_rates(ch0, clock_rate, static_cast<double>(effective_rate));
	}
	if (struct blip_t* ch1 = core->getAudioChannel(core, 1)) {
		blip_set_rates(ch1, clock_rate, static_cast<double>(effective_rate));
	}
	if (!gba_audio_init(&g_audio_state, effective_rate, effective_buf)) {
		GBA_LOGW("OpenSL ES audio init failed; falling back to clock pacing");
	}

	core->setPeripheral(core, mPERIPH_RUMBLE, &g_rumble_iface);

	struct mCoreCallbacks callbacks{};
	callbacks.savedataUpdated = gba_on_savedata_updated;
	callbacks.coreCrashed = gba_on_core_crashed;
	core->addCoreCallbacks(core, &callbacks);

	// Load existing .sav into VFileMemChunk, or start with an empty chunk
	struct VFile* save_vf = nullptr;
	bool existed_on_disk = false;
	if (!g_save_path.empty()) {
		FILE* sf = fopen(g_save_path.c_str(), "rb");
		if (sf) {
			if (fseek(sf, 0, SEEK_END) == 0) {
				long sz = ftell(sf);
				if (sz > 0) {
					rewind(sf);
					std::vector<uint8_t> buf(static_cast<size_t>(sz));
					if (fread(buf.data(), 1, buf.size(), sf) == buf.size()) {
						save_vf = VFileMemChunk(buf.data(), buf.size());
						existed_on_disk = (save_vf != nullptr);
					}
				}
			}
			fclose(sf);
		}
	}
	if (!save_vf) {
		save_vf = VFileMemChunk(nullptr, 0);
		existed_on_disk = false;
	}
	if (!save_vf || !core->loadSave(core, save_vf)) {
		if (save_vf) {
			save_vf->close(save_vf);
		}
		gba_audio_destroy(&g_audio_state);
		set_last_error("Failed to initialize GBA save data");
		mCoreConfigDeinit(&core->config);
		core->deinit(core);
		return JNI_FALSE;
	}

	// Reset AFTER loadSave so cartridge overrides and RTC data are read back on boot
	core->reset(core);

	auto* gba = static_cast<struct GBA*>(core->board);
	g_has_rumble.store((gba->memory.hw.devices & HW_RUMBLE) != 0, std::memory_order_release);

	pthread_mutex_lock(&g_core_mutex);
	g_core = core;
	g_save_vf = save_vf;
	pthread_mutex_unlock(&g_core_mutex);

	pthread_mutex_lock(&g_save_io_mutex);
	g_save_existed_on_disk = existed_on_disk;
	pthread_mutex_unlock(&g_save_io_mutex);

	g_turbo_speed.store(0.0f, std::memory_order_relaxed);

	std::string shader_name;
	read_preferences(env, prefs, shader_name);

	pthread_mutex_lock(&g_render_mutex);
	gba_gl_set_shader(&g_gl_state, shader_name.c_str());
	pthread_mutex_unlock(&g_render_mutex);

	if (configFile != nullptr) {
		std::string config_path = jstring_to_std_string(env, configFile);
		if (!config_path.empty()) {
			read_config_file(config_path);
		}
	}

	if (g_options.initialised && g_options.magic == GBA_OPTIONS_MAGIC) {
		g_turbo_speed.store(g_options.turbo_speed, std::memory_order_release);
		g_autosave.store(g_options.autosave, std::memory_order_release);
		g_frame_blending.store(g_options.frame_blending, std::memory_order_release);
		g_interlacing.store(g_options.interlacing, std::memory_order_release);
		g_show_fps.store(g_options.show_fps, std::memory_order_release);
		g_sync_to_video.store(g_options.sync_to_video, std::memory_order_release);
		if (g_options.shader[0] != '\0') {
			pthread_mutex_lock(&g_render_mutex);
			gba_gl_set_shader(&g_gl_state, g_options.shader);
			pthread_mutex_unlock(&g_render_mutex);
		}
	}

	if (pthread_create(&g_emu_thread, nullptr, emu_thread_main, nullptr) != 0) {
		set_last_error("Failed to start GBA emulation thread");
		shutdown_emulation(false);
		return JNI_FALSE;
	}
	g_emu_thread_running = true;

	GBA_LOGI("Loaded GBA ROM: %s", rom_path.c_str());
	return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeQuit(
	JNIEnv*,
	jobject) {
	shutdown_emulation(true);
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSetPaused(
	JNIEnv*,
	jobject,
	jboolean paused) {
	bool is_paused = (paused != JNI_FALSE);
	g_paused_flag.store(is_paused, std::memory_order_release);
	gba_audio_set_paused(&g_audio_state, is_paused);
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativePress(
	JNIEnv*,
	jobject,
	jint button,
	jboolean pressed) {
	const bool is_pressed = (pressed != JNI_FALSE);
	const uint32_t bit = button_to_gba_key_bit(button);
	if (bit != 0u) {
		if (is_pressed) {
			g_keys_mask.fetch_or(bit, std::memory_order_acq_rel);
		} else {
			g_keys_mask.fetch_and(~bit, std::memory_order_acq_rel);
		}
		return;
	}

	if (!is_pressed) {
		return;
	}

	switch (button) {
		case 8:
			toggle_turbo_internal();
			break;
		case 9: {
			bool next_paused = toggle_atomic_bool(g_paused_flag);
			gba_audio_set_paused(&g_audio_state, next_paused);
			break;
		}
		case 11:
			toggle_atomic_bool(g_show_fps);
			break;
		case 12:
			toggle_atomic_bool(g_frame_blending);
			break;
		case 13:
			toggle_atomic_bool(g_sync_to_video);
			break;
		case 15:
			toggle_atomic_bool(g_autosave);
			break;
		case 17:
			toggle_atomic_bool(g_interlacing);
			break;
		case 18:
			pthread_mutex_lock(&g_render_mutex);
			gba_gl_cycle_shader(&g_gl_state);
			pthread_mutex_unlock(&g_render_mutex);
			break;
		default:
			break;
	}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeIsPressed(
	JNIEnv*,
	jobject,
	jint button) {
	const uint32_t bit = button_to_gba_key_bit(button);
	if (bit == 0u) {
		return JNI_FALSE;
	}
	return static_cast<jboolean>((g_keys_mask.load(std::memory_order_acquire) & bit) != 0u);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeToggleTurbo(
	JNIEnv*,
	jobject) {
	return static_cast<jboolean>(toggle_turbo_internal());
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSetTurboSpeed(
	JNIEnv*,
	jobject,
	jfloat speed) {
	g_turbo_speed.store(speed, std::memory_order_release);
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetTurboSpeed(
	JNIEnv*,
	jobject) {
	return g_turbo_speed.load(std::memory_order_acquire);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSaveState(
	JNIEnv*,
	jobject,
	jint slot) {
	pthread_mutex_lock(&g_core_mutex);
	if (!g_core || g_save_dir.empty() || g_rom_stem.empty()) {
		pthread_mutex_unlock(&g_core_mutex);
		return JNI_FALSE;
	}

	std::string state_path = join_path(g_save_dir, g_rom_stem + ".s" + std::to_string(slot));
	struct VFile* vf = VFileOpen(state_path.c_str(), O_CREAT | O_TRUNC | O_RDWR);
	if (!vf) {
		GBA_LOGE("Failed to open savestate for writing: %s", state_path.c_str());
		pthread_mutex_unlock(&g_core_mutex);
		return JNI_FALSE;
	}

	bool ok = mCoreSaveStateNamed(g_core, vf, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
	vf->close(vf);
	pthread_mutex_unlock(&g_core_mutex);
	return static_cast<jboolean>(ok);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeLoadState(
	JNIEnv*,
	jobject,
	jint slot) {
	pthread_mutex_lock(&g_core_mutex);
	if (!g_core || g_save_dir.empty() || g_rom_stem.empty()) {
		pthread_mutex_unlock(&g_core_mutex);
		return JNI_FALSE;
	}

	std::string state_path = join_path(g_save_dir, g_rom_stem + ".s" + std::to_string(slot));
	struct VFile* vf = VFileOpen(state_path.c_str(), O_RDONLY);
	if (!vf) {
		pthread_mutex_unlock(&g_core_mutex);
		return JNI_FALSE;
	}

	bool ok = mCoreLoadStateNamed(g_core, vf, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
	vf->close(vf);
	if (ok) {
		g_save_dirty.store(true, std::memory_order_release);
		if (struct blip_t* ch0 = g_core->getAudioChannel(g_core, 0)) {
			blip_clear(ch0);
		}
		if (struct blip_t* ch1 = g_core->getAudioChannel(g_core, 1)) {
			blip_clear(ch1);
		}
	}
	pthread_mutex_unlock(&g_core_mutex);

	if (ok) {
		gba_audio_clear(&g_audio_state);
	}
	return static_cast<jboolean>(ok);
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeReset(
	JNIEnv*,
	jobject) {
	pthread_mutex_lock(&g_core_mutex);
	if (g_core) {
		g_core->reset(g_core);
	}
	pthread_mutex_unlock(&g_core_mutex);

	gba_audio_clear(&g_audio_state);
	g_rumble_state.store(false, std::memory_order_release);
	g_rumble_pending.store(false, std::memory_order_release);
	g_error_flag.store(false, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSetShader(
	JNIEnv* env,
	jobject,
	jstring shaderName) {
	std::string name = jstring_to_std_string(env, shaderName);
	if (name.empty()) {
		return;
	}
	// No GL calls here: gba_gl_set_shader only updates requested_shader and cur_shader index
	pthread_mutex_lock(&g_render_mutex);
	gba_gl_set_shader(&g_gl_state, name.c_str());
	pthread_mutex_unlock(&g_render_mutex);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetShader(
	JNIEnv* env,
	jobject) {
	pthread_mutex_lock(&g_render_mutex);
	std::string current = gba_gl_get_shader(&g_gl_state);
	pthread_mutex_unlock(&g_render_mutex);
	return env->NewStringUTF(current.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSetFrameBlending(
	JNIEnv*,
	jobject,
	jboolean enabled) {
	g_frame_blending.store(enabled != JNI_FALSE, std::memory_order_release);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetFrameBlending(
	JNIEnv*,
	jobject) {
	return static_cast<jboolean>(g_frame_blending.load(std::memory_order_acquire));
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSetShowFps(
	JNIEnv*,
	jobject,
	jboolean enabled) {
	g_show_fps.store(enabled != JNI_FALSE, std::memory_order_release);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetShowFps(
	JNIEnv*,
	jobject) {
	return static_cast<jboolean>(g_show_fps.load(std::memory_order_acquire));
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetFps(
	JNIEnv*,
	jobject) {
	return g_current_fps.load(std::memory_order_acquire);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetOptions(
	JNIEnv* env,
	jobject) {
	gba_temp_options opts{};
	opts.magic = GBA_OPTIONS_MAGIC;
	opts.initialised = true;
	opts.turbo_speed = g_turbo_speed.load(std::memory_order_acquire);
	opts.autosave = g_autosave.load(std::memory_order_acquire);
	opts.frame_blending = g_frame_blending.load(std::memory_order_acquire);
	opts.interlacing = g_interlacing.load(std::memory_order_acquire);
	opts.show_fps = g_show_fps.load(std::memory_order_acquire);
	opts.sync_to_video = g_sync_to_video.load(std::memory_order_acquire);

	pthread_mutex_lock(&g_render_mutex);
	const char* shader_name = gba_gl_get_shader(&g_gl_state);
	if (shader_name) {
		strncpy(opts.shader, shader_name, GBA_MAX_SHADER_LEN - 1);
		opts.shader[GBA_MAX_SHADER_LEN - 1] = '\0';
	}
	pthread_mutex_unlock(&g_render_mutex);

	g_options = opts;
	jbyteArray ret = env->NewByteArray(static_cast<jsize>(sizeof(opts)));
	if (ret) {
		env->SetByteArrayRegion(
			ret,
			0,
			static_cast<jsize>(sizeof(opts)),
			reinterpret_cast<const jbyte*>(&opts));
	}
	return ret;
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSetOptions(
	JNIEnv* env,
	jobject,
	jbyteArray opts) {
	if (!opts) {
		return;
	}
	jsize len = env->GetArrayLength(opts);
	if (static_cast<size_t>(len) != sizeof(gba_temp_options)) {
		GBA_LOGW("Ignoring gba_temp_options with size %d (expected %zu)",
			static_cast<int>(len), sizeof(gba_temp_options));
		return;
	}
	gba_temp_options tmp{};
	env->GetByteArrayRegion(opts, 0, len, reinterpret_cast<jbyte*>(&tmp));
	if (tmp.magic == GBA_OPTIONS_MAGIC && tmp.initialised) {
		tmp.shader[GBA_MAX_SHADER_LEN - 1] = '\0';
		g_options = tmp;
		if (tmp.shader[0] != '\0') {
			pthread_mutex_lock(&g_render_mutex);
			gba_gl_set_shader(&g_gl_state, tmp.shader);
			pthread_mutex_unlock(&g_render_mutex);
		}
	}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeCheckVibration(
	JNIEnv*,
	jobject) {
	bool active = g_rumble_state.load(std::memory_order_acquire);
	bool pulsed = g_rumble_pending.exchange(false, std::memory_order_acq_rel);
	return static_cast<jboolean>(active || pulsed);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeCheckTurbo(
	JNIEnv*,
	jobject) {
	return static_cast<jboolean>(g_turbo_flag.load(std::memory_order_acquire));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeCheckError(
	JNIEnv*,
	jobject) {
	return static_cast<jboolean>(g_error_flag.load(std::memory_order_acquire));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeHasRumble(
	JNIEnv*,
	jobject) {
	return static_cast<jboolean>(g_has_rumble.load(std::memory_order_acquire));
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeInitWindow(
	JNIEnv*,
	jobject) {
	pthread_mutex_lock(&g_render_mutex);
	gba_gl_init(&g_gl_state, nullptr);
	pthread_mutex_unlock(&g_render_mutex);
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeUpdateWindow(
	JNIEnv*,
	jobject) {
	if (pthread_mutex_trylock(&g_render_mutex) != 0) {
		return;
	}
	if (!g_gl_state.initialised) {
		gba_gl_init(&g_gl_state, nullptr);
	}
	if (g_gl_state.initialised) {
		uint32_t frame_counter = 0;
		pthread_mutex_lock(&g_frame_mutex);
		memcpy(g_render_fb, g_display_fb, sizeof(g_render_fb));
		frame_counter = g_frame_counter;
		pthread_mutex_unlock(&g_frame_mutex);

		gba_gl_render(
			&g_gl_state,
			g_render_fb,
			frame_counter,
			g_frame_blending.load(std::memory_order_acquire),
			g_interlacing.load(std::memory_order_acquire));
	}
	pthread_mutex_unlock(&g_render_mutex);
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeResizeWindow(
	JNIEnv*,
	jobject,
	jint width,
	jint height) {
	pthread_mutex_lock(&g_render_mutex);
	gba_gl_resize(&g_gl_state, static_cast<int>(width), static_cast<int>(height));
	pthread_mutex_unlock(&g_render_mutex);
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeDestroyWindow(
	JNIEnv*,
	jobject) {
	pthread_mutex_lock(&g_render_mutex);
	gba_gl_destroy_context_lost(&g_gl_state);
	pthread_mutex_unlock(&g_render_mutex);
}

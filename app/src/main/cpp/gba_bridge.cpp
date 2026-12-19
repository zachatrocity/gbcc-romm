#include "gba_internal.h"

#include <fcntl.h>
#include <jni.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <string>
#include <vector>

extern "C" {
#include <mgba/core/blip_buf.h>
#include <mgba/core/config.h>
#include <mgba/core/core.h>
#include <mgba/core/log.h>
#include <mgba/core/serialize.h>
#include <mgba/gba/core.h>
#include <mgba/gba/interface.h>
#include <mgba/internal/defines.h>
#include <mgba/internal/gba/gba.h>
#include <mgba/internal/gba/input.h>
#include <mgba/internal/gba/savedata.h>
#include <mgba-util/vfs.h>
}

namespace {

constexpr size_t GBA_AUDIO_SCRATCH_FRAMES = 4096;
constexpr int64_t GBA_AUTOSAVE_INTERVAL_NS = 2000000000LL; // 2 seconds

struct gba_state {
	struct mCore* core = nullptr;
	struct VFile* save_vf = nullptr; // non-owning; owned and closed by core->deinit()
	struct mRumble rumble_iface{};
	struct mCoreCallbacks core_callbacks{};

	pthread_t emu_thread{};
	bool thread_started = false;

	pthread_mutex_t core_mutex = PTHREAD_MUTEX_INITIALIZER;
	pthread_mutex_t frame_mutex = PTHREAD_MUTEX_INITIALIZER;
	pthread_mutex_t render_mutex = PTHREAD_MUTEX_INITIALIZER;
	pthread_mutex_t pause_mutex = PTHREAD_MUTEX_INITIALIZER;
	pthread_cond_t pause_cond = PTHREAD_COND_INITIALIZER;
	pthread_mutex_t error_mutex = PTHREAD_MUTEX_INITIALIZER;

	color_t emu_fb[GBA_SCREEN_PIXELS]{};
	color_t display_fb[GBA_SCREEN_PIXELS]{};
	color_t render_fb[GBA_SCREEN_PIXELS]{};
	uint32_t frame_counter = 0;

	std::string rom_path;
	std::string save_dir;
	std::string rom_stem;
	std::string save_path;
	std::string last_error;
	bool save_existed_on_disk = false;
	bool save_dirty_pending = false;

	int sample_rate = 48000;
	int samples_per_buffer = 512;

	std::atomic<bool> running{false};
	std::atomic<bool> quit{false};
	std::atomic<bool> paused{false};
	std::atomic<bool> turbo{false};
	std::atomic<float> turbo_speed{0.0f};
	std::atomic<bool> autosave{false};
	std::atomic<bool> frame_blending{false};
	std::atomic<bool> interlacing{false};
	std::atomic<bool> show_fps{false};
	std::atomic<bool> sync_to_video{false};
	std::atomic<float> audio_volume{1.0f};
	std::atomic<float> fps{0.0f};
	std::atomic<bool> error{false};
	std::atomic<bool> has_rumble{false};
	std::atomic<bool> rumble_active{false};
	std::atomic<bool> rumble_pulsed{false};
	std::atomic<uint32_t> keys_mask{0};

	char shader_name[GBA_MAX_SHADER_LEN] = "Colour Correct";
	gba_temp_options persisted_options{};

	gba_audio_state audio;
	gba_gl_state gl;
};

static gba_state g_state;
static struct mLogger g_mgba_logger{};
static bool g_logger_installed = false;

static int64_t monotonic_now_ns() {
	struct timespec ts{};
	clock_gettime(CLOCK_MONOTONIC, &ts);
	return static_cast<int64_t>(ts.tv_sec) * 1000000000LL + static_cast<int64_t>(ts.tv_nsec);
}

static void sleep_ns(int64_t ns) {
	if (ns <= 0) {
		return;
	}
	struct timespec req{};
	req.tv_sec = static_cast<time_t>(ns / 1000000000LL);
	req.tv_nsec = static_cast<long>(ns % 1000000000LL);
	nanosleep(&req, nullptr);
}

static void set_last_error(const std::string& msg) {
	pthread_mutex_lock(&g_state.error_mutex);
	g_state.last_error = msg;
	pthread_mutex_unlock(&g_state.error_mutex);
}

static std::string get_utf_string(JNIEnv* env, jstring jstr) {
	if (!jstr) {
		return {};
	}
	jsize len = env->GetStringUTFLength(jstr);
	const char* chars = env->GetStringUTFChars(jstr, nullptr);
	if (!chars) {
		return {};
	}
	std::string out(chars, static_cast<size_t>(len));
	env->ReleaseStringUTFChars(jstr, chars);
	return out;
}

static std::string extract_rom_stem(const std::string& path) {
	size_t slash = path.find_last_of("/\\");
	std::string base = (slash == std::string::npos) ? path : path.substr(slash + 1);
	size_t dot = base.find_last_of('.');
	if (dot != std::string::npos && dot > 0) {
		return base.substr(0, dot);
	}
	return base;
}

static std::string make_state_path(int slot) {
	return g_state.save_dir + "/" + g_state.rom_stem + ".s" + std::to_string(slot);
}

static void mgba_android_log(struct mLogger*, int category, enum mLogLevel level, const char* format, va_list args) {
	int prio = ANDROID_LOG_DEBUG;
	switch (level) {
		case mLOG_FATAL:
		case mLOG_ERROR:
			prio = ANDROID_LOG_ERROR;
			break;
		case mLOG_WARN:
		case mLOG_GAME_ERROR:
			prio = ANDROID_LOG_WARN;
			break;
		case mLOG_INFO:
			prio = ANDROID_LOG_INFO;
			break;
		default:
			return;
	}
	char buf[512];
	vsnprintf(buf, sizeof(buf), format, args);
	const char* cat = mLogCategoryName(category);
	__android_log_print(prio, GBA_LOG_TAG, "[%s] %s", cat ? cat : "mGBA", buf);
}

static void install_mgba_logger() {
	if (!g_logger_installed) {
		g_mgba_logger.log = mgba_android_log;
		g_mgba_logger.filter = nullptr;
		mLogSetDefaultLogger(&g_mgba_logger);
		g_logger_installed = true;
	}
}

static void gba_rumble_callback(struct mRumble*, int enable) {
	bool on = (enable != 0);
	g_state.rumble_active.store(on, std::memory_order_release);
	if (on) {
		g_state.rumble_pulsed.store(true, std::memory_order_release);
	}
}

static void gba_core_crashed_callback(void*) {
	GBA_LOGE("mGBA reported core crash");
	set_last_error("GBA emulation encountered a fatal error");
	g_state.error.store(true, std::memory_order_release);
}

static void apply_paused_state(bool paused) {
	g_state.paused.store(paused, std::memory_order_release);
	gba_audio_set_paused(&g_state.audio, paused);
	pthread_mutex_lock(&g_state.pause_mutex);
	pthread_cond_broadcast(&g_state.pause_cond);
	pthread_mutex_unlock(&g_state.pause_mutex);
}

static void update_preferences(JNIEnv* env, jobject prefs) {
	if (!prefs) {
		return;
	}
	jclass prefs_class = env->GetObjectClass(prefs);
	if (!prefs_class) {
		return;
	}

	jmethodID get_bool = env->GetMethodID(prefs_class, "getBoolean", "(Ljava/lang/String;Z)Z");
	jmethodID get_int = env->GetMethodID(prefs_class, "getInt", "(Ljava/lang/String;I)I");
	jmethodID get_str = env->GetMethodID(prefs_class, "getString", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");

	auto read_bool = [&](const char* key, bool def_val) -> bool {
		if (!get_bool) {
			return def_val;
		}
		jstring jkey = env->NewStringUTF(key);
		jboolean val = env->CallBooleanMethod(prefs, get_bool, jkey, def_val ? JNI_TRUE : JNI_FALSE);
		env->DeleteLocalRef(jkey);
		return val != JNI_FALSE;
	};

	auto read_int = [&](const char* key, int def_val) -> int {
		if (!get_int) {
			return def_val;
		}
		jstring jkey = env->NewStringUTF(key);
		jint val = env->CallIntMethod(prefs, get_int, jkey, def_val);
		env->DeleteLocalRef(jkey);
		return static_cast<int>(val);
	};

	auto read_str = [&](const char* key, const char* def_val) -> std::string {
		if (!get_str) {
			return def_val ? std::string(def_val) : std::string();
		}
		jstring jkey = env->NewStringUTF(key);
		auto jval = static_cast<jstring>(env->CallObjectMethod(prefs, get_str, jkey, nullptr));
		env->DeleteLocalRef(jkey);
		if (!jval) {
			return def_val ? std::string(def_val) : std::string();
		}
		std::string result = get_utf_string(env, jval);
		env->DeleteLocalRef(jval);
		return result;
	};

	g_state.autosave.store(read_bool("auto_save", false), std::memory_order_release);
	g_state.frame_blending.store(read_bool("frame_blend", false), std::memory_order_release);
	g_state.sync_to_video.store(read_bool("vsync", false), std::memory_order_release);
	g_state.interlacing.store(read_bool("interlacing", false), std::memory_order_release);
	g_state.show_fps.store(read_bool("show_fps", false), std::memory_order_release);

	int vol = std::clamp(read_int("audio_volume", 100), 0, 100);
	g_state.audio_volume.store(static_cast<float>(vol) / 100.0f, std::memory_order_release);

	std::string turbo_str = read_str("turbo_speed", nullptr);
	if (!turbo_str.empty()) {
		float speed = static_cast<float>(strtod(turbo_str.c_str(), nullptr));
		g_state.turbo_speed.store(speed >= 0.0f ? speed : 0.0f, std::memory_order_release);
	} else {
		g_state.turbo_speed.store(0.0f, std::memory_order_release);
	}

	std::string shader = read_str("shader_gba", "Colour Correct");
	if (shader.empty()) {
		shader = "Colour Correct";
	}
	strncpy(g_state.shader_name, shader.c_str(), GBA_MAX_SHADER_LEN - 1);
	g_state.shader_name[GBA_MAX_SHADER_LEN - 1] = '\0';

	env->DeleteLocalRef(prefs_class);
}

// Caller must hold g_state.core_mutex or ensure the emulation thread is joined.
static void gba_flush_save_locked(bool force_rtc) {
	if (!g_state.core || !g_state.save_vf || g_state.save_path.empty()) {
		return;
	}

	auto* gba = static_cast<struct GBA*>(g_state.core->board);
	if (force_rtc) {
		if (gba->memory.savedata.maskWriteback) {
			GBASavedataUnmask(&gba->memory.savedata);
		}
		if (gba->memory.savedata.dirty) {
			gba->memory.savedata.dirty = mSAVEDATA_DIRT_SEEN;
			GBASavedataClean(&gba->memory.savedata, gba->video.frameCounter + mSAVEDATA_CLEANUP_THRESHOLD + 1);
		}
		if ((gba->memory.hw.devices & HW_RTC) && gba->memory.savedata.vf && gba->memory.savedata.data) {
			GBASavedataRTCWrite(&gba->memory.savedata);
		}
	} else {
		GBASavedataClean(&gba->memory.savedata, gba->video.frameCounter);
	}

	ssize_t raw_size = g_state.save_vf->size(g_state.save_vf);
	if (raw_size <= 0) {
		return;
	}

	size_t size = static_cast<size_t>(raw_size);
	off_t prev_pos = g_state.save_vf->seek(g_state.save_vf, 0, SEEK_CUR);
	if (g_state.save_vf->seek(g_state.save_vf, 0, SEEK_SET) < 0) {
		return;
	}

	std::vector<uint8_t> buf(size);
	ssize_t nread = g_state.save_vf->read(g_state.save_vf, buf.data(), size);
	if (prev_pos >= 0) {
		g_state.save_vf->seek(g_state.save_vf, prev_pos, SEEK_SET);
	}
	if (nread <= 0) {
		return;
	}
	size = static_cast<size_t>(nread);

	// Blank-save guard: never write a freshly initialized all-0xFF or all-0x00 save file
	if (!g_state.save_existed_on_disk) {
		size_t chip_len = (size >= 16 && (size % 512 == 16)) ? (size - 16) : size;
		if (chip_len == 0) {
			return;
		}
		bool all_ff = true;
		bool all_00 = true;
		for (size_t i = 0; i < chip_len; ++i) {
			if (buf[i] != 0xFF) {
				all_ff = false;
			}
			if (buf[i] != 0x00) {
				all_00 = false;
			}
			if (!all_ff && !all_00) {
				break;
			}
		}
		if (all_ff || all_00) {
			return;
		}
	}

	std::string tmp_path = g_state.save_path + ".tmp";
	FILE* fp = fopen(tmp_path.c_str(), "wb");
	if (!fp) {
		GBA_LOGE("Failed to open temp save file %s", tmp_path.c_str());
		return;
	}

	bool ok = (fwrite(buf.data(), 1, size, fp) == size);
	if (ok) {
		ok = (fflush(fp) == 0);
	}
	if (ok) {
		fsync(fileno(fp));
	}
	if (fclose(fp) != 0) {
		ok = false;
	}

	if (ok) {
		if (rename(tmp_path.c_str(), g_state.save_path.c_str()) == 0) {
			g_state.save_existed_on_disk = true;
		} else {
			GBA_LOGE("Failed to rename save %s -> %s", tmp_path.c_str(), g_state.save_path.c_str());
			unlink(tmp_path.c_str());
		}
	} else {
		GBA_LOGE("Failed to write temp save file %s", tmp_path.c_str());
		unlink(tmp_path.c_str());
	}
}

static void configure_blip_rates_locked() {
	if (!g_state.core) {
		return;
	}
	struct blip_t* left = g_state.core->getAudioChannel(g_state.core, 0);
	struct blip_t* right = g_state.core->getAudioChannel(g_state.core, 1);
	double clock_rate = static_cast<double>(g_state.core->frequency(g_state.core));
	double sample_rate = static_cast<double>(g_state.sample_rate);
	if (left) {
		blip_set_rates(left, clock_rate, sample_rate);
	}
	if (right) {
		blip_set_rates(right, clock_rate, sample_rate);
	}
}

static void pace_monotonic_until(int64_t target_ns) {
	while (!g_state.quit.load(std::memory_order_acquire) && !g_state.paused.load(std::memory_order_acquire)) {
		int64_t remaining = target_ns - monotonic_now_ns();
		if (remaining <= 0) {
			break;
		}
		// Bounded chunk sleeps keep quit/pause responsive
		sleep_ns(std::min<int64_t>(remaining, 8000000LL));
	}
}

static void* gba_emu_thread_main(void*) {
	std::vector<int16_t> audio_scratch(GBA_AUDIO_SCRATCH_FRAMES * 2);

	int64_t next_frame_ns = monotonic_now_ns();
	int64_t fps_window_start_ns = next_frame_ns;
	uint32_t fps_window_frames = 0;
	int64_t last_autosave_ns = next_frame_ns;
	bool was_turbo = false;

	while (!g_state.quit.load(std::memory_order_acquire)) {
		if (g_state.paused.load(std::memory_order_acquire)) {
			g_state.fps.store(0.0f, std::memory_order_release);
			pthread_mutex_lock(&g_state.pause_mutex);
			while (g_state.paused.load(std::memory_order_acquire) && !g_state.quit.load(std::memory_order_acquire)) {
				pthread_cond_wait(&g_state.pause_cond, &g_state.pause_mutex);
			}
			pthread_mutex_unlock(&g_state.pause_mutex);
			next_frame_ns = monotonic_now_ns();
			fps_window_start_ns = next_frame_ns;
			fps_window_frames = 0;
			continue;
		}

		size_t audio_frames = 0;
		bool ran_frame = false;

		pthread_mutex_lock(&g_state.core_mutex);
		if (g_state.core && !g_state.quit.load(std::memory_order_acquire)) {
			g_state.core->setKeys(g_state.core, g_state.keys_mask.load(std::memory_order_acquire));
			g_state.core->runFrame(g_state.core);
			ran_frame = true;

			// Publish completed video frame to double buffer
			pthread_mutex_lock(&g_state.frame_mutex);
			memcpy(g_state.display_fb, g_state.emu_fb, sizeof(g_state.display_fb));
			g_state.frame_counter++;
			pthread_mutex_unlock(&g_state.frame_mutex);

			// Drain stereo audio from mGBA blip buffers
			struct blip_t* left = g_state.core->getAudioChannel(g_state.core, 0);
			struct blip_t* right = g_state.core->getAudioChannel(g_state.core, 1);
			if (left && right) {
				int avail = std::min(blip_samples_avail(left), blip_samples_avail(right));
				if (avail > 0) {
					size_t to_read = std::min<size_t>(static_cast<size_t>(avail), GBA_AUDIO_SCRATCH_FRAMES);
					blip_read_samples(left, audio_scratch.data(), static_cast<int>(to_read), 1);
					blip_read_samples(right, audio_scratch.data() + 1, static_cast<int>(to_read), 1);
					audio_frames = to_read;

					// Discard any excess if blip buffer accumulated more than scratch size
					int remaining_l = blip_samples_avail(left);
					int remaining_r = blip_samples_avail(right);
					if (remaining_l > static_cast<int>(GBA_AUDIO_SCRATCH_FRAMES)) {
						blip_clear(left);
					}
					if (remaining_r > static_cast<int>(GBA_AUDIO_SCRATCH_FRAMES)) {
						blip_clear(right);
					}
				}
			}

			// Track savedata dirtiness & run periodic autosave flush (~2s throttle)
			auto* gba = static_cast<struct GBA*>(g_state.core->board);
			if (gba->memory.savedata.dirty != 0) {
				g_state.save_dirty_pending = true;
				GBASavedataClean(&gba->memory.savedata, gba->video.frameCounter);
			}
			if (g_state.autosave.load(std::memory_order_acquire) &&
				g_state.save_dirty_pending &&
				gba->memory.savedata.dirty == 0) {
				int64_t now_ns = monotonic_now_ns();
				if (now_ns - last_autosave_ns >= GBA_AUTOSAVE_INTERVAL_NS) {
					gba_flush_save_locked(false);
					g_state.save_dirty_pending = false;
					last_autosave_ns = now_ns;
				}
			}
		}
		pthread_mutex_unlock(&g_state.core_mutex);

		if (!ran_frame) {
			break;
		}

		// Update rolling FPS estimate (~250 ms window)
		fps_window_frames++;
		int64_t now_ns = monotonic_now_ns();
		int64_t elapsed_ns = now_ns - fps_window_start_ns;
		if (elapsed_ns >= 250000000LL) {
			float measured = static_cast<float>(fps_window_frames) * 1e9f / static_cast<float>(elapsed_ns);
			g_state.fps.store(measured, std::memory_order_release);
			fps_window_start_ns = now_ns;
			fps_window_frames = 0;
		}

		// Audio output & frame pacing (outside core_mutex so savestates/reset never stall)
		bool is_turbo = g_state.turbo.load(std::memory_order_acquire);
		if (is_turbo != was_turbo) {
			gba_audio_clear(&g_state.audio);
			next_frame_ns = monotonic_now_ns();
			was_turbo = is_turbo;
		}

		if (is_turbo) {
			float speed = g_state.turbo_speed.load(std::memory_order_acquire);
			if (speed > 0.0f) {
				int64_t period_ns = static_cast<int64_t>(static_cast<double>(GBA_FRAME_PERIOD_NS) / static_cast<double>(speed));
				if (period_ns > 0) {
					next_frame_ns += period_ns;
					int64_t cur_ns = monotonic_now_ns();
					if (cur_ns - next_frame_ns > 100000000LL) {
						next_frame_ns = cur_ns;
					} else if (next_frame_ns > cur_ns) {
						pace_monotonic_until(next_frame_ns);
					}
				}
			}
			// Unlimited turbo (speed == 0): drop audio and run unthrottled
		} else {
			if (audio_frames > 0) {
				float vol = g_state.audio_volume.load(std::memory_order_acquire);
				if (vol <= 0.0f) {
					memset(audio_scratch.data(), 0, audio_frames * 2 * sizeof(int16_t));
				} else if (vol < 0.999f) {
					size_t total_samples = audio_frames * 2;
					for (size_t i = 0; i < total_samples; ++i) {
						int scaled = static_cast<int>(static_cast<float>(audio_scratch[i]) * vol);
						audio_scratch[i] = static_cast<int16_t>(std::clamp(scaled, -32768, 32767));
					}
				}
			}

			bool paced_by_audio = false;
			if (audio_frames > 0 && g_state.audio.initialised.load(std::memory_order_acquire)) {
				paced_by_audio = gba_audio_push(
					&g_state.audio,
					audio_scratch.data(),
					audio_frames,
					true,
					g_state.quit,
					g_state.paused);
			}

			if (paced_by_audio) {
				next_frame_ns = monotonic_now_ns();
			} else {
				next_frame_ns += GBA_FRAME_PERIOD_NS;
				int64_t cur_ns = monotonic_now_ns();
				if (cur_ns - next_frame_ns > 100000000LL) {
					next_frame_ns = cur_ns;
				} else if (next_frame_ns > cur_ns) {
					pace_monotonic_until(next_frame_ns);
				}
			}
		}
	}

	return nullptr;
}

static int map_button_to_gba_key(jint key) {
	switch (key) {
		case 0:  return GBA_KEY_A;
		case 1:  return GBA_KEY_B;
		case 2:  return GBA_KEY_START;
		case 3:  return GBA_KEY_SELECT;
		case 4:  return GBA_KEY_UP;
		case 5:  return GBA_KEY_DOWN;
		case 6:  return GBA_KEY_LEFT;
		case 7:  return GBA_KEY_RIGHT;
		case 19: return GBA_KEY_L;
		case 20: return GBA_KEY_R;
		default: return GBA_KEY_NONE;
	}
}

static void shutdown_core_internal() {
	g_state.quit.store(true, std::memory_order_release);
	g_state.paused.store(false, std::memory_order_release);
	pthread_mutex_lock(&g_state.pause_mutex);
	pthread_cond_broadcast(&g_state.pause_cond);
	pthread_mutex_unlock(&g_state.pause_mutex);
	gba_audio_wake(&g_state.audio);

	if (g_state.thread_started) {
		pthread_join(g_state.emu_thread, nullptr);
		g_state.thread_started = false;
	}

	g_state.running.store(false, std::memory_order_release);
	gba_audio_destroy(&g_state.audio);

	pthread_mutex_lock(&g_state.core_mutex);
	if (g_state.core) {
		// Synchronous battery save + RTC flush before tearing down core
		gba_flush_save_locked(true);
		g_state.save_vf = nullptr;
		mCoreConfigDeinit(&g_state.core->config);
		g_state.core->deinit(g_state.core);
		g_state.core = nullptr;
	}
	pthread_mutex_unlock(&g_state.core_mutex);

	g_state.keys_mask.store(0, std::memory_order_release);
	g_state.rumble_active.store(false, std::memory_order_release);
	g_state.rumble_pulsed.store(false, std::memory_order_release);
	g_state.has_rumble.store(false, std::memory_order_release);
	g_state.turbo.store(false, std::memory_order_release);
	g_state.fps.store(0.0f, std::memory_order_release);
	g_state.save_dirty_pending = false;
	g_state.save_existed_on_disk = false;
}

} // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeChdir(
		JNIEnv* env,
		jobject,
		jstring dirName) {
	std::string path = get_utf_string(env, dirName);
	if (!path.empty()) {
		chdir(path.c_str());
	}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeCheckRom(
		JNIEnv* env,
		jobject,
		jstring file) {
	install_mgba_logger();
	std::string path = get_utf_string(env, file);
	if (path.empty()) {
		set_last_error("Empty ROM path");
		return JNI_FALSE;
	}
	struct VFile* vf = VFileOpen(path.c_str(), O_RDONLY);
	if (!vf) {
		set_last_error("Failed to open ROM file: " + path);
		return JNI_FALSE;
	}
	bool ok = (mCoreIsCompatible(vf) == mPLATFORM_GBA);
	vf->close(vf);
	if (!ok) {
		set_last_error("File is not a valid Game Boy Advance ROM");
	}
	return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetErrorMessage(
		JNIEnv* env,
		jobject) {
	pthread_mutex_lock(&g_state.error_mutex);
	std::string msg = g_state.last_error;
	pthread_mutex_unlock(&g_state.error_mutex);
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
		jobject prefs) {
	install_mgba_logger();

	if (g_state.core || g_state.thread_started) {
		shutdown_core_internal();
	}

	g_state.rom_path = get_utf_string(env, file);
	g_state.save_dir = get_utf_string(env, saveDir);
	g_state.rom_stem = extract_rom_stem(g_state.rom_path);
	g_state.save_path = g_state.save_dir.empty()
		? (g_state.rom_stem + ".sav")
		: (g_state.save_dir + "/" + g_state.rom_stem + ".sav");
	g_state.sample_rate = (sampleRate > 0) ? static_cast<int>(sampleRate) : 48000;
	g_state.samples_per_buffer = (samplesPerBuffer > 0) ? static_cast<int>(samplesPerBuffer) : 512;

	update_preferences(env, prefs);

	if (g_state.persisted_options.initialised && g_state.persisted_options.magic == GBA_OPTIONS_MAGIC) {
		g_state.turbo_speed.store(g_state.persisted_options.turbo_speed, std::memory_order_release);
		g_state.autosave.store(g_state.persisted_options.autosave, std::memory_order_release);
		g_state.frame_blending.store(g_state.persisted_options.frame_blending, std::memory_order_release);
		g_state.interlacing.store(g_state.persisted_options.interlacing, std::memory_order_release);
		g_state.show_fps.store(g_state.persisted_options.show_fps, std::memory_order_release);
		g_state.sync_to_video.store(g_state.persisted_options.sync_to_video, std::memory_order_release);
		if (g_state.persisted_options.shader[0] != '\0') {
			strncpy(g_state.shader_name, g_state.persisted_options.shader, GBA_MAX_SHADER_LEN - 1);
			g_state.shader_name[GBA_MAX_SHADER_LEN - 1] = '\0';
		}
	}

	pthread_mutex_lock(&g_state.render_mutex);
	gba_gl_set_shader(&g_state.gl, g_state.shader_name);
	pthread_mutex_unlock(&g_state.render_mutex);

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
	mCoreConfigSetDefaultIntValue(&core->config, "volume", 0x100);
	mCoreConfigSetDefaultUIntValue(&core->config, "audioBuffers", 2048);
	mCoreConfigSetDefaultUIntValue(&core->config, "sampleRate", static_cast<unsigned>(g_state.sample_rate));
	mCoreConfigSetDefaultValue(&core->config, "idleOptimization", "detect");
	mCoreLoadForeignConfig(core, &core->config);

	// Optional external BIOS if present in <cwd>/bios/gba_bios.bin (16 KiB)
	struct stat bios_st{};
	if (stat("bios/gba_bios.bin", &bios_st) == 0 && bios_st.st_size == 16384) {
		struct VFile* bios_vf = VFileOpen("bios/gba_bios.bin", O_RDONLY);
		if (bios_vf) {
			if (!core->loadBIOS(core, bios_vf, 0)) {
				bios_vf->close(bios_vf);
			} else {
				GBA_LOGI("Loaded external GBA BIOS from bios/gba_bios.bin");
			}
		}
	}

	struct VFile* rom_vf = VFileOpen(g_state.rom_path.c_str(), O_RDONLY);
	if (!rom_vf) {
		set_last_error("Failed to open ROM file: " + g_state.rom_path);
		mCoreConfigDeinit(&core->config);
		core->deinit(core);
		return JNI_FALSE;
	}

	if (!core->loadROM(core, rom_vf)) {
		rom_vf->close(rom_vf);
		set_last_error("Failed to load GBA ROM: " + g_state.rom_path);
		mCoreConfigDeinit(&core->config);
		core->deinit(core);
		return JNI_FALSE;
	}

	// Prepare in-memory VFile for battery save so blank 0xFF saves are never written to disk
	struct VFile* save_vf = nullptr;
	g_state.save_existed_on_disk = false;
	FILE* existing_sav = fopen(g_state.save_path.c_str(), "rb");
	if (existing_sav) {
		std::vector<uint8_t> sav_buf;
		if (fseek(existing_sav, 0, SEEK_END) == 0) {
			long sav_size = ftell(existing_sav);
			if (sav_size > 0) {
				sav_buf.resize(static_cast<size_t>(sav_size));
				rewind(existing_sav);
				size_t got = fread(sav_buf.data(), 1, sav_buf.size(), existing_sav);
				sav_buf.resize(got);
			}
		}
		fclose(existing_sav);
		save_vf = VFileMemChunk(sav_buf.empty() ? nullptr : sav_buf.data(), sav_buf.size());
		g_state.save_existed_on_disk = true;
	} else {
		save_vf = VFileMemChunk(nullptr, 0);
		g_state.save_existed_on_disk = false;
	}

	if (!save_vf) {
		set_last_error("Failed to allocate save memory buffer");
		mCoreConfigDeinit(&core->config);
		core->deinit(core);
		return JNI_FALSE;
	}
	core->loadSave(core, save_vf);

	memset(g_state.emu_fb, 0, sizeof(g_state.emu_fb));
	pthread_mutex_lock(&g_state.frame_mutex);
	memset(g_state.display_fb, 0, sizeof(g_state.display_fb));
	g_state.frame_counter = 0;
	pthread_mutex_unlock(&g_state.frame_mutex);

	core->setVideoBuffer(core, g_state.emu_fb, GBA_SCREEN_WIDTH);

	g_state.rumble_iface.setRumble = gba_rumble_callback;
	core->setPeripheral(core, mPERIPH_RUMBLE, &g_state.rumble_iface);

	memset(&g_state.core_callbacks, 0, sizeof(g_state.core_callbacks));
	g_state.core_callbacks.context = nullptr;
	g_state.core_callbacks.coreCrashed = gba_core_crashed_callback;
	core->addCoreCallbacks(core, &g_state.core_callbacks);

	core->reset(core);
	core->setAudioBufferSize(core, 2048);

	auto* gba = static_cast<struct GBA*>(core->board);
	g_state.has_rumble.store((gba->memory.hw.devices & HW_RUMBLE) != 0, std::memory_order_release);

	pthread_mutex_lock(&g_state.core_mutex);
	g_state.core = core;
	g_state.save_vf = save_vf;
	configure_blip_rates_locked();
	pthread_mutex_unlock(&g_state.core_mutex);

	gba_audio_init(&g_state.audio, g_state.sample_rate, g_state.samples_per_buffer);

	g_state.quit.store(false, std::memory_order_release);
	g_state.paused.store(false, std::memory_order_release);
	g_state.turbo.store(false, std::memory_order_release);
	g_state.error.store(false, std::memory_order_release);
	g_state.rumble_active.store(false, std::memory_order_release);
	g_state.rumble_pulsed.store(false, std::memory_order_release);
	g_state.keys_mask.store(0, std::memory_order_release);
	g_state.fps.store(0.0f, std::memory_order_release);
	g_state.save_dirty_pending = false;
	g_state.running.store(true, std::memory_order_release);

	if (pthread_create(&g_state.emu_thread, nullptr, gba_emu_thread_main, nullptr) != 0) {
		set_last_error("Failed to start GBA emulation thread");
		shutdown_core_internal();
		return JNI_FALSE;
	}
	g_state.thread_started = true;

	GBA_LOGI("Loaded GBA ROM: %s (save=%s, rumble=%d)",
		g_state.rom_path.c_str(),
		g_state.save_path.c_str(),
		g_state.has_rumble.load() ? 1 : 0);
	return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeQuit(
		JNIEnv*,
		jobject) {
	shutdown_core_internal();
	g_state.persisted_options = {};
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSetPaused(
		JNIEnv*,
		jobject,
		jboolean paused) {
	apply_paused_state(paused != JNI_FALSE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativePress(
		JNIEnv*,
		jobject,
		jint key,
		jboolean pressed) {
	bool is_down = (pressed != JNI_FALSE);
	int gba_key = map_button_to_gba_key(key);
	if (gba_key != GBA_KEY_NONE) {
		uint32_t bit = 1u << static_cast<unsigned>(gba_key);
		if (is_down) {
			g_state.keys_mask.fetch_or(bit, std::memory_order_acq_rel);
		} else {
			g_state.keys_mask.fetch_and(~bit, std::memory_order_acq_rel);
		}
		return;
	}

	if (!is_down) {
		return;
	}

	switch (key) {
		case 8: { // Turbo toggle
			bool next = !g_state.turbo.load(std::memory_order_acquire);
			g_state.turbo.store(next, std::memory_order_release);
			gba_audio_wake(&g_state.audio);
			break;
		}
		case 9: { // Pause toggle
			bool next = !g_state.paused.load(std::memory_order_acquire);
			apply_paused_state(next);
			break;
		}
		case 11: { // Show FPS toggle
			bool next = !g_state.show_fps.load(std::memory_order_acquire);
			g_state.show_fps.store(next, std::memory_order_release);
			break;
		}
		case 12: { // Frame blending toggle
			bool next = !g_state.frame_blending.load(std::memory_order_acquire);
			g_state.frame_blending.store(next, std::memory_order_release);
			break;
		}
		case 13: { // Sync to video toggle
			bool next = !g_state.sync_to_video.load(std::memory_order_acquire);
			g_state.sync_to_video.store(next, std::memory_order_release);
			break;
		}
		case 15: { // Autosave toggle
			bool next = !g_state.autosave.load(std::memory_order_acquire);
			g_state.autosave.store(next, std::memory_order_release);
			break;
		}
		case 17: { // Interlacing toggle
			bool next = !g_state.interlacing.load(std::memory_order_acquire);
			g_state.interlacing.store(next, std::memory_order_release);
			break;
		}
		case 18: { // Cycle shader
			pthread_mutex_lock(&g_state.render_mutex);
			const char* next = gba_gl_cycle_shader(&g_state.gl);
			if (next) {
				strncpy(g_state.shader_name, next, GBA_MAX_SHADER_LEN - 1);
				g_state.shader_name[GBA_MAX_SHADER_LEN - 1] = '\0';
			}
			pthread_mutex_unlock(&g_state.render_mutex);
			break;
		}
		default:
			break;
	}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeIsPressed(
		JNIEnv*,
		jobject,
		jint key) {
	int gba_key = map_button_to_gba_key(key);
	if (gba_key == GBA_KEY_NONE) {
		return JNI_FALSE;
	}
	uint32_t bit = 1u << static_cast<unsigned>(gba_key);
	return (g_state.keys_mask.load(std::memory_order_acquire) & bit) != 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeToggleTurbo(
		JNIEnv*,
		jobject) {
	bool next = !g_state.turbo.load(std::memory_order_acquire);
	g_state.turbo.store(next, std::memory_order_release);
	gba_audio_wake(&g_state.audio);
	return next ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSetTurboSpeed(
		JNIEnv*,
		jobject,
		jfloat speed) {
	g_state.turbo_speed.store(speed >= 0.0f ? speed : 0.0f, std::memory_order_release);
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetTurboSpeed(
		JNIEnv*,
		jobject) {
	return g_state.turbo_speed.load(std::memory_order_acquire);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSaveState(
		JNIEnv*,
		jobject,
		jint slot) {
	if (slot < 0) {
		return JNI_FALSE;
	}
	pthread_mutex_lock(&g_state.core_mutex);
	if (!g_state.core) {
		pthread_mutex_unlock(&g_state.core_mutex);
		return JNI_FALSE;
	}

	std::string path = make_state_path(static_cast<int>(slot));
	std::string tmp_path = path + ".tmp";
	struct VFile* vf = VFileOpen(tmp_path.c_str(), O_CREAT | O_TRUNC | O_RDWR);
	if (!vf) {
		GBA_LOGE("Failed to open savestate for write: %s", tmp_path.c_str());
		pthread_mutex_unlock(&g_state.core_mutex);
		return JNI_FALSE;
	}

	bool ok = mCoreSaveStateNamed(g_state.core, vf, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
	vf->close(vf);

	if (ok) {
		if (rename(tmp_path.c_str(), path.c_str()) != 0) {
			GBA_LOGE("Failed to rename savestate %s -> %s", tmp_path.c_str(), path.c_str());
			unlink(tmp_path.c_str());
			ok = false;
		}
	} else {
		unlink(tmp_path.c_str());
	}

	pthread_mutex_unlock(&g_state.core_mutex);
	return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeLoadState(
		JNIEnv*,
		jobject,
		jint slot) {
	if (slot < 0) {
		return JNI_FALSE;
	}
	pthread_mutex_lock(&g_state.core_mutex);
	if (!g_state.core) {
		pthread_mutex_unlock(&g_state.core_mutex);
		return JNI_FALSE;
	}

	std::string path = make_state_path(static_cast<int>(slot));
	struct VFile* vf = VFileOpen(path.c_str(), O_RDONLY);
	if (!vf) {
		pthread_mutex_unlock(&g_state.core_mutex);
		return JNI_FALSE;
	}

	bool ok = mCoreLoadStateNamed(g_state.core, vf, SAVESTATE_SAVEDATA | SAVESTATE_RTC);
	vf->close(vf);
	if (ok) {
		configure_blip_rates_locked();
		gba_audio_clear(&g_state.audio);
		g_state.save_dirty_pending = true;
	}

	pthread_mutex_unlock(&g_state.core_mutex);
	return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeReset(
		JNIEnv*,
		jobject) {
	pthread_mutex_lock(&g_state.core_mutex);
	if (g_state.core) {
		g_state.core->reset(g_state.core);
		configure_blip_rates_locked();
		gba_audio_clear(&g_state.audio);
		g_state.rumble_active.store(false, std::memory_order_release);
		g_state.rumble_pulsed.store(false, std::memory_order_release);
	}
	pthread_mutex_unlock(&g_state.core_mutex);
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSetShader(
		JNIEnv* env,
		jobject,
		jstring shaderName) {
	std::string name = get_utf_string(env, shaderName);
	if (name.empty()) {
		return;
	}
	pthread_mutex_lock(&g_state.render_mutex);
	gba_gl_set_shader(&g_state.gl, name.c_str());
	const char* active = gba_gl_get_shader(&g_state.gl);
	if (active) {
		strncpy(g_state.shader_name, active, GBA_MAX_SHADER_LEN - 1);
		g_state.shader_name[GBA_MAX_SHADER_LEN - 1] = '\0';
	}
	pthread_mutex_unlock(&g_state.render_mutex);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetShader(
		JNIEnv* env,
		jobject) {
	pthread_mutex_lock(&g_state.render_mutex);
	std::string active = gba_gl_get_shader(&g_state.gl);
	pthread_mutex_unlock(&g_state.render_mutex);
	return env->NewStringUTF(active.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSetFrameBlending(
		JNIEnv*,
		jobject,
		jboolean enabled) {
	g_state.frame_blending.store(enabled != JNI_FALSE, std::memory_order_release);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetFrameBlending(
		JNIEnv*,
		jobject) {
	return g_state.frame_blending.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSetShowFps(
		JNIEnv*,
		jobject,
		jboolean enabled) {
	g_state.show_fps.store(enabled != JNI_FALSE, std::memory_order_release);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetShowFps(
		JNIEnv*,
		jobject) {
	return g_state.show_fps.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetFps(
		JNIEnv*,
		jobject) {
	return g_state.fps.load(std::memory_order_acquire);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeGetOptions(
		JNIEnv* env,
		jobject) {
	gba_temp_options opts{};
	opts.magic = GBA_OPTIONS_MAGIC;
	opts.initialised = true;
	opts.turbo_speed = g_state.turbo_speed.load(std::memory_order_acquire);
	opts.autosave = g_state.autosave.load(std::memory_order_acquire);
	opts.frame_blending = g_state.frame_blending.load(std::memory_order_acquire);
	opts.interlacing = g_state.interlacing.load(std::memory_order_acquire);
	opts.show_fps = g_state.show_fps.load(std::memory_order_acquire);
	opts.sync_to_video = g_state.sync_to_video.load(std::memory_order_acquire);

	pthread_mutex_lock(&g_state.render_mutex);
	const char* active_shader = gba_gl_get_shader(&g_state.gl);
	if (active_shader) {
		strncpy(opts.shader, active_shader, sizeof(opts.shader) - 1);
		opts.shader[sizeof(opts.shader) - 1] = '\0';
	}
	pthread_mutex_unlock(&g_state.render_mutex);

	g_state.persisted_options = opts;

	jbyteArray ret = env->NewByteArray(static_cast<jsize>(sizeof(opts)));
	if (ret) {
		env->SetByteArrayRegion(ret, 0, static_cast<jsize>(sizeof(opts)), reinterpret_cast<const jbyte*>(&opts));
	}
	return ret;
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeSetOptions(
		JNIEnv* env,
		jobject,
		jbyteArray opts) {
	if (!opts || env->GetArrayLength(opts) != static_cast<jsize>(sizeof(gba_temp_options))) {
		return;
	}
	gba_temp_options tmp{};
	env->GetByteArrayRegion(opts, 0, static_cast<jsize>(sizeof(tmp)), reinterpret_cast<jbyte*>(&tmp));
	if (tmp.magic == GBA_OPTIONS_MAGIC) {
		tmp.shader[sizeof(tmp.shader) - 1] = '\0';
		g_state.persisted_options = tmp;
	}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeCheckVibration(
		JNIEnv*,
		jobject) {
	bool active = g_state.rumble_active.load(std::memory_order_acquire);
	bool pulsed = g_state.rumble_pulsed.exchange(false, std::memory_order_acq_rel);
	return (active || pulsed) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeCheckTurbo(
		JNIEnv*,
		jobject) {
	return g_state.turbo.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeCheckError(
		JNIEnv*,
		jobject) {
	return g_state.error.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeHasRumble(
		JNIEnv*,
		jobject) {
	return g_state.has_rumble.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeInitWindow(
		JNIEnv*,
		jobject) {
	pthread_mutex_lock(&g_state.render_mutex);
	const char* initial_shader = g_state.shader_name;
	if (g_state.persisted_options.initialised &&
		g_state.persisted_options.magic == GBA_OPTIONS_MAGIC &&
		g_state.persisted_options.shader[0] != '\0') {
		initial_shader = g_state.persisted_options.shader;
	}
	gba_gl_init(&g_state.gl, initial_shader);
	pthread_mutex_unlock(&g_state.render_mutex);
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeUpdateWindow(
		JNIEnv*,
		jobject) {
	if (pthread_mutex_trylock(&g_state.render_mutex) != 0) {
		return;
	}
	if (g_state.running.load(std::memory_order_acquire)) {
		if (!g_state.gl.initialised) {
			gba_gl_init(&g_state.gl, g_state.shader_name);
		}
		if (g_state.gl.initialised) {
			pthread_mutex_lock(&g_state.frame_mutex);
			memcpy(g_state.render_fb, g_state.display_fb, sizeof(g_state.render_fb));
			uint32_t fc = g_state.frame_counter;
			pthread_mutex_unlock(&g_state.frame_mutex);

			gba_gl_render(
				&g_state.gl,
				g_state.render_fb,
				fc,
				g_state.frame_blending.load(std::memory_order_acquire),
				g_state.interlacing.load(std::memory_order_acquire));
		}
	}
	pthread_mutex_unlock(&g_state.render_mutex);
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeResizeWindow(
		JNIEnv*,
		jobject,
		jint width,
		jint height) {
	pthread_mutex_lock(&g_state.render_mutex);
	gba_gl_resize(&g_state.gl, static_cast<int>(width), static_cast<int>(height));
	pthread_mutex_unlock(&g_state.render_mutex);
}

extern "C" JNIEXPORT void JNICALL
Java_com_philj56_gbcc_emu_MgbaCore_nativeDestroyWindow(
		JNIEnv*,
		jobject) {
	pthread_mutex_lock(&g_state.render_mutex);
	gba_gl_destroy_context_lost(&g_state.gl);
	pthread_mutex_unlock(&g_state.render_mutex);
}

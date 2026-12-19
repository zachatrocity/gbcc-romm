#include "gba_internal.h"

#include <algorithm>
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <ctime>

static bool s_cond_uses_monotonic = false;

static void sl_buffer_callback(SLAndroidSimpleBufferQueueItf bq, void* context) {
	auto* a = static_cast<gba_audio_state*>(context);
	if (!a || a->shutting_down.load(std::memory_order_acquire)) {
		return;
	}

	int16_t* dst = a->playback_buffers[a->next_playback_buffer];
	a->next_playback_buffer = (a->next_playback_buffer + 1) % GBA_SL_NUM_BUFFERS;

	size_t copied = 0;
	pthread_mutex_lock(&a->ring_mutex);
	if (!a->shutting_down.load(std::memory_order_relaxed) && a->ring_buffer && a->ring_used_frames > 0) {
		copied = std::min(a->ring_used_frames, a->buffer_frames);
		size_t first = std::min(copied, a->ring_capacity_frames - a->ring_read_pos);
		memcpy(dst, a->ring_buffer + a->ring_read_pos * 2, first * 2 * sizeof(int16_t));
		size_t second = copied - first;
		if (second > 0) {
			memcpy(dst + first * 2, a->ring_buffer, second * 2 * sizeof(int16_t));
		}
		a->ring_read_pos = (a->ring_read_pos + copied) % a->ring_capacity_frames;
		a->ring_used_frames -= copied;
		pthread_cond_signal(&a->space_cond);
	}
	pthread_mutex_unlock(&a->ring_mutex);

	if (copied < a->buffer_frames) {
		memset(dst + copied * 2, 0, (a->buffer_frames - copied) * 2 * sizeof(int16_t));
	}

	if (!a->shutting_down.load(std::memory_order_acquire)) {
		(*bq)->Enqueue(bq, dst, static_cast<SLuint32>(a->buffer_bytes));
	}
}

bool gba_audio_init(gba_audio_state* a, int sample_rate, int samples_per_buffer) {
	if (!a) {
		return false;
	}
	if (a->initialised.load(std::memory_order_acquire)) {
		gba_audio_destroy(a);
	}

	a->shutting_down.store(false, std::memory_order_release);
	a->sample_rate = (sample_rate > 0) ? sample_rate : 48000;
	a->buffer_frames = static_cast<size_t>(std::max(samples_per_buffer, 256));
	a->buffer_bytes = a->buffer_frames * 2 * sizeof(int16_t);
	a->next_playback_buffer = 0;

	// Pacing watermark keeps max buffered latency around ~66ms (sample_rate / 15) or 4 SL buffers
	a->pace_watermark_frames = std::max<size_t>(
		a->buffer_frames * 4,
		static_cast<size_t>(a->sample_rate) / 15);
	// Ring capacity: >= 6144 stereo frames, >= 8 SL buffers, with headroom above pace watermark
	a->ring_capacity_frames = std::max<size_t>(
		std::max<size_t>(6144, a->buffer_frames * 8),
		a->pace_watermark_frames + a->buffer_frames * 2);

	if (!a->sync_init) {
		pthread_mutex_init(&a->ring_mutex, nullptr);
		pthread_condattr_t cond_attr;
		pthread_condattr_init(&cond_attr);
		if (pthread_condattr_setclock(&cond_attr, CLOCK_MONOTONIC) == 0) {
			s_cond_uses_monotonic = true;
			pthread_cond_init(&a->space_cond, &cond_attr);
		} else {
			s_cond_uses_monotonic = false;
			pthread_cond_init(&a->space_cond, nullptr);
		}
		pthread_condattr_destroy(&cond_attr);
		a->sync_init = true;
	}

	a->ring_buffer = static_cast<int16_t*>(calloc(a->ring_capacity_frames * 2, sizeof(int16_t)));
	a->ring_read_pos = 0;
	a->ring_write_pos = 0;
	a->ring_used_frames = 0;
	if (!a->ring_buffer) {
		GBA_LOGE("Failed to allocate GBA audio ring buffer");
		gba_audio_destroy(a);
		return false;
	}

	for (size_t i = 0; i < GBA_SL_NUM_BUFFERS; ++i) {
		a->playback_buffers[i] = static_cast<int16_t*>(calloc(a->buffer_frames * 2, sizeof(int16_t)));
		if (!a->playback_buffers[i]) {
			GBA_LOGE("Failed to allocate OpenSL playback buffer %zu", i);
			gba_audio_destroy(a);
			return false;
		}
	}

	SLresult res = slCreateEngine(&a->engine_object, 0, nullptr, 0, nullptr, nullptr);
	if (res != SL_RESULT_SUCCESS) {
		GBA_LOGE("slCreateEngine failed: %u", static_cast<unsigned>(res));
		gba_audio_destroy(a);
		return false;
	}

	res = (*a->engine_object)->Realize(a->engine_object, SL_BOOLEAN_FALSE);
	if (res != SL_RESULT_SUCCESS) {
		GBA_LOGE("OpenSL engine Realize failed: %u", static_cast<unsigned>(res));
		gba_audio_destroy(a);
		return false;
	}

	res = (*a->engine_object)->GetInterface(a->engine_object, SL_IID_ENGINE, &a->engine);
	if (res != SL_RESULT_SUCCESS) {
		GBA_LOGE("OpenSL GetInterface(SL_IID_ENGINE) failed: %u", static_cast<unsigned>(res));
		gba_audio_destroy(a);
		return false;
	}

	res = (*a->engine)->CreateOutputMix(a->engine, &a->output_mix, 0, nullptr, nullptr);
	if (res != SL_RESULT_SUCCESS) {
		GBA_LOGE("CreateOutputMix failed: %u", static_cast<unsigned>(res));
		gba_audio_destroy(a);
		return false;
	}

	res = (*a->output_mix)->Realize(a->output_mix, SL_BOOLEAN_FALSE);
	if (res != SL_RESULT_SUCCESS) {
		GBA_LOGE("OutputMix Realize failed: %u", static_cast<unsigned>(res));
		gba_audio_destroy(a);
		return false;
	}

	SLDataLocator_AndroidSimpleBufferQueue bq_locator = {
		SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE,
		static_cast<SLuint32>(GBA_SL_NUM_BUFFERS)
	};

	SLDataFormat_PCM format = {
		SL_DATAFORMAT_PCM,
		2,
		static_cast<SLuint32>(a->sample_rate) * 1000u,
		SL_PCMSAMPLEFORMAT_FIXED_16,
		SL_PCMSAMPLEFORMAT_FIXED_16,
		SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT,
		SL_BYTEORDER_LITTLEENDIAN
	};

	SLDataSource source = {&bq_locator, &format};
	SLDataLocator_OutputMix outmix_locator = {SL_DATALOCATOR_OUTPUTMIX, a->output_mix};
	SLDataSink sink = {&outmix_locator, nullptr};

	const SLInterfaceID ids[1] = {SL_IID_ANDROIDSIMPLEBUFFERQUEUE};
	const SLboolean req[1] = {SL_BOOLEAN_TRUE};

	res = (*a->engine)->CreateAudioPlayer(a->engine, &a->player_object, &source, &sink, 1, ids, req);
	if (res != SL_RESULT_SUCCESS) {
		GBA_LOGE("CreateAudioPlayer failed: %u", static_cast<unsigned>(res));
		gba_audio_destroy(a);
		return false;
	}

	res = (*a->player_object)->Realize(a->player_object, SL_BOOLEAN_FALSE);
	if (res != SL_RESULT_SUCCESS) {
		GBA_LOGE("AudioPlayer Realize failed: %u", static_cast<unsigned>(res));
		gba_audio_destroy(a);
		return false;
	}

	res = (*a->player_object)->GetInterface(a->player_object, SL_IID_PLAY, &a->player);
	if (res != SL_RESULT_SUCCESS) {
		GBA_LOGE("GetInterface(SL_IID_PLAY) failed: %u", static_cast<unsigned>(res));
		gba_audio_destroy(a);
		return false;
	}

	res = (*a->player_object)->GetInterface(a->player_object, SL_IID_ANDROIDSIMPLEBUFFERQUEUE, &a->buffer_queue);
	if (res != SL_RESULT_SUCCESS) {
		GBA_LOGE("GetInterface(SL_IID_ANDROIDSIMPLEBUFFERQUEUE) failed: %u", static_cast<unsigned>(res));
		gba_audio_destroy(a);
		return false;
	}

	res = (*a->buffer_queue)->RegisterCallback(a->buffer_queue, sl_buffer_callback, a);
	if (res != SL_RESULT_SUCCESS) {
		GBA_LOGE("RegisterCallback failed: %u", static_cast<unsigned>(res));
		gba_audio_destroy(a);
		return false;
	}

	// Prime the OpenSL buffer queue with silence buffers
	for (size_t i = 0; i < GBA_SL_NUM_BUFFERS; ++i) {
		res = (*a->buffer_queue)->Enqueue(a->buffer_queue, a->playback_buffers[i], static_cast<SLuint32>(a->buffer_bytes));
		if (res != SL_RESULT_SUCCESS) {
			GBA_LOGE("Initial Enqueue(%zu) failed: %u", i, static_cast<unsigned>(res));
			gba_audio_destroy(a);
			return false;
		}
	}

	res = (*a->player)->SetPlayState(a->player, SL_PLAYSTATE_PLAYING);
	if (res != SL_RESULT_SUCCESS) {
		GBA_LOGE("SetPlayState(PLAYING) failed: %u", static_cast<unsigned>(res));
		gba_audio_destroy(a);
		return false;
	}

	a->initialised.store(true, std::memory_order_release);
	GBA_LOGI("OpenSL ES audio initialized: %d Hz, %zu frames/buffer, ring=%zu frames",
		a->sample_rate, a->buffer_frames, a->ring_capacity_frames);
	return true;
}

void gba_audio_destroy(gba_audio_state* a) {
	if (!a) {
		return;
	}

	a->shutting_down.store(true, std::memory_order_release);
	a->initialised.store(false, std::memory_order_release);

	if (a->sync_init) {
		pthread_mutex_lock(&a->ring_mutex);
		pthread_cond_broadcast(&a->space_cond);
		pthread_mutex_unlock(&a->ring_mutex);
	}

	if (a->player) {
		(*a->player)->SetPlayState(a->player, SL_PLAYSTATE_STOPPED);
	}
	if (a->buffer_queue) {
		(*a->buffer_queue)->Clear(a->buffer_queue);
	}
	if (a->player_object) {
		(*a->player_object)->Destroy(a->player_object);
		a->player_object = nullptr;
	}
	a->player = nullptr;
	a->buffer_queue = nullptr;

	if (a->output_mix) {
		(*a->output_mix)->Destroy(a->output_mix);
		a->output_mix = nullptr;
	}
	if (a->engine_object) {
		(*a->engine_object)->Destroy(a->engine_object);
		a->engine_object = nullptr;
	}
	a->engine = nullptr;

	for (size_t i = 0; i < GBA_SL_NUM_BUFFERS; ++i) {
		free(a->playback_buffers[i]);
		a->playback_buffers[i] = nullptr;
	}

	if (a->sync_init) {
		pthread_mutex_lock(&a->ring_mutex);
		free(a->ring_buffer);
		a->ring_buffer = nullptr;
		a->ring_capacity_frames = 0;
		a->ring_read_pos = 0;
		a->ring_write_pos = 0;
		a->ring_used_frames = 0;
		a->pace_watermark_frames = 0;
		pthread_mutex_unlock(&a->ring_mutex);

		pthread_cond_destroy(&a->space_cond);
		pthread_mutex_destroy(&a->ring_mutex);
		a->sync_init = false;
		s_cond_uses_monotonic = false;
	} else {
		free(a->ring_buffer);
		a->ring_buffer = nullptr;
		a->ring_capacity_frames = 0;
		a->ring_read_pos = 0;
		a->ring_write_pos = 0;
		a->ring_used_frames = 0;
		a->pace_watermark_frames = 0;
	}
	a->next_playback_buffer = 0;
	a->buffer_frames = 0;
	a->buffer_bytes = 0;
	a->sample_rate = 0;
}

void gba_audio_set_paused(gba_audio_state* a, bool paused) {
	if (!a || !a->initialised.load(std::memory_order_acquire) || !a->player) {
		return;
	}
	(*a->player)->SetPlayState(a->player, paused ? SL_PLAYSTATE_PAUSED : SL_PLAYSTATE_PLAYING);
	gba_audio_wake(a);
}

void gba_audio_clear(gba_audio_state* a) {
	if (!a || !a->initialised.load(std::memory_order_acquire)) {
		return;
	}
	pthread_mutex_lock(&a->ring_mutex);
	a->ring_read_pos = 0;
	a->ring_write_pos = 0;
	a->ring_used_frames = 0;
	pthread_cond_broadcast(&a->space_cond);
	pthread_mutex_unlock(&a->ring_mutex);
}

void gba_audio_wake(gba_audio_state* a) {
	if (!a || !a->initialised.load(std::memory_order_acquire)) {
		return;
	}
	pthread_mutex_lock(&a->ring_mutex);
	pthread_cond_broadcast(&a->space_cond);
	pthread_mutex_unlock(&a->ring_mutex);
}

bool gba_audio_push(
	gba_audio_state* a,
	const int16_t* stereo_frames,
	size_t frame_count,
	bool block_for_space,
	const std::atomic<bool>& stop_flag,
	const std::atomic<bool>& paused_flag) {
	if (!a || !a->initialised.load(std::memory_order_acquire) || !stereo_frames || frame_count == 0) {
		return false;
	}

	bool timed_out = false;
	pthread_mutex_lock(&a->ring_mutex);
	if (!a->ring_buffer || a->ring_capacity_frames == 0 || a->shutting_down.load(std::memory_order_acquire)) {
		pthread_mutex_unlock(&a->ring_mutex);
		return false;
	}

	if (block_for_space) {
		const clockid_t clk = s_cond_uses_monotonic ? CLOCK_MONOTONIC : CLOCK_REALTIME;
		// Allow up to ~120ms (or 3 SL buffer periods) in 20ms slices so large device buffers pace
		// smoothly while stalled audio devices still fall back cleanly without hanging.
		const int64_t buffer_ms = (a->sample_rate > 0)
			? static_cast<int64_t>((a->buffer_frames * 1000ULL) / static_cast<size_t>(a->sample_rate))
			: 20;
		const int64_t max_wait_ms = std::max<int64_t>(120, buffer_ms * 3);
		int64_t waited_ms = 0;

		while (a->ring_used_frames >= a->pace_watermark_frames &&
			!stop_flag.load(std::memory_order_acquire) &&
			!paused_flag.load(std::memory_order_acquire) &&
			!a->shutting_down.load(std::memory_order_acquire)) {
			struct timespec slice_deadline;
			clock_gettime(clk, &slice_deadline);
			slice_deadline.tv_nsec += 20000000L; // 20ms slice
			if (slice_deadline.tv_nsec >= 1000000000L) {
				slice_deadline.tv_sec += 1;
				slice_deadline.tv_nsec -= 1000000000L;
			}

			int rc = pthread_cond_timedwait(&a->space_cond, &a->ring_mutex, &slice_deadline);
			if (rc == ETIMEDOUT) {
				waited_ms += 20;
				if (waited_ms >= max_wait_ms) {
					timed_out = (a->ring_used_frames >= a->pace_watermark_frames);
					break;
				}
			}
		}
	}

	if (stop_flag.load(std::memory_order_acquire) ||
		paused_flag.load(std::memory_order_acquire) ||
		a->shutting_down.load(std::memory_order_acquire)) {
		pthread_mutex_unlock(&a->ring_mutex);
		return true;
	}

	// Clamp incoming batch if somehow larger than entire ring
	if (frame_count > a->ring_capacity_frames) {
		stereo_frames += (frame_count - a->ring_capacity_frames) * 2;
		frame_count = a->ring_capacity_frames;
	}

	size_t free_frames = a->ring_capacity_frames - a->ring_used_frames;
	if (frame_count > free_frames) {
		size_t drop = frame_count - free_frames;
		a->ring_read_pos = (a->ring_read_pos + drop) % a->ring_capacity_frames;
		a->ring_used_frames -= drop;
	}

	size_t first = std::min(frame_count, a->ring_capacity_frames - a->ring_write_pos);
	memcpy(a->ring_buffer + a->ring_write_pos * 2, stereo_frames, first * 2 * sizeof(int16_t));
	size_t second = frame_count - first;
	if (second > 0) {
		memcpy(a->ring_buffer, stereo_frames + first * 2, second * 2 * sizeof(int16_t));
	}
	a->ring_write_pos = (a->ring_write_pos + frame_count) % a->ring_capacity_frames;
	a->ring_used_frames += frame_count;

	pthread_mutex_unlock(&a->ring_mutex);
	return !timed_out;
}

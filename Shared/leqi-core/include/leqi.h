#pragma once
#include <stddef.h>
#include <stdint.h>
#include <stdbool.h>
#ifdef __cplusplus
extern "C" {
#endif

enum { LQ_AUTH = 0, LQ_WAIT_BT, LQ_OPEN, LQ_PENDING, LQ_READY };
enum { LQ_UNKNOWN = 0, LQ_PAUSED, LQ_NO_PLAYBACK, LQ_UNCONFIRMED, LQ_BUSY, LQ_OPENED };
int32_t lq_link_action(bool authorized, bool bluetooth, bool started, bool ready);
bool lq_update_due(int64_t age_ms, bool checking, int64_t now_ms, int64_t retry_ms);
bool lq_event_visible(int64_t start, int64_t end, int64_t now, int64_t until);
bool lq_block(int64_t total, int64_t offset, int64_t length);
bool lq_home_available(const uint8_t *input, size_t len);
int64_t lq_photo_id(const uint8_t *input, size_t len);
int32_t lq_audio_status(const uint8_t *input, size_t len);

int64_t lq_fragment(int64_t total, int32_t parts, int32_t index);
int32_t lq_snapshot(int64_t received, int64_t offset, int64_t total, int64_t expected);
bool lq_viewfinder(int64_t length, int32_t minimum);
int64_t lq_resume(int64_t size, int64_t partial);
int32_t lq_media_progress(int64_t size, int64_t done);
bool lq_hrv(int64_t now, int64_t measured, int32_t hundredths);
int32_t lq_retry_seconds(int32_t failures);
int32_t lq_frames(int64_t interval, int64_t duration);
int64_t lq_next_slot(int64_t slot, int64_t elapsed, int64_t interval);
double lq_feedback(double previous, float rms, float peak, double duration, bool speaker);
bool lq_intercom(int64_t length, int32_t limit);
double lq_slow_ratio(double fps);
int32_t lq_pano_samples(double seconds, int32_t limit);
bool lq_stack_count(int64_t count);
bool lq_pan_shift(double dx, double dy, int32_t w, int32_t h);

typedef struct { float rms, peak; } LqLevels;
typedef struct { uint8_t *data; size_t capacity, row, pixel; } LqPlane;
// All buffers are borrowed for one call. Counts are elements, except byte lengths for PCM.
LqLevels lq_levels_f32(const float *input, size_t count);
LqLevels lq_levels_i16(const int16_t *input, size_t count);
bool lq_decode(const uint8_t *input, size_t len, float *output);
bool lq_wave(uint8_t *header44, int64_t len, uint32_t rate);
int32_t lq_peak(const uint8_t *pcm, size_t len);
float lq_normalize(uint8_t *pcm, size_t len);
int32_t lq_monitor(int16_t *samples, size_t count, int16_t *delay, size_t size,
                   size_t pos, float gain, bool reverb);
bool lq_feather(float *output, size_t len, size_t w, size_t h);
bool lq_yuv(const uint32_t *colors, size_t len, size_t w, size_t h, const LqPlane *planes);
double lq_correlation(const uint8_t *a, const uint8_t *b, size_t len, size_t w, size_t h,
                      float focal, float angle, float shift, size_t step);
#ifdef __cplusplus
}
#endif

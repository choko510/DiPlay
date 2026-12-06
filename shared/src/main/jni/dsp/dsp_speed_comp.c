#include "dsp_speed_comp.h"

#include <math.h>
#include <stddef.h>
#include <string.h>

// The control side already smooths the target. This short native ramp only removes the
// step at block boundaries and matches the 250 ms production ramp used before.
#define DSP_SPEED_COMP_RAMP_MS 250.0
#define DSP_SPEED_COMP_RAMP_MIN_FRAMES 1
#define DSP_SPEED_COMP_MIN_LINEAR_GAIN 0.5
#define DSP_SPEED_COMP_MAX_LINEAR_GAIN 1.0
#define DSP_SPEED_COMP_TARGET_EPSILON 1.0e-9

int dsp_speed_comp_config_is_valid(const dsp_speed_comp_config *config) {
    return config != NULL && isfinite(config->linear_gain) &&
        config->linear_gain >= DSP_SPEED_COMP_MIN_LINEAR_GAIN &&
        config->linear_gain <= DSP_SPEED_COMP_MAX_LINEAR_GAIN;
}

static int ramp_frames_for_rate(int sample_rate) {
    const int frames = (int)llround((double)sample_rate * DSP_SPEED_COMP_RAMP_MS / 1000.0);
    return frames < DSP_SPEED_COMP_RAMP_MIN_FRAMES ? DSP_SPEED_COMP_RAMP_MIN_FRAMES : frames;
}

static void snap_to_target(dsp_speed_comp *comp) {
    comp->current_gain = comp->target_gain;
    comp->ramp_frames_remaining = 0;
    comp->gain_step = 0.0f;
}

int dsp_speed_comp_prepare(
    dsp_speed_comp *comp,
    int sample_rate,
    int channels,
    const dsp_speed_comp_config *config) {
    if (comp == NULL || sample_rate < 8000 || sample_rate > 192000 ||
        channels < 1 || channels > 2 || !dsp_speed_comp_config_is_valid(config)) {
        return 0;
    }
    memset(comp, 0, sizeof(*comp));
    comp->sample_rate = sample_rate;
    comp->channels = channels;
    comp->current_gain = (float)config->linear_gain;
    comp->target_gain = (float)config->linear_gain;
    return 1;
}

int dsp_speed_comp_set_config(dsp_speed_comp *comp, const dsp_speed_comp_config *config) {
    if (comp == NULL || comp->sample_rate < 8000 || !dsp_speed_comp_config_is_valid(config)) return 0;
    // Graph creation only: no audio is running, so apply the current target directly.
    comp->target_gain = (float)config->linear_gain;
    snap_to_target(comp);
    return 1;
}

int dsp_speed_comp_apply_hot(dsp_speed_comp *comp, const dsp_speed_comp_config *config) {
    if (comp == NULL || comp->sample_rate < 8000 || !dsp_speed_comp_config_is_valid(config)) return 0;
    const float next = (float)config->linear_gain;
    if (fabsf(next - comp->target_gain) < (float)DSP_SPEED_COMP_TARGET_EPSILON) {
        // Repeated identical updates must not restart the ramp.
        return 1;
    }
    comp->target_gain = next;
    if (comp->current_gain == next) {
        snap_to_target(comp);
        return 1;
    }
    comp->ramp_frames_remaining = ramp_frames_for_rate(comp->sample_rate);
    comp->gain_step = (comp->target_gain - comp->current_gain) / (float)comp->ramp_frames_remaining;
    return 1;
}

void dsp_speed_comp_process_frame(dsp_speed_comp *comp, float *left, float *right, int channels) {
    if (comp == NULL || left == NULL || channels < 1 || channels > 2) return;

    if (comp->ramp_frames_remaining > 0) {
        comp->current_gain += comp->gain_step;
        const int reached = comp->gain_step > 0.0f
            ? comp->current_gain >= comp->target_gain
            : comp->current_gain <= comp->target_gain;
        if (reached) {
            snap_to_target(comp);
        } else if (--comp->ramp_frames_remaining == 0) {
            snap_to_target(comp);
        }
    }

    const float gain = comp->current_gain;
    if (gain >= (float)DSP_SPEED_COMP_MAX_LINEAR_GAIN) return;
    *left *= gain;
    if (channels == 2 && right != NULL) *right *= gain;
}

void dsp_speed_comp_reset(dsp_speed_comp *comp) {
    if (comp == NULL) return;
    // The gain is stateless across a seek; keep the active target and present level.
}

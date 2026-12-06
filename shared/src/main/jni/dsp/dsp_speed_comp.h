#ifndef XCERTPLAY_DSP_SPEED_COMP_H
#define XCERTPLAY_DSP_SPEED_COMP_H

/*
 * Speed adaptive audio: a scalar attenuation-released gain driven by the head unit's GPS
 * speed. The gain never exceeds 1.0, so the stage cannot boost, change the timbre, or drive
 * the limiter harder. It runs after the limiter and is independent from the user EQ, Macro
 * Tone, Smart Loudness and Dynamic Bass. A neutral gain is a bit-exact bypass.
 */

typedef struct {
    double linear_gain;
} dsp_speed_comp_config;

typedef struct {
    int sample_rate;
    int channels;
    float current_gain;
    float target_gain;
    float gain_step;
    int ramp_frames_remaining;
} dsp_speed_comp;

int dsp_speed_comp_config_is_valid(const dsp_speed_comp_config *config);

int dsp_speed_comp_prepare(
    dsp_speed_comp *comp,
    int sample_rate,
    int channels,
    const dsp_speed_comp_config *config);

int dsp_speed_comp_set_config(dsp_speed_comp *comp, const dsp_speed_comp_config *config);

int dsp_speed_comp_apply_hot(dsp_speed_comp *comp, const dsp_speed_comp_config *config);

void dsp_speed_comp_process_frame(dsp_speed_comp *comp, float *left, float *right, int channels);

void dsp_speed_comp_reset(dsp_speed_comp *comp);

#endif

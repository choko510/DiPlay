#include "dsp_dynamic_eq.h"

#include <math.h>
#include <stddef.h>

static int band_config_is_valid(const dsp_dynamic_eq_band_config *config) {
    return config != NULL && (config->enabled == 0 || config->enabled == 1) &&
        (config->mode == DSP_DYNAMIC_EQ_CUT || config->mode == DSP_DYNAMIC_EQ_BOOST) &&
        isfinite(config->frequency_hz) && config->frequency_hz >= 20.0 && config->frequency_hz <= 20000.0 &&
        isfinite(config->q) && config->q >= 0.1 && config->q <= 20.0 &&
        isfinite(config->threshold_db) && config->threshold_db >= -60.0 && config->threshold_db <= 0.0 &&
        isfinite(config->ratio) && config->ratio >= 1.0 && config->ratio <= 20.0 &&
        isfinite(config->attack_ms) && config->attack_ms >= 0.1 && config->attack_ms <= 2000.0 &&
        isfinite(config->release_ms) && config->release_ms >= 0.1 && config->release_ms <= 2000.0 &&
        isfinite(config->max_boost_db) && config->max_boost_db >= 0.0 &&
        config->max_boost_db <= DSP_DYNAMIC_EQ_MAX_GAIN_DB &&
        isfinite(config->max_cut_db) && config->max_cut_db >= 0.0 &&
        config->max_cut_db <= DSP_DYNAMIC_EQ_MAX_GAIN_DB;
}

static float time_coefficient(int sample_rate, double time_ms) {
    return (float)exp(-1.0 / ((double)sample_rate * time_ms * 0.001));
}

static int sample_rate_is_valid(int sample_rate) {
    return sample_rate >= 8000 && sample_rate <= 192000;
}

static int design_detector(
    int sample_rate,
    const dsp_dynamic_eq_band_config *config,
    double coefficients[DSP_BIQUAD_COEFFICIENT_COUNT]) {
    if (config->frequency_hz >= (double)sample_rate * 0.45) return 0;
    const double omega = 2.0 * 3.14159265358979323846 * config->frequency_hz / (double)sample_rate;
    const double cosine = cos(omega);
    const double alpha = sin(omega) / (2.0 * config->q);
    const double a0 = 1.0 + alpha;
    if (!isfinite(cosine) || !isfinite(alpha) || !isfinite(a0) || a0 <= 0.0) return 0;
    coefficients[0] = alpha / a0;
    coefficients[1] = 0.0;
    coefficients[2] = -alpha / a0;
    coefficients[3] = -2.0 * cosine / a0;
    coefficients[4] = (1.0 - alpha) / a0;
    return 1;
}

static int design_dynamic_peak(
    int sample_rate,
    const dsp_dynamic_eq_band_config *config,
    double gain_db,
    double coefficients[DSP_BIQUAD_COEFFICIENT_COUNT]) {
    if (config->frequency_hz >= (double)sample_rate * 0.45) return 0;
    const double amplitude = pow(10.0, gain_db / 40.0);
    const double omega = 2.0 * 3.14159265358979323846 * config->frequency_hz / (double)sample_rate;
    const double cosine = cos(omega);
    const double alpha = sin(omega) / (2.0 * config->q);
    const double a0 = 1.0 + alpha / amplitude;
    if (!isfinite(amplitude) || !isfinite(cosine) || !isfinite(alpha) || !isfinite(a0) || a0 <= 0.0) {
        return 0;
    }
    coefficients[0] = (1.0 + alpha * amplitude) / a0;
    coefficients[1] = -2.0 * cosine / a0;
    coefficients[2] = (1.0 - alpha * amplitude) / a0;
    coefficients[3] = -2.0 * cosine / a0;
    coefficients[4] = (1.0 - alpha / amplitude) / a0;
    return 1;
}

int dsp_dynamic_eq_prepare(dsp_dynamic_eq *dynamic_eq, int sample_rate, const dsp_dynamic_eq_config *config) {
    if (dynamic_eq == NULL || config == NULL || !sample_rate_is_valid(sample_rate) ||
        (config->enabled != 0 && config->enabled != 1)) {
        return 0;
    }
    dynamic_eq->config = *config;
    dynamic_eq->sample_rate = sample_rate;
    for (size_t index = 0; index < DSP_DYNAMIC_EQ_MAX_BANDS; index++) {
        dsp_dynamic_eq_band *band = &dynamic_eq->bands[index];
        band->config = config->bands[index];
        if (!band_config_is_valid(&band->config)) return 0;
        band->envelope = 0.0f;
        band->attack_coefficient = time_coefficient(sample_rate, band->config.attack_ms);
        band->release_coefficient = time_coefficient(sample_rate, band->config.release_ms);
        band->current_mix = 0.0f;
        band->target_mix = 0.0f;
        band->mix_step = 0.0f;
        band->frames_until_control = 0;
        band->prepared_peak_gain_db = band->config.mode == DSP_DYNAMIC_EQ_CUT
            ? band->config.max_cut_db
            : band->config.max_boost_db;
        if (!config->enabled || !band->config.enabled) continue;

        double detector_coefficients[DSP_BIQUAD_COEFFICIENT_COUNT];
        double filter_coefficients[DSP_BIQUAD_COEFFICIENT_COUNT];
        const double static_gain_db = band->config.mode == DSP_DYNAMIC_EQ_CUT
            ? -band->prepared_peak_gain_db
            : band->prepared_peak_gain_db;
        if (!design_detector(sample_rate, &band->config, detector_coefficients) ||
            !design_dynamic_peak(sample_rate, &band->config, static_gain_db, filter_coefficients) ||
            !dsp_biquad_prepare(&band->detector, detector_coefficients) ||
            !dsp_biquad_prepare(&band->filter, filter_coefficients)) {
            return 0;
        }
    }
    return 1;
}

int dsp_dynamic_eq_prepare_hot_update(
    int sample_rate,
    const dsp_dynamic_eq_config *config,
    dsp_dynamic_eq_hot_update *update) {
    if (!sample_rate_is_valid(sample_rate) || config == NULL || update == NULL ||
        (config->enabled != 0 && config->enabled != 1)) {
        return 0;
    }

    dsp_dynamic_eq_hot_update prepared = {0};
    prepared.sample_rate = sample_rate;
    prepared.config = *config;
    for (size_t index = 0; index < DSP_DYNAMIC_EQ_MAX_BANDS; index++) {
        const dsp_dynamic_eq_band_config *band = &config->bands[index];
        if (!band_config_is_valid(band)) return 0;
        const float attack = time_coefficient(sample_rate, band->attack_ms);
        const float release = time_coefficient(sample_rate, band->release_ms);
        if (!isfinite(attack) || attack < 0.0f || attack >= 1.0f ||
            !isfinite(release) || release < 0.0f || release >= 1.0f) {
            return 0;
        }
        prepared.attack_coefficients[index] = attack;
        prepared.release_coefficients[index] = release;
    }
    *update = prepared;
    return 1;
}

int dsp_dynamic_eq_prepare_hot_update_with_coefficients(
    int sample_rate,
    const dsp_dynamic_eq_config *config,
    const float *attack_coefficients,
    const float *release_coefficients,
    dsp_dynamic_eq_hot_update *update) {
    if (!sample_rate_is_valid(sample_rate) || config == NULL || attack_coefficients == NULL ||
        release_coefficients == NULL || update == NULL || (config->enabled != 0 && config->enabled != 1)) return 0;
    dsp_dynamic_eq_hot_update prepared = { .sample_rate = sample_rate, .config = *config };
    for (size_t index = 0; index < DSP_DYNAMIC_EQ_MAX_BANDS; index++) {
        if (!band_config_is_valid(&config->bands[index]) || !isfinite(attack_coefficients[index]) ||
            attack_coefficients[index] < 0.0f || attack_coefficients[index] >= 1.0f ||
            !isfinite(release_coefficients[index]) || release_coefficients[index] < 0.0f ||
            release_coefficients[index] >= 1.0f) return 0;
        prepared.attack_coefficients[index] = attack_coefficients[index];
        prepared.release_coefficients[index] = release_coefficients[index];
    }
    *update = prepared;
    return 1;
}

dsp_dynamic_eq_hot_update_result dsp_dynamic_eq_can_apply_hot_update(
    const dsp_dynamic_eq *dynamic_eq,
    const dsp_dynamic_eq_hot_update *update) {
    if (dynamic_eq == NULL || update == NULL || !sample_rate_is_valid(dynamic_eq->sample_rate) ||
        update->sample_rate != dynamic_eq->sample_rate ||
        (update->config.enabled != 0 && update->config.enabled != 1) ||
        update->config.enabled != dynamic_eq->config.enabled) {
        return DSP_DYNAMIC_EQ_HOT_UPDATE_REJECTED;
    }

    int exceeds_prepared_peak = 0;
    for (size_t index = 0; index < DSP_DYNAMIC_EQ_MAX_BANDS; index++) {
        const dsp_dynamic_eq_band_config *target = &update->config.bands[index];
        const dsp_dynamic_eq_band_config *current = &dynamic_eq->bands[index].config;
        const float attack = update->attack_coefficients[index];
        const float release = update->release_coefficients[index];
        if (!band_config_is_valid(target) || target->enabled != current->enabled ||
            target->mode != current->mode || target->frequency_hz != current->frequency_hz ||
            target->q != current->q || !isfinite(attack) || attack < 0.0f || attack >= 1.0f ||
            !isfinite(release) || release < 0.0f || release >= 1.0f) {
            return DSP_DYNAMIC_EQ_HOT_UPDATE_REJECTED;
        }
        const double target_peak_gain_db = target->mode == DSP_DYNAMIC_EQ_CUT
            ? target->max_cut_db
            : target->max_boost_db;
        if (dynamic_eq->config.enabled && current->enabled &&
            target_peak_gain_db > dynamic_eq->bands[index].prepared_peak_gain_db) {
            exceeds_prepared_peak = 1;
        }
    }
    if (exceeds_prepared_peak) return DSP_DYNAMIC_EQ_HOT_UPDATE_DEFERRED;

    return DSP_DYNAMIC_EQ_HOT_UPDATE_APPLIED;
}

dsp_dynamic_eq_hot_update_result dsp_dynamic_eq_apply_hot_update(
    dsp_dynamic_eq *dynamic_eq,
    const dsp_dynamic_eq_hot_update *update) {
    const dsp_dynamic_eq_hot_update_result preflight =
        dsp_dynamic_eq_can_apply_hot_update(dynamic_eq, update);
    if (preflight != DSP_DYNAMIC_EQ_HOT_UPDATE_APPLIED) return preflight;
    dynamic_eq->config = update->config;
    for (size_t index = 0; index < DSP_DYNAMIC_EQ_MAX_BANDS; index++) {
        dsp_dynamic_eq_band *band = &dynamic_eq->bands[index];
        band->config.threshold_db = update->config.bands[index].threshold_db;
        band->config.ratio = update->config.bands[index].ratio;
        band->config.attack_ms = update->config.bands[index].attack_ms;
        band->config.release_ms = update->config.bands[index].release_ms;
        band->config.max_boost_db = update->config.bands[index].max_boost_db;
        band->config.max_cut_db = update->config.bands[index].max_cut_db;
        band->attack_coefficient = update->attack_coefficients[index];
        band->release_coefficient = update->release_coefficients[index];
        /* Recalculate the mix target next frame without changing the current mix. */
        band->frames_until_control = 0;
        band->hot_transition_remaining = dynamic_eq->config.enabled && band->config.enabled
            ? DSP_DYNAMIC_EQ_CONTROL_FRAMES : 0;
    }
    return DSP_DYNAMIC_EQ_HOT_UPDATE_APPLIED;
}

void dsp_dynamic_eq_reset(dsp_dynamic_eq *dynamic_eq) {
    if (dynamic_eq == NULL) return;
    for (size_t index = 0; index < DSP_DYNAMIC_EQ_MAX_BANDS; index++) {
        dsp_dynamic_eq_band *band = &dynamic_eq->bands[index];
        dsp_biquad_reset(&band->detector);
        dsp_biquad_reset(&band->filter);
        band->envelope = 0.0f;
        band->current_mix = 0.0f;
        band->target_mix = 0.0f;
        band->mix_step = 0.0f;
        band->frames_until_control = 0;
        band->hot_transition_remaining = 0;
    }
}

static float target_mix(const dsp_dynamic_eq_band *band) {
    const float level_db = 20.0f * log10f(fmaxf(band->envelope, 1e-12f));
    float boost_gate = 1.0f;
    if (band->config.mode == DSP_DYNAMIC_EQ_BOOST) {
        // Softly gate out digital silence and sub-floor noise across -80..-70 dBFS to avoid hard boundary chatter.
        if (level_db <= -80.0f) return 0.0f;
        if (level_db < -70.0f) {
            const float t = (level_db + 80.0f) * 0.1f;
            boost_gate = t * t * (3.0f - 2.0f * t);
        }
    }
    const float overshoot = band->config.mode == DSP_DYNAMIC_EQ_CUT
        ? level_db - (float)band->config.threshold_db
        : (float)band->config.threshold_db - level_db;
    if (overshoot <= 0.0f || band->config.ratio <= 1.0) return 0.0f;
    const float maximum = (float)(band->config.mode == DSP_DYNAMIC_EQ_CUT
        ? band->config.max_cut_db
        : band->config.max_boost_db);
    if (maximum <= 0.0f) return 0.0f;
    const float gain_change_db = fminf(
        maximum,
        overshoot * (float)(1.0 - 1.0 / band->config.ratio));
    const float sign = band->config.mode == DSP_DYNAMIC_EQ_CUT ? -1.0f : 1.0f;
    const float desired_gain = powf(10.0f, sign * gain_change_db / 20.0f);
    const float static_gain = powf(10.0f, sign * (float)band->prepared_peak_gain_db / 20.0f);
    const float denominator = static_gain - 1.0f;
    if (!isfinite(desired_gain) || !isfinite(static_gain) || fabsf(denominator) <= 1e-12f) return 0.0f;
    const float mix = ((desired_gain - 1.0f) / denominator) * boost_gate;
    return fminf(1.0f, fmaxf(0.0f, mix));
}

void dsp_dynamic_eq_process_frame(dsp_dynamic_eq *dynamic_eq, float *left, float *right, int channels) {
    if (dynamic_eq == NULL || left == NULL || right == NULL || channels < 1 || channels > 2 ||
        !dynamic_eq->config.enabled) {
        return;
    }
    for (size_t index = 0; index < DSP_DYNAMIC_EQ_MAX_BANDS; index++) {
        dsp_dynamic_eq_band *band = &dynamic_eq->bands[index];
        if (!band->config.enabled) continue;

        const float source_left = *left;
        const float source_right = channels == 2 ? *right : 0.0f;
        const float detector_left = dsp_biquad_process_sample(&band->detector, source_left, 0);
        float detector_peak = fabsf(detector_left);
        if (channels == 2) {
            const float detector_right = dsp_biquad_process_sample(&band->detector, source_right, 1);
            detector_peak = fmaxf(detector_peak, fabsf(detector_right));
        }
        const float envelope_coefficient = detector_peak > band->envelope
            ? band->attack_coefficient
            : band->release_coefficient;
        band->envelope = envelope_coefficient * band->envelope +
            (1.0f - envelope_coefficient) * detector_peak;

        if (band->frames_until_control == 0) {
            band->target_mix = target_mix(band);
            band->mix_step = (band->target_mix - band->current_mix) / DSP_DYNAMIC_EQ_CONTROL_FRAMES;
            band->frames_until_control = DSP_DYNAMIC_EQ_CONTROL_FRAMES;
        }
        band->current_mix += band->mix_step;
        band->frames_until_control--;
        if (band->frames_until_control == 0) band->current_mix = band->target_mix;
        band->current_mix = fminf(1.0f, fmaxf(0.0f, band->current_mix));

        const float filtered_left = dsp_biquad_process_sample(&band->filter, source_left, 0);
        *left = source_left + band->current_mix * (filtered_left - source_left);
        if (channels == 2) {
            const float filtered_right = dsp_biquad_process_sample(&band->filter, source_right, 1);
            *right = source_right + band->current_mix * (filtered_right - source_right);
        }
        if (band->hot_transition_remaining > 0) band->hot_transition_remaining--;
    }
}

int dsp_dynamic_eq_hot_transition_pending(const dsp_dynamic_eq *dynamic_eq) {
    if (dynamic_eq == NULL) return 0;
    for (size_t index = 0; index < DSP_DYNAMIC_EQ_MAX_BANDS; index++) {
        if (dynamic_eq->bands[index].hot_transition_remaining > 0) return 1;
    }
    return 0;
}

void dsp_dynamic_eq_flush_denormals(dsp_dynamic_eq *dynamic_eq) {
    if (dynamic_eq == NULL) return;
    for (size_t index = 0; index < DSP_DYNAMIC_EQ_MAX_BANDS; index++) {
        dsp_biquad_flush_denormals(&dynamic_eq->bands[index].detector);
        dsp_biquad_flush_denormals(&dynamic_eq->bands[index].filter);
        if (fabsf(dynamic_eq->bands[index].envelope) < 1e-20f) dynamic_eq->bands[index].envelope = 0.0f;
    }
}

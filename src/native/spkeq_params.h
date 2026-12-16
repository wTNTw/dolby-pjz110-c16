#pragma once
#include <math.h>
#include <stdint.h>

#ifdef __cplusplus
namespace spkeq {
#endif

static const uint32_t SPKEQ_PARAM_MAGIC   = 0x53504B33u; // "SPK3"
static const uint32_t SPKEQ_PARAM_VERSION = 1u;
static const uint32_t SPKEQ_MAX_BIQUADS   = 32u;
static const uint32_t SPKEQ_MAX_MBC       = 5u;

static const uint32_t SPKEQ_FLAG_ENABLED   = 1u << 0;
static const uint32_t SPKEQ_FLAG_MBC       = 1u << 1;
static const uint32_t SPKEQ_FLAG_LIMITER   = 1u << 2;
static const uint32_t SPKEQ_FLAG_LANDSCAPE = 1u << 3;
static const uint32_t SPKEQ_FLAG_DEESSER   = 1u << 4;

// Filter types aligned with DynEqService.java
static const uint32_t SPKEQ_FILT_PK        = 0u; // RBJ peaking EQ
static const uint32_t SPKEQ_FILT_LS        = 1u; // RBJ low shelf (q = shelf Q)
static const uint32_t SPKEQ_FILT_HS        = 2u; // RBJ high shelf (q = shelf Q)
static const uint32_t SPKEQ_FILT_HP2       = 3u; // 2nd-order Butterworth HPF
static const uint32_t SPKEQ_FILT_LP2       = 4u; // 2nd-order Butterworth LPF
static const uint32_t SPKEQ_FILT_LS_SLOPE  = 5u; // RBJ low shelf (q = slope S)
static const uint32_t SPKEQ_FILT_HS_SLOPE  = 6u; // RBJ high shelf (q = slope S)

static const char* const SPKEQ_PARAMS_PATH = "/data/vendor/audio/spkeq_params.bin";

// Custom AIDL Effect V2 UUIDs:
//   type: e5a71300-5b2e-11ef-8a01-0242ac130002
//   impl: e5a71301-5b2e-11ef-8a01-0242ac130002
static const uint32_t SPKEQ_TYPE_TIME_LOW  = 0xe5a71300u;
static const uint32_t SPKEQ_IMPL_TIME_LOW  = 0xe5a71301u;
static const uint32_t SPKEQ_UUID_TIME_MID  = 0x5b2eu;
static const uint32_t SPKEQ_UUID_TIME_HI   = 0x11efu;
static const uint32_t SPKEQ_UUID_CLOCK_SEQ = 0x8a01u;
static const uint8_t  SPKEQ_UUID_NODE[6]   = {0x02, 0x42, 0xac, 0x13, 0x00, 0x02};

typedef struct __attribute__((packed)) {
    float freq;
    float gainDb;
    float q;
    uint32_t type;
} SpkEqBiquadSpec; // 16 bytes

typedef struct __attribute__((packed)) {
    float cutoffHz;
    float thresholdDb;
    float ratio;
    float attackMs;
    float releaseMs;
    float kneeDb;
    float preGainDb;
    float postGainDb;
} SpkEqMbcSpec; // 32 bytes

typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint32_t version;
    uint32_t seq;
    uint32_t flags;

    float inputGainDbL;
    float inputGainDbR;
    float hpfHzL;
    float hpfHzR;

    float vbassAmount;    // 0.0 .. 1.0
    float widthAmount;    // 0.0 .. 1.0 (only applied when SPKEQ_FLAG_LANDSCAPE set)
    float limThresholdDb; // e.g. -24.0 .. 0.0
    float limAttackMs;    // e.g. 1.5
    float limReleaseMs;   // e.g. 50.0
    float limRatio;       // e.g. 16.0 (20+ behaves as brickwall)

    uint32_t eqCountL;
    uint32_t eqCountR;
    uint32_t mbcCount;
    uint32_t reserved;

    SpkEqBiquadSpec eqL[SPKEQ_MAX_BIQUADS];
    SpkEqBiquadSpec eqR[SPKEQ_MAX_BIQUADS];
    SpkEqMbcSpec    mbc[SPKEQ_MAX_MBC];

    uint32_t checksum; // FNV-1a 32-bit over all bytes before checksum
} SpkEqParamBlock;

static inline uint32_t spkeq_fnv1a32(const void* data, uint32_t len) {
    const uint8_t* p = (const uint8_t*)data;
    uint32_t h = 2166136261u;
    for (uint32_t i = 0; i < len; ++i) {
        h ^= (uint32_t)p[i];
        h *= 16777619u;
    }
    return h;
}

static inline int spkeq_is_finite_f(float v) {
    return isfinite(v) ? 1 : 0;
}

static inline int spkeq_validate_params(const SpkEqParamBlock* b) {
    if (!b) return 0;
    if (b->magic != SPKEQ_PARAM_MAGIC || b->version != SPKEQ_PARAM_VERSION) return 0;
    if (b->eqCountL > SPKEQ_MAX_BIQUADS || b->eqCountR > SPKEQ_MAX_BIQUADS) return 0;
    if (b->mbcCount > SPKEQ_MAX_MBC) return 0;
    if (!spkeq_is_finite_f(b->inputGainDbL) || !spkeq_is_finite_f(b->inputGainDbR)
        || !spkeq_is_finite_f(b->hpfHzL) || !spkeq_is_finite_f(b->hpfHzR)
        || !spkeq_is_finite_f(b->vbassAmount) || !spkeq_is_finite_f(b->widthAmount)
        || !spkeq_is_finite_f(b->limThresholdDb) || !spkeq_is_finite_f(b->limAttackMs)
        || !spkeq_is_finite_f(b->limReleaseMs) || !spkeq_is_finite_f(b->limRatio)) {
        return 0;
    }
    for (uint32_t i = 0; i < b->eqCountL; ++i) {
        if (!spkeq_is_finite_f(b->eqL[i].freq) || !spkeq_is_finite_f(b->eqL[i].gainDb)
            || !spkeq_is_finite_f(b->eqL[i].q)) return 0;
    }
    for (uint32_t i = 0; i < b->eqCountR; ++i) {
        if (!spkeq_is_finite_f(b->eqR[i].freq) || !spkeq_is_finite_f(b->eqR[i].gainDb)
            || !spkeq_is_finite_f(b->eqR[i].q)) return 0;
    }
    for (uint32_t i = 0; i < b->mbcCount; ++i) {
        if (!spkeq_is_finite_f(b->mbc[i].cutoffHz) || !spkeq_is_finite_f(b->mbc[i].thresholdDb)
            || !spkeq_is_finite_f(b->mbc[i].ratio) || !spkeq_is_finite_f(b->mbc[i].attackMs)
            || !spkeq_is_finite_f(b->mbc[i].releaseMs) || !spkeq_is_finite_f(b->mbc[i].kneeDb)
            || !spkeq_is_finite_f(b->mbc[i].preGainDb) || !spkeq_is_finite_f(b->mbc[i].postGainDb)) {
            return 0;
        }
    }
    uint32_t expected = spkeq_fnv1a32(b, (uint32_t)(sizeof(SpkEqParamBlock) - sizeof(uint32_t)));
    return expected == b->checksum;
}

#ifdef __cplusplus
} // namespace spkeq
#endif

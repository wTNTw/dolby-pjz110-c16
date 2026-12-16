#pragma once
#include "spkeq_params.h"
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>

namespace spkeq {

static constexpr double kPi = 3.14159265358979323846;
static constexpr double kSqrt2 = 1.41421356237309504880;
static constexpr double kInvSqrt2 = 0.70710678118654752440;
static constexpr int kMaxLookahead = 640; // >= 1.6 ms at 384 kHz

static inline double flushDenorm(double x) {
    return (std::fabs(x) < 1e-24) ? 0.0 : x;
}

static inline double dbToLin(double db) {
    return std::pow(10.0, db * 0.05);
}

static inline double linToDb(double lin) {
    return 20.0 * std::log10(lin > 1e-12 ? lin : 1e-12);
}

static inline float clampf(float v, float lo, float hi) {
    if (!std::isfinite(v)) return lo;
    return v < lo ? lo : (v > hi ? hi : v);
}

static inline double clampd(double v, double lo, double hi) {
    if (!std::isfinite(v)) return lo;
    return v < lo ? lo : (v > hi ? hi : v);
}

// Double-precision Transposed Direct Form II biquad (minimal quantization noise & HF warping)
struct Biquad {
    double b0 = 1.0, b1 = 0.0, b2 = 0.0;
    double a1 = 0.0, a2 = 0.0;
    double s1 = 0.0, s2 = 0.0;

    void reset() { s1 = 0.0; s2 = 0.0; }

    void setIdentity() {
        b0 = 1.0; b1 = 0.0; b2 = 0.0;
        a1 = 0.0; a2 = 0.0;
    }

    inline double process(double x) {
        double y = b0 * x + s1;
        s1 = flushDenorm(b1 * x - a1 * y + s2);
        s2 = flushDenorm(b2 * x - a2 * y);
        return y;
    }

    void normalize(double nb0, double nb1, double nb2, double na0, double na1, double na2) {
        if (!std::isfinite(na0) || std::fabs(na0) < 1e-18) { setIdentity(); return; }
        double inv = 1.0 / na0;
        double cb0 = nb0 * inv, cb1 = nb1 * inv, cb2 = nb2 * inv;
        double ca1 = na1 * inv, ca2 = na2 * inv;
        if (!std::isfinite(cb0) || !std::isfinite(cb1) || !std::isfinite(cb2)
            || !std::isfinite(ca1) || !std::isfinite(ca2)) {
            setIdentity();
            return;
        }
        b0 = cb0;
        b1 = cb1;
        b2 = cb2;
        a1 = ca1;
        a2 = ca2;
    }

    void setPeaking(double fs, double fc, double gainDb, double q) {
        if (std::fabs(gainDb) < 0.005) { setIdentity(); return; }
        fc = clampd(fc, 10.0, fs * 0.465);
        q = clampd(q, 0.25, 16.0);
        double clampedDb = clampd(gainDb, -24.0, 18.0);
        double w0 = 2.0 * kPi * fc / fs;

        // Vicanek (2016) Matched-Z Peaking EQ for zero HF frequency/Q cramping at 48 kHz
        double G = std::pow(10.0, clampedDb * 0.05);
        double sqrtG = std::sqrt(G);
        double qd = 1.0 / (2.0 * q * sqrtG);
        double a1n, a2n;
        double e1 = std::exp(-qd * w0);
        if (qd <= 1.0) {
            a1n = -2.0 * e1 * std::cos(w0 * std::sqrt(std::max(0.0, 1.0 - qd * qd)));
        } else {
            a1n = -2.0 * e1 * std::cosh(w0 * std::sqrt(qd * qd - 1.0));
        }
        a2n = e1 * e1;

        double sHalf = std::sin(0.5 * w0);
        double phi1 = sHalf * sHalf;
        double phi0 = 1.0 - phi1;
        double phi2 = 4.0 * phi0 * phi1;

        double A0 = (1.0 + a1n + a2n) * (1.0 + a1n + a2n);
        double A1 = (1.0 - a1n + a2n) * (1.0 - a1n + a2n);
        double A2 = -4.0 * a2n;

        // Match exact analog prototype magnitude at Nyquist (w = pi)
        double r = kPi / w0;
        double r2 = 1.0 - r * r;
        double r2sq = r2 * r2;
        double bwTerm = (r / q) * (r / q);
        double nyqG2 = (r2sq + bwTerm * G) / (r2sq + bwTerm / G);

        double B0 = A0;
        double B1 = A1 * nyqG2;
        double R1 = (A0 * phi0 + A1 * phi1 + A2 * phi2) * (G * G);
        double B2 = (phi2 > 1e-12) ? ((R1 - B0 * phi0 - B1 * phi1) / phi2) : 0.0;

        double sB0 = std::sqrt(std::max(0.0, B0));
        double sB1 = std::sqrt(std::max(0.0, B1));
        double W = 0.5 * (sB0 + sB1);
        double disc = W * W + B2;
        if (disc >= 0.0) {
            double b0n = 0.5 * (W + std::sqrt(disc));
            if (b0n > 1e-12) {
                b0 = b0n;
                b1 = 0.5 * (sB0 - sB1);
                b2 = -B2 / (4.0 * b0n);
                a1 = a1n;
                a2 = a2n;
                return;
            }
        }

        // Safe RBJ bilinear fallback for extreme edge cases
        double A = sqrtG;
        double cw = std::cos(w0);
        double alpha = std::sin(w0) / (2.0 * q);
        normalize(1.0 + alpha * A, -2.0 * cw, 1.0 - alpha * A,
                  1.0 + alpha / A, -2.0 * cw, 1.0 - alpha / A);
    }

    void setLowShelf(double fs, double fc, double gainDb, double qOrS, bool isSlope) {
        if (std::fabs(gainDb) < 0.005) { setIdentity(); return; }
        fc = clampd(fc, 10.0, fs * 0.465);
        double A = std::pow(10.0, clampd(gainDb, -24.0, 18.0) / 40.0);
        double w0 = 2.0 * kPi * fc / fs;
        double cw = std::cos(w0);
        double sw = std::sin(w0);
        double alpha;
        if (isSlope) {
            double S = clampd(qOrS, 0.25, 2.5);
            double inner = (A + 1.0 / A) * (1.0 / S - 1.0) + 2.0;
            alpha = (sw * 0.5) * std::sqrt(inner > 0.01 ? inner : 0.01);
        } else {
            double q = clampd(qOrS, 0.30, 4.0);
            alpha = sw / (2.0 * q);
        }
        double twoSqrtAAlpha = 2.0 * std::sqrt(A) * alpha;
        normalize(A * ((A + 1.0) - (A - 1.0) * cw + twoSqrtAAlpha),
                  2.0 * A * ((A - 1.0) - (A + 1.0) * cw),
                  A * ((A + 1.0) - (A - 1.0) * cw - twoSqrtAAlpha),
                  (A + 1.0) + (A - 1.0) * cw + twoSqrtAAlpha,
                  -2.0 * ((A - 1.0) + (A + 1.0) * cw),
                  (A + 1.0) + (A - 1.0) * cw - twoSqrtAAlpha);
    }

    void setHighShelf(double fs, double fc, double gainDb, double qOrS, bool isSlope) {
        if (std::fabs(gainDb) < 0.005) { setIdentity(); return; }
        fc = clampd(fc, 10.0, fs * 0.465);
        double A = std::pow(10.0, clampd(gainDb, -24.0, 18.0) / 40.0);
        double w0 = 2.0 * kPi * fc / fs;
        double cw = std::cos(w0);
        double sw = std::sin(w0);
        double alpha;
        if (isSlope) {
            double S = clampd(qOrS, 0.25, 2.5);
            double inner = (A + 1.0 / A) * (1.0 / S - 1.0) + 2.0;
            alpha = (sw * 0.5) * std::sqrt(inner > 0.01 ? inner : 0.01);
        } else {
            double q = clampd(qOrS, 0.30, 4.0);
            alpha = sw / (2.0 * q);
        }
        double twoSqrtAAlpha = 2.0 * std::sqrt(A) * alpha;
        normalize(A * ((A + 1.0) + (A - 1.0) * cw + twoSqrtAAlpha),
                  -2.0 * A * ((A - 1.0) + (A + 1.0) * cw),
                  A * ((A + 1.0) + (A - 1.0) * cw - twoSqrtAAlpha),
                  (A + 1.0) - (A - 1.0) * cw + twoSqrtAAlpha,
                  2.0 * ((A - 1.0) - (A + 1.0) * cw),
                  (A + 1.0) - (A - 1.0) * cw - twoSqrtAAlpha);
    }

    void setLowPass(double fs, double fc, double q = kInvSqrt2) {
        fc = clampd(fc, 10.0, fs * 0.47);
        double w0 = 2.0 * kPi * fc / fs;
        double cw = std::cos(w0);
        double alpha = std::sin(w0) / (2.0 * q);
        normalize((1.0 - cw) * 0.5, 1.0 - cw, (1.0 - cw) * 0.5,
                  1.0 + alpha, -2.0 * cw, 1.0 - alpha);
    }

    void setHighPass(double fs, double fc, double q = kInvSqrt2) {
        fc = clampd(fc, 10.0, fs * 0.47);
        double w0 = 2.0 * kPi * fc / fs;
        double cw = std::cos(w0);
        double alpha = std::sin(w0) / (2.0 * q);
        normalize((1.0 + cw) * 0.5, -(1.0 + cw), (1.0 + cw) * 0.5,
                  1.0 + alpha, -2.0 * cw, 1.0 - alpha);
    }

    // Constant-0 dB peak gain RBJ bandpass (exact unity gain & 0-deg phase at fc)
    void setBandPass0dB(double fs, double fc, double q = 1.45) {
        fc = clampd(fc, 20.0, fs * 0.45);
        q = clampd(q, 0.3, 12.0);
        double w0 = 2.0 * kPi * fc / fs;
        double cw = std::cos(w0);
        double alpha = std::sin(w0) / (2.0 * q);
        normalize(alpha, 0.0, -alpha,
                  1.0 + alpha, -2.0 * cw, 1.0 - alpha);
    }

    // 2nd-order Butterworth allpass: matches exact phase of LP2^2 + HP2^2 (LR4 pair) at fc
    void setAllPassLR4(double fs, double fc) {
        fc = clampd(fc, 10.0, fs * 0.47);
        double w0 = 2.0 * kPi * fc / fs;
        double cw = std::cos(w0);
        double alpha = std::sin(w0) / (2.0 * kInvSqrt2);
        normalize(1.0 - alpha, -2.0 * cw, 1.0 + alpha,
                  1.0 + alpha, -2.0 * cw, 1.0 - alpha);
    }

    void setFromSpec(double fs, const SpkEqBiquadSpec& s) {
        switch (s.type) {
            case SPKEQ_FILT_LS:
                setLowShelf(fs, s.freq, s.gainDb, s.q, false);
                break;
            case SPKEQ_FILT_HS:
                setHighShelf(fs, s.freq, s.gainDb, s.q, false);
                break;
            case SPKEQ_FILT_HP2:
                setHighPass(fs, s.freq, kInvSqrt2);
                break;
            case SPKEQ_FILT_LP2:
                setLowPass(fs, s.freq, kInvSqrt2);
                break;
            case SPKEQ_FILT_LS_SLOPE:
                setLowShelf(fs, s.freq, s.gainDb, s.q, true);
                break;
            case SPKEQ_FILT_HS_SLOPE:
                setHighShelf(fs, s.freq, s.gainDb, s.q, true);
                break;
            case SPKEQ_FILT_PK:
            default:
                setPeaking(fs, s.freq, s.gainDb, s.q);
                break;
        }
    }
};

struct LR4Pair {
    Biquad lp1, lp2;
    Biquad hp1, hp2;

    void configure(double fs, double fc) {
        lp1.setLowPass(fs, fc, kInvSqrt2);
        lp2.setLowPass(fs, fc, kInvSqrt2);
        hp1.setHighPass(fs, fc, kInvSqrt2);
        hp2.setHighPass(fs, fc, kInvSqrt2);
    }

    void reset() {
        lp1.reset(); lp2.reset();
        hp1.reset(); hp2.reset();
    }

    inline void split(double x, double& lo, double& hi) {
        lo = lp2.process(lp1.process(x));
        hi = hp2.process(hp1.process(x));
    }
};

// Cytomic TPT Zero-Delay-Feedback State-Variable Filter (2nd-order HPF stage).
// Unconditionally stable and click-free under sample-by-sample cutoff modulation.
struct TptSvfHp {
    double ic1eq = 0.0, ic2eq = 0.0;
    void reset() { ic1eq = 0.0; ic2eq = 0.0; }
    inline double process(double x, double g, double k) {
        double a1 = 1.0 / (1.0 + g * (g + k));
        double a2 = g * a1;
        double a3 = g * a2;
        double v3 = x - ic2eq;
        double v1 = a1 * ic1eq + a2 * v3;
        double v2 = ic2eq + a2 * ic1eq + a3 * v3;
        ic1eq = flushDenorm(2.0 * v1 - ic1eq);
        ic2eq = flushDenorm(2.0 * v2 - ic2eq);
        return x - k * v1 - v2;
    }
};

// Open-loop excursion-aware adaptive 4th-order Butterworth sliding HPF (Smart-PA proxy).
// Relaxes down to 0.82*baseHz on quiet/moderate passages for warmer low end, and slides
// smoothly up to 1.08*baseHz within ~3 ms during heavy sub-bass peaks to protect micro-speakers.
struct AdaptiveHpf {
    Biquad subDetLp;
    TptSvfHp st1, st2;
    double fs = 48000.0;
    double baseHz = 0.0;
    double curHz = 0.0;
    double env = 0.0;
    double envAtt = 0.0, envRel = 0.0;
    double fcAtt = 0.0, fcRel = 0.0;
    double mixCoef = 0.0;
    double targetMix = 0.0, curMix = 0.0;

    void init(double sampleRate) {
        fs = clampd(sampleRate, 8000.0, 384000.0);
        subDetLp.setLowPass(fs, 140.0, kInvSqrt2);
        envAtt = std::exp(-1.0 / (0.002 * fs));
        envRel = std::exp(-1.0 / (0.080 * fs));
        fcAtt  = std::exp(-1.0 / (0.003 * fs));
        fcRel  = std::exp(-1.0 / (0.120 * fs));
        mixCoef = std::exp(-1.0 / (0.010 * fs));
        reset();
    }

    void configure(double hpfHz, bool immediate = false) {
        double nextHz = (hpfHz > 5.0) ? clampd(hpfHz, 15.0, fs * 0.20) : 0.0;
        bool wasOff = (targetMix < 0.5);
        bool willOn = (nextHz > 5.0);
        if (willOn) {
            baseHz = nextHz;
            if (wasOff || curHz < 5.0) {
                if (wasOff && curMix < 1e-4) {
                    st1.reset();
                    st2.reset();
                }
                curHz = baseHz;
            }
            targetMix = 1.0;
        } else {
            targetMix = 0.0;
            if (immediate) baseHz = 0.0;
        }
        if (immediate) {
            curMix = targetMix;
            curHz = baseHz;
        }
    }

    void reset() {
        subDetLp.reset();
        st1.reset();
        st2.reset();
        env = 0.0;
        curHz = baseHz;
        curMix = targetMix;
        lastTanHz = -1.0;
        cachedG = 0.0;
    }

    double lastTanHz = -1.0;
    double cachedG = 0.0;

    inline double process(double x) {
        curMix = targetMix + mixCoef * (curMix - targetMix);
        if (curMix < 1e-5 && targetMix == 0.0) {
            return x;
        }
        if (baseHz < 5.0) return x;
        double sub = std::fabs(subDetLp.process(x));
        double ec = (sub > env) ? envAtt : envRel;
        env = flushDenorm(sub + ec * (env - sub));

        // Map sub-bass excursion envelope: <= -22 dBFS (0.079) -> 0.82x, >= -4 dBFS (0.631) -> 1.08x
        static constexpr double kLo = 0.0794328235;
        static constexpr double kHi = 0.6309573445;
        double t = clampd((env - kLo) / (kHi - kLo), 0.0, 1.0);
        double targetHz = baseHz * (0.82 + 0.26 * t);
        double fcCoef = (targetHz > curHz) ? fcAtt : fcRel;
        curHz = targetHz + fcCoef * (curHz - targetHz);

        double clampedHz = clampd(curHz, 12.0, fs * 0.25);
        if (std::fabs(clampedHz - lastTanHz) > 1e-3) {
            cachedG = std::tan(kPi * clampedHz / fs);
            lastTanHz = clampedHz;
        }
        double g = cachedG;
        static constexpr double kBw4K1 = 1.8477590650225735;
        static constexpr double kBw4K2 = 0.7653668647301795;
        double y = st1.process(x, g, kBw4K1);
        double hp = st2.process(y, g, kBw4K2);
        return x + curMix * (hp - x);
    }
};

struct EqBank {
    static constexpr int kMaxSections = SPKEQ_MAX_BIQUADS;
    int countL = 0;
    int countR = 0;
    Biquad secL[kMaxSections];
    Biquad secR[kMaxSections];

    void reset() {
        for (int i = 0; i < countL; ++i) secL[i].reset();
        for (int i = 0; i < countR; ++i) secR[i].reset();
    }

    void build(double fs, const SpkEqParamBlock& p) {
        countL = 0;
        uint32_t nL = std::min(p.eqCountL, SPKEQ_MAX_BIQUADS);
        for (uint32_t i = 0; i < nL; ++i) {
            const auto& sp = p.eqL[i];
            if ((sp.type == SPKEQ_FILT_PK || sp.type == SPKEQ_FILT_LS || sp.type == SPKEQ_FILT_HS
                 || sp.type == SPKEQ_FILT_LS_SLOPE || sp.type == SPKEQ_FILT_HS_SLOPE)
                && std::fabs(sp.gainDb) < 0.005f) {
                continue;
            }
            secL[countL++].setFromSpec(fs, sp);
        }

        countR = 0;
        uint32_t nR = std::min(p.eqCountR, SPKEQ_MAX_BIQUADS);
        for (uint32_t i = 0; i < nR; ++i) {
            const auto& sp = p.eqR[i];
            if ((sp.type == SPKEQ_FILT_PK || sp.type == SPKEQ_FILT_LS || sp.type == SPKEQ_FILT_HS
                 || sp.type == SPKEQ_FILT_LS_SLOPE || sp.type == SPKEQ_FILT_HS_SLOPE)
                && std::fabs(sp.gainDb) < 0.005f) {
                continue;
            }
            secR[countR++].setFromSpec(fs, sp);
        }
    }

    inline void process(double& l, double& r) {
        double xl = l;
        for (int i = 0; i < countL; ++i) xl = secL[i].process(xl);
        double xr = r;
        for (int i = 0; i < countR; ++i) xr = secR[i].process(xr);
        l = xl;
        r = xr;
    }
};

// Dual-subband studio psychoacoustic missing-fundamental bass synthesizer.
// Splits true sub-bass (36-98 Hz) into two orthogonal LR4 sub-bands (36-62 Hz deep sub
// + 62-98 Hz kick/bass) BEFORE smooth full-wave rectification, eliminating f_kick +/- f_sub
// intermodulation when kick and 808 hit together, while keeping 250-400 Hz vocals 100% pure.
struct VirtualBass {
    Biquad extHp1, extHp2, extLp1, extLp2;
    LR4Pair subSplit; // 62 Hz LR4 crossover inside 36-98 Hz
    Biquad outHp1, outHp2, outLp1, outLp2;
    Biquad punchPeak;
    double dcX1 = 0.0, dcY1 = 0.0, dcCoef = 0.996;
    double env = 0.0;
    double attCoef = 0.0, relCoef = 0.0;
    double compEnv = 0.0;
    double compAttCoef = 0.0, compRelCoef = 0.0;

    void init(double fs) {
        extHp1.setHighPass(fs, 36.0, kInvSqrt2);
        extHp2.setHighPass(fs, 36.0, kInvSqrt2);
        extLp1.setLowPass(fs, 98.0, kInvSqrt2);
        extLp2.setLowPass(fs, 98.0, kInvSqrt2);
        subSplit.configure(fs, 62.0);
        outHp1.setHighPass(fs, 108.0, kInvSqrt2);
        outHp2.setHighPass(fs, 108.0, kInvSqrt2);
        outLp1.setLowPass(fs, 220.0, kInvSqrt2);
        outLp2.setLowPass(fs, 220.0, kInvSqrt2);
        punchPeak.setPeaking(fs, 155.0, 2.0, 1.1);
        dcCoef = std::exp(-2.0 * kPi * 35.0 / fs);
        attCoef = std::exp(-1.0 / (0.002 * fs));
        relCoef = std::exp(-1.0 / (0.045 * fs));
        compAttCoef = std::exp(-1.0 / (0.004 * fs));
        compRelCoef = std::exp(-1.0 / (0.075 * fs));
        reset();
    }

    void reset() {
        extHp1.reset(); extHp2.reset(); extLp1.reset(); extLp2.reset();
        subSplit.reset();
        outHp1.reset(); outHp2.reset(); outLp1.reset(); outLp2.reset();
        punchPeak.reset();
        dcX1 = 0.0; dcY1 = 0.0; env = 0.0; compEnv = 0.0;
    }

    inline double processMono(double mono) {
        double subAll = extLp2.process(extLp1.process(extHp2.process(extHp1.process(mono))));
        double a = std::fabs(subAll);
        double c = (a > env) ? attCoef : relCoef;
        env = flushDenorm(a + c * (env - a));

        static constexpr double kGateLo = 0.0025118864;
        static constexpr double kGateHi = 0.0158489319;
        double raw = 0.0;
        if (env <= kGateLo) {
            double dummyLo, dummyHi;
            subSplit.split(0.0, dummyLo, dummyHi);
        } else {
            double gate = clampd((env - kGateLo) / (kGateHi - kGateLo), 0.0, 1.0);
            gate = gate * gate;

            // Orthogonal dual-subband split prevents kick + 808 intermodulation
            double subLo = 0.0, subHi = 0.0;
            subSplit.split(subAll, subLo, subHi);

            static constexpr double kEps = 0.003;
            // Sub-lo (36-62 Hz): pure 2nd (72-124 Hz) + soft 3rd (108-186 Hz) for deep 808 audibility
            double h2Lo = std::sqrt(subLo * subLo + kEps * kEps) - kEps;
            double s2Lo = subLo * subLo;
            double h3Lo = 0.28 * (subLo * s2Lo) / (s2Lo + 0.035);

            // Sub-hi (62-98 Hz): pure 2nd harmonic only (124-196 Hz), zero 3rd harmonic bleed
            double h2Hi = std::sqrt(subHi * subHi + kEps * kEps) - kEps;

            raw = (h2Lo + h3Lo + 0.90 * h2Hi) * gate;
        }

        double hp = raw - dcX1 + dcCoef * dcY1;
        dcX1 = raw;
        dcY1 = flushDenorm(hp);

        double shaped = outLp2.process(outLp1.process(outHp2.process(outHp1.process(hp))));
        shaped = punchPeak.process(shaped);

        // Smooth feed-forward soft-knee harmonic output compressor (tames heavy 808/EDM drops
        // before the safety ceiling so synthesized 108-220 Hz harmonics never muddy vocals or pump)
        double absShaped = std::fabs(shaped);
        double cc = (absShaped > compEnv) ? compAttCoef : compRelCoef;
        compEnv = flushDenorm(absShaped + cc * (compEnv - absShaped));
        double compGain = 1.0;
        if (compEnv > 1e-6) {
            static constexpr double kThrDb = -20.0;
            static constexpr double kKneeDb = 6.0;
            static constexpr double kHalfK = 3.0;
            static constexpr double kSlope = 1.0 - 1.0 / 3.5;
            double over = linToDb(compEnv) - kThrDb;
            double grDb = 0.0;
            if (over > -kHalfK && over < kHalfK) {
                double t = over + kHalfK;
                grDb = -kSlope * (t * t) / (2.0 * kKneeDb);
            } else if (over >= kHalfK) {
                grDb = -kSlope * over;
            }
            if (grDb < 0.0) compGain = dbToLin(grDb);
        }
        shaped *= compGain;

        static constexpr double kCap = 0.22;
        return kCap * std::tanh(shaped / kCap);
    }
};

// Ratio-and-level gated split-band dynamic De-Esser (5.2-9.2 kHz sidechain, 6.8 kHz target).
// Uses constant-0 dB peak BPF dynamic subtraction: y = x - (1 - g) * bp(x), giving exact
// zero-zipper peaking attenuation with zero per-sample coefficient recomputation.
// Remains 0.00 dB transparent on normal vowels/music and smoothly tames harsh sibilants up to -5.5 dB.
struct DynamicDeEsser {
    Biquad scHp, scLp;   // 5.2-9.2 kHz sibilance detector
    Biquad refLp;        // <3.5 kHz body/vocal reference
    Biquad bpL, bpR;     // 6.8 kHz Q=1.45 constant-0dB peak bandpass
    bool active = true;
    double sibEnv = 0.0;
    double refEnv = 0.0;
    double gainSmooth = 1.0;
    double detAtt = 0.0, detRel = 0.0;
    double gAtt = 0.0, gRel = 0.0;

    void init(double fs) {
        active = (fs >= 22000.0);
        scHp.setHighPass(fs, 5200.0, kInvSqrt2);
        scLp.setLowPass(fs, 9200.0, kInvSqrt2);
        refLp.setLowPass(fs, 3500.0, kInvSqrt2);
        bpL.setBandPass0dB(fs, 6800.0, 1.45);
        bpR.setBandPass0dB(fs, 6800.0, 1.45);
        detAtt = std::exp(-1.0 / (0.0010 * fs));
        detRel = std::exp(-1.0 / (0.0250 * fs));
        gAtt   = std::exp(-1.0 / (0.0012 * fs));
        gRel   = std::exp(-1.0 / (0.0350 * fs));
        reset();
    }

    void reset() {
        scHp.reset(); scLp.reset(); refLp.reset();
        bpL.reset(); bpR.reset();
        sibEnv = 0.0; refEnv = 0.0; gainSmooth = 1.0;
    }

    inline void process(double& l, double& r) {
        if (!active) return;
        double mono = 0.5 * (l + r);
        double sib = std::fabs(scLp.process(scHp.process(mono)));
        double ref = std::fabs(refLp.process(mono));

        double sc = (sib > sibEnv) ? detAtt : detRel;
        sibEnv = flushDenorm(sib + sc * (sibEnv - sib));
        double rc = (ref > refEnv) ? detAtt : detRel;
        refEnv = flushDenorm(ref + rc * (refEnv - ref));

        // Engage only when sibilance is both audible (> -28 dBFS) and dominates body energy (ratio > 0.22)
        double targetG = 1.0;
        static constexpr double kAbsThrLin = 0.0398107171; // -28 dBFS
        if (sibEnv > kAbsThrLin) {
            double ratio = sibEnv / (refEnv + 1e-6);
            if (ratio > 0.22) {
                double ratioExcessDb = 20.0 * std::log10(ratio / 0.22);
                double levelExcessDb = linToDb(sibEnv) - (-28.0);
                double excessDb = std::min(ratioExcessDb, levelExcessDb);
                double grDb = std::min(5.5, 0.55 * excessDb);
                targetG = dbToLin(-grDb);
            }
        }

        double gc = (targetG < gainSmooth) ? gAtt : gRel;
        gainSmooth = targetG + gc * (gainSmooth - targetG);

        // Always advance bandpass states so onset is click-free
        double bL = bpL.process(l);
        double bR = bpR.process(r);
        double cut = 1.0 - gainSmooth;
        if (cut > 1e-5) {
            l -= cut * bL;
            r -= cut * bR;
        }
    }
};

// Band-limited Recursive Ambiophonic Crosstalk Elimination (RACE / XTC) + M/S stereo widener.
// Phone speaker span (~16.2 cm) at ~35 cm viewing distance yields ~0.205 ms contralateral ITD,
// acoustically suppressing the Side signal across 380-5000 Hz. Inverting (1 - alpha * z^-D)
// strictly on the Side channel throws stereo cues outside the phone edges while leaving the
// Mid (center lead vocal / dialogue) channel 100% uncombed and pure.
struct StereoWidener {
    static constexpr int kMaxXtcDelay = 128; // >= 0.33 ms at 384 kHz
    LR4Pair xoLoL, xoLoR;
    LR4Pair xoHiL, xoHiR;
    Biquad apLoL, apLoR;
    // 1st-order loop damping minimizes excess phase shift so cancellation locks onto physical 0.208 ms ITD
    double hpCoef = 0.968, lpCoef = 0.46;
    double hpX1 = 0.0, hpY1 = 0.0, lpY1 = 0.0;
    double sideDelay[kMaxXtcDelay] = {};
    int delaySamp = 10; // ~0.208 ms at 48 kHz
    int dPos = 0;

    double midE = 1e-8, sideE = 1e-8;
    double meterCoef = 0.999;

    void init(double fs) {
        xoLoL.configure(fs, 360.0);
        xoLoR.configure(fs, 360.0);
        xoHiL.configure(fs, 6200.0);
        xoHiR.configure(fs, 6200.0);
        apLoL.setAllPassLR4(fs, 6200.0);
        apLoR.setAllPassLR4(fs, 6200.0);
        hpCoef = std::exp(-2.0 * kPi * 260.0 / fs);
        lpCoef = 1.0 - std::exp(-2.0 * kPi * 4800.0 / fs);
        delaySamp = std::max(2, std::min(kMaxXtcDelay - 2, (int)std::llround(0.000208 * fs)));
        meterCoef = std::exp(-1.0 / (0.045 * fs));
        reset();
    }

    void reset() {
        xoLoL.reset(); xoLoR.reset();
        xoHiL.reset(); xoHiR.reset();
        apLoL.reset(); apLoR.reset();
        hpX1 = 0.0; hpY1 = 0.0; lpY1 = 0.0;
        std::memset(sideDelay, 0, sizeof(sideDelay));
        dPos = 0;
        midE = 1e-8; sideE = 1e-8;
    }

    inline void process(double& l, double& r, double w) {
        double loL, hi1L, midL, hiL;
        double loR, hi1R, midR, hiR;
        xoLoL.split(l, loL, hi1L);
        xoLoR.split(r, loR, hi1R);
        xoHiL.split(hi1L, midL, hiL);
        xoHiR.split(hi1R, midR, hiR);
        loL = apLoL.process(loL);
        loR = apLoR.process(loR);

        // Low (<360 Hz): mono-safe (tightens bass center so both speakers stay phase-coherent)
        double loM = (loL + loR) * 0.5;
        double loS = (loL - loR) * 0.5 * (1.0 - 0.12 * w);

        // Mid (360-6200 Hz): keep Mid completely free of comb filtering; apply RACE XTC strictly to Side
        double midM = (midL + midR) * 0.5;
        double midS = (midL - midR) * 0.5;
        int rPos = (dPos - delaySamp + kMaxXtcDelay) % kMaxXtcDelay;
        double dSig = sideDelay[rPos];
        double hp = dSig - hpX1 + hpCoef * hpY1;
        hpX1 = dSig; hpY1 = flushDenorm(hp);
        lpY1 = flushDenorm(lpY1 + lpCoef * (hp - lpY1));
        double fb = lpY1;
        double alpha = 0.58 * w; // strictly < 1 -> unconditionally stable (pole radius <= 0.58)
        double sDrive = 1.0 + 0.95 * w;
        // True inverse crosstalk compensation on Side while keeping Mid pure
        double xtcS = flushDenorm(midS * sDrive * (1.0 - 0.25 * alpha) + alpha * fb);
        // Gentle safety bound prevents wildly phase-inverted stems from overpowering vocals
        double softS = 0.78 * std::tanh(xtcS / 0.78);
        sideDelay[dPos] = softS;
        dPos = (dPos + 1) % kMaxXtcDelay;

        midE = flushDenorm(midM * midM + meterCoef * (midE - midM * midM));
        sideE = flushDenorm(softS * softS + meterCoef * (sideE - softS * softS));
        double sideRatio = sideE / (midE + sideE + 1e-12);
        // Solo mono voice has sideRatio == 0 -> mGain == 1.000 (zero coloration / level drop)
        double mGain = 1.0 - 0.24 * w * sideRatio;
        midM *= mGain;

        // High (>6200 Hz): natural air expansion (head shadow already isolates crosstalk above ~6 kHz)
        double hiM = (hiL + hiR) * 0.5;
        double hiS = (hiL - hiR) * 0.5 * (1.0 + 0.55 * w);

        l = (loM + loS) + (midM + softS) + (hiM + hiS);
        r = (loM - loS) + (midM - softS) + (hiM - hiS);
    }
};

// Phase-coherent allpass-matched LR4 multiband soft-knee stereo-linked compressor (1..5 bands)
struct MultibandComp {
    int numBands = 0;
    double lastFs = 0.0;
    float cutoffs[SPKEQ_MAX_MBC] = {};
    LR4Pair xoL[SPKEQ_MAX_MBC - 1];
    LR4Pair xoR[SPKEQ_MAX_MBC - 1];
    Biquad apL[SPKEQ_MAX_MBC - 2][SPKEQ_MAX_MBC - 1];
    Biquad apR[SPKEQ_MAX_MBC - 2][SPKEQ_MAX_MBC - 1];

    struct BandState {
        double thrDb = -20.0;
        double ratio = 2.0;
        double kneeDb = 8.0;
        double preLin = 1.0;
        double postLin = 1.0;
        double attCoef = 0.99;
        double relCoef = 0.999;
        double env = 0.0;
    } band[SPKEQ_MAX_MBC];

    void resetStates() {
        for (uint32_t i = 0; i < SPKEQ_MAX_MBC - 1; ++i) { xoL[i].reset(); xoR[i].reset(); }
        for (uint32_t i = 0; i < SPKEQ_MAX_MBC - 2; ++i)
            for (uint32_t j = 0; j < SPKEQ_MAX_MBC - 1; ++j) { apL[i][j].reset(); apR[i][j].reset(); }
        for (uint32_t i = 0; i < SPKEQ_MAX_MBC; ++i) band[i].env = 0.0;
    }

    void configure(double fs, const SpkEqMbcSpec* specs, int count) {
        count = std::max(0, std::min(count, (int)SPKEQ_MAX_MBC));
        float targetCutoffs[SPKEQ_MAX_MBC] = {};
        for (int i = 0; i < count - 1; ++i) {
            float fc = clampf(specs[i].cutoffHz, 40.0f, (float)(fs * 0.44));
            if (i > 0 && fc <= targetCutoffs[i - 1] + 20.0f) fc = targetCutoffs[i - 1] + 20.0f;
            targetCutoffs[i] = fc;
        }
        bool topoChanged = (count != numBands) || (std::fabs(fs - lastFs) > 0.5);
        for (int i = 0; i < count - 1 && !topoChanged; ++i) {
            if (std::fabs(cutoffs[i] - targetCutoffs[i]) > 1.0f) topoChanged = true;
        }
        numBands = count;
        lastFs = fs;
        if (topoChanged) {
            for (int i = 0; i < count - 1; ++i) {
                cutoffs[i] = targetCutoffs[i];
                xoL[i].configure(fs, cutoffs[i]);
                xoR[i].configure(fs, cutoffs[i]);
            }
            // Band b (< count-2) passed through crossovers 0..b; align phase with subsequent b+1..count-2
            for (int b = 0; b < count - 2; ++b) {
                for (int j = b + 1; j < count - 1; ++j) {
                    apL[b][j].setAllPassLR4(fs, cutoffs[j]);
                    apR[b][j].setAllPassLR4(fs, cutoffs[j]);
                }
            }
            resetStates();
        }
        for (int i = 0; i < count; ++i) {
            const auto& s = specs[i];
            auto& bs = band[i];
            bs.thrDb = clampd(s.thresholdDb, -60.0, 0.0);
            bs.ratio = clampd(s.ratio, 1.0, 30.0);
            bs.kneeDb = clampd(s.kneeDb, 0.0, 24.0);
            bs.preLin = dbToLin(clampd(s.preGainDb, -12.0, 12.0));
            bs.postLin = dbToLin(clampd(s.postGainDb, -12.0, 12.0));
            double attS = clampd(s.attackMs, 0.5, 250.0) * 1e-3;
            double relS = clampd(s.releaseMs, 8.0, 1500.0) * 1e-3;
            bs.attCoef = std::exp(-1.0 / (attS * fs));
            bs.relCoef = std::exp(-1.0 / (relS * fs));
        }
    }

    inline void process(double& l, double& r) {
        if (numBands <= 0) return;
        double bL[SPKEQ_MAX_MBC];
        double bR[SPKEQ_MAX_MBC];
        double remL = l, remR = r;
        for (int i = 0; i < numBands - 1; ++i) {
            double loL, hiL, loR, hiR;
            xoL[i].split(remL, loL, hiL);
            xoR[i].split(remR, loR, hiR);
            for (int j = i + 1; j < numBands - 1; ++j) {
                loL = apL[i][j].process(loL);
                loR = apR[i][j].process(loR);
            }
            bL[i] = loL;
            bR[i] = loR;
            remL = hiL;
            remR = hiR;
        }
        bL[numBands - 1] = remL;
        bR[numBands - 1] = remR;

        double sumL = 0.0, sumR = 0.0;
        for (int i = 0; i < numBands; ++i) {
            auto& bs = band[i];
            double xl = bL[i] * bs.preLin;
            double xr = bR[i] * bs.preLin;
            double pk = std::max(std::fabs(xl), std::fabs(xr));
            double rms = std::sqrt(0.5 * (xl * xl + xr * xr));
            double det = 0.60 * rms + 0.40 * pk;
            double c = (det > bs.env) ? bs.attCoef : bs.relCoef;
            bs.env = flushDenorm(det + c * (bs.env - det));

            double grDb = 0.0;
            if (bs.ratio > 1.001 && bs.env > 1e-9) {
                double inDb = linToDb(bs.env);
                double over = inDb - bs.thrDb;
                double halfK = bs.kneeDb * 0.5;
                double slope = 1.0 - 1.0 / bs.ratio;
                if (bs.kneeDb > 0.05 && std::fabs(over) < halfK) {
                    double t = over + halfK;
                    grDb = -slope * (t * t) / (2.0 * bs.kneeDb);
                } else if (over >= halfK) {
                    grDb = -slope * over;
                }
            }
            double g = dbToLin(grDb) * bs.postLin;
            sumL += xl * g;
            sumR += xr * g;
        }
        l = sumL;
        r = sumR;
    }
};

// 1.5 ms look-ahead stereo-linked 4x FIR inter-sample peak limiter + gentle tanh safety ceiling
struct LookAheadLimiter {
    double bufL[kMaxLookahead] = {};
    double bufR[kMaxLookahead] = {};
    double pkRing[kMaxLookahead] = {};
    // Monotonic decreasing deque indices for O(1) sliding window max (64-bit: never wraps)
    int64_t dqIdx[kMaxLookahead] = {};
    int dqHead = 0, dqTail = 0;
    int delay = 72;
    int writePos = 0;
    int64_t sampleSeq = 0;

    // 16 taps, 3 fractional phases plus the integer sample, shared detector gain.
    double histL[16] = {};
    double histR[16] = {};

    double thrLin = 0.70794578; // -3.0 dBFS default
    double thrDb = -3.0;
    double ratio = 16.0;
    double attCoef = 0.96;
    double relCoef = 0.999;
    double gainSmooth = 1.0;

    void init(double fs) {
        delay = std::max(16, std::min(kMaxLookahead - 2, (int)std::llround(0.0015 * fs)));
        configure(fs, -3.0f, 16.0f, 50.0f);
        reset();
    }

    void reset() {
        std::memset(bufL, 0, sizeof(bufL));
        std::memset(bufR, 0, sizeof(bufR));
        std::memset(pkRing, 0, sizeof(pkRing));
        std::memset(histL, 0, sizeof(histL));
        std::memset(histR, 0, sizeof(histR));
        dqHead = 0; dqTail = 0;
        writePos = 0; sampleSeq = 0;
        gainSmooth = 1.0;
    }

    void configure(double fs, float thresholdDb, float ratioIn, float releaseMs) {
        thrDb = clampd(thresholdDb, -24.0, -0.3);
        thrLin = dbToLin(thrDb);
        ratio = clampd(ratioIn, 2.0, 100.0);
        // Fast attack settles ~95% inside the 1.5 ms look-ahead span
        attCoef = std::exp(-3.2 / (double)(delay - 8));
        double relS = clampd(releaseMs, 10.0, 1000.0) * 1e-3;
        relCoef = std::exp(-1.0 / (relS * fs));
    }

    // Normalized Lanczos-8 interpolation at 7.25, 7.5 and 7.75.
    // Phase 3 is the reverse of phase 1. Detector lag fits inside lookahead.
    static inline double truePeak4x(double* h, double x) {
        static constexpr double q[] = {-0.00316484317899084, 0.00930684837023857, -0.0183364519008628, 0.0315740242584627, -0.0519185117727435, 0.0875032990065464, -0.172890305642529, 0.898723518107402, 0.295737012614588, -0.118709800640798, 0.0668295478370291, -0.0405550800475366, 0.0243053420764367, -0.0133984257458039, 0.00592902282724724, -0.000935196168686166};
        static constexpr double m[] = {-0.0028104077629446, 0.0106553665162748, -0.0222729191358288, 0.0392468720434123, -0.0648774823574775, 0.107800928617412, -0.200084104583382, 0.632341746662535};
        std::memmove(h, h+1, 15*sizeof(double));
        h[15]=x;
        double a=0, b=0, c=0;
        for (int i=0; i<8; ++i) {
            a += q[i]*h[i] + q[15-i]*h[15-i];
            b += m[i]*(h[i]+h[15-i]);
            c += q[15-i]*h[i] + q[i]*h[15-i];
        }
        return std::max(std::max(std::fabs(x),std::fabs(h[7])),
                        std::max(std::fabs(a),std::max(std::fabs(b),std::fabs(c))));
    }

    static inline double softClip(double x) {
        // Transparent below -1.0 dBFS (0.89125); smoothly saturates toward -0.12 dBFS (0.98628)
        static constexpr double kKnee = 0.8912509381337456;
        static constexpr double kCeil = 0.9862794856312106;
        static constexpr double kHead = kCeil - kKnee;
        double ax = std::fabs(x);
        if (ax <= kKnee) return x;
        double y = kKnee + kHead * std::tanh((ax - kKnee) / kHead);
        return (x >= 0.0) ? y : -y;
    }

    inline void process(double& l, double& r) {
        double tp = std::max(truePeak4x(histL, l), truePeak4x(histR, r));
        // Read before overwriting so the delay is exactly delay frames.
        double readL = bufL[writePos];
        double readR = bufR[writePos];
        bufL[writePos] = l;
        bufR[writePos] = r;
        pkRing[writePos] = tp;

        int64_t expire = sampleSeq - delay;
        while (dqHead != dqTail && dqIdx[dqHead] <= expire) {
            dqHead = (dqHead + 1) % kMaxLookahead;
        }
        while (dqHead != dqTail) {
            int back = (dqTail - 1 + kMaxLookahead) % kMaxLookahead;
            if (pkRing[dqIdx[back] % delay] <= tp) dqTail = back;
            else break;
        }
        dqIdx[dqTail] = sampleSeq;
        dqTail = (dqTail + 1) % kMaxLookahead;
        double winPeak = pkRing[dqIdx[dqHead] % delay];

        writePos = (writePos + 1) % delay;
        sampleSeq++;

        double targetG = 1.0;
        if (winPeak > thrLin) {
            double overDb = linToDb(winPeak) - thrDb;
            double grDb = overDb * (1.0 - 1.0 / ratio);
            targetG = dbToLin(-grDb);
        }
        double c = (targetG < gainSmooth) ? attCoef : relCoef;
        gainSmooth = targetG + c * (gainSmooth - targetG);
        if (winPeak * gainSmooth > 0.985) {
            gainSmooth = 0.985 / winPeak;
        }

        l = softClip(readL * gainSmooth);
        r = softClip(readR * gainSmooth);
    }
};

class SpkEqEngine {
public:
    void prepare(double sampleRate) {
        fs_ = clampd(sampleRate, 8000.0, 384000.0);
        smoothCoef_ = std::exp(-1.0 / (0.015 * fs_));
        widthCoef_ = std::exp(-1.0 / (0.030 * fs_));
        xfadeLen_ = std::max(64, (int)std::llround(0.018 * fs_));
        hpfL_.init(fs_);
        hpfR_.init(fs_);
        vbass_.init(fs_);
        widener_.init(fs_);
        deEsser_.init(fs_);
        limiter_.init(fs_);
        std::memset(dryBufL_, 0, sizeof(dryBufL_));
        std::memset(dryBufR_, 0, sizeof(dryBufR_));
        dryPos_ = 0;
        banks_[0].reset();
        banks_[1].reset();
        mbc_.resetStates();
        if (hasParams_) {
            applyParams(lastParams_, true);
        }
    }

    void reset() {
        hpfL_.reset();
        hpfR_.reset();
        banks_[0].reset();
        banks_[1].reset();
        vbass_.reset();
        widener_.reset();
        mbc_.resetStates();
        deEsser_.reset();
        limiter_.reset();
        std::memset(dryBufL_, 0, sizeof(dryBufL_));
        std::memset(dryBufR_, 0, sizeof(dryBufR_));
        dryPos_ = 0;
        xfadePos_ = xfadeLen_;
        hasPendingEq_ = false;
        wasBypassed_ = false;
        vbassActive_ = (targetVbass_ > 1e-4);
        wideMix_ = (targetWidth_ > 1e-4) ? 1.0 : 0.0;
        mbcMix_ = mbcEnabled_ ? 1.0 : 0.0;
    }

    int lookaheadFrames() const { return limEnabled_ ? limiter_.delay : 0; }
    double sampleRate() const { return fs_; }
    uint32_t currentSeq() const { return hasParams_ ? lastParams_.seq : 0u; }
    bool hasParams() const { return hasParams_; }

    void applyParams(const SpkEqParamBlock& p, bool immediate = false) {
        if (!spkeq_validate_params(&p)) return;
        bool eqChanged = !hasParams_
            || p.eqCountL != lastParams_.eqCountL
            || p.eqCountR != lastParams_.eqCountR
            || (p.eqCountL > 0 && std::memcmp(p.eqL, lastParams_.eqL, p.eqCountL * sizeof(SpkEqBiquadSpec)) != 0)
            || (p.eqCountR > 0 && std::memcmp(p.eqR, lastParams_.eqR, p.eqCountR * sizeof(SpkEqBiquadSpec)) != 0);

        targetWet_ = (p.flags & SPKEQ_FLAG_ENABLED) ? 1.0 : 0.0;
        targetInL_ = dbToLin(clampd(p.inputGainDbL, -24.0, 18.0));
        targetInR_ = dbToLin(clampd(p.inputGainDbR, -24.0, 18.0));
        targetVbass_ = clampd(p.vbassAmount, 0.0, 1.0);
        bool landscape = (p.flags & SPKEQ_FLAG_LANDSCAPE) != 0;
        targetWidth_ = landscape ? clampd(p.widthAmount, 0.0, 1.0) : 0.0;
        bool newMbc = (p.flags & SPKEQ_FLAG_MBC) != 0 && p.mbcCount > 0;
        bool newDeEsser = (p.flags & SPKEQ_FLAG_DEESSER) != 0;
        bool newLim = (p.flags & SPKEQ_FLAG_LIMITER) != 0;

        if (newMbc && mbcMix_ < 1e-4) mbc_.resetStates();
        if (newDeEsser && !deEsserEnabled_) deEsser_.reset();
        if (newLim != limEnabled_) limiter_.reset();

        mbcEnabled_ = newMbc;
        deEsserEnabled_ = newDeEsser;
        limEnabled_ = newLim;

        hpfL_.configure(p.hpfHzL, immediate);
        hpfR_.configure(p.hpfHzR, immediate);
        if (mbcEnabled_) {
            mbc_.configure(fs_, p.mbc, (int)p.mbcCount);
        }
        limiter_.configure(fs_, p.limThresholdDb, p.limRatio, p.limReleaseMs);

        if (eqChanged || immediate) {
            if (immediate || !hasParams_) {
                banks_[activeBank_].build(fs_, p);
                banks_[activeBank_].reset();
                xfadePos_ = xfadeLen_;
                hasPendingEq_ = false;
            } else if (xfadePos_ < xfadeLen_) {
                // Defer overlapping EQ swap until current 18 ms crossfade completes cleanly
                pendingEqParams_ = p;
                hasPendingEq_ = true;
            } else {
                int nextBank = 1 - activeBank_;
                banks_[nextBank].build(fs_, p);
                banks_[nextBank].reset();
                prevBank_ = activeBank_;
                activeBank_ = nextBank;
                xfadePos_ = 0;
                hasPendingEq_ = false;
            }
        }
        if (immediate) {
            curWet_ = targetWet_;
            curInL_ = targetInL_;
            curInR_ = targetInR_;
            curVbass_ = targetVbass_;
            curWidth_ = targetWidth_;
            wideMix_ = (targetWidth_ > 1e-4) ? 1.0 : 0.0;
            mbcMix_ = mbcEnabled_ ? 1.0 : 0.0;
            vbassActive_ = (targetVbass_ > 1e-4);
            wasBypassed_ = (targetWet_ == 0.0);
        }
        lastParams_ = p;
        hasParams_ = true;
    }

    // Interleaved float32 stereo processing (in-place safe: in == out supported)
    void processStereo(const float* in, float* out, int frames) {
        if (frames <= 0 || !in || !out) return;
        if (!hasParams_) {
            if (in != out) std::memcpy(out, in, (size_t)frames * 2 * sizeof(float));
            return;
        }
        for (int i = 0; i < frames; ++i) {
            double dryL = in[i * 2];
            double dryR = in[i * 2 + 1];
            if (!std::isfinite(dryL) || !std::isfinite(dryR)) {
                reset();
                out[i * 2] = 0.0f;
                out[i * 2 + 1] = 0.0f;
                continue;
            }

            curWet_ = targetWet_ + smoothCoef_ * (curWet_ - targetWet_);
            curInL_ = targetInL_ + smoothCoef_ * (curInL_ - targetInL_);
            curInR_ = targetInR_ + smoothCoef_ * (curInR_ - targetInR_);
            curVbass_ = targetVbass_ + smoothCoef_ * (curVbass_ - targetVbass_);
            curWidth_ = targetWidth_ + widthCoef_ * (curWidth_ - targetWidth_);

            // Always keep dry lookahead delay line primed so wet/dry crossfade aligns with limiter latency.
            dryBufL_[dryPos_] = dryL;
            dryBufR_[dryPos_] = dryR;
            int readPos = dryPos_ - (limEnabled_ ? limiter_.delay : 0);
            if (readPos < 0) readPos += kMaxLookahead;
            double alignedDryL = dryBufL_[readPos];
            double alignedDryR = dryBufR_[readPos];
            if (++dryPos_ >= kMaxLookahead) dryPos_ = 0;

            if (curWet_ < 1e-5 && targetWet_ == 0.0) {
                wasBypassed_ = true;
                out[i * 2] = (float)alignedDryL;
                out[i * 2 + 1] = (float)alignedDryR;
                continue;
            }
            if (wasBypassed_) {
                wasBypassed_ = false;
                hpfL_.reset(); hpfR_.reset();
                banks_[activeBank_].reset();
                vbass_.reset();
                widener_.reset();
                mbc_.resetStates();
                deEsser_.reset();
                limiter_.reset();
                wideMix_ = (targetWidth_ > 1e-4) ? 1.0 : 0.0;
                mbcMix_ = mbcEnabled_ ? 1.0 : 0.0;
                vbassActive_ = (targetVbass_ > 1e-4);
            }

            double l = dryL * curInL_;
            double r = dryR * curInR_;

            // 1. Psychoacoustic Virtual Bass (harvest 36-98 Hz before HPF trims <115 Hz)
            double vbAdd = 0.0;
            if (curVbass_ > 1e-4) {
                if (!vbassActive_) { vbass_.reset(); vbassActive_ = true; }
                // Smooth perceptual taper: ~0.66x at 50% (tight & clean), ~1.55x at 100% (rich punch, never muddy)
                double vbScale = curVbass_ * (1.10 + 0.45 * curVbass_);
                vbAdd = vbass_.processMono(0.5 * (l + r)) * vbScale;
            } else if (vbassActive_ && targetVbass_ == 0.0) {
                vbass_.reset();
                vbassActive_ = false;
            }

            // 1.5 Excursion-aware adaptive 4th-order TPT SVF sliding HPF
            l = hpfL_.process(l);
            r = hpfR_.process(r);

            // 2. Minimum-phase double-precision Vicanek Matched-Z / RBJ IIR biquad chain (18 ms crossfade)
            if (xfadePos_ < xfadeLen_) {
                double oldL = l, oldR = r;
                banks_[prevBank_].process(oldL, oldR);
                banks_[activeBank_].process(l, r);
                double t = (double)xfadePos_ / (double)xfadeLen_;
                double a = 0.5 * (1.0 - std::cos(kPi * t));
                l = oldL + a * (l - oldL);
                r = oldR + a * (r - oldR);
                xfadePos_++;
                if (xfadePos_ >= xfadeLen_ && hasPendingEq_) {
                    int nextBank = 1 - activeBank_;
                    banks_[nextBank].build(fs_, pendingEqParams_);
                    banks_[nextBank].reset();
                    prevBank_ = activeBank_;
                    activeBank_ = nextBank;
                    xfadePos_ = 0;
                    hasPendingEq_ = false;
                }
            } else {
                banks_[activeBank_].process(l, r);
            }

            // Inject synthesized 108-220 Hz punch harmonics after HPF/speaker EQ
            l += vbAdd;
            r += vbAdd;

            // 3. Band-limited landscape M/S stereo widener (auto-retracted in portrait, click-free crossfade)
            double targetWideMix = (targetWidth_ > 1e-4 || curWidth_ > 5e-3) ? 1.0 : 0.0;
            if (targetWideMix > 0.5 && wideMix_ < 1e-4) widener_.reset();
            wideMix_ = targetWideMix + smoothCoef_ * (wideMix_ - targetWideMix);
            if (wideMix_ > 1e-4) {
                double wl = l, wr = r;
                widener_.process(wl, wr, curWidth_);
                l += wideMix_ * (wl - l);
                r += wideMix_ * (wr - r);
            } else if (targetWideMix == 0.0) {
                wideMix_ = 0.0;
            }

            // 4. Phase-coherent LR4 5-band soft-knee MBC (click-free crossfade) + independent dynamic De-Esser
            double targetMbcMix = mbcEnabled_ ? 1.0 : 0.0;
            mbcMix_ = targetMbcMix + smoothCoef_ * (mbcMix_ - targetMbcMix);
            if (mbcMix_ > 1e-4 && mbc_.numBands > 0) {
                double ml = l, mr = r;
                mbc_.process(ml, mr);
                l += mbcMix_ * (ml - l);
                r += mbcMix_ * (mr - r);
            } else if (!mbcEnabled_) {
                mbcMix_ = 0.0;
            }
            if (deEsserEnabled_) {
                deEsser_.process(l, r);
            }

            // 5. 1.5 ms look-ahead stereo-linked true-peak limiter + soft clipper
            if (limEnabled_) {
                limiter_.process(l, r);
            } else {
                l = LookAheadLimiter::softClip(l);
                r = LookAheadLimiter::softClip(r);
            }

            if (!std::isfinite(l) || !std::isfinite(r)) {
                reset();
                l = alignedDryL;
                r = alignedDryR;
            }

            double outL = alignedDryL + curWet_ * (l - alignedDryL);
            double outR = alignedDryR + curWet_ * (r - alignedDryR);
            out[i * 2] = (float)outL;
            out[i * 2 + 1] = (float)outR;
        }
    }

private:
    double fs_ = 48000.0;
    double smoothCoef_ = 0.9986;
    double widthCoef_ = 0.9993;
    int xfadeLen_ = 864;
    int xfadePos_ = 864;
    int activeBank_ = 0;
    int prevBank_ = 0;

    bool hasParams_ = false;
    bool hasPendingEq_ = false;
    bool wasBypassed_ = false;
    bool vbassActive_ = false;
    bool mbcEnabled_ = false;
    bool deEsserEnabled_ = false;
    bool limEnabled_ = true;
    SpkEqParamBlock lastParams_ = {};
    SpkEqParamBlock pendingEqParams_ = {};

    double dryBufL_[kMaxLookahead] = {};
    double dryBufR_[kMaxLookahead] = {};
    int dryPos_ = 0;

    double targetWet_ = 0.0, curWet_ = 0.0;
    double targetInL_ = 1.0, curInL_ = 1.0;
    double targetInR_ = 1.0, curInR_ = 1.0;
    double targetVbass_ = 0.0, curVbass_ = 0.0;
    double targetWidth_ = 0.0, curWidth_ = 0.0;
    double wideMix_ = 0.0;
    double mbcMix_ = 0.0;

    AdaptiveHpf hpfL_, hpfR_;
    EqBank banks_[2];
    VirtualBass vbass_;
    StereoWidener widener_;
    MultibandComp mbc_;
    DynamicDeEsser deEsser_;
    LookAheadLimiter limiter_;
};

} // namespace spkeq

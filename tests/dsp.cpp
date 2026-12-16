#include "spkeq_dsp.hpp"
#include <cassert>
#include <cstdio>
#include <chrono>
using namespace spkeq;
int main(){
    for(int rate : {44100,48000,96000,192000,384000}) {
        LookAheadLimiter lim;
        lim.init(rate);
        int first=-1;
        for(int n=0;n<rate/10;n++){
            double x=n==0?.2:0, y=x*.5;
            lim.process(x,y);
            if(x && first<0)first=n;
            assert(std::abs(x-2*y)<1e-12);
        }
        printf("%d Hz impulse delay %d frames\n",rate,first);
        assert(first==std::llround(rate*.0015));
        for(int n=0;n<rate/10;n++){
            double x=4*std::sin(2*kPi*n*.21), y=-x;
            lim.process(x,y);
            assert(std::isfinite(x)&&std::abs(x)<=.98628&&x==-y);
        }
    }
    double sum=0,worst=0;
    int count=0;
    for(int f=1000;f<=20000;f+=250)for(int phase=0;phase<16;++phase) {
        double h[16]={}, peak=0,ref=0;
        auto sine=[=](double n){return sin(2*kPi*f*n/48000.+phase*kPi/16);};
        for(int i=0;i<256;i++){
            double t=LookAheadLimiter::truePeak4x(h,sine(i));
            if(i>=16){
                peak=std::max(peak,t);
                for(int j=0;j<64;j++)ref=std::max(ref,std::abs(sine(i-8+j/64.)));
            }
        }
        double error=std::abs(linToDb(peak/ref));
        sum+=error; worst=std::max(worst,error);count++;
    }
    printf("%d cases vs 64x analytic sine: mean abs %.5f dB, worst %.5f dB\n",count,sum/count,worst);
    auto start=std::chrono::steady_clock::now();
    LookAheadLimiter lim;
    lim.init(48000);
    double acc=0;
    for(int i=0;i<480000;i++){
        double l=std::sin(i*.45),r=std::sin(i*.9);
        lim.process(l,r); acc+=l+r;
    }
    printf("desktop limiter 10s: %.1f ms checksum %f\n",std::chrono::duration<double,std::milli>(std::chrono::steady_clock::now()-start).count(),acc);

    // v4.0.9 DSP regression tests:
    auto signBlock = [](SpkEqParamBlock& p) {
        p.magic = SPKEQ_PARAM_MAGIC;
        p.version = SPKEQ_PARAM_VERSION;
        p.checksum = spkeq_fnv1a32(&p, (uint32_t)(sizeof(SpkEqParamBlock) - sizeof(uint32_t)));
    };

    // 1) Independent SPKEQ_FLAG_DEESSER toggle
    {
        SpkEqParamBlock p{};
        p.flags = SPKEQ_FLAG_ENABLED | SPKEQ_FLAG_MBC; // MBC on, De-Esser OFF
        p.mbcCount = 1;
        p.mbc[0] = {24000.f, -2.f, 1.5f, 10.f, 80.f, 6.f, 0.f, 0.f};
        signBlock(p);
        SpkEqEngine dspOff, dspOn;
        dspOff.prepare(48000);
        dspOn.prepare(48000);
        dspOff.applyParams(p, true);
        p.flags |= SPKEQ_FLAG_DEESSER;
        signBlock(p);
        dspOn.applyParams(p, true);
        double rmsOff = 0, rmsOn = 0;
        const int N = 4800;
        for (int n = 0; n < N; ++n) {
            float s = static_cast<float>(0.707 * std::sin(2.0 * kPi * 6500.0 * n / 48000.0));
            float bufOff[2] = {s, s}, bufOn[2] = {s, s};
            dspOff.processStereo(bufOff, bufOff, 1);
            dspOn.processStereo(bufOn, bufOn, 1);
            if (n >= 2400) {
                rmsOff += bufOff[0] * bufOff[0];
                rmsOn += bufOn[0] * bufOn[0];
            }
        }
        double diffDb = 10.0 * std::log10((rmsOn + 1e-18) / (rmsOff + 1e-18));
        printf("De-Esser 6.5kHz -3dBFS delta (ON vs OFF): %.2f dB\n", diffDb);
        assert(diffDb < -1.5);
    }

    // 2) Limiter OFF->ON reset: no stale burst leakage
    {
        SpkEqParamBlock p{};
        p.flags = SPKEQ_FLAG_ENABLED | SPKEQ_FLAG_LIMITER;
        p.limThresholdDb = -3.f; p.limRatio = 16.f; p.limAttackMs = 1.5f; p.limReleaseMs = 50.f;
        signBlock(p);
        SpkEqEngine dsp;
        dsp.prepare(48000);
        dsp.applyParams(p, true);
        for (int n = 0; n < 200; ++n) { float b[2] = {0.8f, -0.8f}; dsp.processStereo(b, b, 1); }
        p.flags = SPKEQ_FLAG_ENABLED;
        p.seq = 2;
        signBlock(p);
        dsp.applyParams(p, false);
        for (int n = 0; n < 2000; ++n) { float b[2] = {0.f, 0.f}; dsp.processStereo(b, b, 1); }
        p.flags = SPKEQ_FLAG_ENABLED | SPKEQ_FLAG_LIMITER;
        p.seq = 3;
        signBlock(p);
        dsp.applyParams(p, false);
        double maxLeak = 0.0;
        for (int n = 0; n < 200; ++n) {
            float b[2] = {0.f, 0.f};
            dsp.processStereo(b, b, 1);
            maxLeak = std::max(maxLeak, std::max(std::abs((double)b[0]), std::abs((double)b[1])));
        }
        printf("Limiter toggle max stale leak: %.2e\n", maxLeak);
        assert(maxLeak < 1e-5);
    }

    // 3) Wet/dry crossfade delay alignment: zero comb dip at 333 Hz (half-wavelength of 1.5ms)
    {
        SpkEqParamBlock p{};
        p.flags = SPKEQ_FLAG_ENABLED | SPKEQ_FLAG_LIMITER;
        p.limThresholdDb = -1.f; p.limRatio = 16.f; p.limAttackMs = 1.5f; p.limReleaseMs = 50.f;
        signBlock(p);
        SpkEqEngine dsp;
        dsp.prepare(48000);
        dsp.applyParams(p, true);
        for (int n = 0; n < 1000; ++n) {
            float s = static_cast<float>(0.25 * std::sin(2.0 * kPi * 333.333 * n / 48000.0));
            float b[2] = {s, s};
            dsp.processStereo(b, b, 1);
        }
        // Fade from active -> bypass (wet -> dry): wet and alignedDry are both in-phase at 72-frame delay
        p.flags = SPKEQ_FLAG_LIMITER;
        p.seq = 2;
        signBlock(p);
        dsp.applyParams(p, false);
        double minPeak = 1.0;
        for (int blk = 0; blk < 16; ++blk) {
            double blkPeak = 0.0;
            for (int k = 0; k < 144; ++k) {
                int n = 1000 + blk * 144 + k;
                float s = static_cast<float>(0.25 * std::sin(2.0 * kPi * 333.333 * n / 48000.0));
                float b[2] = {s, s};
                dsp.processStereo(b, b, 1);
                blkPeak = std::max(blkPeak, std::abs((double)b[0]));
            }
            minPeak = std::min(minPeak, blkPeak);
        }
        double dipDb = 20.0 * std::log10(minPeak / 0.25);
        printf("Crossfade 333Hz worst dip (aligned): %.3f dB\n", dipDb);
        assert(dipDb > -0.5);
    }

    // 4) AdaptiveHpf 0 <-> 115 Hz click-free transition
    {
        AdaptiveHpf hpf;
        hpf.init(48000);
        hpf.configure(0.0f, true);
        double prev = 0.0, maxStep = 0.0;
        for (int n = 0; n < 600; ++n) {
            double x = 0.3 + 0.2 * std::sin(2.0 * kPi * 40.0 * n / 48000.0);
            if (n == 200) hpf.configure(115.0f, false);
            if (n == 400) hpf.configure(0.0f, false);
            double y = hpf.process(x);
            if (n > 0) maxStep = std::max(maxStep, std::abs(y - prev));
            prev = y;
        }
        printf("AdaptiveHpf 0<->115Hz max sample jump: %.5f\n", maxStep);
        assert(maxStep < 0.02);
    }

    // 5) Long bypass fade past 1e-5 (>220 ms): zero 1.5 ms latency time-jump
    {
        SpkEqParamBlock p{};
        p.flags = SPKEQ_FLAG_ENABLED | SPKEQ_FLAG_LIMITER;
        p.limThresholdDb = -1.f; p.limRatio = 16.f; p.limAttackMs = 1.5f; p.limReleaseMs = 50.f;
        signBlock(p);
        SpkEqEngine dsp;
        dsp.prepare(48000);
        dsp.applyParams(p, true);
        double prev = 0.0, maxStep = 0.0;
        for (int n = 0; n < 13000; ++n) {
            if (n == 1000) {
                p.flags = SPKEQ_FLAG_LIMITER;
                p.seq = 2;
                signBlock(p);
                dsp.applyParams(p, false);
            }
            float s = static_cast<float>(0.3 * std::sin(2.0 * kPi * 1000.0 * n / 48000.0));
            float b[2] = {s, s};
            dsp.processStereo(b, b, 1);
            if (n > 1000) maxStep = std::max(maxStep, std::abs((double)b[0] - prev));
            prev = b[0];
        }
        printf("Long bypass fade (>220ms) max step: %.5f\n", maxStep);
        assert(maxStep < 0.06);
    }

    // 6) StereoWidener landscape <-> portrait transition: zero +-171deg click
    {
        SpkEqParamBlock p{};
        p.flags = SPKEQ_FLAG_ENABLED | SPKEQ_FLAG_LANDSCAPE | SPKEQ_FLAG_LIMITER;
        p.widthAmount = 0.6f;
        p.limThresholdDb = -1.f; p.limRatio = 16.f; p.limAttackMs = 1.5f; p.limReleaseMs = 50.f;
        signBlock(p);
        SpkEqEngine dsp;
        dsp.prepare(48000);
        dsp.applyParams(p, true);
        double prev = 0.0, maxStep = 0.0;
        for (int n = 0; n < 16000; ++n) {
            if (n == 2000) {
                p.flags = SPKEQ_FLAG_ENABLED | SPKEQ_FLAG_LIMITER; // portrait: width -> 0
                p.seq = 2;
                signBlock(p);
                dsp.applyParams(p, false);
            }
            float sL = static_cast<float>(0.35 * std::sin(2.0 * kPi * 360.0 * n / 48000.0));
            float sR = static_cast<float>(0.35 * std::cos(2.0 * kPi * 360.0 * n / 48000.0));
            float b[2] = {sL, sR};
            dsp.processStereo(b, b, 1);
            if (n > 2000) maxStep = std::max(maxStep, std::abs((double)b[0] - prev));
            prev = b[0];
        }
        printf("StereoWidener 360Hz retract max step: %.5f\n", maxStep);
        assert(maxStep < 0.04);
    }

    // 7) MultibandComp rebuilds crossovers on sample-rate change
    {
        SpkEqParamBlock p{};
        p.flags = SPKEQ_FLAG_ENABLED | SPKEQ_FLAG_MBC;
        p.mbcCount = 2;
        p.mbc[0] = {1000.f, -20.f, 1.0f, 10.f, 80.f, 6.f, 0.f, 0.f};
        p.mbc[1] = {24000.f, -20.f, 1.0f, 10.f, 80.f, 6.f, 0.f, 0.f};
        signBlock(p);
        SpkEqEngine dsp;
        dsp.prepare(48000);
        dsp.applyParams(p, true);
        dsp.prepare(96000);
        // Verify unity pass-through with ratio=1.0 after fs change (flat sum of LR4 bands)
        double err = 0.0;
        for (int n = 0; n < 4000; ++n) {
            float s = static_cast<float>(0.25 * std::sin(2.0 * kPi * 1000.0 * n / 96000.0));
            float b[2] = {s, s};
            dsp.processStereo(b, b, 1);
            if (n >= 2000) err = std::max(err, std::abs((double)b[0]));
        }
        assert(std::abs(err - 0.25) < 0.02);
    }

    // 8) NaN parameter block rejected cleanly
    {
        SpkEqParamBlock p{};
        p.flags = SPKEQ_FLAG_ENABLED;
        p.inputGainDbL = std::nanf("");
        signBlock(p);
        assert(!spkeq_validate_params(&p));
    }

#ifdef REGRESSION
    assert(worst<.9 && sum/count<.08);
#endif
}

#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <dlfcn.h>
#include <mutex>

// Android legacy effect ABI, arm64. The donor exports AELI, not an IEffect.
class VoiceEngine {
  struct Id {
    uint32_t low;
    uint16_t mid, hi, seq;
    uint8_t node[6];
  };
  struct Buffer {
    size_t frames;
    void *data;
  };
  struct Config {
    Buffer buffer;
    uint32_t rate, mask;
    void *provider[3];
    uint8_t format, access;
    uint16_t fields;
  };
  static_assert(sizeof(Config) == 56);
  struct Effect;
  using Handle = Effect **;
  struct Effect {
    int (*process)(Handle, Buffer *, Buffer *);
    int (*command)(Handle, unsigned, unsigned, void *, unsigned *, void *);
  };
  struct Library {
    uint32_t tag, version;
    const char *name, *vendor;
    int (*create)(Id *, int, int, Handle *);
    int (*release)(Handle);
  };
  Library *lib = nullptr;
  Handle handle = nullptr;
  int factor = 1, phase = 0;
  // Two polyphase lowpass filters for the 96/192 kHz mixer.
  static constexpr int taps = 81;
  float coeff[taps]{}, down[2][taps]{}, up[2][taps]{};
  float input[4096], output[4096];
  int di = 0, ui = 0;
  bool command(unsigned id, void *data = nullptr, unsigned size = 0) {
    int result = -1;
    unsigned len = 4;
    return (*handle)->command(handle, id, size, data, &len, &result) == 0 &&
           result == 0;
  }

public:
  ~VoiceEngine() { close(); }
  void close() {
    if (handle) {
      lib->release(handle);
      handle = nullptr;
    }
  }
  void reset() {
    phase = di = ui = 0;
    for (auto &a : down)
      std::fill_n(a, taps, 0.f);
    for (auto &a : up)
      std::fill_n(a, taps, 0.f);
    if (handle)
      (void)command(2); // EFFECT_CMD_RESET
  }
  bool prepare(int rate) {
    close();
    if (rate != 44100 && rate != 48000 && rate != 96000 && rate != 192000)
      return false;
    static std::mutex dlMu;
    static void *so = nullptr;
    {
      std::lock_guard<std::mutex> lk(dlMu);
      if (!so)
        so = dlopen("/vendor/lib64/soundfx/libswvqe.so", RTLD_NOW | RTLD_LOCAL);
    }
    if (!so)
      return false;
    lib = static_cast<Library *>(dlsym(so, "AELI"));
    Id id = {0x64a0f614,
             0x7fa4,
             0x48b8,
             0xb081,
             {0xd5, 0x9d, 0xc9, 0x54, 0x61, 0x6f}};
    if (!lib || lib->create(&id, 0, 0, &handle) || !handle)
      return false;
    factor = rate > 48000 ? rate / 48000 : 1;
    Config cfg[2] = {};
    for (auto &c : cfg) {
      c.rate = rate / factor;
      c.mask = 3;
      c.format = 5;
      c.fields = 0x3f;
    }
    cfg[0].access = 1;
    if (!command(0) || !command(1, cfg, sizeof cfg) || !command(3)) {
      close();
      return false;
    }
    phase = di = ui = 0;
    for (auto &a : down)
      std::fill_n(a, taps, 0.f);
    for (auto &a : up)
      std::fill_n(a, taps, 0.f);
    double sum = 0;
    for (int i = 0; i < taps; i++) {
      int x = i - taps / 2;
      double f = 0.8 / factor;
      double w = 0.5 - 0.5 * cos(2 * M_PI * i / (taps - 1));
      sum += coeff[i] = w * (x ? sin(M_PI * f * x) / (M_PI * x) : f);
    }
    for (auto &h : coeff)
      h /= sum;
    return true;
  }
  bool process(float *data, int frames) {
    if (!handle || frames < 1 || frames > 2048)
      return false;
    bool badInput = false;
    for (int i = 0; i < 2 * frames; i++) {
      if (!std::isfinite(data[i])) {
        data[i] = 0.f;
        badInput = true;
      }
    }
    if (badInput)
      reset();
    int n = 0;
    if (factor == 1) {
      n = frames;
      std::copy_n(data, 2 * n, input);
    } else {
      int pos = phase;
      for (int i = 0; i < frames; i++) {
        for (int c = 0; c < 2; c++)
          down[c][di] = data[2 * i + c];
        if (pos == 0) {
          for (int c = 0; c < 2; c++) {
            float y = 0;
            for (int j = 0; j < taps; j++)
              y += coeff[j] * down[c][(di + taps - j) % taps];
            input[2 * n + c] = y;
          }
          n++;
        }
        di = (di + 1) % taps;
        pos = (pos + 1) % factor;
      }
    }
    Buffer in{size_t(n), input}, out{size_t(n), output};
    if (n && (*handle)->process(handle, &in, &out))
      return false;
    for (int i = 0; i < 2 * n; i++) {
      if (!std::isfinite(output[i])) {
        reset();
        return false;
      }
    }
    if (factor == 1)
      std::copy_n(output, 2 * n, data);
    else {
      int k = 0;
      for (int i = 0; i < frames; i++) {
        if (!phase) {
          ui = (ui + 1) % taps;
          for (int c = 0; c < 2; c++)
            up[c][ui] = output[2 * k + c];
          k++;
        }
        for (int c = 0; c < 2; c++) {
          float y = 0;
          for (int j = phase; j < taps; j += factor)
            y += coeff[j] * up[c][(ui + taps - j / factor) % taps];
          data[2 * i + c] = y * factor;
        }
        phase = (phase + 1) % factor;
      }
    }
    for (int i = 0; i < 2 * frames; i++)
      data[i] = std::clamp(data[i], -1.f, 1.f);
    return true;
  }
};

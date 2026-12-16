// Isolated playback DSP test. No microphone, audio track or Binder session.
#include "../src/native/vqe.hpp"
#include <cassert>
#include <cstdio>
#include <cstdlib>
int main(int argc, char **argv) {
  if (argc == 2) {
    VoiceEngine engine;
    assert(engine.prepare(48000));
    FILE *f = fopen(argv[1], "rb");
    assert(f);
    float b[1920];
    while (fread(b, sizeof(float), 1920, f) == 1920) {
      assert(engine.process(b, 960));
      assert(fwrite(b, sizeof(float), 1920, stdout) == 1920);
    }
    fclose(f);
    return 0;
  }
  for (int rate : {44100, 48000, 96000, 192000}) {
    VoiceEngine engine;
    assert(engine.prepare(rate));
    double in = 0, out = 0;
    float b[4096];
    unsigned seed = 37;
    for (int i = 0; i < 600; i++) {
      int frames = i % 2 ? 957 : 961;
      for (int j = 0; j < frames; j++) {
        seed = 1664525 * seed + 1013904223;
        float v = (float(seed) / 4294967296.f - .5f) * .06f;
        b[j * 2] = b[j * 2 + 1] = v;
        if (i >= 300)
          in += v * v;
      }
      assert(engine.process(b, frames));
      for (int j = 0; j < frames * 2; j++) {
        assert(std::isfinite(b[j]) && fabs(b[j]) <= 1);
        if (i >= 300)
          out += .5 * b[j] * b[j];
      }
    }
    printf("rate=%d noise delta %.2f dB\n", rate, 10 * log10(out / in));
    fflush(stdout);
    assert(out < in * .5 && out > 0);
  }
}

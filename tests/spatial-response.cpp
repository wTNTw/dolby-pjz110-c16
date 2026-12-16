// PJZ110 ColorOS 17, audio effect AIDL V2. Standalone test process only.
// Local binder, private queues, synthetic PCM only. No AudioTrack or recording.
// Compile with assertions enabled. The process exits after closing the effect.
#ifdef NDEBUG
#error This test requires assertions
#endif
#include <android/binder_ibinder.h>
#include <android/binder_parcel.h>
#include <dlfcn.h>
#include <initializer_list>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#define CHECK(x)                                                               \
  do {                                                                         \
    int status = (x);                                                          \
    if (status) {                                                              \
      printf("%s failed %d\n", #x, status);                                    \
      _exit(1);                                                                \
    }                                                                          \
  } while (0)
struct Uuid {
  uint32_t low, mid, high, seq;
  uint8_t *start, *end, *cap;
};
struct Instance {
  void *ptr, *control;
};
static AIBinder *effect;
static AParcel *in, *out;
static void begin() { CHECK(AIBinder_prepareTransaction(effect, &in)); }
static void send(int code) {
  CHECK(AIBinder_transact(effect, code, &in, &out, 0));
  AStatus *s = nullptr;
  CHECK(AParcel_readStatusHeader(out, &s));
  if (!AStatus_isOk(s)) {
    printf("tx%d: %s\n", code, AStatus_getDescription(s));
    _exit(3);
  }
  AStatus_delete(s);
}
static void w(int v) { CHECK(AParcel_writeInt32(in, v)); }
static int r() {
  int v;
  CHECK(AParcel_readInt32(out, &v));
  return v;
}
static int start() {
  w(1);
  int pos = AParcel_getDataPosition(in);
  w(0);
  return pos;
}
static void finish(int pos) {
  int end = AParcel_getDataPosition(in);
  CHECK(AParcel_setDataPosition(in, pos));
  w(end - pos);
  CHECK(AParcel_setDataPosition(in, end));
}
static const int frames = 960;
#include <assert.h>
#include <linux/futex.h>
#include <math.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
static int64_t r64() {
  int64_t v;
  CHECK(AParcel_readInt64(out, &v));
  return v;
}
struct Queue {
  uint64_t *rd, *wr, len;
  uint8_t *data;
  uint32_t *event;
  void init() {
    assert(r() == 1);
    int p = AParcel_getDataPosition(out);
    int size = r(), n = r();
    assert(n == 3 || n == 4);
    int idx[4] = {};
    int64_t extent[4] = {};
    for (int i = 0; i < n; i++) {
      assert(r() == 1);
      assert(r() == 20);
      assert(r() == 0);
      idx[i] = r();
      extent[i] = r64();
    }
    assert(r() == 1);
    int h = AParcel_getDataPosition(out);
    int span = r();
    assert(r() == 1);
    int fd;
    CHECK(AParcel_readParcelFileDescriptor(out, &fd));
    CHECK(AParcel_setDataPosition(out, h + span));
    int quantum = r();
    assert(r() == 1);
    int64_t bytes = lseek(fd, 0, SEEK_END);
    for (int i = 0; i < n; i++)
      assert(idx[i] >= 0 && extent[i] > 0 && extent[i] <= bytes - idx[i]);
    auto m = (uint8_t *)mmap(nullptr, bytes, PROT_READ | PROT_WRITE, MAP_SHARED,
                             fd, 0);
    assert(m != MAP_FAILED);
    close(fd);
    rd = (uint64_t *)(m + idx[0]);
    wr = (uint64_t *)(m + idx[1]);
    data = m + idx[2];
    len = extent[2];
    event = n == 4 ? (uint32_t *)(m + idx[3]) : nullptr;
    printf("queue q=%d len=%lu event=%d\n", quantum, len, n == 4);
    CHECK(AParcel_setDataPosition(out, p + size));
  }
  void write(const void *from, size_t bytes) {
    auto pos = __atomic_load_n(wr, __ATOMIC_ACQUIRE);
    assert(bytes <= len && pos == __atomic_load_n(rd, __ATOMIC_ACQUIRE));
    size_t first = len - pos % len;
    if (first > bytes)
      first = bytes;
    memcpy(data + pos % len, from, first);
    memcpy(data, (const char *)from + first, bytes - first);
    __atomic_store_n(wr, pos + bytes, __ATOMIC_RELEASE);
  }
  void read(void *dst, size_t bytes) {
    auto pos = __atomic_load_n(rd, __ATOMIC_ACQUIRE);
    for (int i = 0; __atomic_load_n(wr, __ATOMIC_ACQUIRE) - pos < bytes; i++) {
      if (i >= 3000) {
        puts("timeout");
        _exit(4);
      }
      usleep(100);
    }
    assert(bytes <= len);
    size_t first = len - pos % len;
    if (first > bytes)
      first = bytes;
    memcpy(dst, data + pos % len, first);
    memcpy((char *)dst + first, data, bytes - first);
    __atomic_store_n(rd, pos + bytes, __ATOMIC_RELEASE);
  }
  void wake(int bits) {
    assert(event);
    __atomic_fetch_or(event, bits, __ATOMIC_RELEASE);
    syscall(SYS_futex, event, FUTEX_WAKE, 1, nullptr, nullptr, 0);
  }
};

static void config(int mask) {
  int c = start(), b = start();
  w(48000);
  w(1);
  w(3);
  w(mask);
  int f = start();
  w(1);
  w(4);
  CHECK(AParcel_writeString(in, "", 0));
  finish(f);
  finish(b);
  w(1);
  w(4);
  CHECK(AParcel_writeInt64(in, frames));
  finish(c);
}
int main(int argc, char **argv) {
  setbuf(stdout, nullptr);
  bool track = argc == 3 && !strcmp(argv[2], "track");
  if ((track && strcmp(argv[1], "dolby")) || (!track && argc != 2) ||
      (strcmp(argv[1], "dolby") && strcmp(argv[1], "oplus"))) {
    puts("Expected dolby [track] or oplus");
    return 2;
  }
  bool oplus = !strcmp(argv[1], "oplus");
  void *lib = dlopen(oplus ? "/odm/lib64/soundfx/libOplusSpatializerAidl_DKY.so"
                           : "/vendor/lib64/soundfx/libswspatializeraidl.so",
                     RTLD_NOW);
  if (!lib) {
    puts(dlerror());
    return 1;
  }
  auto create = (int (*)(Uuid *, Instance *))dlsym(lib, "createEffect");
  const char *stockWriter =
      "_ZN4aidl7android8hardware5audio6effect7IEffect13writeToParcelEP7AParcelR"
      "KNSt6__ndk110shared_ptrIS4_EE";
  auto serialize = (int (*)(AParcel *, Instance *))dlsym(
      lib, oplus ? stockWriter
                 : "_ZN4aidl7android8hardware5audio6effect7IEffect13writeToParc"
                   "elEP7AParcelRKNSt3__110shared_ptrIS4_EE");
  if (!create || !serialize) {
    puts("Effect ABI unavailable");
    return 2;
  }
  uint8_t node[] = {0x06, 0xa1, 0x69, 0x8d, 0x6c, 0x8f};
  Uuid uuid = {0xccd4cf09, 0xa79d, 0x46c2, 0x9aae, node, node + 6, node + 6};
  uint8_t stock[] = {0x81, 0x68, 0x4c, 0xe9, 0x2d, 0x50, 0xa6, 0x37};
  if (oplus)
    uuid = {0xde4d6aaf, 0x4e9d,    0x473d,   0x8168,
            stock + 2,  stock + 8, stock + 8};
  Instance inst = {};
  CHECK(create(&uuid, &inst));
  puts("created");
  AParcel *parcel = AParcel_create();
  CHECK(serialize(parcel, &inst));
  CHECK(AParcel_setDataPosition(parcel, 0));
  AIBinder *binder = nullptr;
  CHECK(AParcel_readStrongBinder(parcel, &binder));
  assert(binder && !AIBinder_isRemote(binder));
  effect = binder;
  printf("pid=%d\n", getpid());
  begin();
  send(5);
  printf("state=%d\n", r());
  begin();
  int common = start();
  w(-1);
  w(0);
  config(0x2d63f);
  config(3);
  finish(common);
  w(0);
  send(1);
  printf("opened size=%d\n", AParcel_getDataSize(out));
  assert(r() == 1);
  r();
  Queue status, input, output;
  status.init();
  input.init();
  output.init();
  {
    begin();
    w(1);
    w(1);
    w(1);
    int device = start();
    w(136);
    CHECK(AParcel_writeString(in, "bt-a2dp", 7));
    finish(device);
    send(6);
  }
  begin();
  w(0);
  send(4);
  puts("started");
  constexpr int blocks = 16, samples = blocks * frames * 2;
  static float response[12][samples];
  const char *names[] = {"FL", "FR", "FC",  "LFE", "BL",  "BR",
                         "SL", "SR", "TFL", "TFR", "TBL", "TBR"};
  // Dolby uses effect_param_t inside VendorExtension.defaultExt.
  // Legacy effect_spatializer.h IDs: mode=3, head-to-stage=6.
  auto pose = [](float yaw, bool mode = false) {
    begin();
    w(1);
    w(6);
    w(1);
    w(0);
    int vendor = start();
    w(1);
    w(1);
    int size = AParcel_getDataPosition(in);
    w(0);
    constexpr char name[] = "android.hardware.audio.effect.DefaultExtension";
    CHECK(AParcel_writeString(in, name, sizeof(name) - 1));
    int ext = AParcel_getDataPosition(in);
    w(0);
    w(mode ? 17 : 40);
    w(0);
    w(4);
    w(mode ? 1 : 24);
    w(mode ? 3 : 6);
    // Byte mode RELATIVE_WORLD=2 with parcel alignment, or six floats.
    if (mode)
      w(2);
    else
      for (int j = 0; j < 6; j++)
        CHECK(AParcel_writeFloat(in, j == 5 ? yaw : 0.f));
    finish(ext);
    int end = AParcel_getDataPosition(in);
    CHECK(AParcel_setDataPosition(in, size));
    w(end - size - 4);
    CHECK(AParcel_setDataPosition(in, end));
    finish(vendor);
    send(6);
  };
  if (track)
    pose(0, true);
  const int angles[] = {0, 45, -45, 0};
  double ild[4] = {};
  for (int step = 0; step < (track ? 4 : 1); step++) {
    for (int ch = -1; ch < 12; ch++) {
      if (track && ch >= 0 && ch != 2)
        continue;
      double e[2] = {}, peak[2] = {};
      int pos[2] = {};
      for (int i = 0; i < (ch < 0 ? 60 : blocks); i++) {
        float src[frames * 12] = {}, dst[frames * 2];
        if (i == 0 && ch >= 0)
          src[ch] = 0.0625f;
        if (track)
          pose(angles[step] * 0.01745329252f);
        input.write(src, sizeof src);
        status.wake(1 << 11);
        int reply[3];
        status.read(reply, 12);
        status.wake(1);
        if (reply[0] || reply[1] != frames * 12 || reply[2] != frames * 2)
          _exit(5);
        output.read(dst, sizeof dst);
        if (ch < 0)
          continue;
        memcpy(response[ch] + i * frames * 2, dst, sizeof dst);
        for (int j = 0; j < frames * 2; j++) {
          if (!isfinite(dst[j]))
            _exit(6);
          int k = j % 2;
          e[k] += dst[j] * dst[j];
          if (fabs(dst[j]) > peak[k]) {
            peak[k] = fabs(dst[j]);
            pos[k] = i * frames + j / 2;
          }
        }
      }
      // The stock instance defaults to a stereo music path. Do not apply the
      // Dolby 7.1.4 checks to the other ten inputs in that mode.
      if (ch >= 0 && (!oplus || ch < 2)) {
        assert(e[0] > 0 && e[1] > 0);
        if (track)
          ild[step] = 10 * log10(e[0] / e[1]);
        else if (ch == 2 || ch == 3)
          assert(fabs(10 * log10(e[0] / e[1])) < 1);
        else if (ch % 2)
          assert(e[1] > e[0]);
        else
          assert(e[0] > e[1]);
      }
      if (ch >= 0)
        printf("%s L=%.8g R=%.8g ILD=%.2f dB peaks=%d,%d\n", names[ch], e[0],
               e[1], 10 * log10(e[0] / e[1]), pos[0], pos[1]);
    }
  }
  bool pass = true;
  if (track) {
    pass = fabs(ild[0]) < 1 && ild[1] < -3 && ild[2] > 3 &&
           fabs(ild[3] - ild[0]) < 0.5;
    printf("POSE %s %.2f %.2f %.2f %.2f\n", pass ? "PASS" : "FAIL", ild[0],
           ild[1], ild[2], ild[3]);
  } else {
    auto corr = [&](int a, int b, int mirror) {
      double ab = 0, aa = 0, bb = 0;
      for (int j = 0; j < samples; j++) {
        double x = response[a][j], y = response[b][j ^ mirror];
        ab += x * y;
        aa += x * x;
        bb += y * y;
      }
      return ab / sqrt(aa * bb);
    };
    for (int i : {0, 4, 6, 8, 10})
      printf("%s mirror=%.5f direct=%.5f vsFL=%.5f\n", names[i],
             corr(i, i + 1, 1), corr(i, i + 1, 0), corr(i, 0, 0));
    if (!oplus)
      for (int i = 0; i < 12; i++)
        for (int j = 0; j < i; j++)
          assert(fabs(corr(i, j, 0)) < 0.999999);
    uint64_t hash = 14695981039346656037ULL;
    for (size_t j = 0; j < sizeof response; j++)
      hash = (hash ^ ((uint8_t *)response)[j]) * 1099511628211ULL;
    printf("fingerprint=%016lx\n", hash);
  }
  begin();
  w(1);
  send(4);
  begin();
  send(2);
  _exit(pass ? 0 : 7);
}

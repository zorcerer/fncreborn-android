// Periodic performance line in the log, for devices where no profiler can be
// attached (Android handhelds). Every fnc_perf_log seconds:
//   [FNC-PERF] 19.8 fps | mem 2310 MB | GPU Commands 97% cpu7 | Main Thread 64% cpu6 | ...
// fps is the game's own frame swaps; the threads are the ones that used the most
// CPU time since the last line, with the core each last ran on (on a phone
// chip that shows whether a busy thread sits on a slow core).

#include <rex/cvar.h>
#include <rex/logging.h>

// On by default on Android, where the log is the only way to see what a
// device is doing.
#if defined(__ANDROID__)
#define FNC_PERF_LOG_DEFAULT 10
#else
#define FNC_PERF_LOG_DEFAULT 0
#endif
REXCVAR_DEFINE_INT32(fnc_perf_log, FNC_PERF_LOG_DEFAULT, "Game",
                     "Seconds between [FNC-PERF] lines in the log (frame rate and the busiest "
                     "threads). 0 = off. Linux and Android only.");

#if defined(__linux__)

#include <algorithm>
#include <cctype>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

#include <dirent.h>
#include <unistd.h>

namespace fnc_fps {
bool SwapCount(uint64_t& count);  // src/fnc_fps_overlay.cpp
bool GpuCounters(uint64_t* out, uint32_t count);
}

namespace fnc_perf {
namespace {

struct ThreadSample {
  std::string name;
  uint64_t ticks = 0;  // user + system CPU time, in clock ticks
  int core = -1;
};

// One thread's line of /proc/self/task/<tid>/stat. The name is in parentheses
// and may itself contain spaces or parentheses, so the fields are counted from
// the last ')'.
bool ReadThread(const char* tid, ThreadSample& out) {
  char path[64];
  std::snprintf(path, sizeof(path), "/proc/self/task/%s/stat", tid);
  std::FILE* file = std::fopen(path, "r");
  if (!file) {
    return false;
  }
  char line[1024];
  size_t length = std::fread(line, 1, sizeof(line) - 1, file);
  std::fclose(file);
  line[length] = '\0';
  char* open = std::strchr(line, '(');
  char* close = std::strrchr(line, ')');
  if (!open || !close || close < open) {
    return false;
  }
  out.name.assign(open + 1, close);
  // After the name: state (field 3), ..., utime (14), stime (15), ..., processor (39).
  uint64_t utime = 0, stime = 0;
  int field = 2;
  for (char* token = std::strtok(close + 1, " "); token; token = std::strtok(nullptr, " ")) {
    ++field;
    if (field == 14) {
      utime = std::strtoull(token, nullptr, 10);
    } else if (field == 15) {
      stime = std::strtoull(token, nullptr, 10);
    } else if (field == 39) {
      out.core = std::atoi(token);
      break;
    }
  }
  out.ticks = utime + stime;
  return field >= 15;
}

uint64_t ResidentMegabytes() {
  std::FILE* file = std::fopen("/proc/self/statm", "r");
  if (!file) {
    return 0;
  }
  unsigned long long total = 0, resident = 0;
  int read = std::fscanf(file, "%llu %llu", &total, &resident);
  std::fclose(file);
  return read == 2 ? resident * uint64_t(sysconf(_SC_PAGESIZE)) >> 20 : 0;
}

// First number in a small /sys file, or -1 (Android lets an app read some of
// these and not others, depending on the device).
long long ReadNumber(const char* path) {
  std::FILE* file = std::fopen(path, "r");
  if (!file) {
    return -1;
  }
  long long value = -1;
  if (std::fscanf(file, "%lld", &value) != 1) {
    value = -1;
  }
  std::fclose(file);
  return value;
}

// CPU and GPU clocks: current against the highest the system allows right
// now, which a power saving or thermal limit lowers.
std::string DeviceClocks() {
  std::string text;
  for (int policy = 0; policy < 16; ++policy) {
    char path[96];
    std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpufreq/policy%d/scaling_cur_freq",
                  policy);
    long long current = ReadNumber(path);
    if (current < 0) {
      continue;
    }
    std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpufreq/policy%d/scaling_max_freq",
                  policy);
    long long allowed = ReadNumber(path);
    std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpufreq/policy%d/cpuinfo_max_freq",
                  policy);
    long long highest = ReadNumber(path);
    char item[96];
    std::snprintf(item, sizeof(item), "%scpu%d %.2f GHz (limit %.2f of %.2f)",
                  text.empty() ? "" : ", ", policy, current / 1e6, allowed / 1e6, highest / 1e6);
    text += item;
  }
  long long gpu_busy = ReadNumber("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage");
  long long gpu_clock = ReadNumber("/sys/class/kgsl/kgsl-3d0/gpuclk");
  long long gpu_max = ReadNumber("/sys/class/kgsl/kgsl-3d0/max_gpuclk");
  if (gpu_busy >= 0 || gpu_clock >= 0) {
    char item[96];
    std::snprintf(item, sizeof(item), "%sgpu %lld%% busy, %.0f MHz (limit %.0f)",
                  text.empty() ? "" : ", ", gpu_busy, gpu_clock / 1e6, gpu_max / 1e6);
    text += item;
  }
  return text;
}

// Temperatures: the hottest CPU and GPU thermal zones and the battery, in
// degrees Celsius. Zones are found once by their type; any that Android
// doesn't let the app read are left out.
std::string DeviceTemperatures() {
  static const auto zones = [] {
    std::vector<std::pair<bool, std::string>> found;  // is_gpu, temp path
    for (int zone = 0; zone < 128; ++zone) {
      char path[96];
      std::snprintf(path, sizeof(path), "/sys/class/thermal/thermal_zone%d/type", zone);
      std::FILE* file = std::fopen(path, "r");
      if (!file) {
        continue;
      }
      char type[64] = {};
      bool read = std::fgets(type, sizeof(type), file) != nullptr;
      std::fclose(file);
      if (!read) {
        continue;
      }
      std::string name(type);
      for (char& c : name) {
        c = char(std::tolower(static_cast<unsigned char>(c)));
      }
      bool cpu = name.rfind("cpu", 0) == 0 || name.find("cpuss") != std::string::npos;
      bool gpu = name.rfind("gpu", 0) == 0 || name.find("gpuss") != std::string::npos;
      if (cpu || gpu) {
        std::snprintf(path, sizeof(path), "/sys/class/thermal/thermal_zone%d/temp", zone);
        found.emplace_back(gpu, path);
      }
    }
    return found;
  }();
  double hottest[2] = {-1, -1};  // cpu, gpu
  for (const auto& [is_gpu, path] : zones) {
    long long raw = ReadNumber(path.c_str());
    // Millidegrees on most devices, degrees on a few; unused zones report 0.
    double celsius = raw > 1000 ? raw / 1000.0 : double(raw);
    if (celsius > 0 && celsius < 150 && celsius > hottest[is_gpu]) {
      hottest[is_gpu] = celsius;
    }
  }
  std::string text;
  const char* names[2] = {"cpu", "gpu"};
  for (int i = 0; i < 2; ++i) {
    if (hottest[i] >= 0) {
      text += fmt::format("{}{} {:.0f}°C", text.empty() ? "" : ", ", names[i], hottest[i]);
    }
  }
  long long battery = ReadNumber("/sys/class/power_supply/battery/temp");  // tenths
  if (battery > 0 && battery < 1000) {
    text += fmt::format("{}battery {:.0f}°C", text.empty() ? "" : ", ", battery / 10.0);
  }
  return text;
}

void Run(int interval_seconds) {
  const double ticks_per_second = double(sysconf(_SC_CLK_TCK));
  std::unordered_map<std::string, uint64_t> last_ticks;  // by thread id
  uint64_t last_swaps = 0;
  constexpr uint32_t kGpuCounters = 8;
  uint64_t last_gpu[kGpuCounters] = {};
  fnc_fps::GpuCounters(last_gpu, kGpuCounters);
  bool have_swaps = fnc_fps::SwapCount(last_swaps);
  auto last_time = std::chrono::steady_clock::now();

  for (;;) {
    std::this_thread::sleep_for(std::chrono::seconds(interval_seconds));
    auto now = std::chrono::steady_clock::now();
    double seconds = std::chrono::duration<double>(now - last_time).count();
    last_time = now;

    struct Busy {
      std::string name;
      double percent;
      int core;
    };
    std::vector<Busy> busy;
    std::unordered_map<std::string, uint64_t> ticks_now;
    if (DIR* tasks = opendir("/proc/self/task")) {
      while (dirent* entry = readdir(tasks)) {
        if (entry->d_name[0] < '0' || entry->d_name[0] > '9') {
          continue;
        }
        ThreadSample sample;
        if (!ReadThread(entry->d_name, sample)) {
          continue;
        }
        ticks_now[entry->d_name] = sample.ticks;
        auto previous = last_ticks.find(entry->d_name);
        uint64_t before = previous != last_ticks.end() ? previous->second : 0;
        if (sample.ticks > before) {
          busy.push_back({std::move(sample.name),
                          double(sample.ticks - before) / ticks_per_second / seconds * 100.0,
                          sample.core});
        }
      }
      closedir(tasks);
    }
    last_ticks = std::move(ticks_now);
    std::sort(busy.begin(), busy.end(),
              [](const Busy& a, const Busy& b) { return a.percent > b.percent; });

    std::string text;
    uint64_t swaps = 0;
    uint64_t frames_in_interval = 0;
    if (fnc_fps::SwapCount(swaps)) {
      if (have_swaps) {
        frames_in_interval = swaps - last_swaps;
        char fps[32];
        std::snprintf(fps, sizeof(fps), "%.1f fps | ", double(swaps - last_swaps) / seconds);
        text += fps;
      }
      last_swaps = swaps;
      have_swaps = true;
    }
    text += "mem " + std::to_string(ResidentMegabytes()) + " MB";
    // What the GPU backend did per frame: on a phone's tile-based GPU the
    // number of render passes matters more than the number of draws.
    uint64_t gpu[kGpuCounters];
    if (fnc_fps::GpuCounters(gpu, kGpuCounters)) {
      uint64_t frames = frames_in_interval ? frames_in_interval : 1;
      char item[240];
      std::snprintf(item, sizeof(item),
                    " | per frame: %.0f passes, %.0f draws, %.1f submits, %.1f resolves, "
                    "%.0f transfers | readbacks per frame: %.2f at once, %.2f a frame late, "
                    "%.2f skipped",
                    double(gpu[0] - last_gpu[0]) / frames, double(gpu[1] - last_gpu[1]) / frames,
                    double(gpu[2] - last_gpu[2]) / frames, double(gpu[3] - last_gpu[3]) / frames,
                    double(gpu[4] - last_gpu[4]) / frames, double(gpu[5] - last_gpu[5]) / frames,
                    double(gpu[6] - last_gpu[6]) / frames, double(gpu[7] - last_gpu[7]) / frames);
      text += item;
      std::memcpy(last_gpu, gpu, sizeof(gpu));
    }
    for (size_t i = 0; i < busy.size() && i < 8 && busy[i].percent >= 3.0; ++i) {
      char item[96];
      std::snprintf(item, sizeof(item), " | %s %.0f%% cpu%d", busy[i].name.c_str(),
                    busy[i].percent, busy[i].core);
      text += item;
    }
    REXLOG_INFO("[FNC-PERF] {}", text);
    std::string clocks = DeviceClocks();
    std::string temperatures = DeviceTemperatures();
    if (!temperatures.empty()) {
      clocks += (clocks.empty() ? "temperatures " : " | temperatures ") + temperatures;
    }
    if (!clocks.empty()) {
      REXLOG_INFO("[FNC-PERF] clocks: {}", clocks);
    }
  }
}

}  // namespace

void Start() {
  int interval = REXCVAR_GET(fnc_perf_log);
  if (interval <= 0) {
    return;
  }
  // Once, the settings that differ from their defaults: a log from a device
  // otherwise says nothing about how the game was set up.
  std::string settings;
  for (const std::string& name : rex::cvar::ListModifiedFlags()) {
    settings += (settings.empty() ? "" : ", ") + name + "=" + rex::cvar::GetFlagByName(name);
  }
  // Set by the Android launcher for Mesa Turnip drivers; not a setting of ours.
  if (const char* turnip = std::getenv("TU_DEBUG")) {
    settings += std::string(", TU_DEBUG=") + turnip;
  }
  REXLOG_INFO("[FNC-PERF] settings: {}", settings);
  std::thread(Run, interval).detach();
}

}  // namespace fnc_perf

#else

namespace fnc_perf {
void Start() {}
}  // namespace fnc_perf

#endif

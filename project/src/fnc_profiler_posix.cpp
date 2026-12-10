// Sampling profiler for Linux and Android, where fnc_sampler.cpp's Windows one
// does not run and no outside profiler can be attached to a handheld.
// With fnc_profile = true, the busiest threads are interrupted 250 times a
// second while they are running, and every 10 s the log gets, per thread:
//   [FNC-PROF] <thread> tid 123: 2100 samples | 12.1% sub_8245A1B0 | 8.0% ...
//   [FNC-PROF] <thread> hot spots: libmain.so+0x123abc 2.3% | ...
// sub_XXXXXXXX is the recompiled game function the thread was in; a sample
// inside the runtime or a system library is named by library and symbol,
// followed by the game function that called it when that is known. The hot
// spots are exact code addresses, to look up in the library's disassembly.
// A thread that is asleep is sampled 50 times a second as well, and
//   [FNC-PROF] <thread> waits (N samples): 80% <where> < <caller> < ...
// lists the call chains it sleeps in (followed through frame pointers, so
// complete on ARM64 and short on x86-64).

#include <rex/cvar.h>
#include <rex/logging.h>

REXCVAR_DEFINE_BOOL(fnc_profile, false, "Game",
                    "Sample the busiest threads and log [FNC-PROF] lines every 10 seconds "
                    "(which game functions use the CPU). Linux and Android only.");

#if defined(__linux__) && (defined(__aarch64__) || defined(__x86_64__))

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <csignal>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <thread>
#include <type_traits>
#include <unordered_map>
#include <vector>

#include <dirent.h>
#include <dlfcn.h>
#include <link.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <ucontext.h>
#include <unistd.h>

namespace fnc_posix_prof {
namespace {

struct Mapping {  // layout of PPCFuncMapping
  size_t guest;
  void* host;
};
struct HostFn {
  uintptr_t host;
  uint32_t guest;
};
std::vector<HostFn> g_fns;  // sorted by host address
uintptr_t g_game_lo = 0, g_game_hi = 0;

// Written by the signal handler, read by the sampler thread. A slot may be
// read while it is being written; a torn sample among thousands does no harm.
constexpr size_t kMaxFrames = 10;
struct Sample {
  uint32_t tid;
  uint32_t waiting;  // taken while the thread was not running
  uintptr_t pc;
  uintptr_t caller;
  uint32_t depth;
  uintptr_t frames[kMaxFrames];  // return addresses, innermost first
};
constexpr size_t kRingSize = size_t(1) << 15;
Sample g_ring[kRingSize];
std::atomic<uint64_t> g_ring_written{0};

// Reads two words of this process's memory without faulting when the address
// is bad, which a frame pointer found in a signal handler may well be.
bool ReadPair(uintptr_t address, uintptr_t out[2]) {
  iovec local{out, 2 * sizeof(uintptr_t)};
  iovec remote{reinterpret_cast<void*>(address), 2 * sizeof(uintptr_t)};
  return syscall(SYS_process_vm_readv, getpid(), &local, 1, &remote, 1, 0) ==
         ssize_t(2 * sizeof(uintptr_t));
}

void OnSample(int, siginfo_t* info, void* context) {
  int saved_errno = errno;
  auto* uc = static_cast<ucontext_t*>(context);
#if defined(__aarch64__)
  uintptr_t pc = uc->uc_mcontext.pc;
  uintptr_t caller = uc->uc_mcontext.regs[30];  // the link register
  uintptr_t frame = uc->uc_mcontext.regs[29];
  uintptr_t stack = uc->uc_mcontext.sp;
#else
  uintptr_t pc = uintptr_t(uc->uc_mcontext.gregs[REG_RIP]);
  uintptr_t caller = 0;
  uintptr_t frame = uintptr_t(uc->uc_mcontext.gregs[REG_RBP]);
  uintptr_t stack = uintptr_t(uc->uc_mcontext.gregs[REG_RSP]);
#endif
  Sample& sample = g_ring[g_ring_written.fetch_add(1, std::memory_order_relaxed) & (kRingSize - 1)];
  sample.tid = uint32_t(syscall(SYS_gettid));
  sample.waiting = info && info->si_code == SI_QUEUE && info->si_value.sival_int;
  sample.pc = pc;
  sample.caller = caller;
  // The callers, by following the frame pointers: each frame record is the
  // caller's frame pointer and the return address. Code built without frame
  // pointers ends the walk early or yields nonsense, never a crash.
  uint32_t depth = 0;
  if (caller) {
    sample.frames[depth++] = caller;
  }
  while (depth < kMaxFrames) {
    uintptr_t record[2];
    if (frame < stack || frame - stack > (uintptr_t(16) << 20) || (frame & 7) ||
        !ReadPair(frame, record) || !record[1]) {
      break;
    }
    if (record[1] != caller || depth != 1) {
      sample.frames[depth++] = record[1];
    }
    if (record[0] <= frame) {
      break;
    }
    frame = record[0];
  }
  sample.depth = depth;
  errno = saved_errno;
}

// Interrupts a thread for a sample; `waiting` travels with the signal.
void RequestSample(pid_t pid, uint32_t tid, bool waiting) {
  siginfo_t info{};
  info.si_signo = SIGPROF;
  info.si_code = SI_QUEUE;
  info.si_pid = pid;
  info.si_uid = getuid();
  info.si_value.sival_int = waiting ? 1 : 0;
  syscall(SYS_rt_tgsigqueueinfo, pid, tid, SIGPROF, &info);
}

// The address range of the library (or executable) an address belongs to.
struct ModuleRange {
  uintptr_t address;
  uintptr_t lo = 0, hi = 0;
};
int FindModule(dl_phdr_info* info, size_t, void* data) {
  auto* range = static_cast<ModuleRange*>(data);
  uintptr_t lo = UINTPTR_MAX, hi = 0;
  for (int i = 0; i < info->dlpi_phnum; ++i) {
    if (info->dlpi_phdr[i].p_type != PT_LOAD) {
      continue;
    }
    uintptr_t start = info->dlpi_addr + info->dlpi_phdr[i].p_vaddr;
    lo = std::min(lo, start);
    hi = std::max(hi, start + uintptr_t(info->dlpi_phdr[i].p_memsz));
  }
  if (range->address < lo || range->address >= hi) {
    return 0;
  }
  range->lo = lo;
  range->hi = hi;
  return 1;
}

uint32_t GuestOf(uintptr_t pc) {
  if (pc < g_game_lo || pc >= g_game_hi) {
    return 0;
  }
  auto it = std::upper_bound(g_fns.begin(), g_fns.end(), pc,
                             [](uintptr_t value, const HostFn& fn) { return value < fn.host; });
  return it == g_fns.begin() ? 0 : std::prev(it)->guest;
}

// Library and offset of an address, with the nearest exported symbol if any.
std::string Describe(uintptr_t pc, bool with_symbol) {
  Dl_info info{};
  if (!dladdr(reinterpret_cast<void*>(pc), &info) || !info.dli_fname) {
    char text[32];
    std::snprintf(text, sizeof(text), "?+0x%llx", static_cast<unsigned long long>(pc));
    return text;
  }
  const char* slash = std::strrchr(info.dli_fname, '/');
  std::string text = slash ? slash + 1 : info.dli_fname;
  char offset[160];
  if (with_symbol && info.dli_sname) {
    std::snprintf(offset, sizeof(offset), "!%.120s", info.dli_sname);
  } else {
    std::snprintf(offset, sizeof(offset), "+0x%llx",
                  static_cast<unsigned long long>(pc - reinterpret_cast<uintptr_t>(info.dli_fbase)));
  }
  return text + offset;
}

struct ThreadInfo {
  std::string name;
  uint64_t ticks = 0;
  bool running = false;
};

// Name, CPU time and state from /proc/self/task/<tid>/stat. The name is in
// parentheses and may contain spaces, so fields are counted from the last ')'.
bool ReadThread(uint32_t tid, ThreadInfo& out) {
  char path[64];
  std::snprintf(path, sizeof(path), "/proc/self/task/%u/stat", tid);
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
  uint64_t utime = 0, stime = 0;
  int field = 2;
  for (char* token = std::strtok(close + 1, " "); token; token = std::strtok(nullptr, " ")) {
    ++field;
    if (field == 3) {
      out.running = token[0] == 'R';
    } else if (field == 14) {
      utime = std::strtoull(token, nullptr, 10);
    } else if (field == 15) {
      stime = std::strtoull(token, nullptr, 10);
      break;
    }
  }
  out.ticks = utime + stime;
  return field >= 15;
}

// The threads that used the most CPU time since the previous call.
std::vector<uint32_t> BusiestThreads(std::unordered_map<uint32_t, uint64_t>& last_ticks,
                                     size_t count) {
  std::vector<std::pair<uint64_t, uint32_t>> used;
  std::unordered_map<uint32_t, uint64_t> ticks_now;
  uint32_t self = uint32_t(syscall(SYS_gettid));
  if (DIR* tasks = opendir("/proc/self/task")) {
    while (dirent* entry = readdir(tasks)) {
      if (entry->d_name[0] < '0' || entry->d_name[0] > '9') {
        continue;
      }
      uint32_t tid = uint32_t(std::strtoul(entry->d_name, nullptr, 10));
      ThreadInfo info;
      if (tid == self || !ReadThread(tid, info)) {
        continue;
      }
      ticks_now[tid] = info.ticks;
      auto previous = last_ticks.find(tid);
      uint64_t before = previous != last_ticks.end() ? previous->second : 0;
      if (info.ticks > before) {
        used.emplace_back(info.ticks - before, tid);
      }
    }
    closedir(tasks);
  }
  last_ticks = std::move(ticks_now);
  std::sort(used.rbegin(), used.rend());
  std::vector<uint32_t> busiest;
  for (size_t i = 0; i < used.size() && i < count; ++i) {
    busiest.push_back(used[i].second);
  }
  return busiest;
}

// A code address as it goes into the log: the game function, or library and
// symbol or offset.
std::string Name(uintptr_t pc) {
  if (uint32_t guest = GuestOf(pc)) {
    char name[24];
    std::snprintf(name, sizeof(name), "sub_%08X", guest);
    return name;
  }
  return Describe(pc, true);
}

// The most common call chains of some samples, innermost first: where a
// thread sleeps (samples taken while it was not running), or where a thread
// busy in host code spends its time.
void ReportChains(const std::string& thread_name, const char* what,
                  const std::vector<Sample>& samples) {
  std::unordered_map<std::string, uint32_t> by_chain;
  for (const Sample& sample : samples) {
    std::string chain = Describe(sample.pc, false);
    for (uint32_t i = 0; i < sample.depth && i < 8; ++i) {
      chain += " < " + Name(sample.frames[i]);
    }
    ++by_chain[chain];
  }
  std::vector<std::pair<uint32_t, std::string>> order;
  for (auto& entry : by_chain) {
    order.emplace_back(entry.second, entry.first);
  }
  std::sort(order.rbegin(), order.rend());
  std::string text;
  for (size_t i = 0; i < order.size() && i < 6; ++i) {
    char percent[16];
    std::snprintf(percent, sizeof(percent), "%.0f%% ", 100.0 * order[i].first / samples.size());
    text += std::string(" | ") + percent + order[i].second;
  }
  REXLOG_INFO("[FNC-PROF] {} {} ({} samples):{}", thread_name, what, samples.size(), text);
}

void Report(uint32_t tid, const std::vector<Sample>& all_samples, uint64_t idle_ticks) {
  ThreadInfo info;
  ReadThread(tid, info);
  std::vector<Sample> samples, waits;
  for (const Sample& sample : all_samples) {
    (sample.waiting ? waits : samples).push_back(sample);
  }
  if (waits.size() >= 20) {
    ReportChains(info.name, "waits", waits);
  }
  if (samples.size() < 50) {
    return;
  }
  std::unordered_map<std::string, uint32_t> by_function;
  std::unordered_map<uintptr_t, uint32_t> by_address;
  for (const Sample& sample : samples) {
    ++by_address[sample.pc];
    char name[24];
    if (uint32_t guest = GuestOf(sample.pc)) {
      std::snprintf(name, sizeof(name), "sub_%08X", guest);
      ++by_function[name];
    } else {
      std::string where = Describe(sample.pc, true);
      if (uint32_t caller = GuestOf(sample.caller)) {
        std::snprintf(name, sizeof(name), " < sub_%08X", caller);
        where += name;
      }
      ++by_function[where];
    }
  }
  auto top = [&](auto& counts, size_t limit, auto&& label) {
    std::vector<std::pair<uint32_t, typename std::decay_t<decltype(counts)>::key_type>> order;
    for (auto& entry : counts) {
      order.emplace_back(entry.second, entry.first);
    }
    std::sort(order.rbegin(), order.rend());
    std::string text;
    for (size_t i = 0; i < order.size() && i < limit; ++i) {
      char percent[16];
      std::snprintf(percent, sizeof(percent), "%.1f%% ", 100.0 * order[i].first / samples.size());
      text += std::string(" | ") + percent + label(order[i].second);
    }
    return text;
  };
  REXLOG_INFO("[FNC-PROF] {} tid {}: {} samples, {} not running{}", info.name, tid, samples.size(),
              idle_ticks, top(by_function, 16, [](const std::string& name) { return name; }));
  REXLOG_INFO("[FNC-PROF] {} hot spots:{}", info.name,
              top(by_address, 14, [](uintptr_t pc) { return Describe(pc, false); }));
  // A thread busy outside the game's code (the main thread, the GPU
  // emulation): who calls the hot spots.
  size_t host = std::count_if(samples.begin(), samples.end(),
                              [](const Sample& sample) { return !GuestOf(sample.pc); });
  if (host * 2 > samples.size()) {
    ReportChains(info.name, "hot chains", samples);
  }
}

void Run() {
  constexpr auto kPeriod = std::chrono::milliseconds(4);
  constexpr int kTicksPerReport = 2500;  // 10 s
  constexpr size_t kThreads = 7;
  constexpr int kWaitSampleEvery = 5;  // ticks: a sleeping thread is asked 50 times a second
  const pid_t pid = getpid();
  std::unordered_map<uint32_t, uint64_t> last_ticks;
  BusiestThreads(last_ticks, kThreads);
  std::this_thread::sleep_for(std::chrono::seconds(10));

  for (;;) {
    std::vector<uint32_t> targets = BusiestThreads(last_ticks, kThreads);
    std::unordered_map<uint32_t, uint64_t> idle;
    uint64_t first = g_ring_written.load(std::memory_order_relaxed);
    for (int tick = 0; tick < kTicksPerReport; ++tick) {
      for (uint32_t tid : targets) {
        // A sleeping thread is sampled too, to see what it waits for, but
        // less often: the signal ends its wait early (the runtime's waits
        // all recheck and go back to sleep).
        ThreadInfo info;
        if (ReadThread(tid, info) && info.running) {
          RequestSample(pid, tid, false);
        } else {
          ++idle[tid];
          if (tick % kWaitSampleEvery == 0) {
            RequestSample(pid, tid, true);
          }
        }
      }
      std::this_thread::sleep_for(kPeriod);
    }
    uint64_t last = g_ring_written.load(std::memory_order_relaxed);
    if (last - first > kRingSize) {
      first = last - kRingSize;
    }
    std::unordered_map<uint32_t, std::vector<Sample>> by_thread;
    for (uint64_t i = first; i < last; ++i) {
      const Sample& sample = g_ring[i & (kRingSize - 1)];
      by_thread[sample.tid].push_back(sample);
    }
    for (uint32_t tid : targets) {
      Report(tid, by_thread[tid], idle[tid]);
    }
  }
}

}  // namespace

void Start(const void* func_mappings) {
  if (!REXCVAR_GET(fnc_profile)) {
    return;
  }
  // The recompiled functions live in the same library as this code; mappings
  // that point elsewhere (functions the runtime provides) are left out.
  ModuleRange game{reinterpret_cast<uintptr_t>(&OnSample)};
  dl_iterate_phdr(FindModule, &game);
  g_game_lo = game.lo;
  g_game_hi = game.hi;
  for (auto* map = static_cast<const Mapping*>(func_mappings); map && map->host; ++map) {
    uintptr_t host = reinterpret_cast<uintptr_t>(map->host);
    if (host >= g_game_lo && host < g_game_hi) {
      g_fns.push_back({host, uint32_t(map->guest)});
    }
  }
  if (g_fns.empty()) {
    return;
  }
  std::sort(g_fns.begin(), g_fns.end(),
            [](const HostFn& a, const HostFn& b) { return a.host < b.host; });

  struct sigaction action {};
  action.sa_sigaction = OnSample;
  action.sa_flags = SA_SIGINFO | SA_RESTART;
  sigemptyset(&action.sa_mask);
  if (sigaction(SIGPROF, &action, nullptr) != 0) {
    REXLOG_WARN("[FNC-PROF] could not install the sampling signal handler");
    return;
  }
  REXLOG_INFO("[FNC-PROF] profiling the busiest threads ({} game functions indexed)",
              g_fns.size());
  std::thread(Run).detach();
}

}  // namespace fnc_posix_prof

#else

namespace fnc_posix_prof {
void Start(const void*) {}
}  // namespace fnc_posix_prof

#endif

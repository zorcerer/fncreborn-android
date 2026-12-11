// Profile-guided optimization: recording (FNC_PGO=generate builds only).
//
// Clang's profile runtime counts which code paths run. Android rarely lets an
// app exit cleanly, so instead of only writing at exit, the counts are
// written every minute and whenever the app goes to the background (see
// GameActivity.onPause), each time merged into FNCReborn/pgo/fnc-*.profraw
// and then reset, so nothing is counted twice. Merge the files with
// llvm-profdata and build with FNC_PGO=use.

#include <rex/logging.h>

#if defined(FNC_PGO_GENERATE)

#include <chrono>
#include <cstdlib>
#include <filesystem>
#include <mutex>
#include <string>
#include <thread>

extern "C" {
int __llvm_profile_write_file(void);
void __llvm_profile_set_filename(const char* name);
void __llvm_profile_reset_counters(void);
}

namespace fnc_pgo {
namespace {
std::mutex write_mutex;
bool started = false;
}  // namespace

void Write() {
  std::lock_guard<std::mutex> lock(write_mutex);
  if (!started) {
    return;
  }
  if (__llvm_profile_write_file() == 0) {
    __llvm_profile_reset_counters();
    REXLOG_INFO("[FNC-PGO] profile written");
  } else {
    REXLOG_WARN("[FNC-PGO] writing the profile failed");
  }
}

void Start() {
  const char* home = std::getenv("FNC_HOME");
  std::filesystem::path folder =
      home && *home ? std::filesystem::path(home) / "pgo" : std::filesystem::path("pgo");
  std::error_code ec;
  std::filesystem::create_directories(folder, ec);
  // %m: one file per binary, merged into on every write.
  static const std::string pattern = (folder / "fnc-%m.profraw").string();
  __llvm_profile_set_filename(pattern.c_str());
  {
    std::lock_guard<std::mutex> lock(write_mutex);
    started = true;
  }
  REXLOG_INFO("[FNC-PGO] recording build: profiles go to {}", folder.string());
  std::thread([] {
    for (;;) {
      std::this_thread::sleep_for(std::chrono::minutes(1));
      Write();
    }
  }).detach();
}

}  // namespace fnc_pgo

#else

namespace fnc_pgo {
void Write() {}
void Start() {}
}  // namespace fnc_pgo

#endif

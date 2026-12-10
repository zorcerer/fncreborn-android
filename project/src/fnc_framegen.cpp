// Frame generation with lsfg-vk (Lossless Scaling's algorithm), from
// GameNative's Android port of lsfg-vk 1.0.x (MIT). Its shaders come from the
// player's own Lossless.dll, which the launcher imports and passes in
// LSFG_DLL_PATH_UNIX.
//
// First step: at startup, read every shader lsfg-vk needs from the DLL and
// translate it to SPIR-V, and log the result, so a log shows whether the
// player's DLL works before frame generation is wired into the presenter.

#include <chrono>
#include <cstdlib>
#include <exception>
#include <iterator>
#include <string>
#include <thread>

#include <rex/logging.h>

#include "extract/extract.hpp"
#include "extract/trans.hpp"

namespace fnc_framegen {
namespace {

// Every shader of LSFG 3.1 and its performance mode (3.1p), as named in
// lsfg-vk's src/extract/extract.cpp.
const char* const kShaders[] = {
    "mipmaps",     "alpha[0]",    "alpha[1]",    "alpha[2]",    "alpha[3]",    "beta[0]",
    "beta[1]",     "beta[2]",     "beta[3]",     "beta[4]",     "gamma[0]",    "gamma[1]",
    "gamma[2]",    "gamma[3]",    "gamma[4]",    "delta[0]",    "delta[1]",    "delta[2]",
    "delta[3]",    "delta[4]",    "delta[5]",    "delta[6]",    "delta[7]",    "delta[8]",
    "delta[9]",    "generate",    "p_mipmaps",   "p_alpha[0]",  "p_alpha[1]",  "p_alpha[2]",
    "p_alpha[3]",  "p_beta[0]",   "p_beta[1]",   "p_beta[2]",   "p_beta[3]",   "p_beta[4]",
    "p_gamma[0]",  "p_gamma[1]",  "p_gamma[2]",  "p_gamma[3]",  "p_gamma[4]",  "p_delta[0]",
    "p_delta[1]",  "p_delta[2]",  "p_delta[3]",  "p_delta[4]",  "p_delta[5]",  "p_delta[6]",
    "p_delta[7]",  "p_delta[8]",  "p_delta[9]",  "p_generate",
};

void CheckShaders() {
  auto start = std::chrono::steady_clock::now();
  size_t spirv_bytes = 0;
  size_t translated = 0;
  try {
    Extract::extractShaders();
    for (const char* name : kShaders) {
      spirv_bytes += Extract::translateShader(Extract::getShader(name)).size();
      ++translated;
    }
  } catch (const std::exception& e) {
    REXLOG_WARN("[FNC-FRAMEGEN] Lossless.dll: {} of {} shaders read before an error: {}",
                translated, std::size(kShaders), e.what());
    return;
  }
  auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - start)
                .count();
  REXLOG_INFO("[FNC-FRAMEGEN] Lossless.dll: all {} shaders read and translated to SPIR-V "
              "({} KB) in {} ms",
              translated, spirv_bytes / 1024, ms);
}

}  // namespace

void Start() {
  const char* dll = std::getenv("LSFG_DLL_PATH_UNIX");
  if (!dll || !*dll) {
    return;
  }
  // Off the game's startup path: reading and translating takes a moment.
  std::thread(CheckShaders).detach();
}

}  // namespace fnc_framegen

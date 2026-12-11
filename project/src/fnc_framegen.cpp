// Frame generation with lsfg-vk (Lossless Scaling's algorithm), from
// GameNative's Android port of lsfg-vk 1.0.x (MIT). Its shaders come from the
// player's own Lossless.dll, which the launcher imports and passes in
// LSFG_DLL_PATH_UNIX.
//
// At startup, every shader is read from the DLL and translated to SPIR-V on a
// background thread (the result is logged as [FNC-FRAMEGEN]). With
// fnc_frame_generation on, an lsfg-vk frame generator is registered with the
// SDK's Vulkan presenter (rex/ui/vulkan/frame_generator.h), which runs it on
// the game's own device and queue.

#include <chrono>
#include <cstdlib>
#include <exception>
#include <future>
#include <iterator>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#include <rex/cvar.h>
#include <rex/logging.h>
#include <rex/ui/vulkan/frame_generator.h>

#include "extract/extract.hpp"
#include "extract/trans.hpp"
#include "lsfg_3_1.hpp"
#include "lsfg_3_1p.hpp"

REXCVAR_DEFINE_INT32(fnc_frame_generation, 0, "Game",
                     "Frames generated between two game frames with lsfg-vk (needs an imported "
                     "Lossless.dll): 0 = off, 1 = 2x, 2 = 3x");
REXCVAR_DEFINE_BOOL(fnc_frame_generation_performance, true, "Game",
                    "lsfg-vk performance mode: lighter, slightly lower quality");
REXCVAR_DEFINE_INT32(fnc_frame_generation_flow_scale, 70, "Game",
                     "lsfg-vk flow scale in percent, 25 to 100: lower is lighter, higher follows "
                     "blurred and fast motion better");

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

using ShaderMap = std::unordered_map<std::string, std::vector<uint8_t>>;

// The translated shaders, or empty when the DLL could not be read.
std::shared_future<std::shared_ptr<const ShaderMap>> shaders;

std::shared_ptr<const ShaderMap> TranslateShaders() {
  auto start = std::chrono::steady_clock::now();
  auto map = std::make_shared<ShaderMap>();
  size_t spirv_bytes = 0;
  try {
    Extract::extractShaders();
    for (const char* name : kShaders) {
      std::vector<uint8_t> spirv = Extract::translateShader(Extract::getShader(name));
      spirv_bytes += spirv.size();
      map->emplace(name, std::move(spirv));
    }
  } catch (const std::exception& e) {
    REXLOG_WARN("[FNC-FRAMEGEN] Lossless.dll: {} of {} shaders read before an error: {}",
                map->size(), std::size(kShaders), e.what());
    return std::make_shared<ShaderMap>();
  }
  auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - start)
                .count();
  REXLOG_INFO("[FNC-FRAMEGEN] Lossless.dll: all {} shaders read and translated to SPIR-V "
              "({} KB) in {} ms",
              map->size(), spirv_bytes / 1024, ms);
  return map;
}

// lsfg-vk on the presenter's device. lsfg-vk submits to the queue itself, so
// every call into it holds the queue's mutex. Its frame generator takes the
// inverse of the flow scale, as lsfg-vk's layer passes it.
class LsfgFrameGenerator final : public rex::ui::vulkan::VulkanFrameGenerator {
 public:
  LsfgFrameGenerator(uint32_t generated, bool performance, float flow_scale)
      : generated_(generated), performance_(performance), flow_scale_(flow_scale) {}

  uint32_t generated_frame_count() const override { return generated_; }

  bool Initialize(const Device& device) override {
    std::shared_ptr<const ShaderMap> map = shaders.valid() ? shaders.get() : nullptr;
    if (!map || map->empty()) {
      REXLOG_ERROR("[FNC-FRAMEGEN] off: the shaders from Lossless.dll are not available");
      return false;
    }
    auto loader = [map](const std::string& name) {
      auto it = map->find(name);
      if (it == map->end()) {
        throw std::runtime_error("Shader not translated: " + name);
      }
      return it->second;
    };
    queue_mutex_ = device.queue_mutex;
    try {
      std::lock_guard<std::recursive_mutex> lock(*queue_mutex_);
      if (performance_) {
        LSFG_3_1P::initializeExternal(device.get_instance_proc_addr, device.instance,
                                      device.physical_device, device.device, device.queue_family,
                                      device.queue, false, 1.0F / flow_scale_, generated_, loader);
      } else {
        LSFG_3_1::initializeExternal(device.get_instance_proc_addr, device.instance,
                                     device.physical_device, device.device, device.queue_family,
                                     device.queue, false, 1.0F / flow_scale_, generated_, loader);
      }
    } catch (const std::exception& e) {
      REXLOG_ERROR("[FNC-FRAMEGEN] off: lsfg-vk could not start: {}", e.what());
      return false;
    }
    REXLOG_INFO("[FNC-FRAMEGEN] lsfg-vk started: {} generated frame(s), {} mode, flow scale {}",
                generated_, performance_ ? "performance" : "quality", flow_scale_);
    return true;
  }

  bool CreateContext(VkImage input_0, VkImage input_1, const std::vector<VkImage>& outputs,
                     VkExtent2D extent) override {
    DestroyContext();
    try {
      std::lock_guard<std::recursive_mutex> lock(*queue_mutex_);
      context_ = performance_
                     ? LSFG_3_1P::createContextFromImages(input_0, input_1, outputs, extent, kFormat)
                     : LSFG_3_1::createContextFromImages(input_0, input_1, outputs, extent, kFormat);
    } catch (const std::exception& e) {
      REXLOG_ERROR("[FNC-FRAMEGEN] off: lsfg-vk could not create a context: {}", e.what());
      return false;
    }
    has_context_ = true;
    REXLOG_INFO("[FNC-FRAMEGEN] context for {}x{} frames", extent.width, extent.height);
    return true;
  }

  bool Generate() override {
    if (!has_context_) {
      return false;
    }
    try {
      std::lock_guard<std::recursive_mutex> lock(*queue_mutex_);
      // Single-device mode: ordered on the queue, no semaphores.
      if (performance_) {
        LSFG_3_1P::presentContext(context_, -1, {});
      } else {
        LSFG_3_1::presentContext(context_, -1, {});
      }
    } catch (const std::exception& e) {
      REXLOG_ERROR("[FNC-FRAMEGEN] off: lsfg-vk failed: {}", e.what());
      return false;
    }
    return true;
  }

  void DestroyContext() override {
    if (!has_context_) {
      return;
    }
    has_context_ = false;
    try {
      std::lock_guard<std::recursive_mutex> lock(*queue_mutex_);
      if (performance_) {
        LSFG_3_1P::deleteContext(context_);
      } else {
        LSFG_3_1::deleteContext(context_);
      }
    } catch (const std::exception& e) {
      REXLOG_WARN("[FNC-FRAMEGEN] lsfg-vk context cleanup failed: {}", e.what());
    }
  }

 private:
  uint32_t generated_;
  bool performance_;
  float flow_scale_;
  std::recursive_mutex* queue_mutex_ = nullptr;
  int32_t context_ = 0;
  bool has_context_ = false;
};

}  // namespace

void Start() {
  const char* dll = std::getenv("LSFG_DLL_PATH_UNIX");
  if (!dll || !*dll) {
    return;
  }
  // Off the game's startup path: reading and translating takes a moment.
  shaders = std::async(std::launch::async, TranslateShaders).share();

  int32_t generated = REXCVAR_GET(fnc_frame_generation);
  if (generated < 1 || generated > 2) {
    return;
  }
  int32_t flow_percent = REXCVAR_GET(fnc_frame_generation_flow_scale);
  if (flow_percent < 25 || flow_percent > 100) {
    flow_percent = 70;
  }
  double flow_scale = flow_percent / 100.0;
  rex::ui::vulkan::SetVulkanFrameGenerator(std::make_shared<LsfgFrameGenerator>(
      uint32_t(generated), REXCVAR_GET(fnc_frame_generation_performance), float(flow_scale)));
  REXLOG_INFO("[FNC-FRAMEGEN] frame generation requested: {} generated frame(s) per game frame",
              generated);
}

}  // namespace fnc_framegen

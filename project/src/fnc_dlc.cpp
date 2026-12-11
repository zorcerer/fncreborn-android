// DLC: installs the player's own Fight Night Champion DLC packages (Xbox 360
// LIVE/PIRS files). FNC Reborn never includes or downloads DLC.
//
// The launcher copies a picked package into the FNCReborn/dlc folder (a
// package can also be put there by hand). At the next game start, before the
// game looks for content, each one is checked and unpacked with the SDK's
// content manager into FNCReborn/user/0000000000000000/45410915/00000002/,
// with the header the game's content enumeration reads, and then removed from
// the dlc folder. Results are logged as [FNC-DLC].

#include <cstdlib>
#include <filesystem>
#include <string>
#include <system_error>

#include <rex/filesystem/devices/stfs_container_device.h>
#include <rex/logging.h>
#include <rex/string.h>
#include <rex/system/kernel_state.h>
#include <rex/system/xam/content_manager.h>

namespace fnc_dlc {
namespace {

using rex::X_RESULT;  // for the X_ERROR_* macros

constexpr uint32_t kTitleId = 0x45410915;  // Fight Night Champion

// Moves a package that can't be installed aside, so it isn't retried on
// every start but stays there for the player to look at.
void SetAside(const std::filesystem::path& package) {
  std::error_code ec;
  std::filesystem::rename(package, package.string() + ".not-installed", ec);
}

void Install(rex::system::xam::ContentManager& content, const std::filesystem::path& package) {
  std::string name = rex::path_to_utf8(package.filename());
  {
    rex::filesystem::StfsContainerDevice device("", package);
    if (!device.Initialize()) {
      REXLOG_WARN("[FNC-DLC] {}: not an Xbox 360 content package (LIVE/PIRS)", name);
      SetAside(package);
      return;
    }
    const auto& metadata = device.header().metadata;
    uint32_t title_id = metadata.execution_info.title_id;
    if (title_id != kTitleId) {
      REXLOG_WARN("[FNC-DLC] {}: for another game (title {:08X}, this is {:08X})", name, title_id,
                  kTitleId);
      SetAside(package);
      return;
    }
    rex::system::XContentType content_type = metadata.content_type;
    if (content_type != rex::system::XContentType::kMarketplaceContent) {
      REXLOG_WARN("[FNC-DLC] {}: not DLC (content type {:08X})", name, uint32_t(content_type));
      SetAside(package);
      return;
    }
  }
  X_RESULT result = content.InstallContent(package);
  if (result != X_ERROR_SUCCESS) {
    REXLOG_ERROR("[FNC-DLC] {}: install failed ({:08X})", name, result);
    SetAside(package);
    return;
  }
  std::error_code ec;
  std::filesystem::remove(package, ec);
  REXLOG_INFO("[FNC-DLC] {}: installed", name);
}

}  // namespace

void InstallPending() {
  const char* home = std::getenv("FNC_HOME");
  if (!home || !*home) {
    return;
  }
  std::filesystem::path folder = std::filesystem::path(home) / "dlc";
  std::error_code ec;
  if (!std::filesystem::is_directory(folder, ec)) {
    return;
  }
  auto* kernel_state = REX_KERNEL_STATE();
  if (!kernel_state || !kernel_state->content_manager() ||
      kernel_state->title_id() != kTitleId) {
    REXLOG_WARN("[FNC-DLC] packages waiting in {}, but the game is not loaded yet",
                rex::path_to_utf8(folder));
    return;
  }
  for (const auto& entry : std::filesystem::directory_iterator(folder, ec)) {
    if (!entry.is_regular_file(ec) || entry.path().extension() == ".not-installed" ||
        entry.path().extension() == ".partial") {
      continue;
    }
    Install(*kernel_state->content_manager(), entry.path());
  }
}

}  // namespace fnc_dlc

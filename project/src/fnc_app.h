// FNC Reborn - application class (window, paths, overlays).
//
// Customize your app by overriding virtual hooks from rex::ReXApp.
//
// Modified in 2026 by zorcerer for FNC Reborn Android (see NOTICE).

#pragma once

#include <cstdlib>
#include <filesystem>

#include <rex/cvar.h>
#include <rex/logging.h>
#include <rex/rex_app.h>
#include <rex/ui/overlay/achievement_notification.h>

REXCVAR_DECLARE(bool, fnc_achievement_toasts);  // src/fnc_fps_overlay.cpp

namespace fnc_prof {
void Start(const void* func_mappings);  // src/fnc_sampler.cpp
}
#if defined(FNC_FRAMEGEN)
namespace fnc_framegen {
void Start();  // src/fnc_framegen.cpp (frame generation with lsfg-vk)
}
#endif
namespace fnc_dlc {
void InstallPending();  // src/fnc_dlc.cpp (the player's own DLC packages)
}
namespace fnc_pgo {
void Start();  // src/fnc_pgo.cpp (profile-guided optimization recording)
}
namespace fnc_perf {
void Start();  // src/fnc_perf_log.cpp ([FNC-PERF] lines in the log)
}
namespace rex::ui { class ImGuiDrawer; class Window; }
namespace fnc_fps {
void Install(rex::ui::ImGuiDrawer* drawer, rex::ui::Window* window);  // src/fnc_fps_overlay.cpp (F1 FPS, F11 windowed)
}

class FncApp : public rex::ReXApp {
 public:
  using rex::ReXApp::ReXApp;

  static std::unique_ptr<rex::ui::WindowedApp> Create(
      rex::ui::WindowedAppContext& ctx) {
    // The name sets FNCReborn.toml (next to the exe) and the save folder Documents\FNCReborn.
    return std::unique_ptr<FncApp>(new FncApp(ctx, "FNCReborn",
        PPCImageConfig));
  }

  // Override virtual hooks for customization:
  void OnPostInitLogging() override {
    // The Android launcher describes the app version, device and GPU in
    // FNC_APP_INFO, so a log says which version it came from.
    if (const char* info = std::getenv("FNC_APP_INFO")) {
      REXLOG_INFO("[FNC-APP] {}", info);
    }
#if defined(FNC_FRAMEGEN)
    // Before the presenter connects to the window: frame generation needs
    // FIFO presentation, chosen when the swapchain is created.
    fnc_framegen::Start();
#endif
    fnc_pgo::Start();
  }
  // void OnPreSetup(rex::RuntimeConfig& config) override {}
  // void OnLoadXexImage(std::string& xex_image) override {}
  // void OnPostLoadXexImage() override {}
  void OnPostSetup() override {
    // Crash reporter; the sampling profiler only runs when a "profile_on" file sits next to
    // FNCReborn.exe.
    fnc_prof::Start(PPCImageConfig.func_mappings);
    fnc_perf::Start();
    // The game is loaded and has not looked for content yet.
    fnc_dlc::InstallPending();
  }
  void OnCreateDialogs(rex::ui::ImGuiDrawer* drawer) override {
    if (window()) window()->SetTitle("FNC Reborn");
    fnc_fps::Install(drawer, window());
  }
  // std::unique_ptr<rex::ui::ImGuiDialog> CreateAchievementsOverlay() override;
  std::unique_ptr<rex::ui::AchievementNotificationDialog> CreateAchievementNotificationDialog()
      override {
    // The pop-up is an overlay that stays registered for the whole run, and
    // while any overlay is registered the window thread redraws the screen at
    // the display's rate instead of once per game frame. On a handheld those
    // redraws take GPU time away from the game.
    if (!REXCVAR_GET(fnc_achievement_toasts)) {
      return nullptr;
    }
    return rex::ReXApp::CreateAchievementNotificationDialog();
  }
  // void OnShutdown() override {}
  void OnConfigurePaths(rex::PathConfig& paths) override {
#if defined(__ANDROID__)
    // On Android there is no folder "next to the exe": the launcher picks the
    // FNCReborn folder (game files, saves, settings, log) and passes it in
    // FNC_HOME before the game's thread starts.
    if (const char* home = std::getenv("FNC_HOME")) {
      const std::filesystem::path root(home);
      // The app installs the game files in its private storage and says
      // where in FNC_GAME.
      if (const char* game = std::getenv("FNC_GAME"); game && paths.game_data_root.empty()) {
        paths.game_data_root = game;
      }
      if (paths.game_data_root.empty()) {
        paths.game_data_root = root / "game";
      }
      paths.user_data_root = root / "user";
      paths.cache_root = root / "user" / "cache";
      paths.config_path = root / "FNCReborn.toml";
      return;
    }
#endif
    auto exe_dir = rex::filesystem::GetExecutableFolder();
    {
      // A relative game_data_root is relative to the exe, not to wherever the
      // game was started from (shortcuts and Explorer use other folders).
      std::error_code ec;
      auto has_xex = [&ec](const std::filesystem::path& p) {
        return std::filesystem::exists(p / "default.xex", ec);
      };
      if (!paths.game_data_root.empty() && paths.game_data_root.is_relative()) {
        paths.game_data_root = exe_dir / paths.game_data_root;
      }
      if (paths.game_data_root.empty() || !has_xex(paths.game_data_root)) {
        // dist\game next to the exe (normal install). The others cover starting
        // the copy in build\game, or a development tree with ..\extracted_game.
        const std::filesystem::path candidates[] = {
            exe_dir / "game",
            exe_dir.parent_path() / "dist" / "game",
            exe_dir.parent_path().parent_path() / "dist" / "game",
            exe_dir.parent_path() / "extracted_game",
        };
        auto found = exe_dir / "game";  // shown in the error if nothing is found
        for (const auto& c : candidates) {
          if (has_xex(c)) {
            found = c;
            break;
          }
        }
        paths.game_data_root = found;
      }
    }
    // Saves used to live in Documents\fnc: move them to Documents\FNCReborn once.
    // If the move fails (folder in use), keep using the old folder.
    std::error_code ec;
    auto old_dir = paths.user_data_root.parent_path() / "fnc";
    if (!std::filesystem::exists(paths.user_data_root, ec) && std::filesystem::exists(old_dir, ec)) {
      std::filesystem::rename(old_dir, paths.user_data_root, ec);
      if (ec) {
        if (paths.cache_root == paths.user_data_root / "cache") paths.cache_root = old_dir / "cache";
        paths.user_data_root = old_dir;
      }
    }
  }
};

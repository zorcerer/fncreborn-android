// Stand-in for lsfg-vk's layer configuration (include/config/config.hpp).
// lsfg-vk's shader extraction (src/extract/extract.cpp), built into FNC
// Reborn, only reads the DLL path from it; FNC passes the path in
// LSFG_DLL_PATH_UNIX instead, so it stays empty here.
#pragma once

#include <string>

namespace Config {
struct ExtractConfig {
  std::string dll;
};
inline ExtractConfig activeConf;
}  // namespace Config

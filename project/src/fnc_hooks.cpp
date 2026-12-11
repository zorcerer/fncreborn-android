// Game-specific function overrides for Fight Night Champion (default.xex v0.0.0.3,
// media 2DC50868). Addresses are only valid for that executable.
//
// Recompiled functions are weak symbols; defining one here replaces it, and
// __imp__<name> is always the original.

#include <chrono>
#include <thread>

#include <rex/cvar.h>
#include <rex/logging.h>
#include <rex/ppc.h>

REXCVAR_DEFINE_DOUBLE(fnc_frame_rate, 60.0, "Game",
                      "Frame rate cap. The retail game runs at 30. Set 30 to restore it.");

// ---------------------------------------------------------------------------
// 60 FPS.
// sub_827C6380 builds one of the game's fixed-rate frame timers; f1 = rate in Hz,
// which sub_827C5E60 turns into a tick period (timebase / rate). The game makes
// exactly two, each once:
//   sub_822A9570 -> 30 Hz (constant 0x82008430), returns to 0x822A9594  <- changed
//   sub_822AA558 -> 60 Hz (constant 0x82008454), returns to 0x822AA580  <- untouched
// The community "Unlock FPS" patch for TU2 (illusion, xenia-canary/game-patches)
// raises the same 30.0 constant (it sits at 0x82008574 in TU2).
// ---------------------------------------------------------------------------
extern "C" void __imp__sub_827C6380(PPCContext& __restrict ctx, uint8_t* base);
extern "C" void sub_827C6380(PPCContext& __restrict ctx, uint8_t* base) {
  if (ctx.lr == 0x822A9594 && ctx.f1.f64 == 30.0) {
    double rate = REXCVAR_GET(fnc_frame_rate);
    if (rate >= 10.0 && rate <= 240.0 && rate != 30.0) {
      REXLOG_INFO("[FNC-60FPS] frame timer 30 Hz -> {:.0f} Hz (fnc_frame_rate)", rate);
      ctx.f1.f64 = rate;
    } else {
      REXLOG_INFO("[FNC-60FPS] frame timer left at 30 Hz (fnc_frame_rate = {})", rate);
    }
  }
  __imp__sub_827C6380(ctx, base);
}

// ---------------------------------------------------------------------------
// GPU waits without spinning.
// sub_82CE41A8 is one step of the game's Direct3D wait loops (a fence the GPU
// has to pass, and five more callers of the same kind): a few no-op pause
// instructions, a look at what the GPU has written back, and after a while a
// fallback (sub_82CF4A08). It returns 1 to keep waiting, 0 to stop. The loops
// call it back to back, so a thread waiting for the emulated GPU keeps a big
// core at full load (about 60% of the render thread in the ring), which also
// heats the phone and lowers the clocks of every other thread.
// After the first steps of a wait, sleep briefly between steps instead.
// ---------------------------------------------------------------------------
REXCVAR_DEFINE_BOOL(fnc_gpu_wait_sleep, true, "Game",
                    "Sleep between the steps of the game's GPU wait loops instead of spinning");

extern "C" void __imp__sub_82CE41A8(PPCContext& __restrict ctx, uint8_t* base);
extern "C" void sub_82CE41A8(PPCContext& __restrict ctx, uint8_t* base) {
  __imp__sub_82CE41A8(ctx, base);
  if (ctx.r3.u32 == 0 || !REXCVAR_GET(fnc_gpu_wait_sleep)) {
    return;
  }
  // Steps less than 1 ms apart belong to the same wait; short waits stay
  // spinning so they end as soon as the GPU is there.
  constexpr int kSpinSteps = 32;
  thread_local auto last_step = std::chrono::steady_clock::time_point{};
  thread_local int steps = 0;
  auto now = std::chrono::steady_clock::now();
  steps = now - last_step < std::chrono::milliseconds(1) ? steps + 1 : 0;
  last_step = now;
  if (steps >= kSpinSteps) {
    std::this_thread::sleep_for(std::chrono::microseconds(50));
    last_step = std::chrono::steady_clock::now();
  }
}

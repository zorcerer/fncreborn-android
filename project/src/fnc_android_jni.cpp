// Android only: what the Java side of the app reads from the game. The frame
// rate counter is an Android view drawn above the game's surface by the
// system, so that showing it costs the game nothing; it gets its number here.
// The on-screen touch controls are an SDL virtual gamepad that the app sets
// from its touch overlay; the SDK's input driver reads it like any pad.

#if defined(__ANDROID__)

#include <cstdint>
#include <mutex>

#include <jni.h>
#include <rex/logging.h>
#include <SDL3/SDL_gamepad.h>
#include <SDL3/SDL_init.h>
#include <SDL3/SDL_joystick.h>

namespace fnc_fps {
bool SwapCount(uint64_t& count);  // src/fnc_fps_overlay.cpp
}

namespace {

// The touch pad's buttons, in SDL_GamepadButton order up to the d-pad.
constexpr int kTouchButtons = SDL_GAMEPAD_BUTTON_DPAD_RIGHT + 1;

std::mutex touch_mutex;
SDL_Joystick* touch_pad = nullptr;

Sint16 StickAxis(jfloat value) {
  if (value >= 1.0f) {
    return SDL_JOYSTICK_AXIS_MAX;
  }
  if (value <= -1.0f) {
    return SDL_JOYSTICK_AXIS_MIN;
  }
  return static_cast<Sint16>(value * SDL_JOYSTICK_AXIS_MAX);
}

// A virtual trigger rests at the axis minimum and is fully pressed at the
// maximum.
Sint16 TriggerAxis(jfloat value) {
  return value > 0.0f ? SDL_JOYSTICK_AXIS_MAX : SDL_JOYSTICK_AXIS_MIN;
}

}  // namespace

namespace fnc_pgo {
void Write();  // src/fnc_pgo.cpp (profile-guided optimization recording)
}

// Called when the app goes to the background: recording builds write their
// profile then, as Android may end the app without a clean exit.
extern "C" JNIEXPORT void JNICALL
Java_io_github_fncreborn_android_GameActivity_nativeWriteProfile(JNIEnv*, jclass) {
  fnc_pgo::Write();
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_fncreborn_android_GameActivity_nativeSwapCount(JNIEnv*, jclass) {
  // Frames the game has presented so far, or -1 before the GPU backend is up.
  uint64_t count = 0;
  return fnc_fps::SwapCount(count) ? jlong(count) : jlong(-1);
}

// Connects the touch pad. False until the game's input driver has started
// SDL's gamepad support; the app calls again until it succeeds.
extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_fncreborn_android_GameActivity_nativeTouchPadAttach(JNIEnv*, jclass) {
  std::lock_guard<std::mutex> lock(touch_mutex);
  if (touch_pad) {
    return JNI_TRUE;
  }
  if (!SDL_WasInit(SDL_INIT_GAMEPAD)) {
    return JNI_FALSE;
  }
  SDL_VirtualJoystickDesc desc;
  SDL_INIT_INTERFACE(&desc);
  desc.type = SDL_JOYSTICK_TYPE_GAMEPAD;
  desc.naxes = SDL_GAMEPAD_AXIS_COUNT;
  desc.nbuttons = kTouchButtons;
  desc.name = "FNC Reborn touch controls";
  SDL_JoystickID id = SDL_AttachVirtualJoystick(&desc);
  if (!id) {
    REXLOG_WARN("Touch controls: could not attach the virtual pad: {}", SDL_GetError());
    return JNI_FALSE;
  }
  touch_pad = SDL_OpenJoystick(id);
  if (touch_pad) {
    REXLOG_INFO("Touch controls: virtual pad connected");
  } else {
    REXLOG_WARN("Touch controls: could not open the virtual pad: {}", SDL_GetError());
    SDL_DetachVirtualJoystick(id);
    return JNI_FALSE;
  }
  return JNI_TRUE;
}

// The whole touch pad state: buttons as a bit mask in SDL_GamepadButton order,
// sticks from -1 to 1 (down and right positive) and triggers 0 or 1.
extern "C" JNIEXPORT void JNICALL Java_io_github_fncreborn_android_GameActivity_nativeTouchPadSet(
    JNIEnv*, jclass, jint buttons, jfloat left_x, jfloat left_y, jfloat right_x, jfloat right_y,
    jfloat left_trigger, jfloat right_trigger) {
  std::lock_guard<std::mutex> lock(touch_mutex);
  if (!touch_pad) {
    return;
  }
  for (int i = 0; i < kTouchButtons; ++i) {
    SDL_SetJoystickVirtualButton(touch_pad, i, (buttons >> i) & 1);
  }
  SDL_SetJoystickVirtualAxis(touch_pad, SDL_GAMEPAD_AXIS_LEFTX, StickAxis(left_x));
  SDL_SetJoystickVirtualAxis(touch_pad, SDL_GAMEPAD_AXIS_LEFTY, StickAxis(left_y));
  SDL_SetJoystickVirtualAxis(touch_pad, SDL_GAMEPAD_AXIS_RIGHTX, StickAxis(right_x));
  SDL_SetJoystickVirtualAxis(touch_pad, SDL_GAMEPAD_AXIS_RIGHTY, StickAxis(right_y));
  SDL_SetJoystickVirtualAxis(touch_pad, SDL_GAMEPAD_AXIS_LEFT_TRIGGER, TriggerAxis(left_trigger));
  SDL_SetJoystickVirtualAxis(touch_pad, SDL_GAMEPAD_AXIS_RIGHT_TRIGGER,
                             TriggerAxis(right_trigger));
}

#endif

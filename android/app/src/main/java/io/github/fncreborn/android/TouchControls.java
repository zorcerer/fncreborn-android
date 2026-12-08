package io.github.fncreborn.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.SparseIntArray;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * On-screen controls drawn above the game: two sticks, A B X Y, a d-pad, the
 * shoulder buttons and triggers, Back and Start. Every finger stays with the
 * control it first touched, so a stick and a button can be held together.
 * The layout is worked out from the view's height, so it keeps its shape on
 * any landscape screen.
 */
final class TouchControls extends View {
    /** Receives the whole pad state whenever it changes. */
    interface Listener {
        void onPadState(int buttons, float leftX, float leftY, float rightX, float rightY,
                float leftTrigger, float rightTrigger);
    }

    // Button bits, in SDL_GamepadButton order (src/fnc_android_jni.cpp).
    static final int A = 1, B = 1 << 1, X = 1 << 2, Y = 1 << 3, BACK = 1 << 4, START = 1 << 6,
            LB = 1 << 9, RB = 1 << 10, UP = 1 << 11, DOWN = 1 << 12, LEFT = 1 << 13,
            RIGHT = 1 << 14;
    // Not buttons on an Xbox pad: the triggers, as their own bits here.
    private static final int LT = 1 << 20, RT = 1 << 21;

    private static final int IDLE_ALPHA = 90;
    private static final int PRESSED_ALPHA = 200;

    /** A round or rounded-rectangle button. */
    private static final class Key {
        final String label;
        final int bit;
        final RectF bounds = new RectF();
        final boolean round;

        Key(String label, int bit, boolean round) {
            this.label = label;
            this.bit = bit;
            this.round = round;
        }
    }

    /** A stick: its value is the knob's offset from the centre, -1 to 1. */
    private static final class Stick {
        float centerX, centerY, radius;
        float x, y;
        int pointer = -1;
    }

    private final Listener listener;
    private final List<Key> keys = new ArrayList<>();
    private final Stick leftStick = new Stick();
    private final Stick rightStick = new Stick();
    // Pointer id -> index into keys, or -1 / -2 for the left / right stick.
    private final SparseIntArray pointers = new SparseIntArray();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int pressed;
    private int sent = -1;
    private float sentLeftX, sentLeftY, sentRightX, sentRightY;

    TouchControls(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        outline.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        for (Object[] key : new Object[][] {
                {"A", A, true}, {"B", B, true}, {"X", X, true}, {"Y", Y, true},
                {"▲", UP, true}, {"▼", DOWN, true}, {"◀", LEFT, true}, {"▶", RIGHT, true},
                {"LB", LB, false}, {"LT", LT, false}, {"RB", RB, false}, {"RT", RT, false},
                {"Back", BACK, false}, {"Start", START, false}}) {
            keys.add(new Key((String) key[0], (Integer) key[1], (Boolean) key[2]));
        }
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        float h = height;
        float margin = 0.05f * h;
        float stickRadius = 0.15f * h;
        float keyRadius = 0.06f * h;
        float spread = 1.55f * keyRadius;

        leftStick.centerX = margin + stickRadius;
        leftStick.centerY = h - margin - stickRadius;
        leftStick.radius = stickRadius;
        rightStick.centerX = width - margin - stickRadius;
        rightStick.centerY = leftStick.centerY;
        rightStick.radius = stickRadius;

        // A B X Y above the right stick, the d-pad above the left one.
        float diamondY = leftStick.centerY - stickRadius - spread - 1.6f * keyRadius;
        diamond(rightStick.centerX, diamondY, spread, keyRadius, A, B, X, Y);
        diamond(leftStick.centerX, diamondY, spread, keyRadius, DOWN, RIGHT, LEFT, UP);

        // Shoulders along the top corners, Back and Start in the middle. On a
        // narrow screen (4:3 tablets) the shoulders get thinner to keep a gap.
        float gap = 0.03f * h;
        float smallWidth = 0.17f * h;
        float smallHeight = 0.08f * h;
        float shoulderWidth = Math.min(0.2f * h,
                (width / 2f - margin - smallWidth - 2.5f * gap) / 2f);
        float shoulderHeight = 0.1f * h;
        place(LT, margin, margin, shoulderWidth, shoulderHeight);
        place(LB, margin + shoulderWidth + gap, margin, shoulderWidth, shoulderHeight);
        place(RT, width - margin - shoulderWidth, margin, shoulderWidth, shoulderHeight);
        place(RB, width - margin - 2 * shoulderWidth - gap, margin, shoulderWidth,
                shoulderHeight);
        place(BACK, width / 2f - gap / 2 - smallWidth, margin, smallWidth, smallHeight);
        place(START, width / 2f + gap / 2, margin, smallWidth, smallHeight);

        text.setTextSize(0.045f * h);
        outline.setStrokeWidth(Math.max(2f, 0.005f * h));
    }

    // Four round keys around a centre: bottom, right, left, top.
    private void diamond(float cx, float cy, float spread, float r, int bottom, int right,
            int left, int top) {
        placeRound(bottom, cx, cy + spread, r);
        placeRound(right, cx + spread, cy, r);
        placeRound(left, cx - spread, cy, r);
        placeRound(top, cx, cy - spread, r);
    }

    private void placeRound(int bit, float cx, float cy, float r) {
        key(bit).bounds.set(cx - r, cy - r, cx + r, cy + r);
    }

    private void place(int bit, float left, float top, float width, float height) {
        key(bit).bounds.set(left, top, left + width, top + height);
    }

    private Key key(int bit) {
        for (Key key : keys) {
            if (key.bit == bit) {
                return key;
            }
        }
        throw new IllegalArgumentException("no key " + bit);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        drawStick(canvas, leftStick);
        drawStick(canvas, rightStick);
        for (Key key : keys) {
            boolean down = (pressed & key.bit) != 0;
            fill.setColor(down ? Ui.GOLD : Ui.SURFACE);
            fill.setAlpha(down ? PRESSED_ALPHA : IDLE_ALPHA);
            outline.setColor(Ui.TEXT);
            outline.setAlpha(down ? PRESSED_ALPHA : IDLE_ALPHA + 40);
            float corner = key.round ? key.bounds.height() / 2 : key.bounds.height() / 3;
            canvas.drawRoundRect(key.bounds, corner, corner, fill);
            canvas.drawRoundRect(key.bounds, corner, corner, outline);
            text.setColor(down ? Ui.BACKGROUND : Ui.TEXT);
            text.setAlpha(down ? 255 : 200);
            canvas.drawText(key.label, key.bounds.centerX(),
                    key.bounds.centerY() - (text.descent() + text.ascent()) / 2, text);
        }
    }

    private void drawStick(Canvas canvas, Stick stick) {
        fill.setColor(Ui.SURFACE);
        fill.setAlpha(IDLE_ALPHA);
        outline.setColor(Ui.TEXT);
        outline.setAlpha(IDLE_ALPHA + 40);
        canvas.drawCircle(stick.centerX, stick.centerY, stick.radius, fill);
        canvas.drawCircle(stick.centerX, stick.centerY, stick.radius, outline);
        boolean held = stick.pointer >= 0;
        fill.setColor(held ? Ui.GOLD : Ui.TEXT);
        fill.setAlpha(held ? PRESSED_ALPHA : IDLE_ALPHA);
        canvas.drawCircle(stick.centerX + stick.x * stick.radius,
                stick.centerY + stick.y * stick.radius, 0.42f * stick.radius, fill);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                press(event.getPointerId(index), event.getX(index), event.getY(index));
                break;
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < event.getPointerCount(); i++) {
                    move(event.getPointerId(i), event.getX(i), event.getY(i));
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                release(event.getPointerId(index));
                break;
            case MotionEvent.ACTION_CANCEL:
                for (int i = pointers.size() - 1; i >= 0; i--) {
                    release(pointers.keyAt(i));
                }
                break;
            default:
                return true;
        }
        update();
        return true;
    }

    private void press(int pointer, float x, float y) {
        // Sticks take a generous area around them; keys need a near hit.
        for (int side = 0; side < 2; side++) {
            Stick stick = side == 0 ? leftStick : rightStick;
            if (stick.pointer < 0 && Math.hypot(x - stick.centerX, y - stick.centerY)
                    <= 1.2f * stick.radius) {
                stick.pointer = pointer;
                pointers.put(pointer, side == 0 ? -1 : -2);
                moveStick(stick, x, y);
                return;
            }
        }
        float slop = 0.15f * leftStick.radius;
        for (int i = 0; i < keys.size(); i++) {
            RectF b = keys.get(i).bounds;
            if (x >= b.left - slop && x <= b.right + slop && y >= b.top - slop
                    && y <= b.bottom + slop) {
                pointers.put(pointer, i);
                pressed |= keys.get(i).bit;
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                return;
            }
        }
    }

    private void move(int pointer, float x, float y) {
        int control = pointers.get(pointer, Integer.MIN_VALUE);
        if (control == -1) {
            moveStick(leftStick, x, y);
        } else if (control == -2) {
            moveStick(rightStick, x, y);
        }
    }

    private static void moveStick(Stick stick, float x, float y) {
        float dx = (x - stick.centerX) / stick.radius;
        float dy = (y - stick.centerY) / stick.radius;
        float length = (float) Math.hypot(dx, dy);
        if (length > 1f) {
            dx /= length;
            dy /= length;
        }
        stick.x = dx;
        stick.y = dy;
    }

    private void release(int pointer) {
        int control = pointers.get(pointer, Integer.MIN_VALUE);
        pointers.delete(pointer);
        if (control == -1 || control == -2) {
            Stick stick = control == -1 ? leftStick : rightStick;
            stick.pointer = -1;
            stick.x = 0;
            stick.y = 0;
        } else if (control >= 0) {
            int bit = keys.get(control).bit;
            // Another finger may still hold the same key.
            boolean held = false;
            for (int i = 0; i < pointers.size(); i++) {
                if (pointers.valueAt(i) == control) {
                    held = true;
                }
            }
            if (!held) {
                pressed &= ~bit;
            }
        }
    }

    private void update() {
        invalidate();
        if (pressed == sent && leftStick.x == sentLeftX && leftStick.y == sentLeftY
                && rightStick.x == sentRightX && rightStick.y == sentRightY) {
            return;
        }
        sent = pressed;
        sentLeftX = leftStick.x;
        sentLeftY = leftStick.y;
        sentRightX = rightStick.x;
        sentRightY = rightStick.y;
        listener.onPadState(pressed & ~(LT | RT), leftStick.x, leftStick.y, rightStick.x,
                rightStick.y, (pressed & LT) != 0 ? 1f : 0f, (pressed & RT) != 0 ? 1f : 0f);
    }
}

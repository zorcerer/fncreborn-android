package io.github.fncreborn.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.SparseArray;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * On-screen controls drawn above the game, laid out for Fight Night Champion:
 * a movement stick and a punch stick that appear where a thumb lands in the
 * lower left and lower right, the four modifiers along the top edge for the
 * index fingers, a d-pad, A B X Y, Back and Start. Every finger stays with the
 * control it first touched. A button at the top hides and shows the rest.
 * Sizes follow the view's height, so the layout keeps its shape on any
 * landscape screen.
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

    private static final int IDLE_ALPHA = 100;
    private static final int PRESSED_ALPHA = 210;
    // Xbox face button colours.
    private static final int GREEN = 0xFF4CAF50, RED = 0xFFD11A22, BLUE = 0xFF2196F3,
            YELLOW = 0xFFF2C14E;

    /** Something a finger can hold: a button, the d-pad or a stick. */
    private abstract static class Control {
        int pointer = -1;

        abstract boolean hit(float x, float y);

        void press(float x, float y) {
        }

        void move(float x, float y) {
        }

        void release() {
        }

        abstract int buttons();
    }

    /** A round or rounded-rectangle button, with an optional action under its name. */
    private static final class Key extends Control {
        final String label;
        final String action;
        final int bit;
        final int color;
        final boolean round;
        final RectF bounds = new RectF();
        float slop;

        Key(String label, String action, int bit, int color, boolean round) {
            this.label = label;
            this.action = action;
            this.bit = bit;
            this.color = color;
            this.round = round;
        }

        @Override
        boolean hit(float x, float y) {
            if (round) {
                return Math.hypot(x - bounds.centerX(), y - bounds.centerY())
                        <= bounds.width() / 2 + slop / 2;
            }
            return x >= bounds.left - slop && x <= bounds.right + slop
                    && y >= bounds.top - slop && y <= bounds.bottom + slop;
        }

        @Override
        int buttons() {
            return pointer >= 0 ? bit : 0;
        }
    }

    /** A d-pad cross: one direction at a time, the one the finger is furthest towards. */
    private static final class Dpad extends Control {
        float centerX, centerY, radius, arm;
        int direction;

        @Override
        boolean hit(float x, float y) {
            return Math.abs(x - centerX) <= 1.15f * radius
                    && Math.abs(y - centerY) <= 1.15f * radius;
        }

        @Override
        void press(float x, float y) {
            move(x, y);
        }

        @Override
        void move(float x, float y) {
            float dx = x - centerX;
            float dy = y - centerY;
            if (Math.max(Math.abs(dx), Math.abs(dy)) < 0.25f * arm) {
                direction = 0;
            } else if (Math.abs(dx) > Math.abs(dy)) {
                direction = dx < 0 ? LEFT : RIGHT;
            } else {
                direction = dy < 0 ? UP : DOWN;
            }
        }

        @Override
        void release() {
            direction = 0;
        }

        @Override
        int buttons() {
            return pointer >= 0 ? direction : 0;
        }
    }

    /**
     * A stick that centres where the thumb lands inside its zone and returns
     * to its resting place when let go. Its value is the knob's offset from
     * the centre, -1 to 1, down and right positive.
     */
    private static final class Stick extends Control {
        final String label;
        final RectF zone = new RectF();
        float restX, restY, radius;
        float centerX, centerY;
        float x, y;
        int screenWidth, screenHeight;

        Stick(String label) {
            this.label = label;
        }

        @Override
        boolean hit(float px, float py) {
            return zone.contains(px, py);
        }

        @Override
        void press(float px, float py) {
            // Keep the whole ring on screen.
            centerX = Math.max(radius, Math.min(screenWidth - radius, px));
            centerY = Math.max(radius, Math.min(screenHeight - radius, py));
            move(px, py);
        }

        @Override
        void move(float px, float py) {
            float dx = (px - centerX) / radius;
            float dy = (py - centerY) / radius;
            float length = (float) Math.hypot(dx, dy);
            if (length > 1f) {
                dx /= length;
                dy /= length;
            }
            x = dx;
            y = dy;
        }

        @Override
        void release() {
            centerX = restX;
            centerY = restY;
            x = 0;
            y = 0;
        }

        @Override
        int buttons() {
            return 0;
        }
    }

    private final Listener listener;
    private final boolean vibrate;
    private final List<Control> controls = new ArrayList<>();
    private final List<Key> keys = new ArrayList<>();
    private final Dpad dpad = new Dpad();
    private final Stick moveStick = new Stick("Move");
    private final Stick punchStick = new Stick("Punch");
    private final RectF toggle = new RectF();
    private final SparseArray<Control> pointers = new SparseArray<>();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint caption = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean shown = true;
    private int sentButtons = -1;
    private float sentMoveX, sentMoveY, sentPunchX, sentPunchY;

    TouchControls(Context context, boolean vibrate, Listener listener) {
        super(context);
        this.listener = listener;
        this.vibrate = vibrate;
        outline.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        caption.setTextAlign(Paint.Align.CENTER);
        for (Key key : new Key[] {
                new Key("LT", "Lean / Body", LT, Ui.SURFACE, false),
                new Key("LB", "Push", LB, Ui.SURFACE, false),
                new Key("RB", "Power", RB, Ui.SURFACE, false),
                new Key("RT", "Block", RT, Ui.SURFACE, false),
                new Key("A", null, A, GREEN, true),
                new Key("B", null, B, RED, true),
                new Key("X", null, X, BLUE, true),
                new Key("Y", null, Y, YELLOW, true),
                new Key("Back", "Camera", BACK, Ui.SURFACE, false),
                new Key("Start", "Pause", START, Ui.SURFACE, false)}) {
            keys.add(key);
        }
        // Buttons and the d-pad come before the sticks, so a press on a button
        // inside a stick's zone goes to the button.
        controls.addAll(keys);
        controls.add(dpad);
        controls.add(moveStick);
        controls.add(punchStick);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        float h = height;
        float margin = 0.04f * h;
        float gap = 0.025f * h;

        // Modifiers along the top edge, under the index fingers. On a narrow
        // screen (4:3 tablets) they get thinner to leave room for the toggle.
        float shoulderHeight = 0.11f * h;
        float shoulderWidth = Math.min(0.24f * h, (width / 2f - margin - 0.1f * h - gap) / 2f);
        place(LT, margin, margin, shoulderWidth, shoulderHeight);
        place(LB, margin + shoulderWidth + gap, margin, shoulderWidth, shoulderHeight);
        place(RT, width - margin - shoulderWidth, margin, shoulderWidth, shoulderHeight);
        place(RB, width - margin - 2 * shoulderWidth - gap, margin, shoulderWidth,
                shoulderHeight);
        float toggleWidth = 0.17f * h;
        toggle.set(width / 2f - toggleWidth / 2, margin, width / 2f + toggleWidth / 2,
                margin + 0.06f * h);

        // D-pad and A B X Y in the middle band, within reach of each thumb.
        dpad.centerX = margin + 0.26f * h;
        dpad.centerY = 0.36f * h;
        dpad.radius = 0.1f * h;
        dpad.arm = 0.04f * h;
        float faceX = width - margin - 0.2f * h;
        float faceY = 0.34f * h;
        float spread = 0.085f * h;
        float faceRadius = 0.052f * h;
        placeRound(A, faceX, faceY + spread, faceRadius);
        placeRound(B, faceX + spread, faceY, faceRadius);
        placeRound(X, faceX - spread, faceY, faceRadius);
        placeRound(Y, faceX, faceY - spread, faceRadius);

        // Back and Start at the bottom centre.
        float smallWidth = 0.16f * h;
        float smallHeight = 0.065f * h;
        float smallTop = h - margin - smallHeight;
        place(BACK, width / 2f - gap / 2 - smallWidth, smallTop, smallWidth, smallHeight);
        place(START, width / 2f + gap / 2, smallTop, smallWidth, smallHeight);

        // The sticks' zones: the lower left and lower right of the screen.
        float zoneTop = 0.5f * h;
        float stickRadius = 0.14f * h;
        setStick(moveStick, 0, zoneTop, 0.45f * width, h, margin + stickRadius,
                h - margin - stickRadius, stickRadius, width, height);
        setStick(punchStick, 0.55f * width, zoneTop, width, h,
                width - margin - stickRadius, h - margin - stickRadius, stickRadius, width,
                height);

        for (Key key : keys) {
            key.slop = 0.4f * gap;
        }
        text.setTextSize(0.042f * h);
        caption.setTextSize(0.028f * h);
        outline.setStrokeWidth(Math.max(2f, 0.004f * h));
    }

    private static void setStick(Stick stick, float left, float top, float right, float bottom,
            float restX, float restY, float radius, int width, int height) {
        stick.zone.set(left, top, right, bottom);
        stick.restX = restX;
        stick.restY = restY;
        stick.radius = radius;
        stick.screenWidth = width;
        stick.screenHeight = height;
        if (stick.pointer < 0) {
            stick.release();
        }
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
        drawToggle(canvas);
        if (!shown) {
            return;
        }
        drawStick(canvas, moveStick);
        drawStick(canvas, punchStick);
        drawDpad(canvas);
        for (Key key : keys) {
            drawKey(canvas, key);
        }
    }

    private void drawToggle(Canvas canvas) {
        fill.setColor(Ui.BACKGROUND);
        fill.setAlpha(170);
        outline.setColor(Ui.GOLD);
        outline.setAlpha(220);
        float corner = toggle.height() / 3;
        canvas.drawRoundRect(toggle, corner, corner, fill);
        canvas.drawRoundRect(toggle, corner, corner, outline);
        caption.setColor(Ui.TEXT);
        caption.setAlpha(230);
        centered(canvas, shown ? "Hide" : "Touch", toggle.centerX(), toggle.centerY(), caption);
    }

    private void drawKey(Canvas canvas, Key key) {
        boolean down = key.pointer >= 0;
        fill.setColor(down ? Ui.GOLD : key.color);
        fill.setAlpha(down ? PRESSED_ALPHA : key.color == Ui.SURFACE ? IDLE_ALPHA : 140);
        outline.setColor(Ui.TEXT);
        outline.setAlpha(down ? PRESSED_ALPHA : IDLE_ALPHA + 50);
        float corner = key.round ? key.bounds.height() / 2 : key.bounds.height() / 4;
        canvas.drawRoundRect(key.bounds, corner, corner, fill);
        canvas.drawRoundRect(key.bounds, corner, corner, outline);
        text.setColor(down ? Ui.BACKGROUND : Ui.TEXT);
        text.setAlpha(down ? 255 : 220);
        if (key.action == null) {
            centered(canvas, key.label, key.bounds.centerX(), key.bounds.centerY(), text);
            return;
        }
        if (key.bit == BACK || key.bit == START) {
            // Too small for two lines: the action goes above the button.
            centered(canvas, key.label, key.bounds.centerX(), key.bounds.centerY(), text);
            caption.setColor(Ui.MUTED);
            caption.setAlpha(220);
            centered(canvas, key.action, key.bounds.centerX(),
                    key.bounds.top - caption.getTextSize() * 0.9f, caption);
            return;
        }
        float line = key.bounds.height() / 4.5f;
        centered(canvas, key.label, key.bounds.centerX(), key.bounds.centerY() - line, text);
        caption.setColor(down ? Ui.BACKGROUND : Ui.MUTED);
        caption.setAlpha(down ? 255 : 220);
        centered(canvas, key.action, key.bounds.centerX(), key.bounds.centerY() + line, caption);
    }

    private void drawDpad(Canvas canvas) {
        float cx = dpad.centerX, cy = dpad.centerY, r = dpad.radius, a = dpad.arm;
        float corner = a / 2;
        fill.setColor(Ui.SURFACE);
        fill.setAlpha(IDLE_ALPHA);
        outline.setColor(Ui.TEXT);
        outline.setAlpha(IDLE_ALPHA + 50);
        RectF vertical = new RectF(cx - a, cy - r, cx + a, cy + r);
        RectF horizontal = new RectF(cx - r, cy - a, cx + r, cy + a);
        canvas.drawRoundRect(vertical, corner, corner, fill);
        canvas.drawRoundRect(horizontal, corner, corner, fill);
        canvas.drawRoundRect(vertical, corner, corner, outline);
        canvas.drawRoundRect(horizontal, corner, corner, outline);
        int pressed = dpad.buttons();
        if (pressed != 0) {
            fill.setColor(Ui.GOLD);
            fill.setAlpha(PRESSED_ALPHA);
            RectF arm = pressed == UP ? new RectF(cx - a, cy - r, cx + a, cy - a)
                    : pressed == DOWN ? new RectF(cx - a, cy + a, cx + a, cy + r)
                    : pressed == LEFT ? new RectF(cx - r, cy - a, cx - a, cy + a)
                    : new RectF(cx + a, cy - a, cx + r, cy + a);
            canvas.drawRoundRect(arm, corner, corner, fill);
        }
        caption.setColor(Ui.MUTED);
        caption.setAlpha(220);
        float pad = caption.getTextSize();
        centered(canvas, "Head butt", cx, cy - r - pad * 0.8f, caption);
        centered(canvas, "Low blow", cx, cy + r + pad * 0.8f, caption);
        caption.setTextAlign(Paint.Align.RIGHT);
        centered(canvas, "Stance", cx - r - pad * 0.5f, cy, caption);
        caption.setTextAlign(Paint.Align.LEFT);
        centered(canvas, "Taunt", cx + r + pad * 0.5f, cy, caption);
        caption.setTextAlign(Paint.Align.CENTER);
    }

    private void drawStick(Canvas canvas, Stick stick) {
        boolean held = stick.pointer >= 0;
        fill.setColor(Ui.SURFACE);
        fill.setAlpha(held ? IDLE_ALPHA + 30 : IDLE_ALPHA);
        outline.setColor(Ui.TEXT);
        outline.setAlpha(IDLE_ALPHA + 50);
        canvas.drawCircle(stick.centerX, stick.centerY, stick.radius, fill);
        canvas.drawCircle(stick.centerX, stick.centerY, stick.radius, outline);
        float knobX = stick.centerX + stick.x * stick.radius;
        float knobY = stick.centerY + stick.y * stick.radius;
        fill.setColor(held ? Ui.GOLD : Ui.TEXT);
        fill.setAlpha(held ? PRESSED_ALPHA : IDLE_ALPHA + 20);
        canvas.drawCircle(knobX, knobY, 0.42f * stick.radius, fill);
        caption.setColor(Ui.BACKGROUND);
        caption.setAlpha(230);
        centered(canvas, stick.label, knobX, knobY, caption);
    }

    // Draws text centred vertically on y, aligned on x by the paint's alignment.
    private static void centered(Canvas canvas, String value, float x, float y, Paint paint) {
        canvas.drawText(value, x, y - (paint.descent() + paint.ascent()) / 2, paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                float x = event.getX(index);
                float y = event.getY(index);
                if (toggle.contains(x, y)) {
                    setShown(!shown);
                    break;
                }
                if (shown) {
                    press(event.getPointerId(index), x, y);
                }
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < event.getPointerCount(); i++) {
                    Control control = pointers.get(event.getPointerId(i));
                    if (control != null) {
                        control.move(event.getX(i), event.getY(i));
                    }
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                release(event.getPointerId(index));
                break;
            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                break;
            default:
                return true;
        }
        update();
        return true;
    }

    private void press(int pointer, float x, float y) {
        for (Control control : controls) {
            if (control.pointer < 0 && control.hit(x, y)) {
                control.pointer = pointer;
                pointers.put(pointer, control);
                control.press(x, y);
                if (vibrate && !(control instanceof Stick)) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                }
                return;
            }
        }
    }

    private void release(int pointer) {
        Control control = pointers.get(pointer);
        pointers.remove(pointer);
        if (control != null && control.pointer == pointer) {
            control.pointer = -1;
            control.release();
        }
    }

    private void releaseAll() {
        pointers.clear();
        for (Control control : controls) {
            control.pointer = -1;
            control.release();
        }
    }

    private void setShown(boolean value) {
        shown = value;
        releaseAll();
    }

    private void update() {
        invalidate();
        int buttons = 0;
        for (Control control : controls) {
            buttons |= control.buttons();
        }
        if (buttons == sentButtons && moveStick.x == sentMoveX && moveStick.y == sentMoveY
                && punchStick.x == sentPunchX && punchStick.y == sentPunchY) {
            return;
        }
        sentButtons = buttons;
        sentMoveX = moveStick.x;
        sentMoveY = moveStick.y;
        sentPunchX = punchStick.x;
        sentPunchY = punchStick.y;
        listener.onPadState(buttons & ~(LT | RT), moveStick.x, moveStick.y, punchStick.x,
                punchStick.y, (buttons & LT) != 0 ? 1f : 0f, (buttons & RT) != 0 ? 1f : 0f);
    }
}

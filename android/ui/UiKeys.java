package io.github.englandlobster.lutcamera;
import android.view.KeyEvent;
final class UiKeys {
    static final int NONE=UiKeyActions.NONE,UP=UiKeyActions.UP,DOWN=UiKeyActions.DOWN,LEFT=UiKeyActions.LEFT,
        RIGHT=UiKeyActions.RIGHT,OK=UiKeyActions.OK,BACK=UiKeyActions.BACK,PLAY=UiKeyActions.PLAY;
    // Sony AppRoot.USER_KEYCODE: DIAL1 and DIAL2 left/right. These are
    // incremental controls, distinct from the physical P/A/S/M mode dial.
    static int dial(KeyEvent e){int k=e.getKeyCode(),s=e.getScanCode();
        if(k==526||k==529||s==526||s==529)return -1;
        if(k==525||k==528||s==525||s==528)return 1;
        return 0;
    }
    /** Rotary input (DIAL1/DIAL2/control wheel/ring) or null. */
    static ControlLayout.Input rotary(KeyEvent e){
        ControlLayout.Input input=ControlLayout.input(e.getScanCode());
        return input!=null?input:ControlLayout.input(e.getKeyCode());
    }
    static int rotaryDirection(KeyEvent e){
        int d=ControlLayout.direction(e.getScanCode());
        return d!=0?d:ControlLayout.direction(e.getKeyCode());
    }
    /** Physical PASM dial notification; must be consumed, see ControlLayout. */
    static boolean modeDial(KeyEvent e){return modeKey(e)!=0;}
    static int modeKey(KeyEvent e){
        int scan=e.getScanCode(),key=e.getKeyCode();
        return ControlLayout.modeDial(scan)?scan:ControlLayout.modeDial(key)?key:0;
    }
    static int key(KeyEvent e){int k=e.getKeyCode(),s=e.getScanCode();
        if(k==207||s==207)return PLAY;
        if(k==KeyEvent.KEYCODE_DPAD_UP||s==103)return UP;
        if(k==KeyEvent.KEYCODE_DPAD_DOWN||s==108)return DOWN;
        if(k==KeyEvent.KEYCODE_DPAD_LEFT||s==105)return LEFT;
        if(k==KeyEvent.KEYCODE_DPAD_RIGHT||s==106)return RIGHT;
        if(k==KeyEvent.KEYCODE_DPAD_CENTER||k==KeyEvent.KEYCODE_ENTER||s==232)return OK;
        if(k==KeyEvent.KEYCODE_BACK||k==KeyEvent.KEYCODE_MENU||s==514)return BACK;
        return NONE;
    }
    /** The trash key leaves the app; Android DEL keys (emulator) by key code. */
    static boolean exit(KeyEvent e){int k=e.getKeyCode();return UiKeyActions.exit(k,e.getScanCode())||k==KeyEvent.KEYCODE_DEL||k==KeyEvent.KEYCODE_FORWARD_DEL;}
    /** Power-zoom lever in playback: ZoomControl.TELE/WIDE/RELEASE/NONE.
     * The same Sony codes the capture page uses for the lens. */
    static int zoom(KeyEvent e){
        int lever=ZoomControl.key(e.getScanCode());
        return lever!=ZoomControl.NONE?lever:ZoomControl.key(e.getKeyCode());
    }
    /** Playback magnify key on bodies without a zoom lever (UiKeyActions.magnify). */
    static boolean magnify(KeyEvent e){return UiKeyActions.magnify(e.getKeyCode(),e.getScanCode());}
    static boolean shutter(KeyEvent e){int k=e.getKeyCode(),s=e.getScanCode();
        return s==516||s==517||s==518||k==516||k==517||k==518||k==KeyEvent.KEYCODE_CAMERA;
    }
}

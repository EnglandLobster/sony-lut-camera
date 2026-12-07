package io.github.englandlobster.lutcamera;

import com.sony.scalar.sysutil.ScalarInput;
import com.sony.scalar.sysutil.ScalarProperties;

public final class CameraInputsTest {
    public static final class FocusHold {
        public void startFocusHold(){throw new AssertionError("diagnostics started focus hold");}
        public void stopFocusHold(){throw new AssertionError("diagnostics stopped focus hold");}
    }
    public static final class PartialFocusHold {
        public void startFocusHold(){throw new AssertionError("diagnostics started focus hold");}
    }
    private static void check(boolean condition,String message){
        if(!condition)throw new AssertionError(message);
    }
    private static CameraInputs.ModeDial probe(){
        return new CameraInputs.ModeDial(CameraInputs.modePositions(),CameraInputs.has(572),CameraInputs.reportedDialPosition());
    }
    public static void main(String[] args){
        ScalarInput.mode=new ScalarInput.KeyStatus(0,539);
        ScalarProperties.positions=new int[]{537,538,539,540};
        check(probe().physical(),"nonempty mode property wins when 572 is invalid");
        ScalarInput.mode=new ScalarInput.KeyStatus(1,539);
        for(int[] empty:new int[][]{new int[0],null}){
            ScalarProperties.positions=empty;
            CameraInputs.ModeDial dial=probe();
            check(!dial.physical(),"valid 572 alone cannot prove a physical dial");
            dial.observe(572,539);
            dial.observe(572,-1);
            check(!dial.physical(),"unchanged or unreadable status is not evidence");
            dial.observe(624,-1);
            for(int command=628;command<=631;command++){
                check(ControlLayout.selectionMode(command)==ManualExposure.Mode.values()[command-628],"P/A/S/M command "+command);
                dial.observe(command,-1);
            }
            check(!dial.physical(),"still/movie and P/A/S/M commands are never position events");
            dial.observe(572,540);
            check(dial.physical(),"changed valid 572 proves presence");
            for(int position:new int[]{534,539,551,680}){
                dial=probe();
                dial.observe(position,-1);
                check(dial.physical(),"position key proves presence: "+position);
                dial.observe(572,-1);
                check(dial.physical(),"transient read failure cannot downgrade a proven dial");
            }
        }
        ScalarProperties.fail=true;
        check(probe().physical(),"property failure falls back to valid 572");
        ScalarInput.mode=new ScalarInput.KeyStatus(0,539);
        check(!probe().physical(),"property failure preserves invalid 572");
        ScalarInput.mode=null;
        check(!probe().physical(),"property failure preserves unknown 572");

        ScalarInput.ev=new ScalarInput.KeyStatus(0,515);
        check(CameraInputs.evStatus().position()==null,"a scan 620 status without valid=1 has no dial");
        ScalarInput.ev=new ScalarInput.KeyStatus(1,515);
        check(CameraInputs.evStatus().position().intValue()==-3,"bit 512 encodes a negative magnitude");
        ScalarInput.ev=new ScalarInput.KeyStatus(1,3);
        check(CameraInputs.evStatus().position().intValue()==3,"raw positive magnitude");
        ScalarInput.ev=new ScalarInput.KeyStatus(1,512);
        check(CameraInputs.evStatus().position().intValue()==0,"negative zero is zero");
        ScalarInput.ev=null;
        check(CameraInputs.evStatus()==null,"unavailable 620 probe");

        ScalarInput.ev=new ScalarInput.KeyStatus(0,515);
        check(CameraInputs.capabilities(CameraInputs.modePositions(),CameraInputs.evStatus(),PartialFocusHold.class).equals(
            "mode_switch_positions=error ev_dial=valid:0,status:515 key_logic=true focus_hold_api=false"),
            "error, invalid raw status and partial focus API diagnostics");
        ScalarProperties.fail=false;
        ScalarProperties.positions=null;
        ScalarInput.ev=null;
        check(CameraInputs.capabilities(CameraInputs.modePositions(),CameraInputs.evStatus(),Object.class).equals(
            "mode_switch_positions=null ev_dial=error key_logic=true focus_hold_api=false"),
            "null property and unavailable EV diagnostics");
        ScalarProperties.positions=new int[0];
        check(CameraInputs.modePositions().describe().equals("[]"),"empty property diagnostics");
        ScalarProperties.positions=new int[]{537,539};
        ScalarInput.ev=new ScalarInput.KeyStatus(1,515);
        check(CameraInputs.capabilities(CameraInputs.modePositions(),CameraInputs.evStatus(),FocusHold.class).equals(
            "mode_switch_positions=[537,539] ev_dial=valid:1,status:515 key_logic=true focus_hold_api=true"),
            "all four controls_ready diagnostics");
        System.out.println("camera inputs PASS");
    }
}

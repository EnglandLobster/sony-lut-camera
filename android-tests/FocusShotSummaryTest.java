package io.github.englandlobster.lutcamera;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class FocusShotSummaryTest {
    private static void check(boolean result,String context){
        if(!result)throw new AssertionError(context);
    }
    public static void main(String[] args){
        FocusShotSummary summary=new FocusShotSummary();
        final List<String> entries=new ArrayList<String>();
        FocusShotSummary.Journal journal=new FocusShotSummary.Journal(){
            public void event(String name,String detail){entries.add(name+" "+detail);}
        };
        summary.start();summary.start();
        summary.done(FocusFeedback.WORKING);
        summary.done(FocusFeedback.LOCK);
        summary.done(FocusFeedback.LOCK_WARN);
        check(summary.started()&&"2".equals(summary.last()),"first start and latest done");
        check(summary.focusWarning(false,false),"LOCK_WARN reports a focus warning even with firmware AF");
        summary.flush(journal);
        check(entries.equals(Arrays.asList("af_start ","af_done status=2")),"bounded SD summary: "+entries);
        summary.flush(journal);
        check(entries.size()==2&&!summary.started()&&"none".equals(summary.last()),"duplicate flush emits nothing");
        check(summary.focusWarning(true,false),"APP still awaiting AF");
        check(!summary.focusWarning(true,true)&&!summary.focusWarning(false,false),"normal cancellation or MF");
        summary.done(FocusFeedback.LOCK);
        check(!summary.started()&&!summary.focusWarning(true,false),"native result completes AF even without a public callback");
        summary.flush(journal);
        check(entries.get(2).equals("af_done status=1")&&entries.size()==3,"lock without native start is still journaled");
        summary.start();summary.done(FocusFeedback.CLEAR);summary.clear();
        summary.flush(journal);
        check(entries.size()==3,"released half-press does not spill into a later attempt");
        System.out.println("PASS FocusShotSummaryTest (SD events bounded and cancellation reason)");
    }
}

package dev.local.mcpagent;
public final class SculptAccessTest {
    public static void main(String[] args){
        for(String name:new String[]{"sculpt_status","sculpt_help","sculpt_review","sculpt_batch","sculpt_timelapse"})
            if(!SculptAccess.nativeTool(name))throw new AssertionError(name);
        for(String name:new String[]{"sculpt_unknown","get_screen","tap","ui_batch","get_screen_sequence","adb_shell","sculpt_ui"})
            if(SculptAccess.nativeTool(name))throw new AssertionError(name);
        if(!SculptAccess.routeAlive(true,true,false))throw new AssertionError("shell loss interrupted direct");
        if(SculptAccess.routeAlive(true,false,true))throw new AssertionError("direct edit switched to shell");
        if(SculptAccess.routeAlive(false,true,false))throw new AssertionError("shell edit switched to direct");
        if(!SculptAccess.routeAlive(false,false,true))throw new AssertionError("legacy transport unavailable");
        for(int bits=0;bits<32;bits++){
            boolean actual=SculptAccess.session((bits&1)!=0,(bits&2)!=0,(bits&4)!=0,(bits&8)!=0,(bits&16)!=0);
            if(actual!=(bits==15))throw new AssertionError(bits);
        }
    }
}

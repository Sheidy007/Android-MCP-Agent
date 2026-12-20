package dev.local.mcpagent;

/** Native project calls only. Screen and input tools keep the keyguard check. */
final class SculptAccess {
    static boolean nativeTool(String name){
        return switch(name){
            case "sculpt_status","sculpt_help","sculpt_review","sculpt_batch","sculpt_timelapse" -> true;
            default -> false;
        };
    }
    static boolean session(boolean active, boolean fullAdb, boolean localEnabled,
                           boolean sameWorker, boolean interrupted){
        return active && fullAdb && localEnabled && sameWorker && !interrupted;
    }
}

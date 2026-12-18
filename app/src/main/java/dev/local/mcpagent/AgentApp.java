package dev.local.mcpagent;
import android.app.Application;
public final class AgentApp extends Application {
    private static AgentApp instance;
    @Override public void onCreate(){super.onCreate();instance=this;}
    static AgentApp get(){return instance;}
}

package dev.local.mcpagent;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;

public final class SculptClientTest {
    private static void check(boolean valid) { if (!valid) throw new AssertionError(); }
    private static final class Fake implements SculptClient.Transport {
        int calls, lists, reviews, movies, polls;
        String state = "closed";
        boolean wrong, lose, failReview;
        public String call(String method,String line) throws Exception {
            if (method.equals("status")) return state;
            if (method.equals("open")) return state="open";
            if (method.equals("recover")) {
                state="open";
                return new JSONObject().put("jsonrpc","2.0").put("id",line)
                    .put("result",new JSONObject().put("isError",false)).toString();
            }
            check(method.equals("exchange"));
            JSONObject request = new JSONObject(line);
            if (request.has("hello")) return "{\"paired\":true,\"resume\":\"private\"}";
            JSONObject reply = new JSONObject().put("id",request.getString("id")).put("jsonrpc","2.0");
            JSONObject result = new JSONObject();
            if (request.getString("method").equals("tools/list")) {
                lists++;
                JSONArray tools = new JSONArray();
                for (String name:new String[]{"sculpt_context","stroke","bad","viewport_multiview"}) {
                    JSONObject props = new JSONObject().put("radius",new JSONObject().put("type","number"));
                    tools.put(new JSONObject().put("name",name).put("inputSchema",new JSONObject().put("properties",props)));
                }
                result.put("tools",tools);
            } else {
                JSONObject params = request.getJSONObject("params");
                String tool = params.getString("name");
                JSONArray content = new JSONArray();
                String message = "done";
                if (tool.equals("project_timelapse")) {
                    JSONObject args=params.getJSONObject("arguments");
                    if (args.getBoolean("status")) { polls++; message="saved Movies/SculptForge/test.mp4"; }
                    else { movies++; check(args.getInt("seconds")==15); message="running 1/450"; }
                } else if (tool.equals("viewport_multiview")) {
                    reviews++;
                    if (failReview) throw new IOException("capture failed");
                    int count=params.getJSONObject("arguments").getString("views").split(" ").length;
                    for (int i=0;i<count;i++)
                        content.put(new JSONObject().put("type","image").put("mimeType","image/png").put("data","YWJj"));
                } else if (tool.equals("sculpt_context")) message="{\"active_id\":7}";
                else {
                    calls++;
                    if (tool.equals("stroke")) check(params.getInt("expected_part_id")==7);
                    if (lose) throw new IOException("timeout");
                    if (wrong) reply.put("id","stale");
                }
                content.put(new JSONObject().put("type","text").put("text",message));
                result.put("content",content).put("isError",tool.equals("bad"));
            }
            return reply.put("result",result).toString();
        }
    }

    public static void main(String[] args) throws Exception {
        SculptClient client = new SculptClient();
        Fake fake = new Fake();
        JSONObject edit = new JSONObject().put("tool","stroke").put("expected_part_id",7);
        JSONArray steps = new JSONArray().put(edit);
        JSONObject a = new JSONObject().put("steps",steps).put("batch_id","a");
        JSONObject ok = new JSONObject(client.run("sculpt_batch",a,fake));
        check(ok.getBoolean("ok") && ok.getJSONArray("images").length()==3 && fake.calls==1);
        check(!ok.toString().contains("private"));
        check(!new JSONObject(client.run("sculpt_batch",a,fake)).getBoolean("ok") && fake.calls==1);
        steps.put(new JSONObject().put("tool","stroke"));
        check(client.run("sculpt_batch",a.put("batch_id","guard"),fake).contains("expected_part_id") && fake.calls==1);
        steps.put(1,new JSONObject().put("tool","typo"));
        check(!new JSONObject(client.run("sculpt_batch",a.put("batch_id","b"),fake)).getBoolean("ok") && fake.calls==1);
        steps.put(1,new JSONObject().put("tool","bad")).put(edit);
        String error = client.run("sculpt_batch",a,fake);
        check(fake.calls==3 && fake.reviews==1 && error.contains("Tool failed"));
        check(new JSONObject(new JSONObject(error).getString("message")).getJSONObject("progress").getInt("completed")==1);
        fake.wrong=true;
        check(client.run("sculpt_batch",a.put("batch_id","c"),fake).contains("ID/version") && fake.calls==4);
        fake.wrong=false;
        fake.lose=true;
        check(client.run("sculpt_batch",a.put("batch_id","d"),fake).contains("timeout") && fake.calls==5);
        fake.lose=false;
        fake.state="pending";
        check(client.run("sculpt_status",new JSONObject(),fake).contains("confirmed") && fake.calls==5);
        fake.failReview=true;
        a.put("steps",new JSONArray().put(edit));
        check(client.run("sculpt_batch",a.put("batch_id","e"),fake).contains("capture failed"));
        String status=client.run("sculpt_status",new JSONObject(),fake);
        check(status.contains("review") && status.contains("stopped") && fake.calls==6 && fake.lists==1);
        fake.state="pending";
        check(client.run("sculpt_batch",a.put("batch_id","f"),fake).contains("outstanding") && fake.calls==6);
        Fake movie=new Fake();
        check(client.run("sculpt_timelapse",new JSONObject(),movie).contains("saved Movies"));
        check(movie.movies==1 && movie.polls==1);
        JSONObject progress=new JSONObject().put("batch_id","test-progress").put("capture","progress")
            .put("steps",new JSONArray().put(edit).put(edit));
        JSONObject frames=new JSONObject(client.run("sculpt_batch",progress,movie));
        check(frames.getBoolean("ok") && frames.getJSONArray("images").length()==3 && movie.calls==2);
        System.out.println("SculptClientTest passed");
    }
}

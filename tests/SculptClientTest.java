package dev.local.mcpagent;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;

public final class SculptClientTest {
    private static void check(boolean valid) { if (!valid) throw new AssertionError(); }
    private static final class Fake implements SculptClient.Transport {
        int calls, lists, reviews, movies, polls;
        String state = "closed";
        int requestedWait;
        boolean wrong, lose, failReview, staleSheet;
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
                for (String name:new String[]{"sculpt_context","sculpt_checkpoint","stroke","bad","viewport_multiview","reference_compare"}) {
                    JSONObject props = new JSONObject().put("radius",new JSONObject().put("type","number"));
                    if(name.equals("viewport_multiview"))props.put("wait_ms",new JSONObject().put("type","number")).put("if_version",new JSONObject().put("type","string")).put("base_frame",new JSONObject().put("type","string"));
                    if(name.equals("reference_compare")) {
                        for(String field:new String[]{"size","index","zoom"})
                            props.put(field,new JSONObject().put("type","number"));
                        props.put("visual",new JSONObject().put("type","boolean"));
                    }
                    tools.put(new JSONObject().put("name",name).put("inputSchema",new JSONObject().put("properties",props)));
                }
                result.put("tools",tools);
            } else {
                JSONObject params = request.getJSONObject("params");
                String tool = params.getString("name");
                if(params.has("expected_version")) {
                    check(("v"+calls).equals(params.getString("expected_version")));
                    result.put("structuredContent",new JSONObject().put("ok",true)
                        .put("version","v"+(calls+(tool.equals("stroke")?1:0))));
                }
                JSONArray content = new JSONArray();
                String message = "done";
                if(tool.equals("sculpt_checkpoint"))message="checkpoint.sfproj";
                else if (tool.equals("project_timelapse")) {
                    JSONObject args=params.getJSONObject("arguments");
                    if (args.getBoolean("status")) { polls++; message="saved Movies/SculptForge/test.mp4"; }
                    else { movies++; check(args.getInt("seconds")==15); message="running 1/450"; }
                } else if(tool.equals("reference_compare")) {
                    check(params.getJSONObject("arguments").getBoolean("visual"));
                    result.put("structuredContent",new JSONObject().put("ok",true).put("version","v"+calls));
                    content.put(new JSONObject().put("type","image").put("mimeType","image/png").put("data","YWJj"));
                } else if (tool.equals("viewport_multiview")) {
                    if(!params.has("expected_version")){
                        result.put("structuredContent",new JSONObject().put("ok",true).put("version","v"+calls));
                        requestedWait=params.getJSONObject("arguments").optInt("wait_ms");
                        if(("v"+calls).equals(params.getJSONObject("arguments").optString("if_version"))){
                            content.put(new JSONObject().put("type","text").put("text",
                                new JSONObject().put("unchanged",true).put("version","v"+calls).toString()));
                            return reply.put("result",result.put("content",content).put("isError",false)).toString();
                        }
                    }
                    reviews++;
                    if (failReview) throw new IOException("capture failed");
                    JSONObject opts=params.getJSONObject("arguments");
                    String[] labels=opts.getString("views").split(" ");
                    int count=labels.length;
                    if(opts.has("base_frame") || opts.optBoolean("sheet")){
                        JSONArray frames=new JSONArray();
                        for(int k=0;k<count;k++){
                            JSONObject tile=new JSONObject().put("view",labels[k]).put("size",opts.getInt("size"))
                                .put("x",k*opts.getInt("size")).put("frame_id","f"+reviews+"-"+k);
                            if(!opts.optString("base_frame").isEmpty())tile.put("base_frame",opts.getString("base_frame"));
                            frames.put(tile);
                        }
                        message=new JSONObject().put("frames",frames).put("version",staleSheet&&reviews==2?"stale":"v"+calls).toString();
                        if(opts.optBoolean("sheet"))result.getJSONObject("structuredContent").put("receipt","reviewed");
                    }
                    if(params.getJSONObject("arguments").optBoolean("sheet"))count=1;
                    for (int i=0;i<count;i++)
                        content.put(new JSONObject().put("type","image").put("mimeType","image/png").put("data","YWJj"));
                } else if (tool.equals("sculpt_context")) message=new JSONObject().put("active_id",7).put("review",new JSONObject().put("version","v"+calls)).toString();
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
        SculptClient inspection=new SculptClient();
        Fake demo=new Fake();
        JSONObject survey=new JSONObject().put("survey",true);
        JSONObject full=new JSONObject(inspection.run("sculpt_review",survey,demo));
        check(full.getBoolean("ok")&&full.getJSONArray("images").length()==3&&full.getString("message").contains("reviewed"));
        Fake mixed=new Fake();mixed.staleSheet=true;
        check(!new JSONObject(new SculptClient().run("sculpt_review",survey,mixed)).getBoolean("ok"));
        JSONObject patch=new JSONObject().put("delta",true);
        check(new JSONObject(inspection.run("sculpt_review",patch,demo)).getBoolean("ok"));
        check(inspection.run("sculpt_review",patch,demo).contains("base_frame"));
        check(!inspection.run("sculpt_review",patch.put("views","right"),demo).contains("base_frame"));
        SculptClient many=new SculptClient();
        Fake sequence=new Fake();
        JSONArray entries=new JSONArray();
        for(int i=0;i<100;i++)entries.put(new JSONObject().put("tool","stroke").put("expected_part_id",7));
        JSONObject hundred=new JSONObject().put("expected_version","v0").put("batch_id","hundred").put("steps",entries);
        check(new JSONObject(many.run("sculpt_batch",hundred,sequence)).getBoolean("ok")&&sequence.calls==100);
        check(!new JSONObject(many.run("sculpt_batch",hundred,sequence)).getBoolean("ok")&&sequence.calls==100);
        check(many.run("sculpt_status",new JSONObject().put("since_version","v100"),sequence).contains("unchanged"));
        SculptClient watcher=new SculptClient();
        Fake feed=new Fake();
        JSONObject watch=new JSONObject().put("watch",true);
        check(new JSONObject(watcher.run("sculpt_review",watch,feed)).getJSONArray("images").length()==1);
        JSONObject unchanged=new JSONObject(watcher.run("sculpt_review",watch,feed));
        check(unchanged.getBoolean("ok")&&unchanged.getJSONArray("images").length()==0&&feed.reviews==1);
        check(new JSONObject(watcher.run("sculpt_review",new JSONObject().put("watch",true)
            .put("wait_ms",5000),feed)).getJSONArray("images").length()==0 && feed.requestedWait==5000);
        feed.calls++;
        check(new JSONObject(watcher.run("sculpt_review",watch,feed)).getJSONArray("images").length()==1);
        check(new JSONObject(watcher.run("sculpt_review",watch.put("views","right"),feed)).getJSONArray("images").length()==1);
        check(new JSONObject(watcher.run("sculpt_review",new JSONObject(),feed)).getJSONArray("images").length()==3);
        check(new JSONObject(watcher.run("sculpt_help",new JSONObject().put("query","@"),feed)).getString("message").split(" ").length==15);
        check(watcher.run("sculpt_help",new JSONObject().put("query","@observe"),feed).contains("reference_compare"));
        JSONObject boards=new JSONObject().put("references","0 1").put("zoom",2);
        check(new JSONObject(watcher.run("sculpt_review",boards,feed)).getJSONArray("images").length()==2);
        check(!new JSONObject(watcher.run("sculpt_review",boards.put("references","0 0"),feed)).getBoolean("ok"));
        check(!new JSONObject(watcher.run("sculpt_review",new JSONObject().put("size",1536),feed)).getBoolean("ok"));
        check(new JSONObject(watcher.run("sculpt_review",new JSONObject().put("size",1536).put("views","front"),feed)).getBoolean("ok"));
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
        JSONObject stopped=new JSONObject(new JSONObject(client.run("sculpt_status",new JSONObject().put("compact",true),fake))
            .getString("message")).getJSONObject("last_batch");
        check(stopped.getInt("step")==2 && stopped.getString("tool").equals("bad")
            && stopped.getInt("completed")==1 && stopped.getString("error").contains("Tool failed"));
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
        Fake bridge=new Fake();
        java.io.File dir=java.nio.file.Files.createTempDirectory("journal").toFile();
        SculptClient writer=new SculptClient();
        writer.attach(dir);
        JSONObject batch=new JSONObject().put("expected_version","v0").put("batch_id","persistent")
            .put("steps",new JSONArray().put(edit).put(edit)).put("sheet",true)
            .put("neutral",true).put("views","left30 front right45");
        JSONObject reply=new JSONObject(writer.run("sculpt_batch",batch,bridge));
        check(reply.getBoolean("ok") && reply.getJSONArray("images").length()==1 && bridge.calls==2);
        SculptClient restored=new SculptClient();
        restored.attach(dir);
        check(restored.run("sculpt_batch",batch,bridge).contains("duplicate") && bridge.calls==2);
        check(restored.run("sculpt_batch",batch.put("sheet",false),bridge).contains("Conflicting"));
        check(restored.run("sculpt_review",new JSONObject().put("views","front front"),bridge).contains("Duplicate"));
        bridge.lose=true;
        batch.put("batch_id","lost").put("expected_version","v2");
        check(restored.run("sculpt_batch",batch,bridge).contains("timeout"));
        SculptClient restart=new SculptClient();
        restart.attach(dir);
        bridge.lose=false;
        bridge.state="pending";
        check(restart.run("sculpt_status",new JSONObject(),bridge).contains("confirmed"));
        check(restart.run("sculpt_batch",batch,bridge).contains("duplicate") && bridge.calls==3);
        batch.put("batch_id","different");
        check(restart.run("sculpt_batch",batch,bridge).contains("Uncertain edit") && bridge.calls==3);
        check(new JSONObject(restart.run("sculpt_review",new JSONObject(),bridge)).getBoolean("ok"));
        check(new JSONObject(restart.run("sculpt_status",new JSONObject(),bridge)).getString("message").contains("inspected"));
        System.out.println("SculptClientTest passed");
    }
}

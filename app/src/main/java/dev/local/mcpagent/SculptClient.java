package dev.local.mcpagent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** One serial client per service. Never send a second request to resolve an uncertain first one. */
final class SculptClient {
    interface Transport { String call(String method, String line) throws Exception; }
    private final Map<String,JSONObject> catalog = new TreeMap<>();
    private final LinkedHashSet<String> recent = new LinkedHashSet<>();
    private final String prefix = UUID.randomUUID().toString();
    private long serial;
    private JSONObject last;
    private String pendingId;
    private String recovered;
    private static final Set<String> VIEWS = Set.of("front","right","left","back","top","bottom","three_quarter");

    private static void check(boolean valid, String reason) throws IOException {
        if (!valid) throw new IOException(reason);
    }

    private void connect(Transport t, boolean status) throws Exception {
        String state = t.call("status","");
        if ("pending".equals(state) && status && pendingId!=null) {
            JSONObject reply = new JSONObject(t.call("recover",pendingId));
            check(pendingId.equals(reply.opt("id")) && "2.0".equals(reply.opt("jsonrpc")), "Recovery ID mismatch");
            JSONObject result = reply.optJSONObject("result");
            recovered = pendingId + (result!=null && Boolean.FALSE.equals(result.opt("isError"))
                && !reply.has("error") ? " confirmed" : " error or unknown");
            pendingId = null;
            return;
        }
        if ("open".equals(state)) return;
        check("closed".equals(state),"Bridge "+state+". Resolve the outstanding reply first. Do not resend.");
        catalog.clear();
        check("open".equals(t.call("open","")), "Enable AI Live in SculptForge");
        JSONObject hello = new JSONObject(t.call("exchange",
            new JSONObject().put("hello","sculptforge-live").put("v",1).put("client","Android MCP").toString()));
        check(Boolean.TRUE.equals(hello.opt("paired")), "Approve the connection in SculptForge");
    }

    private JSONObject rpc(Transport t, String method, JSONObject params) throws Exception {
        String id = prefix+"-"+(++serial);
        String line = new JSONObject().put("jsonrpc","2.0").put("id",id).put("method",method)
            .put("params",params).toString();
        check(line.getBytes(StandardCharsets.UTF_8).length<=65536,"Request exceeds 64 KiB");
        pendingId = id;
        JSONObject reply = new JSONObject(t.call("exchange",line));
        check(id.equals(reply.opt("id")) && "2.0".equals(reply.opt("jsonrpc")), "Unexpected RPC reply ID/version");
        pendingId = null;
        if (reply.has("error")) throw new IOException("RPC error: "+reply.getJSONObject("error").optString("message"));
        return reply.getJSONObject("result");
    }

    private void load(Transport t) throws Exception {
        if (!catalog.isEmpty()) return;
        JSONArray tools = rpc(t,"tools/list",new JSONObject()).getJSONArray("tools");
        Map<String,JSONObject> live = new TreeMap<>();
        for (int i=0;i<tools.length();i++) {
            JSONObject tool = tools.getJSONObject(i);
            live.put(tool.getString("name"),tool);
        }
        check(live.containsKey("sculpt_context"),"Update SculptForge");
        catalog.putAll(live);
    }

    private String help(Transport t, JSONObject a) throws Exception {
        if (a.optBoolean("refresh")) catalog.clear();
        load(t);
        String query = a.getString("query").trim().toLowerCase(Locale.ROOT);
        check(!query.isEmpty(),"Give a tool name or substring");
        if (catalog.containsKey(query)) return catalog.get(query).toString();
        JSONArray matches = new JSONArray();
        for (String name : catalog.keySet()) {
            if (!name.contains(query)) continue;
            matches.put(name);
            if (matches.length()==24) break;
        }
        return "First 24 matching names. Ask again with an exact name for its schema. "+matches;
    }

    private void validate(JSONObject step) throws Exception {
        for (Iterator<String> keys=step.keys();keys.hasNext();) {
            String field = keys.next();
            check(Set.of("tool","args","expected_part_id").contains(field),"Unknown step field "+field);
        }
        String name = step.getString("tool");
        check(catalog.containsKey(name),"Unknown tool "+name+". Check sculpt_help.");
        JSONObject schema = catalog.get(name).getJSONObject("inputSchema");
        JSONObject properties = schema.getJSONObject("properties");
        JSONObject args = step.has("args") ? step.getJSONObject("args") : new JSONObject();
        JSONArray required = schema.optJSONArray("required");
        for (int j=0;required!=null && j<required.length();j++)
            check(args.has(required.getString(j)),name+" needs "+required.getString(j));
        check(args.length()<=64,"Too many arguments");
        for (Iterator<String> it=args.keys();it.hasNext();) {
            String key = it.next();
            check(properties.has(key),name+": unknown argument "+key);
            String type = properties.getJSONObject(key).optString("type");
            Object value = args.get(key);
            boolean valid = switch(type) {
                case "number" -> value instanceof Number;
                case "integer" -> value instanceof Number n && n.doubleValue()==n.longValue();
                case "boolean" -> value instanceof Boolean;
                case "string" -> value instanceof String;
                case "array" -> value instanceof JSONArray;
                case "object" -> value instanceof JSONObject;
                default -> false;
            };
            check(valid,name+"."+key+" expects "+type);
        }
        if (Set.of("stroke","stroke_screen","stroke_reference","stroke_sequence","surface_pick").contains(name))
            check(step.has("expected_part_id"),"Set expected_part_id from sculpt_status for "+name);
        if (step.has("expected_part_id"))
            check(step.get("expected_part_id") instanceof Number n && n.longValue()>0 &&
                n.longValue()<=4294967295L && n.doubleValue()==n.longValue(),"Bad expected_part_id");
    }

    private static JSONObject review(JSONObject a) throws Exception {
        String views = a.optString("views","front right three_quarter").trim();
        String[] list = views.split("\\s+");
        check(list.length<=3,"Choose up to three views");
        for (String item:list) check(VIEWS.contains(item),"Unknown view "+item);
        int size = a.optInt("size",384);
        check(size>=256 && size<=512,"Size must be 256..512");
        JSONObject args=new JSONObject().put("views",views).put("size",size);
        if (a.has("center") || a.has("radius")) {
            check(a.has("center") && a.has("radius") && a.getDouble("radius")>0,"Supply center and radius");
            args.put("center",a.getString("center")).put("radius",a.getDouble("radius"));
        }
        return new JSONObject().put("tool","viewport_multiview").put("args",args);
    }

    private String execute(Transport t, JSONObject step, JSONArray images) throws Exception {
        JSONObject params = new JSONObject().put("name",step.getString("tool"))
            .put("arguments",step.has("args") ? step.getJSONObject("args") : new JSONObject());
        if (step.has("expected_part_id")) params.put("expected_part_id",step.getLong("expected_part_id"));
        JSONObject result = rpc(t,"tools/call",params);
        JSONArray content = result.getJSONArray("content");
        StringBuilder message = new StringBuilder();
        int prior=images.length();
        int bytes = 0;
        for (int i=0;i<content.length();i++) {
            JSONObject item = content.getJSONObject(i);
            if ("text".equals(item.getString("type"))) message.append(item.getString("text")).append('\n');
            else if ("image".equals(item.getString("type"))) {
                String data = item.getString("data");
                bytes += data.length();
                check("image/png".equals(item.getString("mimeType")) && images.length()<3 && bytes<=5000000,
                    "Image budget exceeded. Use smaller views.");
                images.put(new JSONObject().put("mime","image/png").put("data",data));
            } else throw new IOException("Unexpected content");
        }
        check(Boolean.FALSE.equals(result.opt("isError")),"Tool failed: "+message);
        check(content.length()>0,"Empty result");
        if ("viewport_multiview".equals(step.getString("tool")) && !params.getJSONObject("arguments").has("recent")) {
            String views = params.getJSONObject("arguments").optString("views","front right three_quarter");
            check(images.length()-prior==views.trim().split("\\s+").length,"Missing review image");
        }
        return message.toString().trim();
    }

    private static String response(boolean ok,String message,JSONArray images) throws Exception {
        return new JSONObject().put("ok",ok).put("message",message).put("images",images).toString();
    }

    synchronized String run(String name,JSONObject a,Transport t) throws Exception {
        JSONArray images = new JSONArray();
        JSONObject report = new JSONObject();
        try {
            connect(t,"sculpt_status".equals(name));
            switch(name) {
                case "sculpt_timelapse": {
                    JSONObject args=new JSONObject().put("seconds",a.optInt("seconds",15))
                        .put("fps",a.optInt("fps",8)).put("status",a.optBoolean("status"));
                    JSONObject movie=new JSONObject().put("tool","project_timelapse").put("args",args);
                    long until=System.nanoTime()+55000000000L;
                    String state=execute(t,movie,images);
                    args.put("status",true);
                    while (state.startsWith("running") && !a.optBoolean("status") && System.nanoTime()<until) {
                        Thread.sleep(1000);
                        state=execute(t,movie,images);
                    }
                    if (state.startsWith("running")) state+=". Poll sculpt_timelapse with status=true.";
                    return response(true,state,images);
                }
                case "sculpt_help": return response(true,help(t,a),images);
                case "sculpt_status": {
                    JSONObject context = new JSONObject(execute(t,new JSONObject().put("tool","sculpt_context")
                        .put("args",new JSONObject().put("offset",a.optInt("offset",0))),images));
                    return response(true,context.put("last_batch",last).put("last_recovery",recovered).toString(),images);
                }
                case "sculpt_review": {
                    JSONObject request=review(a);
                    if (a.has("recent")) request.put("args",new JSONObject().put("recent",a.getInt("recent")));
                    return response(true,execute(t,request,images),images);
                }
                case "sculpt_batch": break;
                default: throw new IOException("Unknown SculptForge operation");
            }
            String key = a.getString("batch_id");
            check(key.matches("[A-Za-z0-9._-]{1,64}"),"Invalid batch_id");
            check(!recent.contains(key),"Duplicate batch_id. Inspect sculpt_status and sculpt_review.");
            JSONArray steps = a.getJSONArray("steps");
            check(steps.length()>0 && steps.length()<=12,"Expected 1..12 steps");
            String mode=a.optString("capture","review");
            check(Set.of("review","compare","progress").contains(mode),"Invalid capture mode");
            boolean compare=!mode.equals("review");
            if (compare && !a.has("views")) a.put("views","front");
            JSONObject capture = review(a);
            if (compare) check(VIEWS.contains(capture.getJSONObject("args").getString("views")),"Choose one view for comparison");
            load(t);
            check(catalog.containsKey("viewport_multiview"),"Final review unavailable. Refresh sculpt_help.");
            boolean checkpoint=a.optBoolean("checkpoint");
            for (int i=0;i<steps.length();i++) {
                JSONObject step=steps.getJSONObject(i);
                validate(step);
                String tool=step.getString("tool");
                check(!tool.equals("project_timelapse"),"Use sculpt_timelapse explicitly");
                if (tool.contains("merge") || tool.contains("remesh") || tool.contains("boolean") ||
                    tool.equals("part_delete") || tool.equals("sculpt_stage")) checkpoint=true;
            }
            if (checkpoint) check(catalog.containsKey("sculpt_checkpoint"),"Checkpoint unavailable");
            recent.add(key);
            if (recent.size()>128) recent.remove(recent.iterator().next());
            recovered = null;
            last = new JSONObject().put("batch_id",key).put("completed",0);
            JSONArray results = new JSONArray();
            report.put("progress",last).put("results",results);
            if (compare) {
                last.put("phase","before");
                capture.getJSONObject("args").put("framing","start");
                report.put("before",execute(t,capture,images));
                capture.getJSONObject("args").put("framing","reuse");
            }
            if (checkpoint) {
                last.put("phase","checkpoint");
                last.put("checkpoint",execute(t,new JSONObject().put("tool","sculpt_checkpoint"),new JSONArray()));
            }
            long start = System.nanoTime();
            for (int i=0;i<steps.length();i++) {
                JSONObject step = steps.getJSONObject(i);
                last.put("phase","step").put("tool",step.getString("tool")).put("step",i+1);
                check(System.nanoTime()-start<70000000000L,"Batch deadline");
                long before = System.nanoTime();
                // Intermediate images are replaced by the final review.
                String text = execute(t,step,new JSONArray());
                last.put("completed",i+1);
                if (mode.equals("progress") && i+1==steps.length()/2) {
                    last.put("phase","midpoint");
                    report.put("after_step_"+(i+1),execute(t,capture,images));
                }
                results.put(new JSONObject().put("tool",step.getString("tool")).put("ms",(System.nanoTime()-before)/1000000)
                    .put("text",text.length()>3000?text.substring(0,3000)+" [truncated]":text));
            }
            last.put("phase","review").put("tool","viewport_multiview");
            report.put("review",execute(t,capture,images));
            last.put("phase","done");
            return response(true,report.toString(),images);
        } catch(Exception failure) {
            String reason = failure instanceof IOException ? failure.getMessage() : failure.getClass().getSimpleName();
            if (report.has("progress")) {
                last.put("stopped",true);
                if (pendingId!=null) last.put("uncertain_rpc",pendingId);
            }
            report.put("error",reason==null?"Failed":reason.substring(0,Math.min(500,reason.length())))
                .put("next","Check sculpt_status and the scene before continuing. Never replay an uncertain edit.");
            return response(false,report.toString(),null);
        }
    }
}

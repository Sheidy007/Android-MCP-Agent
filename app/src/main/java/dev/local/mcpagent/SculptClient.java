package dev.local.mcpagent;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** One serial client per service. Never send a second request to resolve an uncertain first one. */
final class SculptClient {
    interface Transport { String call(String method, String line) throws Exception; }
    private final Map<String,JSONObject> catalog = new TreeMap<>();
    private final LinkedHashMap<String,JSONObject> recent = new LinkedHashMap<>();
    private File journal;
    private boolean unreadable, writing;
    private JSONObject structured;
    private String expected, deliveredVersion, inspectedStatus;
    private String watchView="", watchVersion="", patchId="", patchKey="";
    private static String conciseReview(String raw) {
        try {
            JSONObject reply=new JSONObject(raw);
            JSONArray frames=reply.optJSONArray("frames");
            if(frames==null)return raw;
            for(int i=0;i<frames.length();i++)frames.getJSONObject(i).remove("world_to_clip_columns");
            reply.remove("cache_hits");reply.remove("render_ms");reply.remove("pack_ms");
            return reply.toString();
        }catch(Exception ignored){return raw;}
    }
    private boolean requiresInspection(){
        return journal!=null && last!=null && last.optBoolean("unknown") && !last.optBoolean("inspected");
    }
    private final Set<String> delivered=new TreeSet<>();
    private static final Set<String> REQUIRED=Set.of("front","left","right","top","bottom","back","three_quarter");

    // No scene images, prompts, bridge credentials or unfiltered tool replies on disk.
    synchronized void attach(File dir) {
        journal = new File(dir,"sculpt-operations.json");
        if (!journal.exists()) return;
        try {
            if(journal.length()>4L*1024*1024){unreadable=true;return;}
            JSONObject stored = new JSONObject(new String(Files.readAllBytes(journal.toPath()),StandardCharsets.UTF_8));
            JSONArray rows=stored.getJSONArray("entries");
            for(int i=0;i<rows.length();i++) {
                last=rows.getJSONObject(i);
                recent.put(last.getString("batch_id"),last);
            }
            if (last!=null && !last.optBoolean("finished")) {
                last.put("unknown",true);
                pendingId=stored.optString("pending",null);
            }
        } catch(Exception e) { unreadable=true; }
    }

    private void persist() throws Exception {
        if(journal==null || unreadable) return;
        JSONArray rows=new JSONArray();
        for(JSONObject row:recent.values()) rows.put(row);
        byte[] bytes=new JSONObject().put("entries",rows).put("pending",pendingId)
            .toString().getBytes(StandardCharsets.UTF_8);
        File tmp=new File(journal.getParentFile(),journal.getName()+".tmp");
        try(FileOutputStream out=new FileOutputStream(tmp)){
            out.write(bytes);
            out.getFD().sync();
        }
        Files.move(tmp.toPath(),journal.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }

    private static String digest(JSONObject request) throws Exception {
        byte[] hash=MessageDigest.getInstance("SHA-256").digest(request.toString().getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(hash);
    }
    private final String prefix = UUID.randomUUID().toString();
    private long serial;
    private JSONObject last;
    private String pendingId;
    private String recovered;
    private static final Set<String> VIEWS = Set.of("front","right","left","back","top","bottom","three_quarter","left30","right30","left45","right45","left60","right60");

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
            if(last!=null) {last.put("recovery",recovered);persist();}
            return;
        }
        if ("open".equals(state)) return;
        check("closed".equals(state),"Bridge "+state+". Resolve the outstanding reply first. Do not resend.");
        catalog.clear();delivered.clear();watchVersion="";watchView="";patchId="";patchKey="";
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
        if(writing) persist();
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

    // Intents are discovery only. Never infer a mutating command from a vague request.
    private static final String[] ROUTES={
        "@observe sculpt_context reference_list reference_compare viewport_multiview",
        "@inspect frame_pick surface_pick surface_contact sculpt_sections brush_list uv_sheet view_closeup view_turntable",
        "@create part_append sculpt_loft reference_add reference_set reference_calibrate reference_hull sculpt_lid tube_from_curve",
        "@reshape sculpt_pin sculpt_handles sculpt_move surface_fit transform deform_relax place_parts tube_repath",
        "@sculpt stroke stroke_reference stroke_sequence brush_create brush_save brush_load brush_use brush_set_alpha",
        "@select part_select part_visibility part_solo part_show_all mask_clear mask_lasso mask_by_facegroup mask_invert",
        "@separate part_detach part_bisect part_split_groups part_split_masked",
        "@combine sculpt_merge_copy part_join_copy curve_bridge part_boolean solidify",
        "@refine sculpt_branch workspace_trim remesh qremesh mesh_fix subdiv_divide subdiv_level dyntopo micro_divide",
        "@detail surface_pattern detail_pass layer_add layer_set_weight micro_noise mane_lock mane_guide mane_groom",
        "@paint uv_auto uv_unwrap uv_pack texture_views texture_project texture_import texture_create",
        "@material material_recipe texture_channels texture_map_import mesh_maps bake micro_bake displace_map",
        "@validate asset_check mesh_check uv_info skeleton_info mesh_info",
        "@checkpoint sculpt_checkpoint sculpt_trial sculpt_stage sculpt_brief sculpt_card sculpt_landmark",
        "@finish save_project export_glb export_lods texture_export skeleton_bind skeleton_weight skeleton_clip skeleton_pose"
    };

    private String survey(Transport t,JSONObject a,JSONArray images) throws Exception {
        for(String key:List.of("recent","watch","views","center","radius","references","delta","zoom","u","v","opacity","markers"))
            check(!a.has(key),"Omit "+key+" for a full survey");
        int size=a.optInt("size",256);
        check(size>=256 && size<=320,"Survey size 256..320 per tile");
        JSONArray sheets=new JSONArray();
        String version=null;
        int bytes=0;
        try {
            for(String group:List.of("front right left","back top bottom","three_quarter")){
                JSONObject request=review(new JSONObject().put("views",group).put("size",size)
                    .put("neutral",true).put("sheet",true));
                String raw=execute(t,request,images);
                JSONObject board=new JSONObject(conciseReview(raw));
                check(structured!=null && structured.getString("version").equals(board.getString("version")),
                    "Unconfirmed survey version");
                expected=structured.getString("version");
                if(version==null)version=expected;
                check(version.equals(expected),"Scene changed during survey");
                JSONArray frames=board.getJSONArray("frames");
                String[] labels=group.split(" ");
                check(frames.length()==labels.length,"Missing survey tile");
                for(int i=0;i<labels.length;i++){
                    JSONObject f=frames.getJSONObject(i);
                    check(labels[i].equals(f.getString("view")) && f.getInt("size")==size &&
                        f.getInt("x")==size*i && !f.getString("frame_id").isEmpty(),"Invalid survey tile");
                }
                bytes+=images.getJSONObject(images.length()-1).getString("data").length();
                check(bytes<=5000000,"Survey exceeds transfer budget");
                sheets.put(frames);
            }
            String receipt=structured.getString("receipt");
            check(!receipt.isEmpty()&&delivered.containsAll(REQUIRED),"Missing inspection receipt");
            return response(true,new JSONObject().put("version",version).put("receipt",receipt)
                .put("sheets",sheets).put("next","Inspect all seven views before deciding.").toString(),images);
        }catch(Exception e){
            delivered.clear();
            throw e;
        }
    }

    private String boards(Transport t,JSONObject a,JSONArray images) throws Exception {
        for(String k:List.of("views","recent","watch","center","radius","sheet","neutral"))
            check(!a.has(k),"Omit "+k+" for photo boards");
        String[] refs=a.getString("references").trim().split("\\s+");
        check(refs.length<=3 && new HashSet<>(Arrays.asList(refs)).size()==refs.length,"Use 1..3 distinct indices");
        int size=a.optInt("size",a.optBoolean("compact")?256:384);
        check(size>=256 && size<=(refs.length==1?768:384),"Photo boards: 256..384, up to 768 for one");
        load(t);
        if(a.optBoolean("workspace")||a.has("focus")||a.has("silhouette")){
            check(size<=384,"Workspace tiles up to 384");
            JSONObject args=new JSONObject().put("indices",String.join(" ",refs)).put("visual",true).put("size",size);
            for(String field:List.of("zoom","u","v","markers","opacity","silhouette","focus"))
                if(a.has(field))args.put(field,a.get(field));
            if(a.has("focus")&&!a.has("zoom"))args.put("zoom",3);
            JSONObject step=new JSONObject().put("tool","reference_compare").put("args",args);
            validate(step);
            String result=execute(t,step,images);
            JSONObject metadata=new JSONObject(result);
            check(images.length()==1&&structured!=null&&structured.getString("version").equals(metadata.getString("version"))&&
                metadata.getJSONArray("rows").length()==refs.length+(a.has("focus")?1:0),"Incomplete photo sheet");
            return response(true,result,images);
        }
        List<JSONObject> requests=new ArrayList<>();
        for(String index:refs){
            check(index.matches("0|[1-9][0-9]{0,5}"),"Invalid reference index");
            JSONObject args=new JSONObject().put("index",Integer.parseInt(index)).put("visual",true).put("size",size);
            for(String k:List.of("zoom","u","v","opacity","markers"))if(a.has(k))args.put(k,a.get(k));
            JSONObject step=new JSONObject().put("tool","reference_compare").put("args",args);
            validate(step);
            requests.add(step);
        }
        int bytes=0;
        String version=null;
        JSONArray markers=new JSONArray();
        for(JSONObject step:requests){
            int prior=images.length();
            String caption=execute(t,step,images);
            if(a.optBoolean("markers")){
                JSONArray labels=new JSONObject(caption).optJSONArray("markers");
                markers.put(labels==null?new JSONArray():labels);
            }
            check(images.length()==prior+1 && structured!=null,"Missing photo board or version");
            expected=structured.getString("version");
            if(version==null)version=expected;
            check(!expected.isEmpty()&&expected.equals(version),"Scene changed during comparison");
            bytes+=images.getJSONObject(prior).getString("data").length();
            check(bytes<=5000000,"Use smaller boards");
        }
        return response(true,new JSONObject().put("version",version).put("indices",a.getString("references"))
            .put("markers",markers.length()>0?markers:null).put("panels","reference | clay | overlay").toString(),images);
    }

    private String help(Transport t, JSONObject a) throws Exception {
        if (a.optBoolean("refresh")) catalog.clear();
        load(t);
        String query = a.getString("query").trim().toLowerCase(Locale.ROOT);
        check(!query.isEmpty(),"Give a tool name or substring");
        if(query.startsWith("@")){
            // Preserve the old discovery query without advertising a nonexistent alias.
            if(query.equals("@rig")){
                JSONArray hits=new JSONArray();
                for(String tool:List.of("skeleton_bind","skeleton_weight","skeleton_pose","skeleton_clip","face_shapes_generate"))
                    if(catalog.containsKey(tool))hits.put(tool);
                return hits.toString();
            }
            StringJoiner names=new StringJoiner(" ");
            for(String line:ROUTES){
                String[] keys=line.split(" ");
                names.add(keys[0]);
                if(!keys[0].equals(query))continue;
                JSONArray hits=new JSONArray();
                for(int i=1;i<keys.length;i++)if(catalog.containsKey(keys[i]))hits.put(keys[i]);
                return hits.toString();
            }
            return names.toString();
        }
        if (catalog.containsKey(query)) {
            JSONObject found=new JSONObject(catalog.get(query).toString());
            switch(query) {
                case "surface_contact" -> found.put("example","target_id=3 tolerance=0.005. Inspect gap_world and inside_world on a convex target.");
                case "sculpt_handles" -> found.put("example","moves=A,0.02,0,0,0.2,0.1|B,0,0.01,0,0.1,0.05");
                case "sculpt_pin" -> found.put("example","label=A pick_id=<current frame_pick hit>");
                case "reference_hull" -> found.put("example","indices=0 1 resolution=64. Calibrated Scene cutouts with alpha.");
                case "texture_views" -> found.put("example","indices=0 1 size=1024. Inspect UVs and masks first.");
                case "part_detach" -> found.put("example","mode=island triangle=<frame_pick hit> preview=true")
                    .put("effect","Read counts first. Commit with preview=false. Original hidden. Open borders are not capped.");
                case "part_bisect" -> found.put("example","normal=1,0,0 point=0,0,0")
                    .put("effect","Closed baked mesh only, before rig. Two capped halves. Check UVs.");
                case "part_join_copy" -> found.put("example","ids=3 7")
                    .put("effect","Include active ID. Originals hidden. No welding. Repack different textures only on request.");
                case "skeleton_bind" -> found.put("example","joints=Base,-1,0,0,0,1|Lid,0,0,1,0,0.3")
                    .put("effect","Bind active mesh. Attach another rigid part via source_id and rigid=Lid.");
                case "skeleton_clip" -> found.put("example","action=key time=0.5")
                    .put("effect","Record current pose. Sample by time. Reset to bind before export_glb rig=true.");
                case "texture_map_import" -> found.put("example","channel=roughness component=g path=<staged ORM png>")
                    .put("effect","Replace one base material channel. Dimensions must match.");
                case "sculpt_move" -> found.put("example","pick_id from frame_pick, delta=0.01,0,0 radius=0.08 depth=0.04")
                    .put("effect","Smooth local displacement. Stale pick or delta longer than radius is refused.");
                case "sculpt_stage" -> found.put("example","strict=true stage=1 goal=Cabinet stages=dimensions|panels|hinges|delivery note=Inspect dimensions")
                    .put("effect","Advance only after seven neutral views. Submit receipt, worst, next_edit and verified separately.");
                case "frame_pick" -> found.put("example","frame_id from sculpt_review, u=0.5 v=0.45 radius=0.05")
                    .put("effect","Preview only. Blocked if another part is in front. Isolate and review again.");
            }
            return found.toString();
        }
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
        if (Set.of("stroke","stroke_screen","stroke_reference","stroke_sequence","surface_pick","mane_guide","sculpt_landmark","sculpt_move","sculpt_merge_copy","sculpt_lid","sculpt_card","frame_pick","sculpt_sections","uv_sheet","texture_reference_image","view_turntable","view_closeup").contains(name))
            check(step.has("expected_part_id"),"Set expected_part_id from sculpt_status for "+name);
        if (step.has("expected_part_id"))
            check(step.get("expected_part_id") instanceof Number n && n.longValue()>0 &&
                n.longValue()<=4294967295L && n.doubleValue()==n.longValue(),"Bad expected_part_id");
    }

    private static JSONObject review(JSONObject a) throws Exception {
        String views = a.optString("views",a.optBoolean("compact")?"three_quarter":"front right three_quarter").trim();
        String[] list = views.split("\\s+");
        check(new HashSet<>(Arrays.asList(list)).size()==list.length,"Duplicate view");
        check(list.length<=3,"Choose up to three views");
        for (String item:list) check(VIEWS.contains(item),"Unknown view "+item);
        int size = a.optInt("size",a.optBoolean("compact")?256:384);
        check(size>=256 && size<=(list.length==1?1536:512),"Size 256..512, up to 1536 for one view");
        JSONObject args=new JSONObject().put("views",views).put("size",size);
        for(String field:List.of("neutral","sheet","adaptive")) if(a.has(field))args.put(field,a.getBoolean(field));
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
        if(expected!=null)params.put("expected_version",expected);
        long sent=System.nanoTime();
        JSONObject result = rpc(t,"tools/call",params);
        structured=result.optJSONObject("structuredContent");
        if(structured!=null)structured.put("rpc_ms",(System.nanoTime()-sent)/1000000);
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
        if(structured!=null){
            check(Boolean.TRUE.equals(structured.opt("ok")) && structured.opt("version") instanceof String,
                "Inconsistent structured result. Inspect status.");
            structured.put("image_base64_bytes",bytes);
        }
        if(expected!=null) {
            check(structured!=null && structured.optBoolean("ok") && !structured.optString("version").isEmpty(),
                "Missing version confirmation. Inspect status.");
            expected=structured.getString("version");
        }
        check(content.length()>0,"Empty result");
        if ("viewport_multiview".equals(step.getString("tool")) && !params.getJSONObject("arguments").has("recent")) {
            JSONObject request=params.getJSONObject("arguments");
            if(request.has("if_version") && images.length()==prior){
                JSONObject status=new JSONObject(message.toString());
                String version=request.getString("if_version");
                check(status.optBoolean("unchanged") && structured!=null && version.equals(structured.optString("version"))
                    && version.equals(status.optString("version")),"Invalid unchanged response");
                return status.toString(); // not an image, no inspection credit
            }
            String views = request.optString("views","front right three_quarter");
            check(images.length()-prior==(params.getJSONObject("arguments").optBoolean("sheet")?1:views.trim().split("\\s+").length),"Missing review image");
        }
        if("viewport_multiview".equals(step.getString("tool")) && structured!=null){
            JSONObject request=params.getJSONObject("arguments");
            String version=structured.getString("version");
            if(!version.equals(deliveredVersion)){deliveredVersion=version;delivered.clear();}
            if(request.optBoolean("neutral") && !request.has("base_frame") && !request.has("center") && !request.has("framing") && !request.has("recent"))
                delivered.addAll(Arrays.asList(request.getString("views").trim().split("\\s+")));
        }
        return message.toString().trim();
    }

    private static String response(boolean ok,String message,JSONArray images) throws Exception {
        return new JSONObject().put("ok",ok).put("message",message).put("images",images).toString();
    }

    synchronized String run(String name,JSONObject a,Transport t) throws Exception {
        JSONArray images = new JSONArray();
        JSONObject report = new JSONObject();
        expected=null;
        writing=false;
        try {
            connect(t,"sculpt_status".equals(name));
            switch(name) {
                case "sculpt_timelapse": {
                    JSONObject args=new JSONObject().put("seconds",a.optInt("seconds",15))
                        .put("accepted_only",a.optBoolean("accepted_only")).put("fps",a.optInt("fps",8)).put("status",a.optBoolean("status"));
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
                    JSONObject review=context.optJSONObject("review");
                    if(review!=null){
                        Set<String> missing=new TreeSet<>(REQUIRED);
                        if(review.optString("version").equals(deliveredVersion))missing.removeAll(delivered);
                        review.put("missing_on_client",new JSONArray(missing));
                    }
                    if(a.has("since_version") && review!=null && !requiresInspection()&&!unreadable&&recovered==null &&
                        !review.optString("version").isEmpty() && review.optString("version").equals(a.getString("since_version"))){
                        JSONObject summary=new JSONObject().put("active_id",context.getLong("active_id")).put("unchanged",true)
                            .put("review",review);
                        if(last!=null)summary.put("last_batch_id",last.optString("batch_id")).put("completed",last.optInt("completed"));
                        return response(true,summary.toString(),images);
                    }
                    if(a.optBoolean("compact")){
                        JSONArray refs=context.optJSONArray("references");
                        JSONObject pins=context.optJSONObject("pins");
                        context.put("reference_count",refs==null?0:refs.length()).put("pin_count",pins==null?0:pins.length());
                        for(String field:List.of("parts","references","pins","history","recent"))context.remove(field);
                    }
                    if(requiresInspection()){
                        inspectedStatus=review==null?"":review.optString("version");
                        context.put("next","Uncertain edit. Inspect current sculpt_review before any further batch.");
                    }
                    if(unreadable)context.put("journal_error","Cannot read local operation log. Edits blocked.");
                    if(a.optBoolean("compact") && !requiresInspection() && last!=null && last.optBoolean("finished")){
                        JSONObject summary=new JSONObject();
                        for(String key:List.of("batch_id","completed","version","stopped","checkpoint","unknown"))if(last.has(key))summary.put(key,last.get(key));
                        if(last.optBoolean("stopped"))
                            for(String key:List.of("phase","step","tool","error"))
                                if(last.has(key))summary.put(key,last.get(key));
                        context.put("last_batch",summary);
                    }else context.put("last_batch",last);
                    return response(true,context.put("last_recovery",recovered).toString(),images);
                }
                case "sculpt_review": {
                    if(a.optBoolean("survey")){
                        check(!requiresInspection(),"Resolve the uncertain edit via status and ordinary review first");
                        return survey(t,a,images);
                    }
                    boolean delta=a.optBoolean("delta");
                    if(delta){
                        check(!a.has("references")&&!a.has("recent")&&!a.optBoolean("sheet")&&!requiresInspection(),
                            "Delta needs a single current model preview and no unresolved edits");
                        a=new JSONObject(a.toString()).put("compact",true);
                    }
                    if(a.has("references"))return boards(t,a,images);
                    check(!a.has("workspace")&&!a.has("focus")&&!a.has("silhouette"),"Supply references first");
                    for(String field:List.of("zoom","u","v","opacity","markers"))check(!a.has(field),"Supply references for "+field);
                    boolean watch=a.optBoolean("watch");
                    int wait=a.optInt("wait_ms",0);
                    check(wait>=0&&wait<=5000&&(wait==0||watch),"wait_ms requires watch and must be 0..5000");
                    if(watch){
                        check(!a.has("recent"),"watch is for current previews only");
                        a=new JSONObject(a.toString()).put("compact",true);
                    }
                    JSONObject request=review(a);
                    JSONObject settings=request.getJSONObject("args");
                    String viewKey=settings.toString()+(delta?"#delta":"");
                    if(delta){
                        check(settings.getInt("size")<=512 && !settings.getString("views").matches(".*\\s.*"),"Delta needs one view up to 512");
                        load(t);
                        check(catalog.containsKey("viewport_multiview") && catalog.get("viewport_multiview")
                            .getJSONObject("inputSchema").getJSONObject("properties").has("base_frame"),"Refresh sculpt_help or update SculptForge");
                        settings.put("base_frame",viewKey.equals(patchKey)?patchId:"");
                    }
                    if(watch&&!requiresInspection()&&!watchVersion.isEmpty()&&watchView.equals(viewKey)){
                        load(t);
                        JSONObject tool=catalog.get("viewport_multiview");
                        if(tool!=null&&tool.getJSONObject("inputSchema").getJSONObject("properties").has("if_version"))
                            request.getJSONObject("args").put("if_version",watchVersion);
                    }
                    if (a.has("recent")) request.put("args",new JSONObject().put("recent",a.getInt("recent")));
                    boolean nativeWait=wait>0 && settings.has("if_version") &&
                        catalog.get("viewport_multiview").getJSONObject("inputSchema")
                            .getJSONObject("properties").has("wait_ms");
                    if(nativeWait)settings.put("wait_ms",wait);
                    long deadline=System.nanoTime()+wait*1000000L;
                    String result=execute(t,request,images);
                    int polls=1;
                    while(!nativeWait && watch && images.length()==0 && settings.has("if_version") && polls<10){
                        long remaining=(deadline-System.nanoTime())/1000000L;
                        if(remaining<100)break;
                        Thread.sleep(Math.min(remaining,Math.min(800,150*polls)));
                        result=execute(t,request,images);
                        polls++;
                    }
                    if(delta && images.length()>0){
                        JSONObject frame=new JSONObject(result).getJSONArray("frames").getJSONObject(0);
                        if(frame.has("base_frame"))check(!patchId.isEmpty() && patchId.equals(frame.getString("base_frame")),
                            "Unknown preview base. Request a full view.");
                        patchId=frame.getString("frame_id");
                        patchKey=viewKey;
                    }
                    if(watch&&images.length()>0){
                        watchVersion=structured==null?"":structured.optString("version");
                        watchView=viewKey;
                    }
                    if(a.optBoolean("compact"))result=conciseReview(result);
                    if(a.optBoolean("timing") && structured!=null && !a.has("recent")){
                        result=new JSONObject(result).put("rpc_ms",structured.optLong("rpc_ms"))
                            .put("png_base64_bytes",structured.optLong("image_base64_bytes")).put("polls",polls).toString();
                    }
                    if(images.length()>0 && requiresInspection() && inspectedStatus!=null && !a.has("recent") &&
                        inspectedStatus.equals(structured==null?"":structured.optString("version"))){
                        last.put("inspected",true).put("finished",true);
                        persist();
                    }
                    return response(true,result,images);
                }
                case "sculpt_batch": break;
                default: throw new IOException("Unknown SculptForge operation");
            }
            String key = a.getString("batch_id");
            check(key.matches("[A-Za-z0-9._-]{1,64}"),"Invalid batch_id");
            check(!unreadable,"Operation journal unreadable");
            String signature=digest(a);
            JSONObject prior=recent.get(key);
            if(prior!=null){
                check(signature.equals(prior.optString("digest")),"Conflicting batch_id");
                return response(false,new JSONObject().put("duplicate",true).put("progress",prior)
                    .put("next","Already submitted. Read progress and request sculpt_review only.").toString(),images);
            }
            check(!requiresInspection(),"Uncertain edit. Call sculpt_status then sculpt_review. Never replay the edit.");
            inspectedStatus=null;
            if(a.has("expected_version")){
                expected=a.getString("expected_version");
                check(expected.matches("[a-zA-Z0-9._-]{1,100}"),"Invalid expected_version");
            }
            JSONArray steps = a.getJSONArray("steps");
            check(steps.length()>0 && steps.length()<=100,"Expected 1..100 steps");
            if(steps.length()>12)check(expected!=null,"Long batches require expected_version");
            String mode=a.optString("capture","review");
            check(Set.of("review","compare","progress").contains(mode),"Invalid capture mode");
            boolean compare=!mode.equals("review");
            if (compare && !a.has("views")) a=new JSONObject(a.toString()).put("views","front");
            JSONObject capture = review(a);
            if (compare) check(VIEWS.contains(capture.getJSONObject("args").getString("views")),"Choose one view for comparison");
            load(t);
            check(catalog.containsKey("viewport_multiview"),"Final review unavailable. Refresh sculpt_help.");
            boolean checkpoint=a.optBoolean("checkpoint");
            boolean inspect=false;
            for (int i=0;i<steps.length();i++) {
                JSONObject step=steps.getJSONObject(i);
                validate(step);
                String tool=step.getString("tool");
                if(steps.length()>12)check(step.has("expected_part_id") &&
                    !Set.of("open","save_project","new_sphere","part_delete","undo","redo").contains(tool),
                    "Long batches require a guarded part on every step and no file, replacement or history actions");
                inspect=Set.of("surface_contact","reference_compare","frame_pick","sculpt_sections","uv_sheet","texture_reference_image","view_turntable","view_closeup").contains(tool);
                if(inspect||tool.equals("sculpt_stage")||tool.equals("sculpt_trial"))
                    check(steps.length()==1&&!compare,"Inspect, resolve trials and change stages separately");
                if(tool.equals("sculpt_stage") && step.has("args") && step.getJSONObject("args").has("receipt"))
                    check(expected!=null&&expected.equals(deliveredVersion)&&delivered.containsAll(REQUIRED),
                        "Inspect missing_on_client neutral views of the same version before advancing");
                if(tool.equals("sculpt_trial")&&"begin".equals(step.getJSONObject("args").optString("action")))checkpoint=true;
                if(Set.of("mane_guide","sculpt_landmark","sculpt_move","sculpt_merge_copy","sculpt_lid").contains(tool))
                    check(expected!=null,"Use expected_version from sculpt_status.review");
                check(!tool.equals("project_timelapse"),"Use sculpt_timelapse explicitly");
                if(tool.equals("reference_hull"))check(expected!=null,"Supply expected_version");
                if(Set.of("sculpt_branch","surface_contact","sculpt_handles","sculpt_pin","surface_pattern","surface_fit","texture_views","part_detach","part_bisect","part_join_copy","skeleton_bind","skeleton_weight","skeleton_pose","skeleton_reset","skeleton_clip","texture_map_import","texture_import","face_shapes_generate").contains(tool)){
                    check(expected!=null&&step.has("expected_part_id"),"Use expected_version and expected_part_id for part, rig or texture edits");
                }
                if(tool.startsWith("part_split")||tool.equals("part_bisect")||tool.equals("part_join_copy")||
                    (tool.equals("part_detach")&&step.has("args")&&!step.getJSONObject("args").optBoolean("preview",true)))checkpoint=true;
                if(Set.of("sculpt_branch","texture_views","surface_fit","reference_hull","skeleton_bind","texture_import","face_shapes_generate","uv_auto","uv_unwrap","mesh_fix").contains(tool))checkpoint=true;
                if (tool.equals("mane_guide") || tool.contains("merge") || tool.contains("remesh") || tool.contains("boolean") ||
                    tool.equals("part_delete") || tool.equals("sculpt_stage")) checkpoint=true;
            }
            if(steps.length()>12)checkpoint=true;
            if (checkpoint) check(catalog.containsKey("sculpt_checkpoint"),"Checkpoint unavailable");
            recovered = null;
            last = new JSONObject().put("batch_id",key).put("digest",signature).put("completed",0)
                .put("start_version",expected).put("started_ms",System.currentTimeMillis());
            recent.put(key,last);
            if (recent.size()>128) recent.remove(recent.keySet().iterator().next());
            writing=true;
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
                String text = execute(t,step,inspect?images:new JSONArray());
                JSONObject state=structured;
                last.put("completed",i+1).put("version",state==null?expected:state.optString("version")).put("phase","confirmed");
                persist();
                if (mode.equals("progress") && i+1==steps.length()/2) {
                    last.put("phase","midpoint");
                    report.put("after_step_"+(i+1),execute(t,capture,images));
                }
                results.put(new JSONObject().put("state",state).put("tool",step.getString("tool")).put("ms",(System.nanoTime()-before)/1000000)
                    .put("text",text.length()>3000?text.substring(0,3000)+" [truncated]":text));
            }
            if(!inspect){
                last.put("phase","review").put("tool","viewport_multiview");
                String preview=execute(t,capture,images);
                report.put("review",a.optBoolean("compact")?conciseReview(preview):preview);
            }
            last.put("phase","done").put("finished",true).put("finished_ms",System.currentTimeMillis());
            persist();
            if(a.optBoolean("compact")){
                // Compact only the outgoing successful report. Keep the durable log intact.
                JSONObject progress=new JSONObject(last.toString());
                for(String field:List.of("digest","started_ms","finished_ms","phase","tool","step"))progress.remove(field);
                report.put("progress",progress);
                for(int i=0;i<results.length();i++){
                    JSONObject row=results.getJSONObject(i),state=row.optJSONObject("state");
                    row.remove("ms");
                    if(state!=null){
                        row.put("version",state.optString("version"));
                        if(i+1<results.length())row.remove("state");
                    }
                }
            }
            return response(true,report.toString(),images);
        } catch(Exception failure) {
            String reason = failure instanceof IOException ? failure.getMessage() : failure.getClass().getSimpleName();
            if (report.has("progress")) {
                // A client may replace the failed tool reply with INVALID_ARGUMENT.
                // Retain the failing operation alongside the confirmed prefix.
                last.put("stopped",true).put("error",reason==null?"Failed":reason.substring(0,Math.min(320,reason.length())));
                if (pendingId!=null) last.put("uncertain_rpc",pendingId).put("unknown",true);
                else {
                    last.put("finished",true);
                    if("step".equals(last.optString("phase")) && !(reason!=null && reason.startsWith("Tool failed:")))
                        last.put("unknown",true);
                }
                try { persist(); } catch(Exception e) { unreadable=true;report.put("journal_error",true); }
            }
            if(last!=null && report.has("progress") && "review".equals(last.optString("phase"))){
                report.put("edits_confirmed",last.optInt("completed")).put("retry_review_only",true);
            }
            report.put("error",reason==null?"Failed":reason.substring(0,Math.min(500,reason.length())))
                .put("next","Check sculpt_status and the scene before continuing. Never replay an uncertain edit.");
            return response(false,report.toString(),null);
        }
    }
}

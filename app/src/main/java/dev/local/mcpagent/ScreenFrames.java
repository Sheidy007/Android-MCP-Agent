package dev.local.mcpagent;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.util.Base64;
import org.json.*;
import java.io.*;

/** On-demand H.264 screenrecord -> scaled JPEG frames; no persistent video stream. */
final class ScreenFrames {
    static JSONObject capture(Context context,AdbOperations ops,int width,int height,int count)throws Exception{
        if(count<1||count>3||width<1||height<1)throw new IOException("Invalid frame request");
        double scale=Math.min(1,720.0/Math.max(width,height));
        int w=Math.max(16,((int)(width*scale)/16)*16);
        int h=Math.max(16,((int)(height*scale)/16)*16);
        byte[] clip=ops.captureClip(w,h);
        File tmp=File.createTempFile("mcp-frames-",".mp4",context.getCacheDir());
        try{
            try(FileOutputStream out=new FileOutputStream(tmp)){out.write(clip);}
            MediaMetadataRetriever retriever=new MediaMetadataRetriever();
            try{
                retriever.setDataSource(tmp.getAbsolutePath());
                String duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                long durationMs=duration==null?2000:Math.max(1,Long.parseLong(duration));
                JSONArray images=new JSONArray(),times=new JSONArray();
                int total=0;
                for(int i=0;i<count;i++){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    long time=Math.min(durationMs-1,(long)((i+0.5)*durationMs/count));
                    Bitmap b=retriever.getScaledFrameAtTime(time*1000,MediaMetadataRetriever.OPTION_CLOSEST,w,h);
                    if(b==null)continue;
                    try(ByteArrayOutputStream out=new ByteArrayOutputStream()){
                        if(!b.compress(Bitmap.CompressFormat.JPEG,78,out))throw new IOException("Frame encode failed");
                        String encoded=Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP);
                        total+=encoded.length();if(total>2400000)throw new IOException("Frame response too large");
                        images.put(new JSONObject().put("data",encoded).put("mime","image/jpeg"));times.put(time);
                    }finally{b.recycle();}
                }
                if(images.length()==0)throw new IOException("No decodable frames");
                JSONObject meta=new JSONObject().put("backend","android_screenrecord_h264").put("duration_ms",durationMs)
                    .put("requested_frame_times_ms",times).put("count",images.length()).put("size",w+"x"+h)
                    .put("continuous",false).put("note","Requested timestamps are approximate; protected windows remain protected.");
                return new JSONObject().put("ok",true).put("message",meta.toString()).put("images",images);
            }finally{retriever.release();}
        }finally{tmp.delete();}
    }
}

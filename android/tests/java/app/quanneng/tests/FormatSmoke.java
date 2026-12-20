package app.quanneng.tests;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import java.net.*;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Real HTTP, production source factory and decoder: signed extensionless / wrong MIME endpoints. */
public final class FormatSmoke extends Instrumentation {
    private final List<String> qualityRequests=new CopyOnWriteArrayList<>();
    private ServerSocket server;private ExecutorService workers=Executors.newCachedThreadPool();private String base;
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
    @Override public void onStart(){
        PrivateTestAccess.install(this);Bundle result=new Bundle();
        try{
            server=new ServerSocket(0);String host=null;
            for(NetworkInterface n:Collections.list(NetworkInterface.getNetworkInterfaces()))for(InetAddress a:Collections.list(n.getInetAddresses()))if(a instanceof Inet4Address&&a.isSiteLocalAddress())host=a.getHostAddress();
            if(host==null)throw new AssertionError("No private interface for local HTTP fixture");base="http://"+host+":"+server.getLocalPort();
            workers.submit(()->{while(!server.isClosed())try{Socket client=server.accept();workers.submit(()->serve(client));}catch(IOException ignored){}});
            for(String path:new String[]{"/watch?kind=hls","/watch?kind=dash","/wrong.m3u8","/no-range","/no-range-hls"}){
                Activity a=open(path);long deadline=SystemClock.elapsedRealtime()+30000;boolean decoded=false;
                while(SystemClock.elapsedRealtime()<deadline){AtomicReference<Boolean> good=new AtomicReference<>(false);runOnMainSync(()->{try{Object media=field(a,"media");Object video=a.findViewById(1000);good.set(media!=null&&((Number)media.getClass().getMethod("getVideoWidth").invoke(media)).intValue()>0&&((Number)video.getClass().getMethod("getCurrentPosition").invoke(video)).intValue()>200);}catch(Exception ignored){}});if(good.get()){decoded=true;break;}SystemClock.sleep(100);}
                runOnMainSync(a::finish);if(!decoded)throw new AssertionError("No decoded frames for "+path);report("Decoded actual HTTP: "+path);
            }
            Activity html=open("/html.mp4");long deadline=SystemClock.elapsedRealtime()+15000;boolean rejected=false;
            while(SystemClock.elapsedRealtime()<deadline){AtomicReference<Boolean> good=new AtomicReference<>(false);runOnMainSync(()->{try{good.set((Boolean)field(html,"failed")&&String.valueOf(html.findViewById(1000).getClass().getMethod("failureDetail").invoke(html.findViewById(1000))).contains("网页"));}catch(Exception ignored){}});if(good.get()){rejected=true;break;}SystemClock.sleep(100);}
            runOnMainSync(html::finish);if(!rejected)throw new AssertionError("HTML masquerading as MP4 was not diagnosed");
            verifyQuality();
            result.putString("stream","QUANNENG_FORMAT_OK\n");finish(Activity.RESULT_OK,result);
        }catch(Throwable error){result.putString("stream","QUANNENG_FORMAT_FAILED: "+error+"\n");finish(Activity.RESULT_CANCELED,result);}
        finally{try{if(server!=null)server.close();}catch(IOException ignored){}workers.shutdownNow();}
    }
    private void serve(Socket socket){try(Socket client=socket){
        client.setSoTimeout(8000);BufferedReader in=new BufferedReader(new InputStreamReader(client.getInputStream(),StandardCharsets.US_ASCII));String first=in.readLine();if(first==null)return;String path=first.split(" ")[1],range=null,line;
        while((line=in.readLine())!=null&&!line.isEmpty())if(line.toLowerCase(Locale.ROOT).startsWith("range:"))range=line.substring(6).trim();
        byte[] data;String type="application/octet-stream";
        if(path.startsWith("/quality")||path.equals("/low.m3u8")||path.equals("/high.m3u8"))qualityRequests.add(path);
        if(path.equals("/quality.m3u8")){
            data=("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-INDEPENDENT-SEGMENTS\n#EXT-X-STREAM-INF:BANDWIDTH=180000,RESOLUTION=160x90,CODECS=\"avc1.42C01E\"\n/low.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=320000,RESOLUTION=320x180,CODECS=\"avc1.42C01E\"\n/high.m3u8\n").getBytes(StandardCharsets.UTF_8);
            type="application/vnd.apple.mpegurl";
        }
        else if(path.equals("/low.m3u8")||path.equals("/high.m3u8")){
            String variant=path.startsWith("/low")?"low":"high";
            StringBuilder playlist=new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-INDEPENDENT-SEGMENTS\n");
            for(int i=0;i<3;i++)playlist.append("#EXTINF:6.0,\n/quality-").append(variant).append('-').append(i).append(".ts\n");
            data=playlist.append("#EXT-X-ENDLIST\n").toString().getBytes(StandardCharsets.UTF_8);type="application/vnd.apple.mpegurl";
        }
        else if(path.contains("kind=hls")||path.equals("/no-range-hls")){
            data=("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:18\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:18.0,\n/episode.ts\n#EXT-X-ENDLIST\n").getBytes(StandardCharsets.UTF_8);type="video/mp4";
        }
        else if(path.equals("/html.mp4")){data="<!doctype html><html><body>Source login page</body></html>".getBytes(StandardCharsets.UTF_8);type="video/mp4";}
        else{
            String asset=path.contains("kind=dash")?"format/episode.mpd":path.endsWith(".ts")||path.contains(".m4s")?"format/"+path.substring(1):"buffer-fixture.mp4";
            try(InputStream source=getContext().getAssets().open(asset);ByteArrayOutputStream bytes=new ByteArrayOutputStream()){byte[] b=new byte[8192];int count;while((count=source.read(b))!=-1)bytes.write(b,0,count);data=bytes.toByteArray();}
        }
        OutputStream out=client.getOutputStream();
        if(path.startsWith("/no-range")&&range!=null){out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));return;}
        int start=0,end=data.length-1;boolean partial=range!=null&&range.startsWith("bytes=");
        if(partial){String[] bounds=range.substring(6).split("-",-1);start=Integer.parseInt(bounds[0]);if(bounds.length>1&&!bounds[1].isEmpty())end=Math.min(end,Integer.parseInt(bounds[1]));}
        if(start> end)throw new IOException("Bad range");String headers="HTTP/1.1 "+(partial?"206 Partial Content":"200 OK")+"\r\nContent-Type: "+type+"\r\nContent-Length: "+(end-start+1)+"\r\n"+(partial?"Content-Range: bytes "+start+"-"+end+"/"+data.length+"\r\n":"")+"Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));out.write(data,start,end-start+1);out.flush();
    }catch(Exception ignored){}}
    private void verifyQuality()throws Exception{
        Class<?> pipeline=Class.forName("app.quanneng.PlaybackPipeline");
        Method duration=pipeline.getDeclaredMethod("bufferDurations",int.class,boolean.class,boolean.class,int.class,boolean.class);duration.setAccessible(true);
        int[] normal=(int[])duration.invoke(null,1,false,false,10000,true);
        int[] fast=(int[])duration.invoke(null,1,true,false,10000,true);
        int[] weak=(int[])duration.invoke(null,1,true,false,1000,false);
        if(fast[2]>=normal[2]||fast[3]>=normal[3]||weak[2]<=fast[2]||weak[3]<=fast[3]||weak[1]>normal[1])throw new AssertionError("Network buffer thresholds do not scale with link conditions");
        Activity player=open("/quality.m3u8");
        try{
            awaitResolution(player,null);
            long epoch=(Long)field(player,"mediaEpoch");
            int before=chooseQuality(player,"160 × 90");
            report("Manual low variant keys: "+PrivateTestAccess.field(player.findViewById(1000),"pinnedKeys"));
            awaitResolution(player,"160 × 90");
            chooseQuality(player,"320 × 180");int after=awaitResolution(player,"320 × 180");
            if((Long)field(player,"mediaEpoch")!=epoch||after<before-1000)throw new AssertionError("Changing quality restarted the video");
            chooseQuality(player,"原画优先");
            if(!((List<?>)PrivateTestAccess.field(player.findViewById(1000),"pinnedKeys")).isEmpty())throw new AssertionError("Adaptive menu retained a pinned variant");
            SharedPreferences streaming=getTargetContext().getSharedPreferences("streaming",0);
            if(!streaming.getBoolean("prefer-source-quality",false))throw new AssertionError("Source-quality preference was not saved");
            chooseQuality(player,"自动 ·");
            if(streaming.getBoolean("prefer-source-quality",true))throw new AssertionError("Automatic quality was not restored");
            report("Decoded and switched HLS resolutions from 160x90 to 320x180 via the quality menu without restarting; adaptive preference and network buffer thresholds verified");
        }finally{runOnMainSync(player::finish);}
    }
    private int chooseQuality(Activity player,String label)throws Exception{
        Method menu=player.getClass().getDeclaredMethod("chooseVideoQuality");menu.setAccessible(true);
        AtomicReference<Integer> position=new AtomicReference<>();
        AtomicReference<Throwable> failure=new AtomicReference<>();
        runOnMainSync(()->{
            try{
                Object video=player.findViewById(1000);
                position.set((Integer)video.getClass().getMethod("getCurrentPosition").invoke(video));
                menu.invoke(player);
                List<?> dialogs=(List<?>)PrivateTestAccess.field(player,"transientDialogs");
                Object window=dialogs.isEmpty()?null:((java.lang.ref.WeakReference<?>)dialogs.get(dialogs.size()-1)).get();
                if(!(window instanceof AlertDialog)||!((AlertDialog)window).isShowing())throw new AssertionError("Quality menu did not open");
                android.widget.ListView list=((AlertDialog)window).getListView();
                android.widget.ListAdapter adapter=list.getAdapter();
                ArrayList<String> options=new ArrayList<>();
                for(int i=0;i<adapter.getCount();i++){
                    String option=String.valueOf(adapter.getItem(i));options.add(option);
                    if(option.startsWith(label)){
                        if(!list.performItemClick(adapter.getView(i,null,list),i,adapter.getItemId(i)))throw new AssertionError("Quality choice did not respond: "+option);
                        return;
                    }
                }
                throw new AssertionError("Quality option unavailable: "+label+". Options: "+options);
            }catch(Throwable error){failure.set(error);}
        });
        if(failure.get()!=null)throw new AssertionError(failure.get().getMessage(),failure.get());
        return position.get();
    }
    private int awaitResolution(Activity player,String expected)throws Exception{
        long deadline=SystemClock.elapsedRealtime()+10000;
        Object view=player.findViewById(1000);
        Method position=view.getClass().getMethod("getCurrentPosition"),resolution=view.getClass().getDeclaredMethod("resolution");resolution.setAccessible(true);
        AtomicReference<String> actual=new AtomicReference<>();AtomicReference<Integer> time=new AtomicReference<>();
        while(SystemClock.elapsedRealtime()<deadline){
            runOnMainSync(()->{try{actual.set((String)resolution.invoke(view));time.set((Integer)position.invoke(view));}catch(ReflectiveOperationException e){throw new RuntimeException(e);}});
            if(time.get()>200&&(expected==null?actual.get().contains("×"):expected.equals(actual.get())))return time.get();
            SystemClock.sleep(100);
        }
        throw new AssertionError("Expected resolution "+expected+", decoded "+actual.get()+", time="+time.get()+", requests="+qualityRequests);
    }
    private Activity open(String path)throws Exception{Intent i=new Intent().setComponent(new ComponentName("app.quanneng.next","app.quanneng.SystemPlayerActivity")).setData(Uri.parse(base+path)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);Activity a=startActivitySync(i);PrivateTestAccess.awaitUnlocked(this,a);return a;}
    private Object field(Activity a,String name)throws Exception{Field f=a.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(a);}
    private void report(String value){Bundle b=new Bundle();b.putString("stream",value+"\n");sendStatus(0,b);}
}

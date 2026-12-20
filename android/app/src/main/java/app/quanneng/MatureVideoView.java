package app.quanneng;

import android.content.Context;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import android.graphics.Color;
import androidx.media3.common.*;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.datasource.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.exoplayer.hls.HlsManifest;
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import tv.danmaku.ijk.media.exo2.IjkExo2MediaPlayer;
import tv.danmaku.ijk.media.player.IMediaPlayer;
import java.util.*;

/** 现有全能控制界面的薄适配层；实际解复用、缓冲与解码由 GSY + Media3 负责。 */
public final class MatureVideoView extends FrameLayout {
    private static final class Engine extends IjkExo2MediaPlayer {
        Engine(Context context){super(context);mRendererFactory=new DefaultRenderersFactory(context).setEnableDecoderFallback(true);}
        ExoPlayer player(){return mInternalPlayer;}
    }
    private final SurfaceView surface;
    private final TextView subtitle;
    private Engine engine;
    private PlaybackPipeline pipeline;
    private MediaItem playableItem;
    // Retain the complete VOD menu while Media3 exposes only a pinned variant.
    private HlsMultivariantPlaylist master;
    private List<VideoTrack> originalTracks;
    private List<StreamKey> pinnedKeys=Collections.emptyList();
    private Uri uri;
    private String sourceMime;
    private float zoom=1f,panX,panY;
    private float restoredPanX,restoredPanY;
    private boolean restoreViewport;
    private String failureDetail="";
    private java.util.concurrent.Future<?> resolving;
    private static final java.util.concurrent.ExecutorService RESOLVER=java.util.concurrent.Executors.newFixedThreadPool(2);
    public String failureDetail(){return failureDetail;}
    private Map<String,String> headers=Collections.emptyMap();
    private IMediaPlayer.OnPreparedListener prepared;
    private IMediaPlayer.OnCompletionListener completion;
    private IMediaPlayer.OnErrorListener error;
    public MatureVideoView(Context context){
        super(context);setClipChildren(true);
        surface=new SurfaceView(context);addView(surface,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        subtitle=new TextView(context);subtitle.setTextColor(Color.WHITE);subtitle.setTextSize(18);subtitle.setGravity(Gravity.CENTER);subtitle.setShadowLayer(3,1,1,Color.BLACK);subtitle.setPadding(16,8,16,16);addView(subtitle,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        surface.getHolder().addCallback(new SurfaceHolder.Callback(){
            public void surfaceCreated(SurfaceHolder holder){if(engine!=null)engine.setDisplay(holder);}
            public void surfaceChanged(SurfaceHolder holder,int format,int width,int height){if(engine!=null)engine.setDisplay(holder);}
            public void surfaceDestroyed(SurfaceHolder holder){if(engine!=null)engine.setDisplay(null);}
        });
        addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(r-l!=or-ol||b-t!=ob-ot)fitVideo();});
    }
    public void setOnPreparedListener(IMediaPlayer.OnPreparedListener listener){prepared=listener;}
    public void setOnCompletionListener(IMediaPlayer.OnCompletionListener listener){completion=listener;}
    public void setOnErrorListener(IMediaPlayer.OnErrorListener listener){error=listener;}
    public void setSubtitleSize(int sp){subtitle.setTextSize(Math.max(16,Math.min(32,sp)));}
    public void setSourceMime(String mime){sourceMime=mime;}
    public void setVideoURI(Uri value,Map<String,String> requestHeaders){
        stopPlayback();playableItem=null;master=null;originalTracks=null;pinnedKeys=Collections.emptyList();failureDetail="";uri=value;headers=new HashMap<>(requestHeaders);subtitle.setText("");
        final Engine player=new Engine(getContext());engine=player;
        player.setCache(false);player.setPreview(true);
        player.setLoadControl(PlaybackPipeline.loadControl(getContext(),"https".equals(value.getScheme())||"http".equals(value.getScheme())));
        player.setTrackSelector(PlaybackPipeline.trackSelector(getContext()));
        if("application/vnd.apple.mpegurl".equals(sourceMime)||"application/x-mpegurl".equals(sourceMime))player.setOverrideExtension("m3u8");
        else if("application/dash+xml".equals(sourceMime))player.setOverrideExtension("mpd");
        player.setOnPreparedListener(mp->{
            if(engine!=player)return;player.setSeekParameter(SeekParameters.EXACT);fitVideo();
            if(player.player()!=null)player.player().addListener(new Player.Listener(){@Override public void onCues(CueGroup group){StringBuilder text=new StringBuilder();for(Cue cue:group.cues)if(cue.text!=null){if(text.length()>0)text.append('\n');text.append(cue.text);}subtitle.setText(text);}});
            if(prepared!=null)prepared.onPrepared(mp);
        });
        player.setOnVideoSizeChangedListener((mp,w,h,sarN,sarD)->{if(engine==player)fitVideo();});
        player.setOnCompletionListener(mp->{if(engine==player&&completion!=null)completion.onCompletion(mp);});
        player.setOnErrorListener((mp,what,extra)->engine!=player||error!=null&&error.onError(mp,what,extra));
        if(surface.getHolder().getSurface().isValid())player.setDisplay(surface.getHolder());
        player.setDataSource(getContext(),value,headers);
        try{
            final PlaybackPipeline selected=new PlaybackPipeline(getContext(),value,headers);pipeline=selected;
            MediaItem.Builder item=new MediaItem.Builder().setUri(value);if(sourceMime!=null&&!sourceMime.isEmpty())item.setMimeType(sourceMime);
            final MediaItem requested=item.build();
            resolving=RESOLVER.submit(()->{
                MediaItem resolved=requested;
                try{resolved=selected.resolve(requested);}catch(java.io.IOException failure){
                    if("SOURCE_IS_WEBPAGE".equals(failure.getMessage())){post(()->{if(engine==player){failureDetail="来源返回的是网页或验证页面，请回到原网页点击播放后重新转接。";if(error!=null)error.onError(player,3003,0);}});return;}
                    // A probe can be rejected by a Range/CDN policy; let Media3 report the real load error.
                }
                final MediaItem playable=resolved;
                post(()->{if(engine!=player)return;playableItem=playable;sourceMime=playable.localConfiguration.mimeType;player.setMediaSource(selected.create(playable));player.prepareAsync();});
            });
        }catch(java.io.IOException e){if(error!=null)error.onError(player,-1004,0);}
    }
    private void fitVideo(){
        if(engine==null||engine.getVideoWidth()<=0||engine.getVideoHeight()<=0||getWidth()<=0||getHeight()<=0)return;
        if(restoreViewport){panX=restoredPanX*getWidth();panY=restoredPanY*getHeight();restoreViewport=false;}
        float ratio=(float)engine.getVideoWidth()/engine.getVideoHeight();int width=getWidth(),height=Math.round(width/ratio);if(height>getHeight()){height=getHeight();width=Math.round(height*ratio);}width=Math.round(width*zoom);height=Math.round(height*zoom);
        FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)surface.getLayoutParams();if(params.width!=width||params.height!=height){params.width=width;params.height=height;surface.setLayoutParams(params);}
        clampPan(width,height);surface.setTranslationX(panX);surface.setTranslationY(panY);
    }
    private void clampPan(int width,int height){panX=Math.max(-Math.max(0,(width-getWidth())/2f),Math.min(Math.max(0,(width-getWidth())/2f),panX));panY=Math.max(-Math.max(0,(height-getHeight())/2f),Math.min(Math.max(0,(height-getHeight())/2f),panY));}
    public void start(){if(engine!=null)engine.start();}
    public void pause(){if(engine!=null)engine.pause();}
    public boolean isPlaying(){return engine!=null&&engine.isPlaying();}
    public int getDuration(){return engine==null?0:(int)Math.min(Integer.MAX_VALUE,Math.max(0,engine.getDuration()));}
    public int getCurrentPosition(){return engine==null?0:(int)Math.min(Integer.MAX_VALUE,Math.max(0,engine.getCurrentPosition()));}
    public int getBufferPercentage(){return engine==null?0:engine.getBufferedPercentage();}
    public long getBufferedAhead(){return engine==null||engine.player()==null?0:Math.max(0,engine.player().getBufferedPosition()-engine.player().getCurrentPosition());}
    public boolean isBuffering(){return engine!=null&&engine.player()!=null&&engine.player().getPlaybackState()==Player.STATE_BUFFERING;}
    private ExoPlayer player(){return engine==null?null:engine.player();}
    String resolution(){
        ExoPlayer active=player();
        VideoSize size=active==null?VideoSize.UNKNOWN:active.getVideoSize();
        return size.width>0&&size.height>0?size.width+" × "+size.height:"检测中";
    }
    public String streamingStatus(){
        boolean local=uri==null||!"https".equals(uri.getScheme())&&!"http".equals(uri.getScheme());
        String quality="当前画质 · "+resolution();
        if(local)return quality+"\n本地视频 · 不消耗网络流量";
        return quality+" · 已提前缓冲 "+getBufferedAhead()/1000+" 秒\n"+(pipeline!=null&&pipeline.cacheEnabled?"边播边缓存 · 上限 "+PlaybackPipeline.cacheLimitSettingLabel(getContext()):"当前来源不写入磁盘缓存");
    }
    static final class VideoTrack {
        final TrackGroup group;
        final int index;
        final Format format;
        VideoTrack(Tracks.Group tracks,int index){this.group=tracks.getMediaTrackGroup();this.index=index;format=tracks.getTrackFormat(index);}
        String label(){
            String resolution=format.width+" × "+format.height;
            return format.bitrate>0?resolution+" · "+Math.round(format.bitrate/1000f)+" kb/s":resolution;
        }
    }
    List<VideoTrack> videoTracks(){
        if(originalTracks!=null)return originalTracks;
        ArrayList<VideoTrack> choices=new ArrayList<>();
        ExoPlayer active=player();
        if(active==null)return choices;
        for(Tracks.Group group:active.getCurrentTracks().getGroups()){
            if(group.getType()!=C.TRACK_TYPE_VIDEO)continue;
            for(int i=0;i<group.length;i++){
                Format format=group.getTrackFormat(i);
                if(group.isTrackSupported(i)&&format.width>0&&format.height>0)choices.add(new VideoTrack(group,i));
            }
        }
        choices.sort(Comparator.comparingLong((VideoTrack track)->(long)track.format.width*track.format.height)
            .thenComparingInt(track->track.format.bitrate).reversed());
        return choices;
    }
    TrackSelectionOverride videoOverride(){
        ExoPlayer active=player();
        if(active!=null)for(TrackSelectionOverride override:active.getTrackSelectionParameters().overrides.values()){
            if(override.getType()==C.TRACK_TYPE_VIDEO)return override;
        }
        return null;
    }
    private List<StreamKey> variantKeys(HlsMultivariantPlaylist playlist,VideoTrack track){
        if(track==null||playlist==null)return Collections.emptyList();
        // Media3's HlsRedundantGroup.GroupKey strips the manifest id. Keep all
        // mirrors of the chosen rendition, plus separate audio and text tracks.
        Format selected=track.format;
        List<StreamKey> keys=new ArrayList<>();
        for(int i=0;i<playlist.variants.size();i++){
            Format variant=playlist.variants.get(i).format;
            if(variant.width!=selected.width||variant.height!=selected.height)continue;
            if(selected.bitrate>0&&variant.bitrate>0&&variant.bitrate!=selected.bitrate)continue;
            if(selected.frameRate>0&&variant.frameRate>0&&variant.frameRate!=selected.frameRate)continue;
            if(selected.codecs!=null&&variant.codecs!=null&&!variant.codecs.contains(selected.codecs))continue;
            keys.add(new StreamKey(0,HlsMultivariantPlaylist.GROUP_INDEX_VARIANT,i));
        }
        if(keys.isEmpty())return Collections.emptyList();
        for(int j=0;j<playlist.audios.size();j++)keys.add(new StreamKey(0,HlsMultivariantPlaylist.GROUP_INDEX_AUDIO,j));
        for(int j=0;j<playlist.subtitles.size();j++)keys.add(new StreamKey(0,HlsMultivariantPlaylist.GROUP_INDEX_SUBTITLE,j));
        return keys;
    }
    private MediaItem selectedItem(){
        if(pinnedKeys.isEmpty())return playableItem;
        // A self-contained VOD rendition can be loaded directly. Keep the master
        // for alternate renditions, playlist variables, captions, and session keys.
        if(master!=null&&pinnedKeys.size()==1&&master.audios.isEmpty()&&master.videos.isEmpty()
                &&master.subtitles.isEmpty()&&master.closedCaptions.isEmpty()&&master.muxedCaptionFormats==null
                &&master.muxedAudioFormat==null&&master.variableDefinitions.isEmpty()&&master.sessionKeyDrmInitData.isEmpty()){
            Uri rendition=master.variants.get(pinnedKeys.get(0).streamIndex).url;
            if("https".equalsIgnoreCase(rendition.getScheme())||"http".equalsIgnoreCase(rendition.getScheme()))
                return playableItem.buildUpon().setUri(rendition).setMimeType(MimeTypes.APPLICATION_M3U8).build();
        }
        return playableItem.buildUpon().setStreamKeys(pinnedKeys).build();
    }
    void selectVideoQuality(boolean preferSource,VideoTrack track){
        ExoPlayer active=player();
        if(active==null||pipeline==null)return;
        if(track==null)PlaybackPipeline.preferSourceQuality(getContext(),preferSource);
        TrackSelectionParameters.Builder parameters=PlaybackPipeline.videoQuality(getContext(),active.getTrackSelectionParameters().buildUpon(),pipeline.activeProfile,preferSource);
        if(track!=null){
            parameters.setOverrideForType(new TrackSelectionOverride(track.group,track.index));
            parameters.setViewportSize(track.format.width,track.format.height,true);
            parameters.setMaxVideoSize(track.format.width,track.format.height);
            parameters.setMinVideoSize(track.format.width,track.format.height);
        }
        TrackSelectionParameters selected=parameters.build();
        if(selected.equals(active.getTrackSelectionParameters()))return;
        HlsMultivariantPlaylist playlist=master;
        Object manifest=active.getCurrentManifest();
        if(playlist==null&&manifest instanceof HlsManifest&&!active.isCurrentMediaItemLive()){
            playlist=((HlsManifest)manifest).multivariantPlaylist;
        }
        List<StreamKey> keys=variantKeys(playlist,track);
        boolean reload=playableItem!=null&&!keys.equals(pinnedKeys);
        if(reload){
            if(!keys.isEmpty()&&originalTracks==null){
                originalTracks=videoTracks();
                master=playlist;
            }else if(keys.isEmpty()){
                originalTracks=null;
                master=null;
            }
            pinnedKeys=keys;
        }
        long position=active.getCurrentPosition();
        if(reload){
            boolean play=active.getPlayWhenReady();
            active.stop();
            active.clearMediaItems();
            active.setTrackSelectionParameters(selected);
            active.setMediaSource(pipeline.create(selectedItem()),position);
            active.prepare();
            active.setPlayWhenReady(play);
        }else active.setTrackSelectionParameters(selected);
    }
    public void seekTo(int position){if(engine!=null)engine.seekTo(position);}
    public float getZoom(){return zoom;}
    public float getPanXFraction(){return restoreViewport?restoredPanX:panX/Math.max(1,getWidth());}
    public float getPanYFraction(){return restoreViewport?restoredPanY:panY/Math.max(1,getHeight());}
    public void restoreViewport(float value,float x,float y){
        zoom=Float.isNaN(value)||Float.isInfinite(value)?1f:Math.max(1f,Math.min(4f,value));
        restoredPanX=Float.isNaN(x)||Float.isInfinite(x)?0f:Math.max(-2f,Math.min(2f,x));
        restoredPanY=Float.isNaN(y)||Float.isInfinite(y)?0f:Math.max(-2f,Math.min(2f,y));
        restoreViewport=true;fitVideo();
    }
    public void setZoom(float value){setZoomAt(value,getWidth()/2f,getHeight()/2f);}
    public void setZoomAt(float value,float focusX,float focusY){if(Float.isNaN(value)||Float.isInfinite(value))return;restoreViewport=false;float next=Math.max(1f,Math.min(4f,value));float ratio=next/zoom;panX=(focusX-getWidth()/2f)*(1-ratio)+panX*ratio;panY=(focusY-getHeight()/2f)*(1-ratio)+panY*ratio;zoom=next;if(zoom==1f){panX=0;panY=0;}fitVideo();}
    public void panBy(float dx,float dy){if(zoom<=1f)return;panX+=dx;panY+=dy;fitVideo();}
    public void stopPlayback(){if(resolving!=null){resolving.cancel(true);resolving=null;}Engine previous=engine;engine=null;if(previous!=null){previous.release();post(previous::release);}}
    public void addSubtitle(Uri source,String mime){
        if(engine==null||engine.player()==null)return;
        ExoPlayer player=engine.player();long position=player.getCurrentPosition();boolean play=player.getPlayWhenReady();
        MediaItem.SubtitleConfiguration sub=new MediaItem.SubtitleConfiguration.Builder(source).setMimeType(mime).setLanguage("zh").setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build();
        MediaItem.Builder item=new MediaItem.Builder().setUri(uri).setSubtitleConfigurations(Collections.singletonList(sub));if(sourceMime!=null&&!sourceMime.isEmpty())item.setMimeType(sourceMime);
        if(pipeline==null)return;
        playableItem=item.build();
        player.setMediaSource(pipeline.create(selectedItem()),position);player.prepare();player.setPlayWhenReady(play);
    }
}

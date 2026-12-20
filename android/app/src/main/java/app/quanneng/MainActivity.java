package app.quanneng;

import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.util.Rational;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** 全能主界面：可信离线前端、文件选择及全屏桥接。 */
public final class MainActivity extends PrivateActivity {
    private static final String ORIGIN = "https://appassets.androidplatform.net/assets/";
    private static final int PICK_FILE = 41;
    private static final int PICK_NATIVE_VIDEO = 42;
    private static final int NATIVE_PLAYER = 43;
    private static final int WEB_BROWSER = 1402;
    private final Map<String,JSONObject> mediaContexts = new LinkedHashMap<>();
    private WebView web;
    private FrameLayout root;
    private View fullscreen;
    private WebChromeClient.CustomViewCallback fullCallback;
    private ValueCallback<Uri[]> picker;
    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private ImportedVideoController imported;
    private String pendingUrl;
    private boolean pipRequested = false;
    private boolean foreground = false;
    private long mediaRequest = 0;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(8, 12, 16));
        setContentView(root);
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        imported = new ImportedVideoController(this);
        configureWeb();
        whenUnlocked(()->{receiveIntent(getIntent());deliverPendingUrl();});
        web.loadUrl(ORIGIN + "index.html");
    }
    private void configureWeb() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.addJavascriptInterface(new Bridge(), "Quanneng");
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (!"appassets.androidplatform.net".equals(uri.getHost())) return null;
                String path = uri.getPath();
                if (path == null || !path.startsWith("/assets/") || path.contains("..")) return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                try {
                    String name = path.substring(8);
                    String type = name.endsWith(".js") ? "text/javascript" : name.endsWith(".css") ? "text/css" : name.endsWith(".svg") ? "image/svg+xml" : name.endsWith(".jpg")?"image/jpeg":name.endsWith(".png")?"image/png":"text/html";
                    Map<String,String> headers = new HashMap<>();
                    headers.put("X-Content-Type-Options", "nosniff");
                    return new WebResourceResponse(type, "UTF-8", 200, "OK", headers, getAssets().open(name));
                } catch (IOException error) { return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", null, new ByteArrayInputStream(new byte[0])); }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith(ORIGIN)) return false;
                if (isHttps(url)) openBrowser(url);
                return true;
            }
            @Override public void onPageFinished(WebView v, String url) {
                if (url.startsWith(ORIGIN)) deliverPendingUrl();
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (picker != null) picker.onReceiveValue(null);
                picker = callback;
                try {
                    Intent intent = params.createIntent();
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(intent, PICK_FILE);
                } catch (ActivityNotFoundException error) {
                    picker.onReceiveValue(null); picker = null;
                    toast("系统未找到文件选择器，请安装文件管理器");
                }
                return true;
            }
            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                if (fullscreen != null) { callback.onCustomViewHidden(); return; }
                fullscreen = view; fullCallback = callback;
                web.setVisibility(View.GONE);
                root.addView(view, new FrameLayout.LayoutParams(-1,-1));
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }
            @Override public void onHideCustomView() { hideFullscreen(); }
            @Override public boolean onJsConfirm(WebView view,String url,String message,JsResult result) {
                new PrivateDialogBuilder(MainActivity.this).setMessage(message).setPositiveButton("确定",(d,w)->result.confirm()).setNegativeButton("取消",(d,w)->result.cancel()).setOnCancelListener(d->result.cancel()).show(); return true;
            }
        });
    }
    private void hideFullscreen() {
        if (fullscreen == null) return;
        root.removeView(fullscreen); fullscreen = null;
        web.setVisibility(View.VISIBLE);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        getWindow().getDecorView().setSystemUiVisibility(0);
        if (fullCallback != null) { fullCallback.onCustomViewHidden(); fullCallback = null; }
    }
    private boolean trusted() { return privateReady() && web != null && web.getUrl() != null && web.getUrl().startsWith(ORIGIN); }
    static boolean isHttps(String value) {
        if (value == null) return false;
        Uri uri = Uri.parse(value);
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null;
    }
    private static final Set<String> EXTERNAL_VIDEO_PACKAGES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "tv.danmaku.bili", "com.ss.android.ugc.aweme", "com.smile.gifmaker", "com.tencent.qqlive",
        "com.qiyi.video", "com.youku.phone", "com.baidu.netdisk", "com.ss.android.article.video"
    )));
    private boolean externalPackageAllowed(String packageName) {
        return packageName != null && EXTERNAL_VIDEO_PACKAGES.contains(packageName);
    }
    private void publishExternalApps() {
        if (!trusted()) return;
        JSONObject apps = new JSONObject();
        for (String name : EXTERNAL_VIDEO_PACKAGES) {
            try { apps.put(name, getPackageManager().getLaunchIntentForPackage(name) != null); }
            catch (RuntimeException | JSONException ignored) { /* Keep an unknown state for this shortcut. */ }
        }
        web.evaluateJavascript("window.dispatchEvent(new CustomEvent('quanneng-apps',{detail:" + apps + "}))", null);
    }
    private void launchExternalApp(String packageName, String url) {
        if (!trusted() || !externalPackageAllowed(packageName) || !isHttps(url)) return;
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
            if (launch != null) {
                startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            }
        } catch (RuntimeException ignored) { /* Some launchers restrict package queries. */ }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                getPackageManager().getLaunchIntentSenderForPackage(packageName)
                    .sendIntent(this, 0, null, null, null);
            } else {
                startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        } catch (IntentSender.SendIntentException | RuntimeException unavailable) {
            toast("无法启动应用，请检查是否已安装并启用，正在打开官网");
            openBrowser(url);
        }
    }
    private void openBrowser(String url) {
        if (!isHttps(url)) { toast("请使用 HTTPS 网页地址"); return; }
        startActivityForResult(new Intent(this, BrowserActivity.class).putExtra("url", url),WEB_BROWSER);
    }
    private void toast(String text) { runOnUiThread(()->Toast.makeText(this,text,Toast.LENGTH_LONG).show()); }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        whenUnlocked(()->handlePrivateResult(request,result,data));
    }
    private void handlePrivateResult(int request,int result,Intent data){
        if (imported != null && imported.onActivityResult(request,result,data)) return;
        if(request==WEB_BROWSER){
            if(data!=null)try{JSONArray contexts=new JSONArray(data.getStringExtra("browserContexts"));for(int i=0;i<contexts.length();i++){JSONObject context=contexts.optJSONObject(i);if(context!=null&&isHttps(context.optString("url"))){mediaContexts.put(context.getString("url"),context);if(mediaContexts.size()>32)mediaContexts.remove(mediaContexts.keySet().iterator().next());}}}catch(JSONException ignored){}
            deliverBrowserRecords();return;
        }
        if (request == PICK_NATIVE_VIDEO && result == RESULT_OK && data != null) {
            ArrayList<String> queue=new ArrayList<>();
            if(data.getClipData()!=null){for(int i=0;i<data.getClipData().getItemCount();i++)queue.add(data.getClipData().getItemAt(i).getUri().toString());}
            else if(data.getData()!=null)queue.add(data.getData().toString());
            if(!queue.isEmpty())startActivityForResult(new Intent(this,SystemPlayerActivity.class).setData(Uri.parse(queue.get(0))).putStringArrayListExtra("queue",queue).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),NATIVE_PLAYER);
        }
        if (request == NATIVE_PLAYER && data != null && trusted()) {
            try { JSONObject resultData=new JSONObject();resultData.put("url",data.getStringExtra("url"));resultData.put("position",data.getIntExtra("position",0)/1000.0);resultData.put("webFallback",data.getBooleanExtra("webFallback",false));
                web.evaluateJavascript("window.dispatchEvent(new CustomEvent('quanneng-playback',{detail:"+resultData.toString()+"}))",null);
            } catch(JSONException ignored) {}
        }
        if (request == PICK_FILE && picker != null) {
            picker.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result,data)); picker = null;
        }
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); setIntent(intent);whenUnlocked(()->{receiveIntent(intent);deliverPendingUrl();});
    }
    private void deliverBrowserRecords(){
        if(web==null||!trusted())return;String records=BrowserHistory.all(this).toString();if("[]".equals(records))return;
        web.evaluateJavascript("typeof window.quannengBrowserRecords==='function'&&window.quannengBrowserRecords("+records+")===true",done->{if("true".equals(done))BrowserHistory.delivered(this,records);});
    }
    private JSONObject pendingMedia;
    private void deliverPendingUrl() {
        if (pendingUrl == null || !trusted()) return;
        String value = pendingUrl;
        web.evaluateJavascript("typeof window.quannengOpenURL==='function'?(window.quannengOpenURL("+JSONObject.quote(value)+","+(pendingMedia==null?"null":pendingMedia.toString())+"),true):false", result->{
            if ("true".equals(result) && value.equals(pendingUrl)){pendingUrl=null;pendingMedia=null;}
        });
    }
    private void receiveIntent(Intent intent) {
        if (intent == null) return;
        String mediaContext=intent.getStringExtra("mediaContext");
        if(mediaContext!=null&&mediaContext.length()<65536){try{JSONObject c=new JSONObject(mediaContext);String u=c.getString("url");if(isHttps(u)){mediaContexts.put(u,c);if(mediaContexts.size()>32)mediaContexts.remove(mediaContexts.keySet().iterator().next());}}catch(JSONException ignored){}}
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri shared = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if(shared!=null&&"content".equals(shared.getScheme())){
                startActivityForResult(new Intent(this,SystemPlayerActivity.class).setData(shared).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),NATIVE_PLAYER);
                return;
            }
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if(text!=null&&text.startsWith(Handoff.PREFIX)){startActivity(new Intent(this,HandoffActivity.class).putExtra("record",text));return;}
            if (text != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("https://[^\\s<>\\\"]+").matcher(text);
                if (m.find()) {
                    String url=m.group();
                    if(mediaContexts.containsKey(url)){
                        JSONObject c=mediaContexts.get(url);pendingUrl=url;pendingMedia=new JSONObject();
                        try{pendingMedia.put("name",c.optString("title","当前点播视频"));pendingMedia.put("sourcePage",c.optString("page",""));pendingMedia.put("mime",c.optString("mime",""));pendingMedia.put("forceNative",true);}catch(JSONException ignored){}
                    }else if(java.util.regex.Pattern.compile("(?i)\\.(mp4|m3u8|mpd|webm|m4v|mov|mkv)(?:[?#]|$)").matcher(url).find()) {
                        try {launchMedia(new JSONObject().put("url",url));} catch(JSONException ignored) {}
                    } else pendingUrl=url;
                }
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            ArrayList<Uri> shared=intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if(shared!=null&&!shared.isEmpty()){
                ArrayList<String> queue=new ArrayList<>();
                for(Uri uri:shared)if(uri!=null&&"content".equals(uri.getScheme())&&queue.size()<100)queue.add(uri.toString());
                if(!queue.isEmpty())startActivityForResult(new Intent(this,SystemPlayerActivity.class).setData(Uri.parse(queue.get(0))).putStringArrayListExtra("queue",queue).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),NATIVE_PLAYER);
            }
        } else if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            Uri uri = intent.getData();
            if ("content".equals(uri.getScheme())) startActivityForResult(new Intent(this,SystemPlayerActivity.class).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),NATIVE_PLAYER);
        }
    }
    @Override public void onBackPressed() {
        if (fullscreen != null) { hideFullscreen(); return; }
        web.evaluateJavascript("window.quannengBack?window.quannengBack():false", result->{if (!"true".equals(result)) MainActivity.super.onBackPressed();});
    }
    @Override protected void onResume(){super.onResume();foreground=privateReady();}
    @Override protected void onPause() {
        foreground=false;
        if (!pipRequested && !isInPictureInPictureMode()) web.evaluateJavascript("document.querySelectorAll('video').forEach(v=>v.pause())",null);
        super.onPause();
    }
    @Override public void onPictureInPictureModeChanged(boolean active, android.content.res.Configuration config) {
        super.onPictureInPictureModeChanged(active, config);
        if (!active) { pipRequested = false; web.evaluateJavascript("document.documentElement.classList.remove('pip-mode')", null); }
    }
    @Override protected void onDestroy() {
        if (picker != null) picker.onReceiveValue(null);
        worker.shutdownNow();
        if(imported!=null)imported.close();
        web.removeJavascriptInterface("Quanneng"); web.destroy(); super.onDestroy();
    }
    @Override protected void onPrivateUnlocked(){foreground=true;if(web!=null){web.onResume();publishExternalApps();deliverPendingUrl();deliverBrowserRecords();deliverJumpSteps(null);}}
    @Override protected void onPrivateLocked(){foreground=false;if(web!=null)web.evaluateJavascript("document.querySelectorAll('video').forEach(v=>v.pause())",null);}
    private void deliverJumpSteps(String error){deliverJumpSteps(error,null);}
    private void deliverJumpSteps(String error,String requestId){if(web==null||web.getUrl()==null||!web.getUrl().startsWith(ORIGIN))return;try{JSONObject data=new JSONObject();data.put("values",JumpSteps.json(this));if(error!=null)data.put("error",error);if(requestId!=null)data.put("requestId",requestId);web.evaluateJavascript("window.dispatchEvent(new CustomEvent('quanneng-jumps',{detail:"+data.toString()+"}))",null);}catch(JSONException ignored){}}
    public final class Bridge {
        @JavascriptInterface public String getJumpSteps(){return PrivateSession.isUnlocked()?JumpSteps.json(MainActivity.this).toString():"";}
        @JavascriptInterface public void setJumpSteps(String raw){runOnUiThread(()->{String id=null;try{if(raw==null||raw.length()>300)throw new IllegalArgumentException();JSONObject data=new JSONObject(raw);id=data.getString("id");if(id.length()>80)throw new IllegalArgumentException();if(!trusted()){deliverJumpSteps("请先解锁后保存设置",id);return;}JSONArray array=data.getJSONArray("values");if(array.length()!=4)throw new IllegalArgumentException();int[] values=new int[4];for(int i=0;i<4;i++){values[i]=array.getInt(i);if(array.getDouble(i)!=values[i])throw new IllegalArgumentException();}if(!JumpSteps.save(MainActivity.this,values))throw new IllegalArgumentException();deliverJumpSteps(null,id);}catch(Exception error){deliverJumpSteps("请输入范围内的整数，或检查本机存储空间",id);}});}
        @JavascriptInterface public void openFeature(String feature){runOnUiThread(()->{if(!trusted())return;Class<?> screen=null;if("library".equals(feature))screen=LibraryActivity.class;else if("vault".equals(feature))screen=VaultActivity.class;else if("nas".equals(feature))screen=NasActivity.class;else if("cast".equals(feature))screen=CastActivity.class;else if("subtitles".equals(feature))screen=SubtitleActivity.class;else if("handoff".equals(feature))screen=HandoffActivity.class;else if("diagnostics".equals(feature))screen=DiagnosticsActivity.class;else if("gestures".equals(feature))screen=GestureSettingsActivity.class;else if("downloads".equals(feature)||"tools".equals(feature))screen=TransferActivity.class;if(screen!=null)startActivity(new Intent(MainActivity.this,screen).putExtra("tools","tools".equals(feature)));});}
        @JavascriptInterface public void openTransfers(){runOnUiThread(()->{if(trusted())startActivity(new Intent(MainActivity.this,TransferActivity.class));});}
        @JavascriptInterface public void openSecuritySettings(){runOnUiThread(()->{if(trusted())changePrivatePassword();});}
        @JavascriptInterface public void lockApp(){runOnUiThread(()->{if(trusted())lockPrivateApp();});}
        @JavascriptInterface public void frontendReady() { runOnUiThread(()->{deliverPendingUrl();if(trusted()){deliverJumpSteps(null);deliverBrowserRecords();}}); }
        @JavascriptInterface public void refreshExternalApps() {
            runOnUiThread(MainActivity.this::publishExternalApps);
        }
        @JavascriptInterface public void openExternalApp(String packageName, String url) {
            runOnUiThread(()->launchExternalApp(packageName, url));
        }
        @JavascriptInterface public void openWebsite(String url) { runOnUiThread(()->{if(trusted())openBrowser(url);}); }
        @JavascriptInterface public void enterPip(){runOnUiThread(()->{if(trusted())toast("私人模式下暂不支持画中画");});}
        @JavascriptInterface public void systemPlay(String url) { runOnUiThread(()->{if(trusted()&&isHttps(url)){try{JSONObject request=new JSONObject();request.put("url",url);launchMedia(request);}catch(JSONException ignored){}}}); }
        @JavascriptInterface public void playMedia(String raw) {runOnUiThread(()->{if(!trusted()||raw==null||raw.length()>100000)return;try{launchMedia(new JSONObject(raw));}catch(Exception error){toast("视频地址无效，请重新打开原网页");}});}
        @JavascriptInterface public void openLocalVideo() {runOnUiThread(()->{if(!trusted())return;try{Intent select=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);startActivityForResult(select,PICK_NATIVE_VIDEO);}catch(ActivityNotFoundException error){toast("系统未找到文件选择器");}});}

        @JavascriptInterface public void importVideoToPhone() {runOnUiThread(()->{if(trusted()&&imported!=null)imported.begin();});}
    }
    private void launchMedia(JSONObject request) throws JSONException {
        String url=request.getString("url");if(!isHttps(url)){toast("请使用 HTTPS 视频地址");return;}
        JSONObject context=mediaContexts.get(url);
        Intent intent=new Intent(this,SystemPlayerActivity.class).setData(Uri.parse(url));
        intent.putExtra("seriesName",request.optString("seriesName",""));
        intent.putExtra("title",request.optString("name",context==null?"网络视频":context.optString("title","网络视频")));
        String savedPage=request.optString("sourcePage","");
        if(context==null&&isHttps(savedPage)){
            intent.putExtra("sourcePage",savedPage);String ref=PlaybackHeaders.referrer(savedPage,url);
            JSONObject h=new JSONObject();if(!ref.isEmpty())h.put("Referer",ref);intent.putExtra("headers",h.toString());
            intent.putExtra("mime",MediaCandidatePolicy.mime(url,request.optString("mime","")));
        }
        if(context!=null){intent.putExtra("headers",context.optJSONObject("headers")==null?"{}":context.optJSONObject("headers").toString());intent.putExtra("sourcePage",context.optString("page",""));intent.putExtra("mime",context.optString("mime",""));}
        String cookie=android.webkit.CookieManager.getInstance().getCookie(url);
        if(cookie!=null)intent.putExtra("cookie",cookie);
        intent.putExtra("userAgent",web.getSettings().getUserAgentString());
        intent.putExtra("position",Math.max(0,request.optInt("position",0)));
        intent.putExtra("autoNext",request.optBoolean("autoNext",true));
        JSONArray values=request.optJSONArray("queue"),titles=request.optJSONArray("queueTitles");ArrayList<String> queue=new ArrayList<>(),queueTitles=new ArrayList<>();
        if(values!=null){for(int i=0;i<Math.min(100,values.length());i++){String u=values.optString(i,"");if(isHttps(u)){queue.add(u);queueTitles.add(titles==null?"":titles.optString(i,""));}}}
        intent.putStringArrayListExtra("queue",queue).putStringArrayListExtra("queueTitles",queueTitles);
        boolean known=context!=null||java.util.regex.Pattern.compile("(?i)\\.(mp4|m3u8|mpd|webm|m4v|mov|mkv)(?:[?#]|$)").matcher(url).find();
        if(known){startActivityForResult(intent,NATIVE_PLAYER);return;}
        final long token=++mediaRequest;
        final String requestAgent=web.getSettings().getUserAgentString();
        worker.execute(()->{
            boolean html=false;HttpURLConnection probe=null;
            try{probe=(HttpURLConnection)new URL(url).openConnection();probe.setInstanceFollowRedirects(false);probe.setConnectTimeout(8000);probe.setReadTimeout(8000);probe.setRequestProperty("Range","bytes=0-511");probe.setRequestProperty("User-Agent",requestAgent);if(cookie!=null&&cookie.indexOf('\r')<0&&cookie.indexOf('\n')<0)probe.setRequestProperty("Cookie",cookie);
                int status=probe.getResponseCode();String type=probe.getContentType();html=status>=200&&status<300&&type!=null&&(type.toLowerCase(Locale.ROOT).contains("text/html")||type.toLowerCase(Locale.ROOT).contains("application/xhtml"));
            }catch(Exception ignored){}finally{if(probe!=null)probe.disconnect();}
            final boolean webpage=html;
            runOnUiThread(()->{if(isFinishing()||!foreground||token!=mediaRequest)return;if(webpage){toast("这是网页地址，请在网页内开始播放后点击发现视频");openBrowser(url);}else startActivityForResult(intent,NATIVE_PLAYER);});
        });
    }
}

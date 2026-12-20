package app.quanneng.tests;

import android.app.*;
import android.content.*;
import android.os.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.WebView;
import java.util.concurrent.*;

public final class ExternalAppSmoke extends Instrumentation {
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
    private String js(WebView web,String script)throws Exception{
        CompletableFuture<String> result=new CompletableFuture<>();
        runOnMainSync(()->web.evaluateJavascript(script,result::complete));
        return result.get(6,TimeUnit.SECONDS);
    }
    private void await(WebView web,String expression)throws Exception{
        long end=SystemClock.elapsedRealtime()+15000;
        do{
            if("true".equals(js(web,expression)))return;
            SystemClock.sleep(150);
        }while(SystemClock.elapsedRealtime()<end);
        throw new AssertionError("WebView check failed: "+expression);
    }
    @Override public void onStart(){
        PrivateTestAccess.install(this);
        Bundle result=new Bundle();
        try{
            Activity app=startActivitySync(new Intent().setComponent(new ComponentName("app.quanneng.next","app.quanneng.MainActivity")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            PrivateTestAccess.awaitUnlocked(this,app);
            WebView web=(WebView)PrivateTestAccess.field(app,"web");
            await(web,"!!document.querySelector('.bottom-nav')");
            js(web,"document.querySelectorAll('.bottom-nav button')[1].click()");
            await(web,"document.querySelectorAll('.external-card').length===8 && !!document.querySelector('.external-card:first-child .installed')");
            await(web,"document.querySelectorAll('.external-card .installed').length===1");
            UiAutomation ui=getUiAutomation();
            js(web,"document.querySelector('.external-card:first-child button').click()");
            long end=SystemClock.elapsedRealtime()+10000;
            while(SystemClock.elapsedRealtime()<end){
                AccessibilityNodeInfo root=ui.getRootInActiveWindow();
                if(root!=null&&"tv.danmaku.bili".contentEquals(String.valueOf(root.getPackageName()))){
                    result.putString("stream","QUANNENG_EXTERNAL_APP_OK\n");finish(Activity.RESULT_OK,result);return;
                }
                SystemClock.sleep(150);
            }
            throw new AssertionError("Launcher fixture never became foreground");
        }catch(Throwable e){result.putString("stream","QUANNENG_EXTERNAL_APP_FAILED: "+e+"\n");finish(Activity.RESULT_CANCELED,result);}
    }
}

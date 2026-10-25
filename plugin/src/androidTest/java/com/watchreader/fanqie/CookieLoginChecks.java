package com.watchreader.fanqie;

import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.Intent;
import android.os.Build;
import android.webkit.CookieManager;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Run explicitly on the disposable emulator; never inspect an installed user's web session. */
final class CookieLoginChecks {
    private static void check(boolean value,String text){if(!value)throw new AssertionError(text);}
    private static void await(CountDownLatch latch)throws Exception{
        check(latch.await(15,TimeUnit.SECONDS),"WebView cookie callback completed");
    }
    private static void clear(Instrumentation test)throws Exception{
        CountDownLatch done=new CountDownLatch(1);
        test.runOnMainSync(()->CookieManager.getInstance().removeAllCookies(ok->done.countDown()));await(done);
    }
    private static void cookie(Instrumentation test,String header)throws Exception{
        CountDownLatch done=new CountDownLatch(1);boolean[] accepted={false};
        test.runOnMainSync(()->CookieManager.getInstance().setCookie("https://fanqienovel.com/",header,ok->{accepted[0]=ok;done.countDown();}));
        await(done);check(accepted[0],"Synthetic cookie accepted");
    }
    static void run(Instrumentation test)throws Exception{
        check("ranchu".equals(Build.HARDWARE)||"goldfish".equals(Build.HARDWARE),"Cookie tests require a disposable Android emulator");
        check(!test.getTargetContext().getSharedPreferences("vault",0).contains("cookie"),"Disposable emulator must have no existing account");
        check(WebLoginSession.allowed(WebLoginSession.HOME),"Verified HTTPS login entry");
        check(WebLoginSession.allowed("https://www.fanqienovel.com:443/main/writer/login"),"Official www HTTPS");
        for(String url:new String[]{"http://fanqienovel.com/","https://fanqienovel.com.evil.invalid/",
            "https://evil.invalid/?next=https://fanqienovel.com/","https://fanqienovel.com@evil.invalid/",
            "https://evil@fanqienovel.com/","https://fanqienovel.com:8443/","file:///sdcard/test",
            "javascript:alert(1)","intent://fanqienovel.com/","https://fanqienovel.com\\@evil.invalid/"})
            check(!WebLoginSession.allowed(url),"Reject foreign or non-HTTPS navigation");
        Context isolated=new ContextWrapper(test.getTargetContext()){
            @Override public Context getApplicationContext(){return this;}
            @Override public SharedPreferences getSharedPreferences(String name,int mode){return super.getSharedPreferences("web-login-synthetic-"+name,mode);}
        };
        CredentialStore store=new CredentialStore(isolated);
        CookieManager cookies=CookieManager.getInstance();
        try {
            clear(test);
            store.put("cookie","sessionid=synthetic-old-account");
            cookie(test,"ttwid=synthetic-no-login; Path=/; Secure; SameSite=Lax");
            try{WebLoginSession.save(cookies,store,WebLoginSession.HOME);throw new AssertionError("No login must fail");}
            catch(IllegalStateException expected){}
            check(store.get("cookie").equals("sessionid=synthetic-old-account"),"Failed capture preserves old account");
            cookie(test,"sessionid=synthetic-new-account; Path=/; Secure; HttpOnly; SameSite=Lax");
            cookie(test,"sid_tt=synthetic-sid; Path=/; Secure; HttpOnly; SameSite=Lax");
            cookie(test,"unrelated=must-not-import; Path=/; Secure; SameSite=Lax");
            WebLoginSession.save(cookies,store,WebLoginSession.HOME);
            String saved=new CredentialStore(isolated).get("cookie");
            check(saved.contains("sessionid=synthetic-new-account")&&saved.contains("sid_tt=synthetic-sid"),"HttpOnly session survives encrypted reconstruction");
            check(!saved.contains("unrelated")&&!saved.contains("must-not-import"),"Only approved cookie fields retained");
            String disk=isolated.getSharedPreferences("vault",0).getString("cookie","");
            check(!disk.contains("synthetic-new-account")&&!disk.equals(saved),"No plaintext account in vault");
            clear(test);
            check(!cookies.hasCookies(),"Temporary WebView cookie jar cleared");
            check(new CredentialStore(isolated).get("cookie").equals(saved),"Web cleanup preserves encrypted account");
            // Exercise the real private activity: initial reset and cancellation use asynchronous callbacks.
            android.app.Activity page=test.startActivitySync(new Intent(test.getTargetContext(),CookieLoginActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            try {
                long deadline=System.currentTimeMillis()+15000;
                boolean[] ready={false};
                java.lang.reflect.Method readyGetter=CookieLoginActivity.class.getDeclaredMethod("getReady");readyGetter.setAccessible(true);
                while(System.currentTimeMillis()<deadline&&!ready[0]){
                    test.runOnMainSync(()->{try{ready[0]=(Boolean)readyGetter.invoke(page);}catch(Exception e){throw new RuntimeException(e);}});
                    if(!ready[0])Thread.sleep(100);
                }
                check(ready[0],"Actual login WebView initialized after reset");
                cookie(test,"sessionid=synthetic-cancel-only; Path=/; Secure; HttpOnly; SameSite=Lax");
                test.runOnMainSync(page::onBackPressed);
                deadline=System.currentTimeMillis()+15000;
                while(System.currentTimeMillis()<deadline&&!page.isFinishing())Thread.sleep(100);
                check(page.isFinishing(),"Cancel completes after async cleanup");
                check(!cookies.hasCookies(),"Actual cancel removes temporary cookies");
                check(new CredentialStore(isolated).get("cookie").equals(saved),"Cancel preserves encrypted account");
            } finally {test.runOnMainSync(()->{if(!page.isFinishing())page.finish();});}
            android.app.Activity saving=test.startActivitySync(new Intent(test.getTargetContext(),CookieLoginActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            CredentialStore targetStore=new CredentialStore(test.getTargetContext());
            try {
                java.lang.reflect.Method readyGetter=CookieLoginActivity.class.getDeclaredMethod("getReady");readyGetter.setAccessible(true);
                boolean[] ready={false};long deadline=System.currentTimeMillis()+15000;
                while(System.currentTimeMillis()<deadline&&!ready[0]){
                    test.runOnMainSync(()->{try{ready[0]=(Boolean)readyGetter.invoke(saving);}catch(Exception e){throw new RuntimeException(e);}});
                    if(!ready[0])Thread.sleep(100);
                }
                check(ready[0],"Save flow initialized");
                cookie(test,"sessionid=synthetic-actual-save; Path=/; Secure; HttpOnly; SameSite=Lax");
                java.lang.reflect.Method save=CookieLoginActivity.class.getDeclaredMethod("saveLogin");save.setAccessible(true);
                test.runOnMainSync(()->{try{save.invoke(saving);}catch(Exception e){throw new RuntimeException(e);}});
                deadline=System.currentTimeMillis()+15000;
                while(System.currentTimeMillis()<deadline&&!saving.isFinishing())Thread.sleep(100);
                check(saving.isFinishing(),"Actual save returns after async cleanup");
                check(targetStore.get("cookie").contains("sessionid=synthetic-actual-save"),"Activity saves through encrypted vault");
                check(!cookies.hasCookies(),"Actual save clears temporary web cookies");
            } finally {test.runOnMainSync(()->{if(!saving.isFinishing())saving.finish();});targetStore.clear();}
        } finally {clear(test);store.clear();}
    }
}

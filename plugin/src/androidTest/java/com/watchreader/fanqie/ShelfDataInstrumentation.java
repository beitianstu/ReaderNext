package com.watchreader.fanqie;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Bundle;
import org.json.*;
import java.lang.reflect.Field;
import java.util.*;
import static com.watchreader.fanqie.ReaderPlugin.*;

/** Synthetic transport only: never reads the installed account or sends a network request. */
public final class ShelfDataInstrumentation extends Instrumentation {
    private boolean cookieLoginTest;
    @Override public void onCreate(Bundle args){super.onCreate(args);cookieLoginTest=args!=null&&"true".equals(args.getString("cookieLoginTest"));start();}
    private static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
    private static void field(Object target,String name,Object value)throws Exception{
        Field f=FanqiePlugin.class.getDeclaredField(name);f.setAccessible(true);f.set(target,value);
    }
    @Override public void onStart(){Bundle result=new Bundle();try{
        if(cookieLoginTest){
            CookieLoginChecks.run(this);
            result.putString("summary","PASS: first-party navigation, HttpOnly import, encrypted restore, whitelist, old-account preservation and temporary-cookie cleanup; synthetic emulator session only");
            finish(Activity.RESULT_OK,result);return;
        }
        Context isolated=new ContextWrapper(getTargetContext()){
            @Override public Context getApplicationContext(){return this;}
            @Override public SharedPreferences getSharedPreferences(String name,int mode){
                return super.getSharedPreferences("shelf-synthetic-empty-"+name,mode);
            }
        };
        final int[] calls={0};
        FanqiePlugin plugin=new FanqiePlugin(new CredentialStore(isolated),(host,path,query,body,headers)->{
            calls[0]++;
            if(path.equals("/api/bookshelf/multidetail"))return new JSONObject().put("code",0).put("data",
                new JSONObject().put("detail_list",new JSONArray().put(new JSONObject().put("book_id","100")
                    .put("book_name","测试书").put("item_show_title","第一章").put("serial_count",30))));
            check(path.equals("/reading/bookapi/read_progress/get/v/"),"Only expected batch endpoint");
            JSONArray ids=new JSONObject(new String(body,java.nio.charset.StandardCharsets.UTF_8)).getJSONObject("book_ids").getJSONArray("0");
            check(ids.length()==3,"Deduplicated batch ids");
            return new JSONObject().put("code",0).put("data",new JSONArray()
                .put(new JSONObject().put("book_id","100").put("item_id","111").put("read_timestamp_ms",123456)
                    .put("real_chapter_order",8).put("progress_rate",0.25).put("paragraph_id",2))
                .put(new JSONObject().put("book_id","200").put("item_id","222").put("read_timestamp",120)
                    .put("progress_pos_info_v2",new JSONObject()
                        .put("start_container_index",0).put("start_element_index",3).put("start_element_offset",5)))
                .put(new JSONObject().put("book_id","999").put("item_id","9999").put("read_timestamp_ms",1000)));
        });
        field(plugin,"cookie","sessionid=synthetic-only");field(plugin,"device","123");field(plugin,"iid","456");
        Map<String,ReadingProgress> progress=plugin.readProgressBatch(Arrays.asList("100","200","300","100"));
        check(calls[0]==1,"One request for unopened books from multiple groups");
        check(progress.size()==2&&!progress.containsKey("999")&&!progress.containsKey("300"),"Absent and unrelated books handled");
        check(progress.get("100").chapter==7&&progress.get("100").bookRate==0.25,"Chapter order and rate");
        check(progress.get("200").timestamp==120000&&progress.get("200").paragraph==3&&progress.get("200").paragraphOffset==5,"Legacy timestamp and paragraph fallback");
        check(progress.get("200").chapter==-1,"Unknown chapter order stays unknown");
        check(plugin.details(new BookInfo("100","测试书","作者")).latestChapter.isEmpty(),"Requested item title is not latest chapter");
        int before=calls[0];
        try{plugin.readProgressBatch(Collections.nCopies(21,"100"));throw new AssertionError("Must reject oversized batch");}catch(Exception expected){}
        check(before==calls[0],"Oversized batch rejected before network");
        // Isolated encrypted test account: a network failure must not clear persisted login.
        CredentialStore saved=new CredentialStore(isolated);
        saved.put("cookie","sessionid=synthetic-persistence-only");
        final boolean[] failing={true};
        FanqiePlugin.Transport unstable=(host,path,query,body,headers)->{
            if(failing[0])throw new java.net.SocketTimeoutException("must-not-appear-in-user-errors");
            return new JSONObject().put("code",0).put("data",new JSONObject().put("book_shelf_info",new JSONArray()));
        };
        try {
            FanqiePlugin first=new FanqiePlugin(saved,unstable);
            check(first.loggedIn(),"Saved account restored without a network call");
            String account=first.accountScope();
            try{first.shelfGroups();throw new AssertionError("Timeout expected");}
            catch(java.net.SocketTimeoutException expected){check(PluginErrors.message(expected).contains("超时"),"Safe network category");}
            check(first.loggedIn(),"Network failure preserves in-memory login");
            FanqiePlugin restarted=new FanqiePlugin(new CredentialStore(isolated),unstable);
            check(restarted.loggedIn()&&account.equals(restarted.accountScope()),"Encrypted account survives reconstructed plugin");
            failing[0]=false;
            check(!restarted.shelfGroups().isEmpty(),"Read can recover with the saved account, without reimport");
        } finally { saved.clear(); }
        verifyShelfErrors(isolated);
        result.putString("summary","PASS: batch progress, latest chapter, encrypted login restore, timeout recovery, and 101119 diagnostics; synthetic transport only");
        finish(Activity.RESULT_OK,result);
    }catch(Throwable t){result.putString("failure",t.toString());finish(Activity.RESULT_CANCELED,result);}}

    private static void verifyShelfErrors(Context isolated) throws Exception {
        JSONObject[] shelf = {new JSONObject().put("code", 101119)};
        JSONObject[] account = {new JSONObject().put("message", "error")
            .put("data", new JSONObject().put("error_code", 13))};
        FanqiePlugin plugin = new FanqiePlugin(new CredentialStore(isolated), (host,path,query,body,headers) ->
            path.equals("/passport/account/info/v2/") ? account[0] : shelf[0]);
        field(plugin, "cookie", "sessionid=synthetic-only");
        expectShelfError(plugin, "登录已失效");
        account[0] = new JSONObject().put("message", "success")
            .put("data", new JSONObject().put("user_id", "123"));
        expectShelfError(plugin, "账号已登录，但云书架读取失败（101119）");
        account[0] = new JSONObject();
        expectShelfError(plugin, "暂时无法确认登录状态");
        shelf[0] = new JSONObject().put("code", 0).put("data", new JSONObject());
        expectShelfError(plugin, "接口响应格式异常");
        shelf[0].getJSONObject("data").put("book_shelf_info", new JSONArray());
        check(plugin.shelfGroups().get(0).count == 0, "Explicit empty shelf succeeds after malformed response");
        check(plugin.loggedIn(), "Shelf diagnostics preserve the saved session");
    }

    private static void expectShelfError(FanqiePlugin plugin, String message) throws Exception {
        try {
            plugin.shelfGroups();
        } catch (Exception expected) {
            check(PluginErrors.message(expected).contains(message), "Unexpected shelf diagnostic for " + message);
            return;
        }
        throw new AssertionError("Expected shelf diagnostic for " + message);
    }
}

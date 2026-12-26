package com.watchreader.fanqie;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public class ResponseStageTest {
    private static String emptyMessage(String path, String body) {
        IOException error = assertThrows(IOException.class, () ->
            FanqiePlugin.responseText(path, body.getBytes(StandardCharsets.UTF_8)));
        return PluginErrors.message(error);
    }

    @Test public void distinguishChapterPrerequisitesAndBody() {
        String[][] cases = {
            {"/service/2/device_register/", "设备注册"},
            {"/passport/account/info/v2/", "账号查询"},
            {"/reading/crypt/registerkey", "阅读密钥协商"},
            {"/reading/reader/full/v/", "章节正文"},
            {"/reading/bookapi/directory/all_items/v/", "章节目录"},
            {"/reading/bookapi/bookshelf/info/v:version/", "云书架"}
        };
        for (String[] row : cases) {
            assertEquals("番茄" + row[1] + "返回空响应（HTTP 200）", emptyMessage(row[0], ""));
        }
    }

    @Test public void neverReflectAnUnknownPathOrQuery() {
        assertEquals("番茄接口返回空响应（HTTP 200）", emptyMessage("/unknown?private=value", " \r\n\t"));
    }

    @Test public void preserveNonemptyDataForJsonParser() throws Exception {
        String json = " {\"code\":0,\"data\":{}} ";
        assertEquals(json, FanqiePlugin.responseText("/unknown", json.getBytes(StandardCharsets.UTF_8)));
    }
}

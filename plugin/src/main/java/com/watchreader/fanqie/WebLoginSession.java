package com.watchreader.fanqie;

import android.webkit.CookieManager;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Locale;

/** Only the plugin's new, first-party WebView session is eligible for import. */
public final class WebLoginSession {
    public static final String HOME = "https://fanqienovel.com/main/writer/login";
    private WebLoginSession() {}

    public static boolean allowed(String url) {
        if (url == null) return false;
        try {
            URI uri = new URI(url);
            String host = uri.getHost();
            if (host == null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)) return false;
            host = host.toLowerCase(Locale.ROOT);
            return host.equals("fanqienovel.com") || host.equals("www.fanqienovel.com");
        } catch (Exception ignored) { return false; }
    }

    /** CookieManager includes HttpOnly cookies; never return material to the host or a log. */
    public static void save(CookieManager cookies, CredentialStore store, String currentUrl) throws Exception {
        LinkedHashSet<String> targets = new LinkedHashSet<>();
        if (allowed(currentUrl)) targets.add(currentUrl);
        targets.add("https://fanqienovel.com/");
        targets.add("https://www.fanqienovel.com/");
        for (String target : targets) {
            String header = cookies.getCookie(target);
            if (header == null || header.isEmpty()) continue;
            String parsed;
            try { parsed = CredentialStore.parseCookie(header); }
            catch (Exception ignored) { continue; }
            // Write only after parsing succeeds; a cancelled/unsuccessful login preserves the old account.
            store.put("cookie", parsed);
            return;
        }
        throw new IllegalStateException("请先在官网完成登录，再点击保存登录");
    }
}

package com.watchreader.fanqie;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class CookieParsingTest {
    @Test public void filtersRequestHeadersFromStoredCookies() throws Exception {
        String input = "sessionid=test==; x-helios=abc==; x-medusa=def+123/; ttwid=test";
        assertEquals("sessionid=test==; ttwid=test", CredentialStore.parseCookie(input + "; unknown=discard"));
    }

    @Test public void doesNotInventMissingFields() throws Exception {
        assertEquals("sessionid=test", CredentialStore.parseCookie("sessionid=test"));
    }

    @Test(expected = Exception.class) public void stillRequiresLogin() throws Exception {
        CredentialStore.parseCookie("x-helios=test; x-medusa=test");
    }
}

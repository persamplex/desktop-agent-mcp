package io.persamplex.agent;
import java.net.URI;
public final class WebMapPolicyTest {
    private static int checks;
    private static void check(boolean ok){checks++;if(!ok)throw new AssertionError("WebMap policy check "+checks);}
    public static void main(String[] args)throws Exception{
        check(WebMapPolicy.origin(new URI("https://example.com/a?q=private")).equals("https://example.com"));
        check(WebMapPolicy.origin(new URI("https://EXAMPLE.COM:443/")).equals("https://example.com"));
        check(WebMapPolicy.origin(new URI("https://www.example.com/")).equals("https://www.example.com"));
        check(WebMapPolicy.origin(new URI("http://example.com/")).isEmpty());
        check(WebMapPolicy.origin(new URI("https://user:pass@example.com/")).isEmpty());
        check(WebMapPolicy.origin(new URI("https://example.com:8443/")).isEmpty());
        check(WebMapPolicy.origin(new URI("https://example.com/#private")).isEmpty());
        check(WebMapPolicy.label(" Search ").equals("search"));
        check(WebMapPolicy.label("جستجو").equals("جستجو"));
        check(WebMapPolicy.label("user@example.com").isEmpty());
        check(WebMapPolicy.label("Settings for Alice").isEmpty());
        check(WebMapPolicy.label("Delete account").isEmpty());
        check(WebMapPolicy.label("Pay now").isEmpty());
        check(WebMapPolicy.label("123456").isEmpty());
        check(!WebMapPolicy.preferDeep(0,1));
        check(WebMapPolicy.preferDeep(0,2));
        check(!WebMapPolicy.preferDeep(2,3));
        check(WebMapPolicy.increment(10000)==10000);
        System.out.println("WebMap policy: "+checks+" checks passed");
    }
}

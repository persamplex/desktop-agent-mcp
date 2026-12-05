package io.persamplex.agent;
import java.net.URI;
public final class BrowserUrlPolicyTest {
    private static int n;
    private static void check(boolean ok){n++;if(!ok)throw new AssertionError("Browser URL policy check "+n);}
    private static URI u(String s){return BrowserUrlPolicy.parse(s,true);}
    public static void main(String[] args){
        URI root=u("https://console.manageit.dev/");
        URI landing=u("console.manageit.dev/dashboard");
        check(BrowserUrlPolicy.exact(root,u("console.manageit.dev")));
        check(!BrowserUrlPolicy.exact(root,landing));
        check(BrowserUrlPolicy.evidence(root,landing,"site").equals("same_origin_landing"));
        check(BrowserUrlPolicy.evidence(root,landing,"exact").isEmpty());
        check(BrowserUrlPolicy.evidence(u("https://example.org/"),u("example.org/#/start"),"site").equals("same_origin_landing"));
        check(BrowserUrlPolicy.evidence(root,u("evil.manageit.dev/"),"site").isEmpty());
        check(BrowserUrlPolicy.evidence(root,u("console.manageit.dev.evil.org/"),"site").isEmpty());
        check(BrowserUrlPolicy.evidence(root,u("http://console.manageit.dev/"),"site").isEmpty());
        check(BrowserUrlPolicy.evidence(root,u("https://console.manageit.dev:8443/"),"site").isEmpty());
        check(BrowserUrlPolicy.evidence(root,u("https://console.manageit.dev@evil.org/"),"site").isEmpty());
        check(BrowserUrlPolicy.validScope("site",root,0,false));
        check(!BrowserUrlPolicy.validScope("site",root,1,false));
        check(!BrowserUrlPolicy.validScope("site",root,0,true));
        check(!BrowserUrlPolicy.validScope("site",u("https://example.org/search?q=dog"),0,false));
        check(!BrowserUrlPolicy.validScope("site",u("https://example.org/dashboard"),0,false));
        check(!BrowserUrlPolicy.validScope("anything",root,0,false));
        check(!BrowserUrlPolicy.exact(u("https://example.org/search?q=dog"),u("example.org/search?q=cat")));
        check(!BrowserUrlPolicy.exact(u("https://example.org/"),u("www.example.org/")));
        check(BrowserUrlPolicy.exact(u("https://example.org:443/"),u("EXAMPLE.ORG")));
        check(BrowserUrlPolicy.parse("",true)==null);
        check(BrowserUrlPolicy.parse("chrome://settings",true)==null);
        System.out.println("Browser URL policy: "+n+" checks passed");
    }
}

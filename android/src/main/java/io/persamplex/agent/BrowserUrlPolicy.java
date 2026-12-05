package io.persamplex.agent;

import java.net.URI;
import java.util.Objects;

/** Separates exact page verification from explicitly authorized site landing.
 * Site scope never authorizes other origins or mutations. */
final class BrowserUrlPolicy {
    static URI parse(String raw,boolean displayed){
        try {
            String v=raw.trim();
            if(v.isEmpty()||v.length()>1500)return null;
            if(displayed&&!v.contains("://"))v="https://"+v;
            URI u=new URI(v);
            if(!"https".equalsIgnoreCase(u.getScheme())||u.getHost()==null||
                u.getRawUserInfo()!=null||(u.getPort()!=-1&&u.getPort()!=443))return null;
            return u;
        }catch(Exception e){return null;}
    }
    static String path(URI u){String p=u.getRawPath();return p==null||p.isEmpty()?"/":p;}
    static boolean sameOrigin(URI a,URI b){
        return a!=null&&b!=null&&"https".equalsIgnoreCase(a.getScheme())&&"https".equalsIgnoreCase(b.getScheme())
            &&a.getHost()!=null&&b.getHost()!=null&&a.getHost().equalsIgnoreCase(b.getHost())
            &&a.getRawUserInfo()==null&&b.getRawUserInfo()==null
            &&(a.getPort()==-1||a.getPort()==443)&&(b.getPort()==-1||b.getPort()==443);
    }
    static boolean exact(URI a,URI b){
        return sameOrigin(a,b)&&path(a).equals(path(b))&&Objects.equals(a.getRawQuery(),b.getRawQuery())
            &&Objects.equals(a.getRawFragment(),b.getRawFragment());
    }
    static boolean root(URI u){return u!=null&&path(u).equals("/")&&u.getRawQuery()==null&&u.getRawFragment()==null;}
    static boolean validScope(String scope,URI target,int scrolls,boolean partial){
        return "exact".equals(scope)||("site".equals(scope)&&root(target)&&scrolls==0&&!partial);
    }
    static String evidence(URI target,URI actual,String scope){
        if(exact(target,actual))return "exact_visible_address";
        if("site".equals(scope)&&root(target)&&sameOrigin(target,actual))return "same_origin_landing";
        return "";
    }
}

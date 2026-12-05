package io.persamplex.agent;

import java.net.URI;
import java.util.*;

/** Fixed vocabulary only. No user text, paths, query strings, refs or pixels. */
final class WebMapPolicy {
    private static final Set<String> NAV=new HashSet<>(Arrays.asList(
        "home","back","close","menu","navigation menu","open menu","search",
        "next","previous","filter","sort","view","list","grid","refresh","reload",
        "dashboard","overview","devices","reports","help","images","videos","news","all","web","documentation",
        "خانه","بازگشت","بستن","منو","جستجو","جست‌وجو","بعدی","قبلی","مرتب سازی","فیلتر"));
    static String origin(URI u){
        if(u==null||!"https".equalsIgnoreCase(u.getScheme())||u.getHost()==null||
            u.getRawUserInfo()!=null||u.getRawFragment()!=null||(u.getPort()!=-1&&u.getPort()!=443))return "";
        String host=u.getHost().toLowerCase(Locale.ROOT);
        if(host.length()>253||!host.matches("[a-z0-9.-]+")||host.startsWith(".")||host.endsWith("."))return "";
        return "https://"+host;
    }
    static String label(CharSequence text){
        if(text==null||text.length()>48)return "";
        String s=text.toString().trim().toLowerCase(Locale.ROOT).replace('ي','ی').replace('ك','ک').replaceAll("\\s+"," ");
        return NAV.contains(s)?s:"";
    }
    static boolean preferDeep(int fast,int deep){return deep>=2&&deep>fast*2;}
    static int increment(int x){return Math.min(10000,Math.max(0,x)+1);}
}

package io.persamplex.agent;

public final class StructuralPolicyTest {
    private static int count=0;
    private static void check(boolean ok){count++;if(!ok)throw new AssertionError("case "+count);}
    public static void main(String[] args){
        check(StructuralPolicy.description("Search and explore").equals("search and explore"));
        check(StructuralPolicy.description("Open navigation menu").equals("open navigation menu"));
        check(StructuralPolicy.resourceLabel("clips_tab").equals("reels"));
        check(StructuralPolicy.resourceLabel("profile_tab").equals("profile"));
        check(StructuralPolicy.resourceLabel("action_bar_button_search").equals("search"));
        check(StructuralPolicy.description("Unread 23 messages from Person").isEmpty());
        check(StructuralPolicy.description("https://example.com").isEmpty());
        check(StructuralPolicy.description("private chat text").isEmpty());
        check(StructuralPolicy.resourceLabel("chat_user_1234").isEmpty());
        check(StructuralPolicy.resourceLabel("feed_post_123").isEmpty());
        check(StructuralPolicy.genericNavigation("android.view.View","search",true));
        check(StructuralPolicy.genericNavigation("custom","menu",true));
        check(!StructuralPolicy.genericNavigation("android.view.View","",true));
        check(!StructuralPolicy.genericNavigation("android.view.View","search",false));
        check(StructuralPolicy.menuGroup(java.util.Arrays.asList("contacts","calls","saved messages","new group"),true));
        check(!StructuralPolicy.menuGroup(java.util.Arrays.asList("contacts","calls","saved messages"),true));
        check(!StructuralPolicy.menuGroup(java.util.Arrays.asList("contacts","calls","saved messages","private chat"),true));
        check(!StructuralPolicy.menuGroup(java.util.Arrays.asList("contacts","new group","new group"),true));
        check(StructuralPolicy.tabGroup(java.util.Arrays.asList("chats","contacts","settings")));
        check(!StructuralPolicy.tabGroup(java.util.Arrays.asList("chats","contacts","private chat")));
        check(StructuralPolicy.description("New Group").equals("new group"));
        check(StructuralPolicy.description("Saved Messages").equals("saved messages"));
        check(StructuralPolicy.description("Saved Messages 5").isEmpty());
        check(StructuralPolicy.menuSubset(java.util.Arrays.asList("contacts","calls","saved messages","new group"),6,true));
        check(!StructuralPolicy.menuSubset(java.util.Arrays.asList("contacts","calls","saved messages","new group"),9,true));
        check(!StructuralPolicy.menuSubset(java.util.Arrays.asList("search","contacts","calls"),4,true));
        System.out.println("PASS "+count+" structural policy assertions");
    }
}

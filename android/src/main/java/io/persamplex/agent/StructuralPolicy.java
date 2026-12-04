package io.persamplex.agent;

import java.util.*;

/** Finite navigation vocabulary, independent of application package.
 * Unknown labels and resource strings never enter structural memory. */
final class StructuralPolicy {
    private static final Set<String> DESCRIPTIONS=new HashSet<>(Arrays.asList(
      "back","close","cancel","search","settings","menu","more options","navigation menu","open navigation menu",
      "open navigation drawer","close navigation drawer","open menu","navigate up","home","tabs","tab switcher",
      "search and explore","explore","reels","profile","notifications","activity","inbox","direct messages",
      "new message","new chat","compose","chats","calls","contacts","saved messages","archived chats",
      "new tab","open the home page","customize and control google chrome","history","downloads","bookmarks","recent tabs",
      "find in page","new incognito tab","desktop site","reload","refresh",
      "alarm","timer","stopwatch","world clock","calculator","converter","finance",
      "جستجو","جست وجو","بازگشت","بستن","لغو","تنظیمات","منو","خانه","تماس ها","گفتگوها"
    ));
    private static final Map<String,String> IDS=new HashMap<>();
    static {
        add("home","home_tab","feed_tab","tab_home","tab_feed","nav_home","home_button","bottom_nav_home");
        add("search","search_tab","tab_search","nav_search","search_button","search_icon","action_bar_search","action_bar_button_search","bottom_nav_search","explore_tab");
        add("reels","clips_tab","reels_tab","tab_reels","tab_clips","nav_reels");
        add("profile","profile_tab","tab_profile","nav_profile","bottom_nav_profile");
        add("notifications","activity_tab","notifications_tab","tab_notifications","action_bar_button_activity");
        add("inbox","inbox_tab","action_bar_button_inbox","inbox_button","direct_tab");
        add("menu","menu_button","overflow_button","action_bar_menu_button","navigation_button","drawer_button","open_drawer_button","action_bar_button_menu");
        add("back","back_button","action_bar_button_back","nav_back");
        add("new message","compose_button","new_chat_button","new_message_button");
        add("chats","chats_tab","tab_chats","nav_chats");
        add("calls","calls_tab","tab_calls","nav_calls");
        add("contacts","contacts_tab","tab_contacts");
        add("settings","settings_button","settings_tab","tab_settings");
        add("close","close_button","dismiss_button");
    }
    private static void add(String label,String... ids){for(String id:ids)IDS.put(id,label);}
    static String description(CharSequence value){
        if(value==null||value.length()>100)return "";
        String s=value.toString().trim().toLowerCase(Locale.ROOT).replace('ي','ی').replace('ك','ک').replace('\u200c',' ').replaceAll("\\s+"," ");
        return DESCRIPTIONS.contains(s)?s:"";
    }
    static String resourceLabel(String suffix){String s=IDS.get(suffix);return s==null?"":s;}
    static boolean safeResource(String suffix){return IDS.containsKey(suffix);}
    static boolean genericNavigation(String role,String desc,boolean leaf){
        return leaf&&!desc.isEmpty()&&(role.equals("android.view.View")||role.equals("android.widget.ImageView")||
            role.endsWith("Button")||role.equals("android.widget.TextView")||role.equals("custom"));
    }
}

"""Shared Android strategy planning, independent of client transport.

Historical observations rank candidates; they never grant action authority.
Only existing guarded navigation executors may consume the proposed routes.
"""
import re
from urllib.parse import urlsplit
import adaptive_feedback as feedback
import app_map_planner as maps

def strategy(history,kind):
    options={"chat":("reflex","fresh_ref"),"browser":("strict_browser","observe_first"),
             "map":("guarded_map",),"skill":("verified_recipe",)}
    variants=options[kind]
    if kind=="browser" and history.get("strict_browser",{}).get("last_status")=="verification_failed":
        return "observe_first"
    return feedback.choose(history,variants)

def target_state(memory,start,label,selected=False):
    """Choose one reachable, stable, uniquely identified control state."""
    if not memory.get("ok") or not maps.valid_id(start) or not isinstance(label,str):return None
    label=" ".join(label.casefold().split())
    if not label:return None
    candidates=[]
    for state in memory.get("states",[])[:20]:
        if not maps.valid_id(state.get("id")) or state.get("partial") or not state.get("stable"):continue
        matched=[n for n in state.get("nodes",[]) if n.get("clickable") and n.get("stable")
                 and not n.get("advisory_only") and n.get("kind")!="inferred_row"
                 and " ".join(str(n.get("label","")).casefold().split())==label
                 and (not selected or n.get("selected"))]
        if len(matched)==1:candidates.append(state["id"])
    if start in candidates:return start
    reachable=[s for s in candidates if maps.plan(memory,start,s,execution_only=True).get("ok")]
    return reachable[0] if len(reachable)==1 else None

def url_key(value,displayed=False):
    if not isinstance(value,str) or not value or len(value)>1000 or any(ord(x)<=32 for x in value):return None
    if displayed and "://" not in value:value="https://"+value
    try:
        p=urlsplit(value)
        if p.scheme.lower()!="https" or not p.hostname or p.username or p.password or p.fragment or p.port not in (None,443):return None
        return (p.hostname.lower(),p.path or "/",p.query)
    except ValueError:return None

def root_url(value):
    k=url_key(value)
    return bool(k and k[1:]==("/", "") and "?" not in value)

def exact_address(found,url):
    if not found.get("ok") or found.get("foreground")!="com.android.chrome" or found.get("scan_truncated") or found.get("limit_reached"):return False
    nodes=[n for n in found.get("elements",[]) if n.get("resource_id")=="com.android.chrome:id/url_bar" and "focused" not in n.get("states",[]) and n.get("role")=="android.widget.EditText"]
    return bool(len(nodes)==1 and url_key(url) and url_key(nodes[0].get("name"),True)==url_key(url))

def visible_marker(page,marker,window):
    p=page.get("data",{}).get("page_report",{})
    if not page.get("ok") or p.get("app")!="com.android.chrome" or not window or p.get("window_id")!=window:return False
    if not marker.strip():return False
    return any(str(v).strip().casefold()==marker.strip().casefold() for v in p.get("visible_text",[]))

async def observe_browser(r,url,marker):
    """Read-only check. Never expose a conflicting URL or arbitrary page text."""
    if not marker.strip():return {"displayed_address_verified":False,"content_marker_seen":False}
    first=await r.invoke("android_find_elements",query="com.android.chrome:id/url_bar",limit=6)
    window=first.get("window_id")
    if not exact_address(first,url) or not window:
        return {"displayed_address_verified":False,"content_marker_seen":False}
    page=await r.invoke("android_page_report",window_id=window)
    seen=visible_marker(page,marker,window)
    if not seen:return {"displayed_address_verified":False,"content_marker_seen":False}
    last=await r.invoke("android_find_elements",query="com.android.chrome:id/url_bar",limit=6,window_id=window)
    verified=bool(exact_address(last,url) and last.get("window_id")==window)
    return {"displayed_address_verified":verified,"content_marker_seen":bool(verified and seen)}

async def browser(r,url,marker,preferred,resume=False,scope="exact"):
    r.variant=preferred
    if resume or preferred=="observe_first":
        observed=await observe_browser(r,url,marker)
        if observed["displayed_address_verified"] and observed["content_marker_seen"]:
            r.variant_ok=True
            return r.outcome(True,"BROWSER_OBSERVED",**observed,navigation_dispatched=False,
                             verification_scope="visible_address_and_marker")
        if resume:
            return r.outcome(False,"BROWSER_OBSERVATION_UNVERIFIED",**observed,navigation_dispatched=False)
    local=await r.invoke("android_browse",pages=[{"url":url,"expected_text":marker,"scrolls":0,"allow_partial":False,"verification_scope":scope}],auto_task=False)
    pages=local.get("pages",[])
    page=pages[0] if len(pages)==1 else {}
    exact=page.get("url_verified") is True
    landing=scope=="site" and root_url(url) and page.get("site_verified") is True and page.get("verification_scope")=="site" and page.get("url_evidence")=="same_origin_landing"
    if local.get("ok") and (exact or landing) and page.get("visible_content_verified") is True:
        r.variant_ok=True
        page=pages[0]
        local_learning={}
        if type(page.get("web_map_learned_views")) is int and 0<=page["web_map_learned_views"]<=4:
            local_learning={"web_map":{"learned_views":page["web_map_learned_views"],"preferred_deep":page.get("web_map_preferred_deep") is True}}
        return r.outcome(True,"BROWSER_VERIFIED" if exact else "SITE_LANDING_VERIFIED",url_verified=exact,site_verified=True,content_verified=True,navigation_dispatched=True,
                         redirected_within_site=not exact,verification_scope="local_browser" if exact else "same_origin_landing",**local_learning)
    r.variant_ok=False
    block=local.get("partial_page",{}).get("last_block")
    if block in feedback.BLOCKS:
        observed=await observe_browser(r,url,marker)
        if observed["displayed_address_verified"] and observed["content_marker_seen"]:
            return r.outcome(True,"BROWSER_OBSERVED",**observed,navigation_dispatched=True,
                             verification_scope="visible_address_and_marker")
        return r.outcome(False,"BROWSER_OBSERVATION_UNVERIFIED",**observed,
                         navigation_dispatched=True,partial_page={"last_block":block})
    return r.outcome(False,"BROWSER_STOPPED",navigation_dispatched=True,error_code=local.get("error_code"),
                     state=local.get("state"))

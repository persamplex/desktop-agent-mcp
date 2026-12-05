import os,sys,unittest
sys.path.insert(0,os.path.dirname(os.path.dirname(__file__)))
import adaptive_planner as p
from adaptive_goal import Runner
URL="https://google.com/"
def find(address):
    return {"ok":True,"foreground":"com.android.chrome","window_id":"w","elements":[{"resource_id":"com.android.chrome:id/url_bar","name":address,"role":"android.widget.EditText","states":["editable"]}]}
def page():
    return {"ok":True,"data":{"page_report":{"app":"com.android.chrome","window_id":"w","visible_text":["Google"]}}}
class PlannerTest(unittest.IsolatedAsyncioTestCase):
    def test_strategy_from_failure(self):
        self.assertEqual(p.strategy({"strict_browser":{"bad":1,"last_status":"verification_failed"}},"browser"),"observe_first")
        self.assertEqual(p.strategy({"reflex":{"bad":1}},"chat"),"fresh_ref")
    def test_address_strict(self):
        self.assertTrue(p.exact_address(find("google.com"),URL))
        self.assertFalse(p.exact_address(find("www.google.com"),URL))
        self.assertFalse(p.exact_address(find("google.com/?other=1"),URL))
        self.assertFalse(p.exact_address(find("http://google.com/"),URL))
        x=find("google.com");x["elements"][0]["resource_id"]="untrusted"
        self.assertFalse(p.exact_address(x,URL))
    async def test_observe_first_skips_launch(self):
        calls=[]
        async def call(name,**kw):
            calls.append(name)
            if name=="android_find_elements":return find("google.com")
            if name=="android_page_report":return page()
            raise AssertionError("Unexpected launch")
        r=await p.browser(Runner(call,"device","com.android.chrome"),URL,"Google","observe_first")
        self.assertTrue(r["ok"]);self.assertFalse(r["navigation_dispatched"]);self.assertEqual(len(calls),3)
    async def test_mismatch_never_relaunches(self):
        calls=[]
        async def call(name,**kw):
            calls.append(name)
            if name=="android_browse":return {"ok":False,"partial_page":{"last_block":"address_mismatch"}}
            if name=="android_find_elements":return find("www.google.com")
            raise AssertionError(name)
        r=await p.browser(Runner(call,"device","com.android.chrome"),URL,"Google","strict_browser")
        self.assertTrue(r["needs_agent"]);self.assertEqual(calls.count("android_browse"),1)
    async def test_address_changes_during_observe(self):
        answers=iter([find("google.com"),find("example.com")])
        async def call(name,**kw):
            if name=="android_find_elements":return next(answers)
            if name=="android_page_report":return page()
            raise AssertionError(name)
        r=await p.browser(Runner(call,"device","com.android.chrome"),URL,"Google","observe_first",True)
        self.assertFalse(r["ok"]);self.assertFalse(r["navigation_dispatched"])
    async def test_recovery_read_only(self):
        async def call(name,**kw):
            if name=="android_browse":return {"ok":False,"partial_page":{"last_block":"expected_marker_missing"}}
            if name=="android_find_elements":return find("google.com")
            if name=="android_page_report":return page()
            raise AssertionError(name)
        r=await p.browser(Runner(call,"device","com.android.chrome"),URL,"Google","strict_browser")
        self.assertTrue(r["ok"]);self.assertFalse(r["variant_ok"])
    async def test_browser_local_webmap_telemetry(self):
        async def call(name,**kw):
            self.assertEqual(name,"android_browse")
            return {"ok":True,"pages":[{"url_verified":True,"visible_content_verified":True,"web_map_learned_views":1,"web_map_preferred_deep":True}]}
        r=await p.browser(Runner(call,"device","com.android.chrome"),URL,"","strict_browser")
        self.assertTrue(r["ok"]);self.assertEqual(r["web_map"],{"learned_views":1,"preferred_deep":True})
    def test_site_scope_root_only(self):
        self.assertTrue(p.root_url("https://example.org/"))
        self.assertFalse(p.root_url("https://example.org/search?q=dog"))
        self.assertFalse(p.root_url("https://example.org/?"))
    async def test_site_landing_not_exact(self):
        async def call(name,**kw):
            self.assertEqual(name,"android_browse")
            self.assertEqual(kw["pages"][0]["verification_scope"],"site")
            return {"ok":True,"pages":[{"url_verified":False,"site_verified":True,"verification_scope":"site","url_evidence":"same_origin_landing","visible_content_verified":True}]}
        r=await p.browser(Runner(call,"device","com.android.chrome"),"https://example.org/","","strict_browser",scope="site")
        self.assertTrue(r["ok"]);self.assertFalse(r["url_verified"]);self.assertTrue(r["site_verified"]);self.assertEqual(r["reason"],"SITE_LANDING_VERIFIED")
    async def test_exact_cannot_accept_site_landing(self):
        async def call(name,**kw):
            return {"ok":True,"pages":[{"url_verified":False,"site_verified":True,"verification_scope":"site","url_evidence":"same_origin_landing","visible_content_verified":True}]}
        r=await p.browser(Runner(call,"device","com.android.chrome"),URL,"","strict_browser")
        self.assertFalse(r["ok"]);self.assertTrue(r["needs_agent"])
    def test_map_goal(self):
        x,y,n="a"*32,"b"*32,"c"*32
        m={"ok":True,"states":[{"id":x,"stable":True,"nodes":[{"id":n,"label":"calculator","clickable":True,"stable":True}]},{"id":y,"stable":True,"nodes":[{"id":"d"*32,"label":"converter","clickable":True,"stable":True,"selected":True}]}],"edges":[{"from":x,"to":y,"action":n,"observations":3,"verified":1,"confidence":.8}]}
        self.assertEqual(p.target_state(m,x,"converter",True),y)
        m["states"][1]["partial"]=True
        self.assertIsNone(p.target_state(m,x,"converter",True))
if __name__=="__main__":unittest.main()

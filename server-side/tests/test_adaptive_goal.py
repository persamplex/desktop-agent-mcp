import os,sys,unittest,sqlite3,time
sys.path.insert(0,os.path.dirname(os.path.dirname(__file__)))
from adaptive_goal import Runner,chat_result,chat_header,choose_variant,record,stats,TELEGRAM
import ui_atlas
TARGET="Test Person"
def field():return {"name":"Search Chats","role":"android.widget.EditText","states":["editable","clickable"],"ref_id":"field"}
def typed():return {"name":TARGET,"role":"android.widget.EditText","states":["editable"],"ref_id":"typed"}
def result(ref="chat"):return {"name":TARGET+", last seen recently","role":"android.view.ViewGroup","states":["clickable"],"ref_id":ref}
def header():return {"name":TARGET+"\nlast seen recently","role":"android.widget.FrameLayout"}
def find(nodes):return {"ok":True,"foreground":TELEGRAM,"window_id":"win","elements":nodes,"scan_truncated":False,"limit_reached":False}
def memory():return {"ok":True,"states":[{"nodes":[{"label":"search","clickable":True}]}]}
class AdaptiveTest(unittest.IsolatedAsyncioTestCase):
    async def test_chain_then_exact_ref(self):
        calls=[]
        async def call(name,**kwargs):
            calls.append(name)
            if name=="android_open_app":return {"ok":True}
            if name=="android_find_elements":return find([field()] if kwargs["query"]=="Search" else [typed(),result()])
            if name=="android_reflex_chain":return {"ok":True,"completed_steps":1}
            if name=="android_click_element":return {"ok":True,"inspection":{"data":{"page_report":{"app":TELEGRAM,"actionable":[header()]}}}}
            raise AssertionError(name)
        r=await Runner(call,"device",TELEGRAM).chat(memory(),TARGET,"reflex")
        self.assertTrue(r["ok"]);self.assertEqual(calls.count("android_reflex_chain"),1);self.assertEqual(calls.count("android_click_element"),1)
        self.assertNotIn(TARGET,str(r))
    async def test_recover_verified_effect_without_retry(self):
        calls=[]
        async def call(name,**kw):
            calls.append(name)
            if name=="android_open_app":return {"ok":True}
            if name=="android_find_elements":return find([field()] if kw["query"]=="Search" else [typed(),result()])
            if name=="android_reflex_chain":return {"ok":False,"completed_steps":0,"results":[{"op":"type","action_accepted":True,"verified":False}]}
            if name=="android_click_element":return {"ok":True,"inspection":{"data":{"page_report":{"app":TELEGRAM,"actionable":[header()]}}}}
            raise AssertionError(name)
        r=await Runner(call,"device",TELEGRAM).chat(memory(),TARGET,"reflex")
        self.assertTrue(r["ok"]);self.assertFalse(r["variant_ok"]);self.assertEqual(calls.count("android_reflex_chain"),1)
    async def test_ambiguous_never_click(self):
        async def call(name,**kw):
            if name=="android_open_app":return {"ok":True}
            if name=="android_find_elements":return find([field()] if kw["query"]=="Search" else [typed(),result(),result("other")])
            if name=="android_reflex_chain":return {"ok":True,"completed_steps":1}
            raise AssertionError("Unexpected mutation")
        r=await Runner(call,"device",TELEGRAM).chat(memory(),TARGET,"reflex")
        self.assertEqual(r["reason"],"CHAT_AMBIGUOUS");self.assertTrue(r["needs_agent"])
    async def test_no_memory_no_mutation(self):
        async def call(*a,**kw):raise AssertionError("No calls allowed")
        r=await Runner(call,"device",TELEGRAM).chat({"ok":False},TARGET,"reflex")
        self.assertEqual(r["reason"],"MAP_UNAVAILABLE")
    async def test_no_retry_after_click_rejected(self):
        calls=[]
        async def call(name,**kw):
            calls.append(name)
            if name=="android_open_app":return {"ok":True}
            if name=="android_find_elements":return find([field()] if kw["query"]=="Search" else [typed(),result()])
            if name=="android_reflex_chain":return {"ok":True,"completed_steps":1}
            if name=="android_click_element":return {"ok":False}
            raise AssertionError(name)
        r=await Runner(call,"device",TELEGRAM).chat(memory(),TARGET,"reflex")
        self.assertEqual(r["reason"],"CHAT_CLICK_UNVERIFIED");self.assertEqual(calls.count("android_click_element"),1)
    def test_exact_identity(self):
        self.assertTrue(chat_result(result(),TARGET))
        self.assertFalse(chat_result({"name":TARGET+", 200 subscribers","role":"android.view.ViewGroup","states":["clickable"],"ref_id":"x"},TARGET))
        self.assertFalse(chat_result(result(),"Test"))
        self.assertTrue(chat_header([header()],TARGET))
    def test_rank_and_clear(self):
        c=sqlite3.connect(":memory:");c.execute("ATTACH DATABASE ':memory:' AS learning")
        c.execute("CREATE TABLE live_ui(agent TEXT,id TEXT,expires REAL)")
        c.execute("CREATE TABLE task_sessions(agent TEXT,id TEXT,expires REAL)")
        ui_atlas.init(c)
        self.assertFalse(record(c,"a",TELEGRAM,"reflex",False))
        c.execute("INSERT INTO task_sessions VALUES(?,?,?)",("a","t",time.time()+30))
        self.assertEqual(choose_variant(stats(c,"a",TELEGRAM)),"reflex")
        self.assertTrue(record(c,"a",TELEGRAM,"reflex",False))
        self.assertEqual(choose_variant(stats(c,"a",TELEGRAM)),"fresh_ref")
        ui_atlas.clear(c,"a",TELEGRAM)
        self.assertEqual(stats(c,"a",TELEGRAM),{})
        c.close()
if __name__=="__main__":unittest.main()

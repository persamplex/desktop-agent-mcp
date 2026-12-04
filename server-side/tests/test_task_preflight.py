import os,sys,unittest
sys.path.insert(0,os.path.dirname(os.path.dirname(__file__)))
from task_preflight import summarize

A="a"*32; B="b"*32; N="c"*32
def fixture():
    return {"ok":True,"states":[
      {"id":A,"stable":True,"visits":3,"nodes":[{"id":N,"label":"calculator","clickable":True,"stable":True}]},
      {"id":B,"stable":True,"visits":3,"nodes":[]}],
      "edges":[{"from":A,"to":B,"action":N,"observations":3,"verified":1,"failed":0,"confidence":.8,"candidate":False}]}

class PreflightTest(unittest.TestCase):
    def test_denied(self):
        r=summarize("com.miui.calculator",{"ok":False,"error_code":"MAP_SHARING_DISABLED"})
        self.assertEqual(r["strategy"],"manual_observe")
        self.assertEqual(r["states"],[])
        self.assertEqual(r["actions_dispatched"],0)
    def test_supported_route_candidate(self):
        r=summarize("com.miui.calculator",fixture(),A,B)
        self.assertEqual(r["strategy"],"guarded_map_candidate")
        self.assertTrue(r["agent_must_choose"])
        self.assertEqual(r["actions_dispatched"],0)
    def test_social_app_advisory_only(self):
        r=summarize("org.telegram.messenger",fixture(),A,B)
        self.assertEqual(r["strategy"],"inspect_then_reflex")
        self.assertNotIn("guarded_plan",r)
    def test_conflicting_or_unstable_route(self):
        f=fixture();f["states"][0]["nodes"][0]["stable"]=False
        r=summarize("com.miui.calculator",f,A,B)
        self.assertEqual(r["strategy"],"inspect_then_reflex")
    def test_empty_memory(self):
        self.assertEqual(summarize("com.android.chrome",{"ok":True})["strategy"],"manual_observe")
    def test_no_route_requested(self):
        self.assertEqual(summarize("com.miui.calculator",fixture())["strategy"],"inspect_then_reflex")

if __name__=="__main__":unittest.main()

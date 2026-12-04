import os,sys,unittest
sys.path.insert(0,os.path.dirname(os.path.dirname(__file__)))
from app_map_planner import plan,valid_package_id
def ident(i):return f"{i:032x}"
def state(i,controls,stable=True):
 return {"id":ident(i),"stable":stable,"nodes":[{"id":ident(k),"label":label,"clickable":True,"stable":s} for k,label,s in controls]}
def edge(a,k,b,n=2,v=0,f=0,c=.75):
 return {"from":ident(a),"action":ident(k),"to":ident(b),"observations":n,"verified":v,"failed":f,"confidence":c}
class MapTests(unittest.TestCase):
 def setUp(self):
  self.states=[state(1,[(11,"menu",True),(12,"back",True)]),state(2,[(13,"new tab",True)]),state(3,[]),state(4,[(14,"close",True)])]
  self.edges=[edge(1,11,2),edge(2,13,3),edge(1,12,4),edge(4,14,3)]
 def route(self,execution=False):
  return plan({"states":self.states,"edges":self.edges},ident(1),ident(3),execution)
 def test_package_ids(self):
  for p in ("org.telegram.messenger","com.instagram.android","com.android.chrome","com.miui.calculator","org.example.app_2"):
   self.assertTrue(valid_package_id(p),p)
  for p in ("com/android/chrome","com..example","com.example-unsafe","com","",None,"a."+"b"*256):
   self.assertFalse(valid_package_id(p),p)
 def test_partial_never_replay(self):
  self.states[0]["partial"]=True
  self.assertTrue(self.route()["requires_validation"]);self.assertFalse(self.route(True)["ok"])
 def test_inferred_row_never_replay(self):
  self.edges=self.edges[:2]
  self.states[0]["nodes"][0]["kind"]="inferred_row"
  self.states[0]["nodes"][0]["advisory_only"]=True
  self.assertTrue(self.route()["requires_validation"]);self.assertFalse(self.route(True)["ok"])
 def test_alternatives_and_composition(self):
  result=self.route(True);self.assertTrue(result["ok"]);self.assertEqual(len(result["alternatives"]),2);self.assertEqual(len(result["route"]),2)
 def test_candidate_only_advisory(self):
  self.edges=[edge(1,11,2,n=1),edge(2,13,3)]
  self.assertTrue(self.route()["requires_validation"]);self.assertFalse(self.route(True)["ok"])
 def test_conflicting_outcomes_block(self):
  self.edges=[edge(1,11,2),edge(1,11,4,n=1),edge(2,13,3)]
  self.assertFalse(self.route(True)["ok"])
 def test_unstable_control_blocked(self):
  self.states[0]["nodes"][0]["stable"]=False;self.edges=self.edges[:2]
  self.assertFalse(self.route(True)["ok"])
 def test_failed_route_blocked(self):
  self.edges=[edge(1,11,2,f=1),edge(2,13,3)]
  self.assertFalse(self.route(True)["ok"])
 def test_sensitive_or_unknown_action_never_replay(self):
  self.states[0]["nodes"][0]["label"]="delete";self.edges=self.edges[:2]
  self.assertFalse(self.route(True)["ok"])
 def test_missing_node_blocked(self):
  self.edges=[edge(1,99,2),edge(2,13,3)]
  self.assertFalse(self.route()["ok"])
 def test_unknown_state(self):
  self.assertFalse(plan({"states":self.states,"edges":self.edges},ident(99),ident(3))["ok"])
 def test_maximum_four_steps(self):
  states=[state(i,[(100+i,"back",True)]) for i in range(1,7)]
  edges=[edge(i,100+i,i+1) for i in range(1,6)]
  self.assertFalse(plan({"states":states,"edges":edges},ident(1),ident(6),True)["ok"])
if __name__=="__main__":unittest.main()

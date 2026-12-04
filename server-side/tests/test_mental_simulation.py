import os,sys,sqlite3,time,unittest
sys.path.insert(0,os.path.dirname(os.path.dirname(__file__)))
import ui_atlas as atlas,ui_skills as skills
from mental_simulation import simulate

class SimulationTest(unittest.TestCase):
 def setUp(self):
  self.c=sqlite3.connect(":memory:")
  self.c.execute("ATTACH DATABASE ':memory:' AS learning")
  self.c.execute("CREATE TABLE live_ui(agent TEXT,id TEXT,expires REAL)")
  self.c.execute("CREATE TABLE task_sessions(agent TEXT,id TEXT,expires REAL)")
  atlas.init(self.c)
  self.agent="test";self.pkg="com.android.deskclock"
 def tearDown(self):self.c.close()
 def train(self,a,b,ms=200,ok=True):
  step={"op":"click","label":b,"expect":b,"expect_selected":True,"require_visible":a,"require_selected":True,"wait_ms":1800}
  recipe=skills.safe_recipe(self.pkg,[step])
  return skills.train(self.c,self.agent,self.pkg,recipe,{"ok":ok,"completed_steps":1,"results":[{"action_accepted":True,"verified":True,"transition_verified":True}]},ms)
 def plan(self,a,b,**kw):
  return skills.plan(self.c,self.agent,self.pkg,a,b,True,True,**kw)
 def test_combine_and_rank(self):
  self.train("Alarm","Timer",120);self.train("Timer","Stopwatch",130)
  self.train("Alarm","World clock",550);self.train("World clock","Stopwatch",550)
  self.train("Timer","Alarm",100)
  p=self.plan("Alarm","Stopwatch")
  self.assertTrue(p["ok"]);self.assertEqual(len(p["alternatives"]),2)
  self.assertEqual(p["estimated_ms"],250)
  self.assertEqual(p["step_count"],2);self.assertEqual(p["route"][0]["goal"]["label"],"timer")
  self.assertTrue(p["confidence_is_heuristic"])
 def test_demonstrations_not_automatic(self):
  skills.import_demonstrations(self.c,self.agent,self.pkg,[{"from":"alarm","to":"timer","count":3,"mean_ms":110}])
  self.assertFalse(self.plan("Alarm","Timer")["ok"])
  p=self.plan("Alarm","Timer",include_demonstrations=True)
  self.assertTrue(p["requires_validation"]);self.assertEqual(p["route"][0]["successes"],0)
  self.assertIsNotNone(self.train("Alarm","Timer",120))
  p=self.plan("Alarm","Timer",include_demonstrations=True)
  self.assertFalse(p["requires_validation"])
  self.assertEqual(len(skills.entries(self.c,self.agent,self.pkg)),1)
 def test_import_idempotent_and_clear(self):
  e=[{"from":"alarm","to":"timer","count":2,"mean_ms":100}]
  for _ in range(2):self.assertEqual(skills.import_demonstrations(self.c,self.agent,self.pkg,e),1)
  self.assertEqual(skills.demo_entries(self.c,self.agent,self.pkg)[0]["demonstrations"],2)
  atlas.clear(self.c,self.agent,self.pkg)
  self.assertEqual(skills.demo_entries(self.c,self.agent,self.pkg),[])
 def test_invalid_not_stored(self):
  with self.assertRaises(ValueError):skills.import_demonstrations(self.c,self.agent,self.pkg,[{"from":"secret","to":"timer","count":1,"mean_ms":100}])
  with self.assertRaises(ValueError):skills.import_demonstrations(self.c,self.agent,"com.instagram.android",[])
  self.assertEqual(skills.demo_entries(self.c,self.agent,self.pkg),[])
 def test_failed_training(self):
  self.assertIsNone(self.train("Alarm","Timer",ok=False));self.assertFalse(self.plan("Alarm","Timer")["ok"])
 def test_bounded_and_no_cycles(self):
  rows=[{"source":str(i),"target":str(i+1),"steps":[{"op":"click","label":str(i)}],"skill_id":str(i),"mean_ms":10,"reliability":.9,"parameters":0} for i in range(10)]
  self.assertEqual(simulate(rows,"0","9")["alternatives"],[])
  self.assertEqual(simulate(rows,"0","8")["alternatives"][0]["step_count"],8)
 def test_expired_demo(self):
  skills.import_demonstrations(self.c,self.agent,self.pkg,[{"from":"alarm","to":"timer","count":1,"mean_ms":100}])
  self.c.execute("UPDATE learning.demo_edges SET stamp=?",(time.time()-31*86400,))
  atlas.init(self.c)
  self.assertEqual(skills.demo_entries(self.c,self.agent,self.pkg),[])
if __name__=="__main__":unittest.main()

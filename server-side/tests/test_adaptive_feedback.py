import os,sys,sqlite3,time,unittest
sys.path.insert(0,os.path.dirname(os.path.dirname(__file__)))
import adaptive_feedback as f
class FeedbackTest(unittest.TestCase):
    def test_browser_mismatch(self):
        r={"ok":False,"partial_page":{"last_block":"address_mismatch"}}
        self.assertEqual(f.classify(r),"verification_failed")
        self.assertTrue(f.annotate(r)["needs_agent"])
        self.assertFalse(f.annotate(r)["retry_dispatched_action"])
    def test_uncertain_not_retried(self):
        self.assertEqual(f.classify({"ok":False,"results":[{"action_accepted":True,"verified":False}]}),"uncertain")
    def test_recovered(self):
        self.assertEqual(f.classify({"ok":True,"variant_ok":False}),"recovered")
    def test_rank(self):
        self.assertEqual(f.choose({"reflex":{"bad":1}},("reflex","fresh_ref")),"fresh_ref")
    def test_privacy_and_lease(self):
        c=sqlite3.connect(":memory:");c.execute("ATTACH DATABASE ':memory:' AS learning")
        c.execute("CREATE TABLE task_sessions(agent TEXT,id TEXT,expires REAL)")
        f.init(c)
        r={"ok":False,"partial_page":{"last_block":"address_mismatch"},"private":"secret"}
        self.assertFalse(f.record(c,"d","com.android.chrome","browser","strict_browser",r,500,True))
        c.execute("INSERT INTO task_sessions VALUES(?,?,?)",("d","t",time.time()+30))
        self.assertFalse(f.record(c,"d","com.android.chrome","browser","strict_browser",r,500))
        self.assertTrue(f.record(c,"d","com.android.chrome","browser","strict_browser",r,500,True))
        rows=f.history(c,"d","com.android.chrome","browser")
        self.assertEqual(rows["strict_browser"]["bad"],1)
        self.assertNotIn("secret",str(rows))
        c.close()
if __name__=="__main__":unittest.main()

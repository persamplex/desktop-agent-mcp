import time, unittest
from native_actions import Engine

class Fake(Engine):
    def __init__(self):
        super().__init__(); self.n=0; self.active=True; self.tab='New file'; self.focused=True; self.value=''; self.sent=[]
    def start(self,*args):
        self.names.update(('desktop_set_value','desktop_focus','desktop_select','desktop_press')); self.schemas['desktop_set_value']={'properties':{'value':{}}}
    def foreground_matches(self,*args): return self.active
    def call(self,tool,args,deadline,permitted):
        self.sent.append((tool,dict(args)))
        if tool=='desktop_snapshot':
            self.n+=1; snap=f'@s{self.n}:e1'
            return {'ok':True,'data':{'window':{'id':'w-1','title':'Notepad'},'tree':{'children':[{'role':'textfield','name':'Text editor','ref_id':snap,'states':['focused'] if self.focused else [],'value':self.value},{'role':'tab','name':self.tab,'states':['selected']} ]}}}
        if tool=='desktop_set_value':
            self.value=args['value']; return {'ok':True}
        if tool=='desktop_type':
            assert args['ref_id']==f'@s{self.n}:e1'
            self.value+=args['text']; return {'ok':True}
        if tool=='desktop_focus': self.focused=True; return {'ok':True}
        if tool=='desktop_select': return {'ok':True}
        if tool=='desktop_press': return {'ok':True}
        if tool=='desktop_click': return {'ok':True}
        raise AssertionError(tool)

class FocusTests(unittest.TestCase):
    def setUp(self): self.e=Fake(); self.deadline=time.monotonic()+3; self.permitted=lambda:True
    def observe(self):
        d=self.e.execute('native_snapshot',{'window_id':'w-1'},self.deadline,self.permitted)
        self.assertTrue(d['ok']); return next(iter(self.e.refs))
    def type(self,ref): return self.e.execute('native_type',{'window_id':'w-1','ref_id':ref,'text':'test','inspect_after':True},self.deadline,self.permitted)
    def test_ref_refresh(self):
        ref=self.observe(); r=self.type(ref); self.assertTrue(r['ok'],r)
        self.assertEqual(self.e.value,'test'); self.assertEqual([x[0] for x in self.e.sent].count('desktop_type'),1)
        self.assertTrue(r['inspection']['ok']); self.assertNotIn(ref,self.e.refs)
    def test_multiline_unicode(self):
        ref=self.observe()
        value='model:\n  provider: custom\n  name: فارسی\n\t'+('x'*600)
        result=self.e.execute('native_type',{'window_id':'w-1','ref_id':ref,'text':value},self.deadline,self.permitted)
        self.assertTrue(result['ok'],result)
        self.assertEqual(self.e.value,value)
    def test_invalid_control_and_size(self):
        for value in ('bad\x00text','bad\x1btext','x'*16001):
            ref=self.observe()
            result=self.e.execute('native_type',{'window_id':'w-1','ref_id':ref,'text':value},self.deadline,self.permitted)
            self.assertFalse(result['ok'])
        self.assertNotIn('desktop_type',[x[0] for x in self.e.sent])
    def test_wrong_tab(self):
        ref=self.observe(); self.e.tab='Different file'; r=self.type(ref)
        self.assertFalse(r['ok']); self.assertNotIn('desktop_type',[x[0] for x in self.e.sent])
    def test_lost_focus(self):
        ref=self.observe(); self.e.active=False; self.assertFalse(self.type(ref)['ok']); self.assertEqual(self.e.value,'')
    def test_unfocused_element(self):
        ref=self.observe(); self.e.focused=False; self.assertFalse(self.type(ref)['ok']); self.assertEqual(self.e.value,'')
    def test_focus_then_type(self):
        self.e.focused=False; ref=self.observe()
        result=self.e.execute('native_focus',{'window_id':'w-1','ref_id':ref},self.deadline,self.permitted)
        self.assertTrue(result['ok'],result)
        self.assertTrue(self.type(next(iter(self.e.refs)))['ok'])
    def test_select_all(self):
        ref=self.observe()
        result=self.e.execute('native_select_all',{'window_id':'w-1','ref_id':ref},self.deadline,self.permitted)
        self.assertTrue(result['ok'],result)
        self.assertIn(('desktop_press',{'combo':'ctrl+a','window_id':'w-1'}),self.e.sent)
    def test_select_all_unfocused(self):
        self.e.focused=False; ref=self.observe()
        result=self.e.execute('native_select_all',{'window_id':'w-1','ref_id':ref},self.deadline,self.permitted)
        self.assertFalse(result['ok']); self.assertNotIn('desktop_press',[x[0] for x in self.e.sent])
    def test_select_option(self):
        ref=self.observe()
        result=self.e.execute('native_select',{'window_id':'w-1','ref_id':ref,'value':'Option A'},self.deadline,self.permitted)
        self.assertTrue(result['ok'],result)
        self.assertEqual(next(a for t,a in self.e.sent if t=='desktop_select')['value'],'Option A')
    def test_mode_change_invalidates_refs(self):
        ref=self.observe()
        result=self.e.execute('native_focus',{'window_id':'w-1','ref_id':ref},self.deadline,self.permitted,headed=True)
        self.assertFalse(result['ok'])
        self.assertTrue(self.e.headed)
        self.assertNotIn(ref,self.e.refs)
        ref=self.observe()
        result=self.e.execute('native_focus',{'window_id':'w-1','ref_id':ref},self.deadline,self.permitted,headed=True)
        self.assertTrue(result['ok'],result)
        ref=next(iter(self.e.refs))
        result=self.e.execute('native_focus',{'window_id':'w-1','ref_id':ref},self.deadline,self.permitted,headed=False)
        self.assertFalse(result['ok'])
        self.assertFalse(self.e.headed)
    def test_click_snapshot(self):
        ref=self.observe(); r=self.e.execute('native_click',{'ref_id':ref,'window_id':'w-1'},self.deadline,self.permitted)
        self.assertTrue(r['ok']); self.assertTrue(r['inspection']['ok']); self.assertEqual([x[0] for x in self.e.sent],['desktop_snapshot','desktop_click','desktop_snapshot'])
if __name__=='__main__': unittest.main()

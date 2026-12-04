import base64, tempfile,time,unittest
from pathlib import Path
import file_actions as f

class Files(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory(); self.addCleanup(self.temp.cleanup)
        self.root=Path(self.temp.name); self.p=self.root/'test.txt'
    def call(self,op,**args):
        return f.execute(op,{'path':str(self.p),**args},time.monotonic()+3,lambda:True)
    def test_roundtrip(self):
        r=self.call('file_edit',mode='create',content='hello دنیا'); self.assertTrue(r['ok'],r)
        r=self.call('file_read'); self.assertEqual(r['content'],'hello دنیا')
        e=self.call('file_edit',mode='replace_text',expected_revision=r['revision'],find='hello',content='bye'); self.assertTrue(e['ok'],e)
        self.assertEqual(self.p.read_text(),'bye دنیا')
        self.assertFalse(self.call('file_edit',mode='replace',expected_revision=r['revision'],content='bad')['ok'])
        self.assertEqual(self.p.read_text(),'bye دنیا')
        self.assertFalse(self.call('file_edit',mode='create',content='bad')['ok'])
    def test_chunks(self):
        self.p.write_bytes(b'a'*(f.CHUNK*3)+b'end')
        a=self.call('file_read',encoding='base64'); self.assertFalse(a['complete'])
        b=self.call('file_read',offset=a['next_offset'],expected_revision=a['revision'],encoding='base64'); self.assertEqual(len(base64.b64decode(b['content'])),f.CHUNK)
        e=self.call('file_edit',mode='splice',expected_revision=a['revision'],offset=f.CHUNK,remove_bytes=3,content='XYZ'); self.assertTrue(e['ok'],e)
        self.assertEqual(self.p.read_bytes()[f.CHUNK:f.CHUNK+3],b'XYZ')
    def test_no_permission(self):
        self.p.write_text('safe')
        r=f.execute('file_edit',{'path':str(self.p),'mode':'replace','content':'bad'},time.monotonic()+3,lambda:False)
        self.assertFalse(r['ok']); self.assertEqual(self.p.read_text(),'safe')
    def test_ambiguous_search(self):
        self.p.write_text('repeat repeat'); r=self.call('file_read')
        self.assertFalse(self.call('file_edit',mode='replace_text',expected_revision=r['revision'],find='repeat',content='x')['ok'])
        self.assertEqual(self.p.read_text(),'repeat repeat')
    def test_list_stat(self):
        self.p.write_text('abc'); self.assertEqual(self.call('file_read',mode='stat')['size'],3)
        r=f.execute('file_read',{'path':str(self.root),'mode':'list','limit':1},time.monotonic()+3,lambda:True)
        self.assertEqual(r['entries'][0]['name'],'test.txt')
    def test_binary(self):
        self.p.write_bytes(b'\xff\xfe\x00'); r=self.call('file_read'); self.assertEqual(r['encoding'],'base64')
        self.assertEqual(base64.b64decode(r['content']),b'\xff\xfe\x00')
if __name__=='__main__': unittest.main()

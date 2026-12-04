"""Opt-in file operations. Runs locally as the current user, never escalates privileges.
No shell, network shares, device handles or automatic execution of edited files.
"""
from __future__ import annotations
import base64, hashlib, itertools, os, shutil, stat, tempfile, time
from pathlib import Path

CHUNK = 48 * 1024
TEXT_SEARCH_LIMIT = 16 * 1024 * 1024

def check(deadline, permitted):
    if not permitted(): raise PermissionError('File access disabled locally')
    if time.monotonic() >= deadline: raise TimeoutError('File operation deadline reached')

def local_path(raw):
    if not isinstance(raw, str) or not raw or len(raw)>4096 or '\x00' in raw:
        raise ValueError('Provide an absolute local file path')
    if os.name == 'nt':
        if raw.startswith(('\\\\', '//')) or ':' in raw[2:]:
            raise ValueError('Network shares, device namespaces and alternate data streams are not supported')
        # Reject DOS device aliases even on older Python versions.
        for part in Path(raw).parts[1:]:
            name=part.rstrip(' .').split('.')[0].split(':')[0].upper()
            if name in {'CON','PRN','AUX','NUL','CONIN$','CONOUT$'} or (len(name)==4 and name[:3] in ('COM','LPT') and name[-1] in '123456789¹²³'):
                raise ValueError('Device paths are not supported')
    p=Path(raw).expanduser()
    if not p.is_absolute(): raise ValueError('Provide an absolute local file path')
    p=p.resolve(strict=False)
    if os.name == 'nt' and (str(p).startswith(('\\\\','//')) or ':' in str(p)[2:]):
        raise ValueError('Resolved path is not a normal local file')
    return p

def revision(s):
    # Optimistic concurrency token. Metadata, not a cryptographic content signature.
    return hashlib.sha256(f'{s.st_dev}:{s.st_ino}:{s.st_size}:{s.st_mtime_ns}:{s.st_ctime_ns}'.encode()).hexdigest()

def handle_matches_path(handle_stat, path_stat):
    # Windows path stat and CRT descriptor stat can report different file IDs
    # and creation/change timestamps. Compare common metadata across APIs,
    # and compare each API's full revision against its own baseline.
    if not stat.S_ISREG(handle_stat.st_mode): return False
    if os.name == 'nt':
        return (handle_stat.st_size == path_stat.st_size and
                abs(handle_stat.st_mtime_ns - path_stat.st_mtime_ns) < 1000)
    return revision(handle_stat) == revision(path_stat)

def check_handle(f, path_stat):
    hs=os.fstat(f.fileno())
    if not handle_matches_path(hs,path_stat):
        raise ValueError('File changed before operation')
    return revision(hs)

def regular(p):
    s=p.stat()
    if not stat.S_ISREG(s.st_mode): raise ValueError('Expected a regular file')
    return s

def info(p,s):
    return {'path':str(p),'size':s.st_size,'mtime_ns':s.st_mtime_ns,'revision':revision(s)}

def read(args,deadline,permitted):
    p=local_path(args['path']); check(deadline,permitted)
    mode=args.get('mode','read'); offset=int(args.get('offset',0)); limit=int(args.get('limit',CHUNK))
    if offset<0: raise ValueError('Negative offset')
    if mode=='list':
        if not p.is_dir(): raise ValueError('Expected a directory')
        cap=max(1,min(200,limit)); rows=[]
        with os.scandir(p) as entries:
            for i,e in enumerate(entries):
                check(deadline,permitted)
                if i<offset: continue
                if len(rows)>=cap: return {'ok':True,'path':str(p),'entries':rows,'next_offset':offset+len(rows),'complete':False}
                try:
                    typ='symlink' if e.is_symlink() else 'directory' if e.is_dir(follow_symlinks=False) else 'file' if e.is_file(follow_symlinks=False) else 'other'
                    rows.append({'name':e.name,'type':typ})
                except OSError: rows.append({'name':e.name,'type':'unknown'})
        return {'ok':True,'path':str(p),'entries':rows,'complete':True,'next_offset':None}
    s=regular(p); meta=info(p,s)
    expected=args.get('expected_revision','')
    if expected and expected!=meta['revision']: raise ValueError('File changed; read again before continuing')
    if mode=='stat': return {'ok':True,**meta}
    if mode!='read': raise ValueError('Unsupported read mode')
    if not 1<=limit<=CHUNK: raise ValueError(f'Chunk size must be 1..{CHUNK} bytes')
    if offset>s.st_size: raise ValueError('Offset exceeds file size')
    with p.open('rb') as f:
        handle_rev=check_handle(f,s)
        if revision(regular(p))!=meta['revision']: raise ValueError('File changed before read')
        f.seek(offset); data=f.read(limit)
        check(deadline,permitted)
        if revision(os.fstat(f.fileno()))!=handle_rev or revision(regular(p))!=meta['revision']:
            raise ValueError('File changed during read')
    encoding=args.get('encoding','utf-8')
    if encoding=='utf-8':
        try: content=data.decode('utf-8')
        except UnicodeDecodeError: encoding='base64'; content=base64.b64encode(data).decode('ascii')
    elif encoding=='base64': content=base64.b64encode(data).decode('ascii')
    else: raise ValueError('Encoding must be utf-8 or base64')
    end=offset+len(data)
    return {'ok':True,**meta,'offset':offset,'bytes_read':len(data),'encoding':encoding,'content':content,'complete':end>=s.st_size,'next_offset':end if end<s.st_size else None}

def payload(args):
    content=args.get('content','')
    if not isinstance(content,str): raise ValueError('Expected string content')
    if args.get('encoding','utf-8')=='utf-8': data=content.encode('utf-8')
    elif args.get('encoding')=='base64': data=base64.b64decode(content,validate=True)
    else: raise ValueError('Encoding must be utf-8 or base64')
    if len(data)>CHUNK: raise ValueError(f'Write at most {CHUNK} bytes per call; use splice for larger files')
    return data

def copy_part(source,target,count,deadline,permitted):
    while count:
        check(deadline,permitted)
        block=source.read(min(count,1024*1024))
        if not block: raise ValueError('Source file changed during copy')
        target.write(block); count-=len(block)

def edit(args,deadline,permitted):
    p=local_path(args['path']); mode=args.get('mode','replace'); data=payload(args)
    check(deadline,permitted)
    if mode not in ('create','replace','splice','replace_text'): raise ValueError('Unsupported edit mode')
    old=None; expected=args.get('expected_revision','')
    if mode=='create':
        if p.exists(): raise FileExistsError('File already exists; read its revision before editing')
    else:
        old=regular(p)
        if not expected or revision(old)!=expected: raise ValueError('Revision required or file changed; read again before editing')
    if not p.parent.is_dir(): raise FileNotFoundError('Parent directory does not exist')
    offset=0; remove=0
    if mode=='splice':
        offset=int(args.get('offset',0)); remove=int(args.get('remove_bytes',0))
        if offset<0 or remove<0 or offset+remove>old.st_size: raise ValueError('Invalid byte range')
    if mode=='replace_text':
        if args.get('encoding','utf-8')!='utf-8': raise ValueError('replace_text requires UTF-8')
        find=args.get('find','').encode('utf-8')
        if not find or len(find)>CHUNK: raise ValueError('Nonempty exact search text required')
        if old.st_size>TEXT_SEARCH_LIMIT: raise ValueError('Use byte-offset splice for files above 16 MiB')
        with p.open('rb') as source:
            handle_rev=check_handle(source,old)
            raw=source.read(TEXT_SEARCH_LIMIT+1)
            if revision(os.fstat(source.fileno()))!=handle_rev or revision(regular(p))!=expected or len(raw)!=old.st_size: raise ValueError('File changed before edit')
        check(deadline,permitted)
        offset=raw.find(find)
        if offset<0 or raw.find(find,offset+1)>=0: raise ValueError('Exact search text must occur once; no write performed')
        remove=len(find)
    fd,tmp=tempfile.mkstemp(prefix='.desktop-hub-',suffix='.tmp',dir=p.parent)
    try:
        with os.fdopen(fd,'wb') as out:
            if mode in ('splice','replace_text'):
                with p.open('rb') as source:
                    handle_rev=check_handle(source,old)
                    if revision(regular(p))!=expected: raise ValueError('File changed before edit')
                    copy_part(source,out,offset,deadline,permitted)
                    out.write(data); source.seek(offset+remove)
                    copy_part(source,out,old.st_size-offset-remove,deadline,permitted)
                    if revision(os.fstat(source.fileno()))!=handle_rev or revision(regular(p))!=expected: raise ValueError('File changed during edit')
            else: out.write(data)
            out.flush(); os.fsync(out.fileno())
        if old is not None: shutil.copymode(p,tmp)
        check(deadline,permitted)
        if old is not None:
            if revision(regular(p))!=expected: raise ValueError('File changed before commit; no replacement performed')
            os.replace(tmp,p)
        elif os.name=='nt': os.rename(tmp,p) # Windows rename fails if destination exists.
        else: os.link(tmp,p); os.unlink(tmp) # Atomic create without overwrite.
        tmp=None
        return {'ok':True,'committed':True,**info(p,regular(p)),'mode':mode,'bytes_written':len(data)}
    finally:
        if tmp is not None:
            try: os.unlink(tmp)
            except OSError: pass

def execute(operation,args,deadline,permitted):
    try:
        check(deadline,permitted)
        if operation=='file_read': return read(args,deadline,permitted)
        if operation=='file_edit': return edit(args,deadline,permitted)
        raise ValueError('Unsupported file operation')
    except (OSError,ValueError,TypeError,KeyError,AttributeError) as e:
        return {'ok':False,'error':str(e)[:300]}

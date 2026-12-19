"""macOS. Run with a path to the 1.6.0 JAR. Uses disposable data and a test port."""
from pathlib import Path
from urllib.request import build_opener, ProxyHandler, HTTPCookieProcessor, Request
from urllib.parse import urlencode
import json, os, secrets, socket, subprocess, sys, tempfile, time

with tempfile.TemporaryDirectory() as tmp:
    root=Path(tmp)
    old=root/'web-1.6.0'
    new=root/'web-1.7.0'
    old.mkdir()
    new.mkdir()
    with socket.socket() as sock:
        sock.bind(('127.0.0.1',0))
        port=str(sock.getsockname()[1])
    base='http://127.0.0.1:'+port
    script=new/'start.command'
    script.write_text(Path('启动本地版.command').read_text().replace('18646',port))
    (new/'WattLog.jar').symlink_to(Path('WattLog.jar').resolve())
    env=dict(os.environ,METER_KEY_FILE=str(root/'keys'/'master.key'))
    login=dict(username='mockuser',password=secrets.token_hex(20))
    marker=secrets.token_hex(18)
    def api(path,data=None,csrf=None):
        req=Request(base+'/api/'+path)
        if csrf:
            req.add_header('Content-Type','application/json')
            req.add_header('X-CSRF-TOKEN',csrf)
            req.data=json.dumps(data).encode()
        elif data:req.data=urlencode(data).encode()
        with session.open(req,timeout=5) as r:return json.loads(r.read() or b'{}')
    for stage in range(4):
        session=build_opener(ProxyHandler({}),HTTPCookieProcessor())
        args=['bash',str(script),'--no-browser'] if stage else [
            'java','-jar',str(Path(sys.argv[1]).resolve()),'--server.port='+port,
            '--spring.datasource.url=jdbc:h2:file:./local-data/wattlog','--meter.baseline=true']
        log=root/('run%d.log'%stage)
        with log.open('w') as out:
            proc=subprocess.Popen(args,cwd=new if stage else old,env=env,stdout=out,stderr=out)
            try:
                for _ in range(140):
                    if proc.poll()!=None:raise RuntimeError('startup failed: '+str(stage))
                    if stage and '度记本地版已启动' not in log.read_text():
                        time.sleep(.25)
                        continue
                    try:state=api('session');break
                    except OSError:time.sleep(.25)
                else:raise RuntimeError('startup timeout')
                assert state['setup']==(stage==0)
                auth=dict(**login,_csrf=state['csrf'])
                if stage==0:api('setup',auth)
                api('login',auth)
                csrf=api('session')['csrf']
                view=api('view')
                assert view['count']==3 and view['mail']==(stage==2)
                assert marker not in str(view)
                if stage:assert len(api('view?history=samples')['items'])==3
                if stage==1:
                    assert api('notice',dict(enabled='true',sender='demo@qq.com',recipient='demo@example.org',secret=marker),csrf)['ok']
                elif stage==2:
                    assert api('notice',dict(enabled='false'),csrf)['ok']
            finally:
                if proc.poll()==None:
                    proc.terminate()
                    proc.wait(timeout=20)
        original=old/'local-data'/'wattlog.mv.db'
        if stage==0:
            snapshot=original.read_bytes()
            env.update(METER_ID=view['meter'],METER_HOUSE_ID='10001')
        else:
            assert snapshot==original.read_bytes()
            assert marker.encode() not in (new/'local-data'/'wattlog.mv.db').read_bytes()
            assert (root/'keys'/'master.key').stat().st_mode&0o777==0o600
        assert marker not in log.read_text()
        print('Migration stage',stage,'OK',flush=True)
    print('Old database unchanged. Local login, history, SMTP restoration and removal verified.')

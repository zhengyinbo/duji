from urllib.request import build_opener, ProxyHandler, HTTPCookieProcessor, Request
from urllib.parse import urlencode
import http.cookiejar, secrets, json, subprocess as sp, time, tempfile
url='http://127.0.0.1:18645'
session=build_opener(ProxyHandler({}),HTTPCookieProcessor(http.cookiejar.CookieJar()))
def api(path,form=None):
    req=Request(url+'/api/'+path,data=None if form is None else urlencode(form).encode())
    with session.open(req,timeout=16) as r:
        data=r.read()
        return json.loads(data) if data else {}
with open('smoke.log','w') as f, tempfile.TemporaryDirectory() as temp:
    p=sp.Popen(['java','-jar','WattLog.jar','--server.port=18645','--spring.datasource.url=jdbc:h2:mem:smoke;DB_CLOSE_DELAY=-1','--meter.id=DEMO001','--meter.house-id=10001','--spring.config.import=optional:classpath:unused.properties','--meter.key-file='+temp+'/master.key'],stdout=f,stderr=f)
    try:
        for i in range(40):
            if p.poll()!=None: raise Exception('startup failed')
            try:
                s=api('session');break
            except OSError:time.sleep(.5)
        assert s['setup']
        auth={'username':'tester','password':secrets.token_hex(16),'_csrf':s['csrf']}
        api('setup',auth);api('login',auth)
        form={'_csrf':api('session')['csrf']}
        assert api('view')['count']==0
        for kind in ('polls','samples','alerts'):
            assert api('view?history='+kind)==dict(items=[],more=False)
        print('isolated login and dashboard OK')
        def post(path,data):
            req=Request(url+'/api/'+path,data=json.dumps(data).encode(),headers={'X-CSRF-TOKEN':form['_csrf'],'Content-Type':'application/json'})
            with session.open(req) as r:return json.loads(r.read() or b'{}')
        assert not post('connect',dict(mobile='invalid',code='bad'))['ok']
        assert not api('view')['ready']
        assert 'id="smsLogin"' in session.open(url+'/').read().decode()
        print('SMS form and input validation OK')
        post('prefs',dict(low=15,high=8,stale=3,minutes=20))
        assert api('view')['prefs']['minutes']==20
        assert post('notice',dict(enabled='true',sender='sample@qq.com',recipient='sample@example.org',secret='mock-only'))['ok']
        v=api('view')
        assert v['mail'] and 'mock-only' not in str(v)
        assert post('notice',dict(enabled='false'))['ok']
        assert not api('view')['mail']
        print('prefs, redaction and email toggle checks passed')
    finally:
        if p.poll() is None:p.terminate();p.wait(timeout=15)

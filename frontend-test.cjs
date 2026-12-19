const fs=require('fs'),vm=require('vm'),assert=require('assert');
const code=file=>fs.readFileSync('src/main/resources/static/'+file,'utf8');
class Node{
 constructor(){this.classList={toggle(){}};this.style={};this.children=[];this.elements={minutes:{},low:{},high:{},stale:{},password:{}}}
 append(n){this.children.push(n)}
 replaceChildren(){this.children=[]}
}
const ids={};for(let [,key] of code("index.html").matchAll(/id="([^"]+)"/g)){assert.ok(!ids[key]);ids[key]=new Node()}
for(let [,key] of code("app.js").matchAll(/(?:\$|txt|show|drawAlarms)\('([^']+)'/g))assert.ok(ids[key],key);
const session={user:"test",csrf:"test",setup:false};
const last={ts:Date.parse('2024-01-02T00:30:00+08:00')/1000,total:100.125,remaining:50.25,origin:'历史响应',watts:110.125,volts:220.00,amps:0.50,price:1};
const view={prefs:{minutes:30,low:20,high:15,stale:3},room:'Home',meter:'DEMO001',last,samples:[last,{...last,ts:last.ts-1800,remaining:50.375,total:100.00}],count:2,days:Array.from({length:30},(_,i)=>({date:'2024-01-02',usage:i===29?.125:null,state:'今日累计',from:last.ts-1800,to:last.ts})),alerts:[]};
const context={document:{getElementById:k=>ids[k],querySelectorAll:()=>[],createElement:()=>new Node()},fetch:async path=>({ok:true,text:async()=>JSON.stringify(path==='/api/session'?session:view)}),setInterval(){},setTimeout(){},clearTimeout(){},window:{scrollTo(){}},console,URLSearchParams};
vm.createContext(context);
vm.runInContext(code("app.js"),context);
setImmediate(async ()=>{
assert.equal(ids.prefs.elements.minutes.value,30);assert.ok(ids.testMail.disabled);assert.equal(ids.balance.textContent,'50.25');assert.equal(ids.today.textContent,'0.125');assert.equal(ids.health.textContent,'待接入');assert.equal(ids.readings.children.length,2);assert.equal(ids.chart.children.length,7);
assert.equal(ids.total.textContent,'100.125');assert.equal(ids.watts.textContent,'110.125');assert.equal(ids.bill.textContent,'≈ 0.13');assert.equal(ids.keybox.hidden,false);ids.thirty.onclick();assert.equal(ids.chart.children.length,30);ids.more.onclick();assert.equal(ids.days.children.length,30);ids.config.onclick();assert.equal(ids.settings.hidden,false);assert.equal(ids.prefs.elements.low.value,20);assert.ok(!ids.toast.textContent);console.log('Dashboard checks passed',ids.todaydesc.textContent, ids.last.textContent);
 const stored=[],prefs=new Map();
 context.localStorage={getItem:k=>prefs.get(k),setItem:(k,v)=>prefs.set(k,v),removeItem:k=>prefs.delete(k)};
 context.window.PasswordCredential=class{constructor(fields){Object.assign(this,fields)}};
 context.navigator={credentials:{store:async credential=>stored.push(credential)}};
 context.FormData=class extends Map{constructor(){super([['username','demo'],['password','mock-only']])}};
 ids.login.reset=()=>{};
 const login=async checked=>{
   ids.remember.checked=checked;
   await ids.login.onsubmit({target:ids.login,preventDefault(){}});
 };
 const normalFetch=context.fetch;
 context.fetch=async ()=>({ok:false,status:401});
 await login(true);assert.equal(stored.length,0);assert.equal(prefs.size,0);
 context.fetch=normalFetch;
 await login(true);assert.equal(stored.length,1);assert.equal(stored[0].id,'demo');
 assert.equal(stored[0].password,'mock-only');assert.deepEqual([...prefs.values()],['yes']);
 await login(false);assert.equal(stored.length,1);assert.equal(prefs.size,0);
 delete context.window.PasswordCredential;
 await login(true);assert.equal(ids.gate.hidden,true);assert.match(ids.toast.textContent,/密码管理器/);
 view.ready=true;view.retry=1;view.retryLimit=2;view.next=Math.floor(Date.now()/1000)+30;view.retryReason='响应为空';
 await context.refresh();
 assert.equal(ids.sync.disabled,true);assert.equal(ids.health.textContent,'等待重试');assert.match(ids.connection.textContent,/1\/2/);
 Object.assign(view,{ready:false,retry:0,next:null,error:'请重新连接',failureKind:'电表 Token 失效或无权访问'});
 await context.refresh();
 assert.equal(ids.keybox.hidden,false);assert.equal(ids.health.textContent,view.failureKind);
 console.log('Login, password manager fallback and retry states OK');
 const requests=[];
 const sms=()=>ids.smsLogin.onsubmit({preventDefault(){}});
 let accepted=false;
 context.fetch=async (path,init)=>{
  if(path!=='/api/connect')return normalFetch(path);
  assert.equal(init.method,'POST');assert.equal(init.headers['X-CSRF-TOKEN'],'test');
  requests.push(JSON.parse(init.body));
  if(accepted)Object.assign(view,{ready:true,error:'',failureKind:''});
  return {ok:true,text:async()=>JSON.stringify({ok:accepted,msg:accepted?'已连接':'未通过验证'})};
 };
 ids.mobile.value='13900000000';ids.rememberMobile.checked=true;
 ids.smsCode.value='123';await sms();assert.equal(requests.length,0);
 ids.smsCode.value='012345';await sms();
 assert.equal(ids.result.textContent,'未通过验证');assert.equal(ids.smsCode.value,'');
 assert.deepEqual([...prefs.values()],['yes']);
 accepted=true;ids.smsCode.value='012345';
 const pending=sms();assert.equal(ids.smsSubmit.disabled,true);assert.equal(ids.smsCode.value,'');
 ids.smsCode.value='012345';await sms();await pending;
 assert.equal(requests.length,2);assert.deepEqual(requests[1],{mobile:'13900000000',code:'012345'});
 assert.equal(ids.smsSubmit.disabled,false);assert.equal(ids.keybox.hidden,true);
 assert.deepEqual([...prefs.values()],['yes','13900000000']);
 view.ready=false;await context.refresh();assert.equal(ids.mobile.value,'13900000000');
 ids.forgetMobile.onclick();assert.equal(ids.mobile.value,'');assert.deepEqual([...prefs.values()],['yes']);
 ids.authorization.value='manual-marker';await ids.connect.onclick();
 assert.deepEqual(requests[2],{access:'manual-marker'});assert.equal(ids.authorization.value,'');
 console.log('SMS login, storage consent, expiry, double submit and manual fallback OK');
 const historyCalls=[];
 context.fetch=async path=>{
   historyCalls.push(path);
   const older=path.includes('&before=');
   const items=path.includes('polls')?[{id:older?1:2,ts:last.ts,attempt:older?1:2,outcome:older?'新读数':'未更新'}]:[];
   return {ok:true,text:async()=>JSON.stringify({items,more:!older&&items.length>0})};
 };
 ids.more.onclick();await ids.pollsTab.onclick();
 assert.equal(ids.readings.children[0].children[2].textContent,'重试 1');
 assert.equal(ids.newer.disabled,true);assert.equal(ids.older.disabled,false);
 await ids.older.onclick();assert.equal(historyCalls.at(-1),'/api/view?history=polls&before=2');
 assert.equal(ids.readings.children[0].children[1].textContent,'新读数');
 assert.equal(ids.older.disabled,true);await ids.newer.onclick();
 assert.equal(historyCalls.at(-1),'/api/view?history=polls');
 await ids.allAlertHistory.onclick();assert.equal(ids.logtitle.textContent,'预警历史');
 await ids.samplesTab.onclick();assert.equal(ids.export.hidden,false);
 assert.equal(ids.readings.children.length,2);
 console.log('History tabs and cursor navigation OK');
});

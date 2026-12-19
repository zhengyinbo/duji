'use strict';
const $=id=>document.getElementById(id), txt=(id,s)=>$(id).textContent=s, show=(id,flag)=>$(id).hidden=!flag;
const n=x=>x==null?'—':Number(x).toFixed(2);
const precise=x=>x==null?'—':Number(x).toFixed(4).replace(/(\.\d{2}\d*?)0+$/,'$1');
const dt=new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',second:'2-digit',hourCycle:'h23'});
const stamp=x=>x?dt.format(new Date(x*1000)):'—';
let token,first,model,range=7,page='home',toastTimer,logged=false,retryTimer;
const rememberKey='wattlog.remember';
const mobileKey='wattlog.ylz.mobile', mobilePattern=/^1[3-9][0-9]{9}$/;
function restoreMobile(){
 let saved='';
 try{saved=localStorage.getItem(mobileKey)}catch{}
 const valid=mobilePattern.test(saved);
 $('mobile').value=valid?saved:'';
 $('rememberMobile').checked=valid;
 show('forgetMobile',valid);
}
function saveMobile(mobile){
 try{
  if(mobile)localStorage.setItem(mobileKey,mobile);
  else localStorage.removeItem(mobileKey);
  show('forgetMobile',!!mobile);
 }catch{
  $('rememberMobile').checked=false;
  toast('浏览器不允许更改本机保存的手机号');
 }
}
$('rememberMobile').onchange=()=>{if(!$('rememberMobile').checked)saveMobile('')};
$('forgetMobile').onclick=()=>{
 saveMobile('');$('rememberMobile').checked=false;$('mobile').value='';$('smsCode').value='';
};
window.addEventListener?.('pagehide',()=>{$('smsCode').value=''});
function rememberLogin(data,checked){
 try{
  if(checked)localStorage.setItem(rememberKey,'yes');
  else localStorage.removeItem(rememberKey);
 }catch{} // Private browsing may block site storage.
 if(!checked)return;
 const fallback=()=>toast('请在浏览器的密码管理器中确认保存度记密码。');
 try{
  if(!window.PasswordCredential||!navigator.credentials?.store)return fallback();
  const credential=new window.PasswordCredential({id:data.get('username'),password:data.get('password')});
  navigator.credentials.store(credential).catch(fallback);
 }catch{fallback()}
}
function toast(s){txt('toast',s);show('toast',true);clearTimeout(toastTimer);toastTimer=setTimeout(()=>show('toast',false),4800)}
async function api(path,data){
 const init=data?{method:'POST',headers:{'X-CSRF-TOKEN':token},body:data}:{};
 if(data && !(data instanceof URLSearchParams)){init.headers['Content-Type']='application/json';init.body=JSON.stringify(data)}
 const r=await fetch('/api/'+path,init);
 if(r.status===401 && path!=='login'){location.reload();throw Error('登录已过期')}
 if(r.status===409)throw Error('当前密码输入有误');
 if(!r.ok)throw Error(r.status===401?'账号或密码有误':r.status===403?'会话过期或禁止重复创建，请刷新页面':'提交失败，请检查输入');
 const s=await r.text();return s?JSON.parse(s):{};
}
async function start(){
 const session=await api('session'); token=session.csrf;first=session.setup;logged=!!session.user;
 show('gate',!logged);show('panel',logged);
 if(!logged){
 try{$('remember').checked=localStorage.getItem(rememberKey)==='yes'}catch{}
 txt('welcome',first?'创建度记账号':'登录度记');
 txt('tip',first?'首次使用，请设置独立账号和密码。':'查看你的用电情况与预警。');
 txt('submit',first?'创建并登录':'登录');
 $('login').elements.password.autocomplete=first?'new-password':'current-password';
 $('login').elements.password.placeholder=first?'至少 10 位，请勿使用微信密码':'输入密码';
 return;
 }
 restoreMobile();txt('account',session.user);await refresh(true);
}
$('login').onsubmit=async e=>{
 e.preventDefault();$('submit').disabled=true;txt('loginerror','');
 const data=new URLSearchParams(new FormData(e.target));
 try{
 if(first){
 if(!/^[\p{L}0-9_.@-]{2,36}$/u.test(data.get('username')))throw Error('账号限 2–36 位，可使用汉字、字母、数字或 _ . @ -');
 let p=data.get('password');
 if(!p.trim()||p.length<10||new TextEncoder().encode(p).length>72)throw Error('密码至少 10 位，最多 72 字节');
 await api('setup',data);first=false;
 }
 await api('login',data);
 rememberLogin(data,$('remember').checked);
 e.target.reset();await start();
 }catch(ex){txt('loginerror',ex.message)}finally{$('submit').disabled=false}
};
$('logout').onclick=async()=>{try{await api('logout',{});location.reload()}catch(e){toast(e.message)}};
function go(p){
 resetArchive('samples');show('archiveTabs',p==='history');
 $('smsCode').value='';
 page=p;$('secret').value='';$('authorization').value='';show('config',p!=='settings'&&$('health').textContent!=='已连接');document.querySelectorAll('nav button').forEach(b=>b.classList.toggle('selected',b.dataset.page===p));
 show('home',p==='home');show('log',p!=='settings');show('settings',p==='settings');
 show('daily',p==='history');show('more',p==='home');show('export',p==='history');
 txt('logtitle',p==='history'?'原始读数':'最近抄表');txt('title',{home:'用电概览',history:'抄表记录',settings:'监控设置'}[p]);
 if(model){drawRows();if(p==='settings')fill()}window.scrollTo(0,0);
}
document.querySelectorAll('nav button').forEach(b=>b.onclick=()=>go(b.dataset.page));
$('more').onclick=()=>go('history');$('tune').onclick=$('config').onclick=()=>go('settings');
function el(parent,tag,s,css){
 let node=document.createElement(tag);if(s!==undefined)node.textContent=s;if(css)node.className=css;parent.append(node);return node;
}
const archive={
 samples:{title:'原始读数',columns:['抄表时间（北京时间）','剩余电量（度）','累计电量（度）','功率（W）','来源'],
  cells:s=>[stamp(s.ts),n(s.remaining),precise(s.total),precise(s.watts),s.origin]},
 polls:{title:'采集日志',columns:['查询时间（北京时间）','结果','尝试','平台抄表时间','剩余（度）','累计（度）','功率（W）','电压（V）','电流（A）','电价','说明'],
  cells:s=>[stamp(s.ts),s.outcome,s.attempt===1?'首次':'重试 '+(s.attempt-1),stamp(s.readAt),precise(s.remaining),precise(s.total),precise(s.watts),precise(s.volts),precise(s.amps),precise(s.price),s.detail||'—']},
 alerts:{title:'预警历史',columns:['发生时间（北京时间）','类型','状态','投递','详情'],
  cells:s=>[stamp(s.ts),s.kind,s.active?'提醒中':'已结束',s.delivery,s.msg]}
};
let section='samples',cursors=[null],chunk=null,revision=0,busy=false;
function resetArchive(kind){
 revision++;section=kind;cursors=[null];chunk=null;busy=false;
}
async function loadArchive(kind,stack=[null]){
 const current=++revision, before=stack.at(-1);
 busy=true;$('older').disabled=$('newer').disabled=true;
 try{
  const next=kind==='samples'&&!before?null:await api('view?history='+kind+(before?'&before='+before:''));
  if(current!==revision)return;
  if(next&&!Array.isArray(next.items))throw Error('未能读取历史数据');
  section=kind;cursors=stack;chunk=next;
 }catch(e){if(current===revision)toast(e.message)}
 finally{if(current===revision){busy=false;drawRows()}}
}
for(const kind of Object.keys(archive))$(kind+'Tab').onclick=()=>loadArchive(kind);
$('allAlertHistory').onclick=()=>{go('history');return loadArchive('alerts')};
$('newer').onclick=()=>loadArchive(section,cursors.slice(0,-1));
$('older').onclick=()=>{
 const end=(chunk?.items||model.samples).at(-1);
 if(end)return loadArchive(section,[...cursors,section==='samples'?end.ts:end.id]);
};
function drawRows(){
 const history=page==='history',format=archive[section];
 const list=chunk?.items||model.samples.slice(0,history?100:5);
 for(const kind of Object.keys(archive))$(kind+'Tab').classList.toggle('selected',section===kind);
 txt('logtitle',history?format.title:'最近抄表');show('export',history&&section==='samples');
 $('columns').replaceChildren();$('readings').replaceChildren();
 for(const label of format.columns)el($('columns'),'th',label);
 for(const s of list){
  const tr=el($('readings'),'tr');
  format.cells(s).forEach((v,i)=>el(tr,'td',v,section!=='samples'&&i===format.columns.length-1?'detail':''));
 }
 const more=chunk?chunk.more:model.count>list.length;
 show('pager',history&&(more||cursors.length>1));
 $('newer').disabled=busy||cursors.length===1;$('older').disabled=busy||!more;
 const total=section==='samples'?'，共 '+model.count+' 条':'';
 txt('count',history?'第 '+cursors.length+' 页 · 本页 '+list.length+' 条'+total:'显示最近 '+list.length+' 条'+total);
 $('days').replaceChildren();
 if(page==='history') for(const d of [...model.days].reverse()){
 let tr=el($('days'),'tr');[d.date,precise(d.usage),d.to?stamp(d.from).slice(5,16)+' 至 '+stamp(d.to).slice(5,16):'—',d.state].forEach(v=>el(tr,'td',v))
 }
}
function drawChart(){
 const a=model.days.slice(-range),peak=Math.max(.01,...a.map(d=>d.usage||0)),chart=$('chart');
 chart.replaceChildren();
 $('seven').classList.toggle('selected',range===7);$('thirty').classList.toggle('selected',range===30);
 a.forEach((d,i)=>{
 let col=el(chart,'div',undefined,'col');
 col.title=d.date+' · '+(d.usage==null?'—':precise(d.usage)+' 度')+' · '+d.state;
 if(d.usage!=null){
 if(range===7)el(col,'span',precise(d.usage),'val');
 let s=el(col,'div',undefined,'stick'+(d.state==='完整'?'':' partial'));s.style.height=Math.max(1,80*d.usage/peak)+'%';
 }
 if(range===7||i%6===0||i===29)el(col,'span',d.date.slice(5).replace('-','/'),'date');
 });
 if(!a.some(d=>d.usage!=null))el(el(chart,'div',undefined,'placeholder'),'span','等待同一天的第二条抄表记录');
 const complete=a.filter(d=>d.state==='完整');
 txt('chartdesc',complete.length?'完整记录 '+complete.length+' 天，日均 '+n(complete.reduce((sum,d)=>sum+d.usage,0)/complete.length)+' 度。浅色表示部分时段。':'按累计电量差值统计，空白日期表示数据不足。');
}
$('seven').onclick=()=>{range=7;drawChart()};$('thirty').onclick=()=>{range=30;drawChart()};
function drawAlarms(id,items){
 const root=$(id);root.replaceChildren();
 if(!items.length){let block=el(root,'div',undefined,'empty');el(block,'b','✓');el(block,'span','暂无预警记录');el(block,'p','低电量 ≤ '+model.prefs.low+' 度 · 日用电 ≥ '+model.prefs.high+' 度')}
 for(let a of items){let block=el(root,'div',undefined,'event');el(block,a.active?'strong':'b',a.kind+' · '+(a.active?'提醒中':'已结束'));el(block,'p',a.msg);el(block,'small',stamp(a.ts)+' · '+a.delivery)}
}
function fill(){for(let k of ['low','high','stale','minutes'])$('prefs').elements[k].value=model.prefs[k];
 const c=model.notice||{};
 $('enabled').checked=!!c.enabled;
 for(let k of ['sender','recipient'])$(k).value=c[k]||'';
 $('secret').value='';$('secret').placeholder=model.mail?'留空沿用当前授权':'SMTP 授权码或应用专用密码';
 mailState();$('testMail').disabled=!model.mail;
}
function mailState(){
 const active=$('enabled').checked;
 show('mailFields',active);
 for(let k of ['sender','recipient','secret'])$(k).disabled=!active;
 for(let k of ['sender','recipient'])$(k).required=active;
 $('testMail').disabled=true
}
$('enabled').onchange=mailState;
$('mailer').oninput=()=>{$('testMail').disabled=true;txt('mailResult','保存后可测试已配置的邮箱')};
$('mailer').onsubmit=async e=>{
 e.preventDefault();
 const data={enabled:String($('enabled').checked)};
 for(let k of ['sender','recipient','secret'])data[k]=$(k).value.trim();
 $('secret').value='';
 try{const r=await api('notice',data);txt('mailResult',r.msg);
 if(r.ok){await refresh();$('testMail').disabled=!model.mail;if(!model.mail)fill()}}
 catch(ex){txt('mailResult',ex.message)}
};
$('testMail').onclick=async()=>{
 $('testMail').disabled=true;txt('mailResult','正在发送…');
 try{txt('mailResult',(await api('test-mail',{})).msg)}
 catch(ex){txt('mailResult',ex.message)}
 finally{$('testMail').disabled=!model.mail}
};
async function refresh(init=false){
 let m=await api('view');
 if(model?.ready&&!m.ready){restoreMobile();txt('result','')}
 model=m;
 const s=m.last,d=m.days.at(-1);
 txt('info',m.room+'　/　'+m.meter);
 $('sync').disabled=!m.ready||!!m.retry;
 clearTimeout(retryTimer);
 if(m.retry)retryTimer=setTimeout(()=>refresh().catch(()=>toast('更新重试状态失败，稍后再试')),Math.max(5000,m.next*1000-Date.now()+5500));
 let state=m.retry?'等待重试':m.error?(m.failureKind||'同步失败'):!m.ready?'待接入':!m.attempted?'等待同步':m.stale?'数据过期':s?.origin!=='平台查询'?'等待读数更新':'已连接';
 txt('health',state);$('status').classList.toggle('good',state==='已连接');txt('config',!m.ready?'去连接 ›':'查看配置 ›');
 let detail=m.error||(!m.ready?'未连接翼来租，当前仅展示已有记录。':!m.attempted?'正在等待首次查询':m.stale?'请核实平台抄表时间':'最近查询于 '+stamp(m.attempted));
 if(m.retry)detail=m.retryReason+'。预计 '+stamp(m.next)+' 重试（'+m.retry+'/'+m.retryLimit+'）';
 show('keybox',!m.ready);show('disconnect',!!m.ready);
 if(m.ready){$('authorization').value='';$('smsCode').value='';$('mobile').value='';$('manualAccess').open=false}
 txt('snapshot',stamp(s?.ts));
 for(let key of ['watts','volts','amps','price'])txt(key,precise(s?.[key]));
 txt('bill',s?.price!=null&&d.usage!=null?'≈ '+n(s.price*d.usage):'—');
 txt('desc',detail);txt('connection',state+' · '+detail);show('config',page!=='settings'&&state!=='已连接');
 txt('balance',n(s?.remaining));txt('origin',s?.origin||'暂无记录');txt('total',precise(s?.total));txt('last',s?'抄表于 '+stamp(s.ts):'暂无抄表记录');
 txt('reserve',!s?'提醒线 '+m.prefs.low+' 度':s.remaining<=m.prefs.low?'已达到 '+m.prefs.low+' 度提醒线':'距 '+m.prefs.low+' 度提醒线还有 '+n(s.remaining-m.prefs.low)+' 度');
 txt('today',precise(d.usage));txt('todaydesc',d.usage==null?(d.from?'待读数 · 今日仅一条记录':'今日暂无读数'):d.state+' · '+stamp(d.from).slice(11,16)+' 起');
 txt('pollText','自动记录 · 每 '+m.prefs.minutes+' 分钟');
 txt('due',m.next?'下次查询 '+stamp(m.next):'等待电表授权');
 txt('schedule','每 '+m.prefs.minutes+' 分钟查询一次 · '+(m.next?'预计下次 '+stamp(m.next):'连接电表后开始'));
 txt('channel',m.mail?'已启用':m.notice?.enabled?'待补充授权码':'仅站内提醒');
 drawRows();drawChart();drawAlarms('alerts',m.alerts.slice(0,3));drawAlarms('allalerts',m.alerts);
 if(page==='history'&&section!=='samples'&&cursors.length===1&&!busy)await loadArchive(section);
 if(init)fill();
}
$('prefs').onsubmit=async e=>{
 e.preventDefault();
 try{let p=Object.fromEntries([...new FormData(e.target)].map(([k,v])=>[k,Number(v)]));await api('prefs',p);await refresh();toast('间隔和阈值已保存')}catch(ex){toast(ex.message)}
};
$('sync').onclick=async()=>{
 $('sync').disabled=true;txt('sync','同步中…');
 try{let res=await api('sync',{});toast(res.msg);await refresh()}catch(ex){toast(ex.message)}finally{txt('sync','立即同步');$('sync').disabled=!model?.ready||!!model?.retry}
};
$('inspectNet').onclick=async()=>{
 $('inspectNet').disabled=true;txt('net','正在检查翼来租站点…');
 try{txt('net',(await api('diagnose',{})).msg)}catch(e){txt('net',e.message)}
 finally{$('inspectNet').disabled=false}
};
async function connectMeter(data){
 if($('connect').disabled)return;
 $('connect').disabled=$('smsSubmit').disabled=true;
 $('mobile').disabled=$('smsCode').disabled=true;
 $('authorization').value='';$('smsCode').value='';
 txt('result',data.mobile?'正在登录翼来租并核对电表…':'正在查询电表…');
 try{
  const r=await api('connect',data);
  txt('result',r.retrying?'':r.msg);toast(r.msg);
  if(data.mobile&&(r.ok||r.retrying)&&$('rememberMobile').checked)saveMobile(data.mobile);
  await refresh();
 }catch(e){txt('result',e.message)}
 finally{
  $('connect').disabled=$('smsSubmit').disabled=false;
  $('mobile').disabled=$('smsCode').disabled=false;
 }
}
$('smsLogin').onsubmit=async e=>{
 e.preventDefault();
 const mobile=$('mobile').value.trim(),code=$('smsCode').value.trim();
 if(!mobilePattern.test(mobile)||!/^[0-9]{6}$/.test(code))
  return txt('result','请输入 11 位手机号和 6 位短信验证码');
 await connectMeter({mobile,code});
};
$('connect').onclick=async()=>{
 const key=$('authorization').value.trim();
 $('authorization').value='';
 if(/^token\s*[:：]/i.test(key)){txt('result','只填授权值，不要带 token: 前缀');return}
 if(!key){txt('result','请输入本人有权使用的有效授权。');return}
 await connectMeter({access:key});
};
$('disconnect').onclick=async()=>{
 try{await api('disconnect',{});await refresh();txt('result','已清除授权，后台查询已停止。')}
 catch(e){toast(e.message)}
};
$('change').onsubmit=async e=>{
 e.preventDefault();
 const {current,next,repeat}=Object.fromEntries(new FormData(e.target));
 if(next!==repeat)return txt('pwmsg','两次新密码不一致');
 if(next===current||next.length<12||!next.trim()||new TextEncoder().encode(next).length>72)return txt('pwmsg','请使用不同的新密码，至少 12 位且不超过 72 字节');
 try{await api('password',{current,next});e.target.reset();location.reload()}
 catch(err){txt('pwmsg',err.message)}
};
start().catch(e=>toast(e.message));
setInterval(()=>{if(logged&&!document.hidden)refresh().catch(()=>toast('暂时无法连接服务器，显示上次记录'))},60000);

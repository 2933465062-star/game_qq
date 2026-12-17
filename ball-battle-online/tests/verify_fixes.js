// 针对用户反馈的三点做实测：1) 孢子实体质量/可见 2) 吃回守恒 3) 分裂后停球靠拢合体
const fs=require('fs'),vm=require('vm'),path=require('path');
const html=fs.readFileSync(path.join(__dirname,'..','web','index.html'),'utf8');
const code=html.match(/<script>([\s\S]*?)<\/script>/)[1];
const noop=()=>{};
const cx=new Proxy({setTransform:noop,fillRect:noop,beginPath:noop,arc:noop,fill:noop,stroke:noop,strokeRect:noop,fillText:noop,moveTo:noop,lineTo:noop,closePath:noop},{get:(t,k)=>k in t?t[k]:noop,set:()=>true});
const cv={clientWidth:1280,clientHeight:720,getContext:()=>cx,addEventListener:noop,setPointerCapture:noop,getBoundingClientRect:()=>({left:0,top:0})};
const btn={onclick:null,onpointerdown:null};
const sb={console,Math,Date,performance:{now:()=>0},devicePixelRatio:1,document:{getElementById:id=>id==='cv'?cv:btn},addEventListener:noop,requestAnimationFrame:noop};
sb.window=sb;vm.createContext(sb);vm.runInContext(code,sb);
const r=e=>vm.runInContext(e,sb);
let fail=0;
const ok=(cond,msg)=>{console.log((cond?'PASS':'FAIL')+' | '+msg);if(!cond)fail++;};

// ---- 1. 吐球：孢子实体带质量、质量守恒 ----
r('reset(); me.dx=1; me.dy=0;');
const before=r('totalMass(me)');
r('eject(me);');
const after=r('totalMass(me)');
const spMass=r('ejects.length?ejects[ejects.length-1].mass:0');
const spR=r('ejects.length?rOf(ejects[ejects.length-1].mass):0');
ok(spMass>0,'孢子实体带质量 mass='+spMass);
ok(Number.isFinite(spR)&&spR>0,'孢子渲染半径有效 r='+spR.toFixed(1)+'（修复前为 NaN）');
ok(Math.abs((after+spMass)-before)<0.01,'吐球质量守恒 '+before+' → 球'+after.toFixed(0)+'+孢子'+spMass);

// ---- 2. 吃回孢子：自己的孢子冷却后可吃回 ----
r('reset(); me.dx=1; me.dy=0;');
r('me.cells[0].mass=120;');
r('eject(me);');
// 把孢子挪到球心附近，模拟吃回
r('ejects[0].x=me.cells[0].x+4; ejects[0].y=me.cells[0].y; ejects[0].createdAt=-1000;');
const mBeforeEat=r('totalMass(me)');
r('update(0.016);');
const mAfterEat=r('totalMass(me)');
ok(mAfterEat>mBeforeEat,'孢子可被吃回 '+mBeforeEat.toFixed(0)+' → '+mAfterEat.toFixed(0));

// ---- 3. 分裂后停球：两球向质心靠拢并最终合体 ----
// 隔离机器人和刺球，避免随机被吃导致合体测试不稳定
r('reset(); players=players.filter(p=>!p.isBot); viruses=[]; me.dx=1; me.dy=0; me.cells[0].mass=80;');
r('split(me);');
r('me.dx=0; me.dy=0;'); // 停球
const n0=r('me.cells.length');
const d0=r('(()=>{const a=me.cells[0],b=me.cells[1];return b?Math.hypot(a.x-b.x,a.y-b.y):0;})()');
let minD=d0;
for(let i=0;i<700;i++){r('update(0.016);');
  const cur=r('(()=>{if(me.cells.length<2)return 0;const a=me.cells[0],b=me.cells[1];return Math.hypot(a.x-b.x,a.y-b.y);})()');
  if(cur>0)minD=Math.min(minD,cur);
}
const n1=r('me.cells.length');
ok(n0>=2,'分裂产生 '+n0+' 个球');
ok(minD<d0,'停球后两球靠拢 距离 '+d0.toFixed(0)+' → 最近 '+minD.toFixed(0));
ok(n1<n0,'冷却结束后完成合体 '+n0+' → '+n1+' 个球');

console.log(fail?('\nFAILED '+fail+' 项'):'\nALL PASS');
process.exit(fail?1:0);

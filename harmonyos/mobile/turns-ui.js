function resumeTask(message) {
  if (busy || s.messages.at(-1)!==message || !projectPage('继续前检查',()=>sheet.close())) return;
  note('已确认的操作可能已经生效。请核对文件或任务进度，继续时不会自动重放工具。');
  const tools=message.trace.events.filter(e=>e.kind==='tool');
  if (tools.length) {
    const rows=grouped();
    for (const t of tools) {
      const row=node('div',null,'eventReceipt',rows);
      node('span',Object.hasOwn(operations,t.name)?operations[t.name]:t.name,'pathLabel',row);
      node('small',traceStates[t.state]||'待核对','',row);
    }
  }
  if (s.mode!=='pc') {
    const links=grouped();
    panelLink('任务进度','steps',taskPage,links,s.plan?.length?s.plan.length+' 步':'查看清单');
    panelLink('工作区文件','paper',openChild(files,()=>resumeTask(message)),links,s.files.length+' 个文件');
  }
  btn('返回输入栏',()=>{
    if (!s.draft && !attached && s.messages.at(-2)?.role==='user') {
      $('draft').value='请先核对上次任务的进度和已完成的操作，再继续尚未完成的部分。';
      saveDraft();resize();
    }
    sheet.close();$('draft').focus();
  },'primary');
  note('只会准备草稿，由你决定是否发送。');
}
// Use real turn positions. No fractional scrollbar math, recycling or forced follow while reading.
const wheel=$('roundPicker');
let turnNodes=[], activeTurn=0, wheelHold=0, wheelHide=0, wheelFrame=0, dragTurn=null;
let lastReaderMove=-Infinity, startRound=-1, startTop=0, readerDistance=0;
function resetPicker() {
  turnNodes=[];
  clearTimeout(wheelHide);clearTimeout(wheelHold);cancelAnimationFrame(wheelFrame);
  wheelFrame=0;wheel.hidden=true;dragTurn=null;wheel.classList.remove('rolling');
  startRound=-1;lastReaderMove=-Infinity;readerDistance=0;
}
function currentRound() {
  const line=main.getBoundingClientRect().top+Math.min(86,main.clientHeight*.28);
  let lo=0,hi=turnNodes.length;
  while (lo+1<hi) {
    const mid=(lo+hi)>>1;
    if (turnNodes[mid].getBoundingClientRect().top<=line) lo=mid;
    else hi=mid;
  }
  return lo;
}
function drawWheel(at) {
  activeTurn=Math.max(0,Math.min(at,turnNodes.length-1));
  wheel.hidden=false;
  for (let i=0;i<3;i++) {
    const n=activeTurn+i;
    wheel.children[i].textContent=n>=1 && n<=turnNodes.length ? n : '';
  }
  wheel.setAttribute('aria-valuemin','1');
  wheel.setAttribute('aria-valuemax',String(turnNodes.length));
  wheel.setAttribute('aria-valuenow',String(activeTurn+1));
  wheel.setAttribute('aria-valuetext','第 '+(activeTurn+1)+' 轮，共 '+turnNodes.length+' 轮');
}
function fadeWheel() {
  clearTimeout(wheelHide);
  wheelHide=setTimeout(()=>{if(!dragTurn && document.activeElement!==wheel){wheel.hidden=true;startRound=-1;}},1900);
}
function measureReader() {
  if (dragTurn || sheet.open || main.clientHeight<145) return;
  const now=performance.now();
  if (!turnNodes.length) turnNodes=[...$('feed').querySelectorAll('.turn.user')];
  if (turnNodes.length<3) return;
  if (now-lastReaderMove>940 || startRound===-1) {
    startRound=currentRound();startTop=main.scrollTop;readerDistance=0;
  }
  lastReaderMove=now;
}
for (const event of ['touchstart','touchmove','wheel','pointerdown','keydown'])
  main.addEventListener(event,measureReader,{passive:true});
main.addEventListener('scroll',()=>{
  if (wheelFrame || dragTurn || startRound<0 || performance.now()-lastReaderMove>1600) return;
  wheelFrame=requestAnimationFrame(()=>{
    wheelFrame=0;
    if(dragTurn || !turnNodes.length) return;
    const at=currentRound();
    readerDistance=Math.max(readerDistance,Math.abs(main.scrollTop-startTop));
    if (wheel.hidden && (readerDistance<main.clientHeight*.65 ||
        (Math.abs(at-startRound)<1 && readerDistance<main.clientHeight*1.9))) return;
    drawWheel(at);fadeWheel();
  });
},{passive:true});
function jumpTurn(at) {
  if (!turnNodes.length) return;
  drawWheel(at);
  const target=turnNodes[activeTurn];
  main.scrollTop+=target.getBoundingClientRect().top-main.getBoundingClientRect().top-12;
  lastReaderMove=-Infinity;
  fadeWheel();
}
wheel.onpointerdown=e=>{
  if (dragTurn || e.button!==0) return;
  e.preventDefault();
  clearTimeout(wheelHide);
  wheel.setPointerCapture(e.pointerId);
  dragTurn={id:e.pointerId,y:e.clientY,index:activeTurn,zone:e.clientY-wheel.getBoundingClientRect().top};
  wheelHold=setTimeout(()=>{if(dragTurn){dragTurn.held=true;wheel.classList.add('rolling');}},140);
};
wheel.onpointermove=e=>{
  if (dragTurn?.id!==e.pointerId) return;
  const distance=e.clientY-dragTurn.y;
  if (Math.abs(distance)<7 && !dragTurn.moved) return;
  dragTurn.moved=true;
  wheel.classList.add('rolling');
  const next=Math.min(turnNodes.length-1,Math.max(0,dragTurn.index+Math.trunc(distance/26)));
  if (next!==activeTurn) {
    drawWheel(next);
    if (!matchMedia('(prefers-reduced-motion: reduce)').matches)
      wheel.children[1].animate?.([{transform:'translateY('+(distance<0?5:-5)+'px)',opacity:.45},{transform:'none',opacity:1}],{duration:100});
  }
};
function finishWheel(e) {
  if (dragTurn?.id!==e.pointerId) return;
  clearTimeout(wheelHold);
  const drag=dragTurn;dragTurn=null;wheel.classList.remove('rolling');
  if (e.type!=='pointerup') {drawWheel(drag.index);fadeWheel();return;}
  const distance=drag.zone-wheel.clientHeight/2;
  jumpTurn(drag.moved||drag.held ? activeTurn : activeTurn+(Math.abs(distance)>15?Math.sign(distance):0));
}
wheel.onpointerup=wheel.onpointercancel=wheel.onlostpointercapture=finishWheel;
wheel.onblur=fadeWheel;
wheel.onkeydown=e=>{
  const move={ArrowUp:activeTurn-1,ArrowDown:activeTurn+1,Home:0,End:turnNodes.length-1};
  if (Object.hasOwn(move,e.key)) {e.preventDefault();jumpTurn(move[e.key]);}
};

(function(){
  "use strict";
  if(window.__castySetAudioDelay){window.__castySetAudioDelay(window.__castyRequestedDelay);return;}
  var Ctx=window.AudioContext||window.webkitAudioContext;
  var ctx=null, delayMs=Math.max(0,Math.min(3000,Number(window.__castyRequestedDelay)||1340));
  var routed=new WeakMap(), active=new Set(), unavailable=new WeakSet(), lastError="";
  function eligible(el){
    // Do not route protected or clearly cross-origin media: Web Audio would output silence.
    if(el.mediaKeys)return false;
    var src=el.currentSrc||el.src;
    if(!src)return !!el.srcObject;
    try{
      var u=new URL(src,document.baseURI);
      return u.origin===location.origin||u.protocol==="data:"||((u.protocol==="http:"||u.protocol==="https:")&&el.crossOrigin!==null);
    }catch(e){return false;}
  }
  function route(el){
    if(routed.has(el)||unavailable.has(el)||el.paused||el.ended||!ctx||ctx.state!=="running"||delayMs===0)return;
    if(!eligible(el))return;
    var node;
    try{
      node=ctx.createDelay(3.1);node.delayTime.value=delayMs/1000;
      node.connect(ctx.destination);
      var source=ctx.createMediaElementSource(el);
      try{source.connect(node);}catch(e){source.connect(ctx.destination);node.disconnect();throw e;}
      routed.set(el,{source:source,node:node});active.add(el);
    }catch(e){if(node)try{node.disconnect();}catch(ignored){}unavailable.add(el);lastError="Some media cannot be routed";}
  }
  function scan(){
    if(!ctx||ctx.state!=="running")return;
    document.querySelectorAll("video,audio").forEach(route);
    active.forEach(function(el){if(!el.isConnected){var g=routed.get(el);if(g){try{g.source.disconnect();g.node.disconnect();}catch(e){}routed.delete(el);}active.delete(el);unavailable.add(el);}});
  }
  function activate(){
    if(!Ctx){lastError="Web Audio unavailable";return;}
    try{
      if(!ctx)ctx=new Ctx();
      if(ctx.state==="running")scan();
      else ctx.resume().then(scan).catch(function(){lastError="Tap Play to activate audio";});
    }catch(e){lastError="Web Audio unavailable";}
  }
  window.__castySetAudioDelay=function(ms){
    delayMs=Math.max(0,Math.min(3000,Number(ms)||0));
    active.forEach(function(el){var g=routed.get(el);if(g&&ctx)g.node.delayTime.setTargetAtTime(delayMs/1000,ctx.currentTime,0.02);});
    scan();
  };
  window.__castyAudioStatus=function(){
    var playing=0,delayed=0;
    document.querySelectorAll("video,audio").forEach(function(el){if(!el.paused&&!el.ended){playing++;if(routed.has(el)&&ctx&&ctx.state==="running")delayed++;}});
    if(delayed)return "Audio routed through +"+delayMs+" ms delay · "+delayed+" playing media";
    if(playing)return "Media detected, delay not active · "+(lastError||"tap Play; cross-origin or protected media may be unsupported");
    return "Audio +"+delayMs+" ms ready · play compatible media";
  };
  ["pointerdown","touchend","click","keydown"].forEach(function(event){document.addEventListener(event,activate,true);});
  document.addEventListener("play",function(e){if(e.target instanceof HTMLMediaElement){activate();route(e.target);}},true);
  setInterval(scan,1000);
  if(document.querySelector("video,audio"))activate();
})();
/* SONG host adapter for EmilyCoverDemo 0.3.2, 2026-11-01. GPL-3.0-only.
 * The original rendering, DSP, gesture, camera, lyrics and stage-motion modules
 * are local sources. This adapter reads the existing ExoPlayer; it cannot play,
 * select, seek or create an HTMLAudioElement. See licenses/SONG-ADAPTATION-NOTICE.md.
 */
(function () {
  'use strict';
  var ready=false,disposed=false,nativeRequested=false,visible=false,motion=true,raf=0,last=0,lastState=0,lastPcm=0,targetFps=0,lastUserTouchMs=0;
  var current=null,settingsValue=null,lyricValue=null,coverValue=null,sourceUrl='',lastSeek=-1;
  var intent=false,resumePending=false,resumePendingOwner=null,hostSeed=true,fps=0,fpsFrames=0,fpsStart=0;
  var lastLyricOptions='';
  var lyricOptionsTimer=0,pendingLyricOptions=null;
  var presentedKey='';
  var nativePresentationEpoch=0;
  var preparingPresentation=false,preparationDrawn=false,preparationDeadline=0;
  var entryLoading=null,entryTicket=0;
  var alphaCall=0,loadingAlpha=null,loadingAlphaTarget=0;
  var originalAlphaTween=typeof tweenParticleAlpha==='function'?tweenParticleAlpha:null;
  if(originalAlphaTween)tweenParticleAlpha=function(){
    alphaCall++;return originalAlphaTween.apply(this,arguments);
  };
  var neutralTexture=null,neutralScope=null,neutralPresentedKey='';
  var neutralKeys=['uCoverTex','uPrevCoverTex','uHasCover','uHasDepth','uColorMixT','uTintStrength','uCoverFlow'];
  var neutralSlots=new Array(neutralKeys.length),neutralValues=new Array(neutralKeys.length);
  var visualEpoch=0,trackVisual=null,coverRequest=null,loadedCover=null,coverLatestRevision=-1,legacyCoverRevision=0;
  var framePhase='bootstrap',diagnosticErrors=[];
  var stateSubscribed=false;
  var pcmPausedDrained=false;
  var pcmWire=typeof TextDecoder==='function'&&window.SongPcm&&typeof window.SongPcm.postMessage==='function'?window.SongPcm:null;
  var pcmWirePending=null,pcmWireReply=null,pcmWireSerial=0,pcmWireDisabled=false;
  var pcmWireReceived=0,pcmWireBytes=0,pcmWireRejected=0,pcmWireFallbacks=0;
  function pcmIdentity(){return current?[current.key,current.generation,current.seekRevision].join(':'):'';}
  function resetPcmWire(){pcmWirePending=null;pcmWireReply=null;}
  function fallbackPcmWire(){
    if(pcmWireDisabled)return;
    pcmWireDisabled=true;pcmWireFallbacks++;resetPcmWire();
    // The native barrier finishes an old binary drain before text can consume.
    if(window.Android&&typeof Android.useTextPcm==='function')Android.useTextPcm();
  }
  if(pcmWire)pcmWire.onmessage=function(event){
    var request=pcmWirePending;
    if(!request||disposed||!visible||document.hidden)return;
    try{
      if(typeof event.data==='string'){
        if(event.data==='fallback:'+request.id)fallbackPcmWire();
        else if(event.data==='busy:'+request.id)pcmWirePending=null;
        return;
      }
      var batch=EmilyAudio.parseExternalBinary(event.data);
      if(batch.requestId!==request.id){pcmWireRejected++;return;}
      pcmWirePending=null;
      if(request.identity!==pcmIdentity()){pcmWireRejected++;return;}
      pcmWireReceived++;pcmWireBytes+=event.data.byteLength;
      if(batch.empty){if(current&&!current.playing)pcmPausedDrained=true;}
      else pcmWireReply=batch;
    }catch(ignored){fallbackPcmWire();}
  };
  function pollPcm(now){
    if(pcmWireReply){var reply=pcmWireReply;pcmWireReply=null;EmilyAudio.feedExternalPcm(reply,false);}
    if(now-lastPcm<24||pcmPausedDrained&&!(current&&current.playing))return;
    if(pcmWire&&!pcmWireDisabled){
      if(pcmWirePending){if(now-pcmWirePending.at>1000)fallbackPcmWire();return;}
      lastPcm=now;
      var request={id:String(++pcmWireSerial),at:now,identity:pcmIdentity()};pcmWirePending=request;
      try{pcmWire.postMessage(request.id);}catch(ignored){fallbackPcmWire();}
    }else if(window.Android&&Android.drainPcm){
      lastPcm=now;
      var batch=Android.drainPcm();
      if(batch)EmilyAudio.feedExternalPcm(batch,false);
      else if(current&&!current.playing)pcmPausedDrained=true;
    }
  }
  // The unchanged 0.3.2 lyric palette calls a legacy skull-preset hook, but
  // neither its Emily demo host nor this Emily-only scene has skull particles.
  // Supply the absent optional host hook here; never alter lyric colors,
  // highlight shaders or the original lyric module to hide the exception.
  if(typeof window.syncSkullParticleColors!=='function')window.syncSkullParticleColors=function(){};
  var parkedDrawingBuffer=null,parkedResizePending=false,parkedRestoreFailed=false,parkedErrorReported=false;
  function parkDrawingBuffer(ticket){
    if(!ready||disposed||nativeRequested||visible||raf||preparingPresentation||parkedDrawingBuffer||parkedRestoreFailed||
      typeof ticket!=='string'||ticket.length!==36||!window.Android||
      typeof Android.ownsParkedDrawingBuffer!=='function')return;
    var gl=renderer.getContext(),canvas=renderer.domElement;
    if(!gl||!canvas||gl.isContextLost()||renderer.getRenderTarget()!==null||canvas.width<=1||canvas.height<=1||
      canvas.width!==gl.drawingBufferWidth||canvas.height!==gl.drawingBufferHeight||
      !Android.ownsParkedDrawingBuffer(ticket))return;
    parkedDrawingBuffer={ticket:ticket,gl:gl,canvas:canvas,width:canvas.width,height:canvas.height};
    // Leave Three's logical size, pixel ratio, viewport and offscreen textures alone.
    canvas.width=1;canvas.height=1;
    if(gl.drawingBufferWidth!==1||gl.drawingBufferHeight!==1||gl.isContextLost())restoreParkedDrawingBuffer(ticket);
  }
  function resizeHostCanvas(){
    EmilyScene.resize();
    if(window.EmilySongLayout)EmilySongLayout.resize();
  }
  function restoreParkedDrawingBuffer(ticket){
    var parked=parkedDrawingBuffer;
    if(!parked||(ticket!==undefined&&parked.ticket!==ticket))return !parkedRestoreFailed;
    parkedDrawingBuffer=null;
    var resizePending=parkedResizePending;
    parkedResizePending=false;
    // Context loss follows the existing visual-failure route, never a small-buffer first draw.
    var gl=parked.gl,canvas=parked.canvas;
    if(renderer.getContext()!==gl||renderer.domElement!==canvas||gl.isContextLost()){
      parkedRestoreFailed=true;return false;
    }
    canvas.height=parked.height;canvas.width=parked.width;
    if(resizePending||gl.drawingBufferWidth!==parked.width||gl.drawingBufferHeight!==parked.height)resizeHostCanvas();
    parkedRestoreFailed=gl.isContextLost()||gl.drawingBufferWidth<=1||gl.drawingBufferHeight<=1||
      gl.drawingBufferWidth!==canvas.width||gl.drawingBufferHeight!==canvas.height;
    return !parkedRestoreFailed;
  }
  function requireDrawingBufferForPresentation(){
    if(restoreParkedDrawingBuffer())return true;
    if(!parkedErrorReported){
      parkedErrorReported=true;
      renderFailure(new Error('ParkedDrawingBufferRestoreFailed'),'parked-buffer-restore');
    }
    return false;
  }


  function glContextLost(){
    try{
      var gl=typeof renderer!=='undefined'&&renderer&&typeof renderer.getContext==='function'?renderer.getContext():null;
      return !!(gl&&typeof gl.isContextLost==='function'&&gl.isContextLost());
    }catch(ignored){return false;}
  }
  function errorRecord(error,phase){
    var name=String(error&&error.name||'Error');
    var stack=String(error&&error.stack||'');
    var match=/(?:\/emily\/)([a-zA-Z0-9-]+\.js):(\d+):(\d+)/.exec(stack);
    return {name:name,phase:phase||framePhase,module:match?match[1]:'unknown',
      line:match?Number(match[2]):0,column:match?Number(match[3]):0,
      generation:current?current.generation:0,active:visible&&!document.hidden,
      disposed:disposed,contextLost:glContextLost(),
      expectedCancel:name==='AbortError'&&(disposed||!visible||document.hidden)};
  }
  // Keep only source coordinates/lifecycle facts. No lyrics, media URLs, tokens,
  // arbitrary exception messages or complete stack strings cross the bridge.
  window.reportEmilyError=function(error,phase){
    var record=errorRecord(error,phase);
    diagnosticErrors.push(record);if(diagnosticErrors.length>12)diagnosticErrors.shift();
    if(window.Android&&Android.onError)Android.onError(JSON.stringify(record));
  };
  function renderFailure(error,phase){
    reportEmilyError(error,phase);
    suspendScene();
  }
  function cleanupStep(action,phase){
    try{action();}catch(error){
      // Preserve the original fatal report. A broken cleanup module must not
      // stop the remaining releases or recursively trigger another recovery.
      var record=errorRecord(error,phase);record.secondary=true;
      diagnosticErrors.push(record);if(diagnosticErrors.length>12)diagnosticErrors.shift();
    }
  }
  function subscribeState(enabled){stateSubscribed=enabled===true;lastState=0;}
  function notify(value){if(stateSubscribed&&window.Android&&Android.onState)Android.onState(JSON.stringify(value));}
  function lyricHostActive(active){
    if(window.EmilyLyrics&&typeof EmilyLyrics.setHostActive==='function')EmilyLyrics.setHostActive(!!active);
  }
  function clockHostActive(active){
    if(!window.EmilySongClock)return;
    if(active)EmilySongClock.resume(window.Android&&typeof Android.monotonicMs==='function'?function(){return Android.monotonicMs();}:null);
    else EmilySongClock.suspend();
  }
  function external(value){var result={
    generation:value.generation,mediaKey:value.key||'',title:value.title||'',
    positionMs:value.positionMs||0,durationMs:value.durationMs||0,
    playing:!!value.playing,ended:!!value.ended||value.state===4,error:value.error||'',
    playbackSpeed:value.playbackSpeed||1,seekRevision:value.seekRevision,transportSequence:value.transportSequence
  };
    if(Object.prototype.hasOwnProperty.call(value,'sampledAtMs')){
      result.sampledAtMs=value.sampledAtMs;result.sampleUncertaintyMs=value.sampleUncertaintyMs;
    }
    return result;
  }
  function applyStageMotionSettings(s){
    var camera=Number(s.cameraStrength),jump=Number(s.stageJumpStrength);
    fx.cinemaShake=clampRange(s.cameraStrength==null||!isFinite(camera)?0.2:camera,0,1.8);
    var level=clampRange(s.stageJumpStrength==null||!isFinite(jump)?0.2:jump,0,2);
    fx.songStageJumpStrength=level;
    fx.stageJumpStrength=level;
  }
  function settings(value){
    settingsValue=value||{};
    if(!ready||!restoreParkedDrawingBuffer())return;
    var s=settingsValue;
    if(window.EmilySongLayout&&s.layout)EmilySongLayout.configure(s.layout);
    fx.intensity=clampRange(s.intensity==null?.85:s.intensity,0,1.6);
    applyStageMotionSettings(s);
    fx.depth=clampRange(s.depth==null?.28:s.depth,0,1);
    fx.point=clampRange(s.pointScale==null?1:s.pointScale,.55,1.75);
    fx.color=clampRange(s.colorBoost==null?1.1:s.colorBoost,.6,1.8);
    fx.speed=clampRange(s.flowSpeed==null?1:s.flowSpeed,.3,2);
    // lyricScale and lyricGlow are sampled live every frame in updateStageLyrics3D(dt);
    // update them directly without triggering an expensive 3D lyric mesh rebuild.
    fx.lyricScale=clampRange(s.lyricScale==null?1:s.lyricScale,.65,1.4);
    if(s.lyricGlow!=null)fx.lyricGlow=!!s.lyricGlow;
    if(typeof emilySyncUniforms==='function')emilySyncUniforms();
    motion=s.motionEnabled!==false;
    EmilyScene.setMotionEnabled(motion);
    var options={};
    ['particleLyrics','lyricDisplayMode','lyricMotionStyle','lyricTranslationMode'].forEach(function(k){if(s[k]!=null)options[k]=s[k];});
    if(options.lyricDisplayMode==='single')options.lyricDisplayMode='dual';
    var optionKey=JSON.stringify(options);
    if(optionKey!==lastLyricOptions){
      lastLyricOptions=optionKey;
      pendingLyricOptions=options;
      if(lyricOptionsTimer){clearTimeout(lyricOptionsTimer);lyricOptionsTimer=0;}
      // Coalesce structural lyric mode/motion taps onto the next short slice so the
      // UI glass lens animation stays at full frame rate without stacked rebuilds.
      if(!ready||!visible||options.particleLyrics===false){
        var immediate=pendingLyricOptions;pendingLyricOptions=null;
        EmilyLyrics.setOptions(immediate);
      }else{
        lyricOptionsTimer=setTimeout(function(){
          lyricOptionsTimer=0;
          if(disposed||!ready||!pendingLyricOptions)return;
          var next=pendingLyricOptions;pendingLyricOptions=null;
          EmilyLyrics.setOptions(next);
        },56);
      }
    }
    if(!motion){
      EmilyStageMotion.reset();
      if(entryLoading){
        cancelLoadingAlpha(true);
        if(loadingTween){cancelAnimationFrame(loadingTween.raf);loadingTween=null;}
        uniforms.uLoading.value=0;entryLoading.peak=true;entryLoading.phase='cover-wait';
        finishEntryCover(entryLoading);
      }
    }
  }
  function lyrics(value){
    lyricValue=value;
    if(!ready||!restoreParkedDrawingBuffer())return;
    if(value&&value.lines&&value.lines.some(function(l){return !!l.text;}))EmilyLyrics.setLyrics(value,'json');
    else EmilyLyrics.clear();
  }
  function invalidateCover(){emilyCoverToken++;coverRequest=null;}
  function clearCover(){
    if(window.EmilyScene&&EmilyScene.clearCoverFlow)EmilyScene.clearCoverFlow();
    uniforms.uHasCover.value=0;uniforms.uHasDepth.value=0;
    uniforms.uColorMixT.value=1;emilyColorMixAge=1;
  }
  function restoreParticleSampling(release){
    if(neutralScope){
      for(var i=0;i<neutralSlots.length;i++){
        if(neutralSlots[i])neutralSlots[i].value=neutralValues[i];
        neutralSlots[i]=neutralValues[i]=null;
      }
      neutralScope.uniformsNeedUpdate=true;neutralScope=null;
    }
    if(release&&neutralTexture){neutralTexture.dispose();neutralTexture=null;}
  }
  function prepareParticleSampling(){
    restoreParticleSampling(false);
    neutralPresentedKey='';
    if(uniforms.uHasCover.value>.5)return false;
    if(typeof material==='undefined'||!material||!material.uniforms)return false;
    if(!neutralTexture){
      neutralTexture=new THREE.DataTexture(new Uint8Array([176,180,184,255]),1,1,THREE.RGBAFormat);
      neutralTexture.minFilter=neutralTexture.magFilter=THREE.LinearFilter;neutralTexture.needsUpdate=true;
    }
    // r128 caches the uniforms container on its program. Preserve that container
    // AND its uniform objects; override values only for the synchronous draw.
    neutralScope=material;
    for(var i=0;i<neutralKeys.length;i++){
      var slot=material.uniforms[neutralKeys[i]];
      neutralSlots[i]=slot||null;neutralValues[i]=slot?slot.value:null;
      if(slot)slot.value=i<2?neutralTexture:i===2||i===4?1:0;
    }
    material.uniformsNeedUpdate=true;
    return true;
  }
  function entryStillCurrent(entry){
    return entryLoading===entry&&entry.ticket===entryTicket&&entry.epoch===visualEpoch&&
      !disposed&&visible&&!document.hidden&&current&&current.key===entry.key;
  }
  function cancelLoadingAlpha(snap){
    var owner=loadingAlpha;loadingAlpha=null;
    // The original tween replaces its {raf} handle each frame. The call epoch
    // identifies its full chain; a later real playback tween owns another epoch.
    if(!owner||owner.call!==alphaCall||!alphaTween){loadingAlphaTarget=0;return;}
    cancelAnimationFrame(alphaTween.raf);alphaTween=null;
    loadingAlphaTarget=snap?0:owner.target;
    if(snap)uniforms.uAlpha.value=owner.target;
  }
  function continueLoadingAlpha(){
    if(!loadingAlphaTarget||!visible||document.hidden||!current||!current.key||current.error)return;
    if(loadingAlpha&&loadingAlpha.call!==alphaCall){loadingAlpha=null;loadingAlphaTarget=0;return;}
    if(loadingAlpha&&(loadingAlpha.key!==current.key||loadingAlpha.epoch!==visualEpoch))cancelLoadingAlpha(false);
    if(loadingAlpha&&loadingAlpha.call===alphaCall&&alphaTween)return;
    if(uniforms.uAlpha.value>=loadingAlphaTarget-.001){loadingAlphaTarget=0;loadingAlpha=null;return;}
    var target=loadingAlphaTarget;
    tweenParticleAlpha(uniforms.uAlpha.value,target,220);
    loadingAlpha={call:alphaCall,key:current.key,epoch:visualEpoch,target:target};
  }
  function cancelEntryLoading(preserveLoading){
    cancelLoadingAlpha(false);
    var owned=!!entryLoading;entryTicket++;entryLoading=null;
    if(owned&&typeof loadingTween!=='undefined'&&loadingTween){cancelAnimationFrame(loadingTween.raf);loadingTween=null;}
    if(owned&&!preserveLoading&&uniforms&&uniforms.uLoading)uniforms.uLoading.value=0;
    restoreParticleSampling(false);
  }
  function finishEntryCover(entry){
    if(!entryStillCurrent(entry)||!entry.peak||!entry.prepared)return;
    var commit=entry.prepared;entry.prepared=null;
    if(commit()===false)return;
    if(!motion||uniforms.uLoading.value<=.001){
      if(!motion)cancelLoadingAlpha(true);
      if(loadingTween){cancelAnimationFrame(loadingTween.raf);loadingTween=null;}
      uniforms.uLoading.value=0;entryLoading=null;return;
    }
    entry.phase='assemble';
    // Exactly the original track's loading return, without a play/track ripple.
    tweenLoading(0,420,function(){if(entryStillCurrent(entry))entryLoading=null;});
  }
  function ensureEntryLoading(){
    if(!ready||!visible||document.hidden||!current||!current.key||current.error)return;
    if(trackVisual&&EmilyTransitions.state().trackActive)return;
    if(loadedCover&&loadedCover.key===current.key&&(uniforms.uHasCover.value>.5||loadedCover.missing))return;
    if(entryLoading&&entryStillCurrent(entryLoading))return;
    cancelEntryLoading(true);
    var entry={key:current.key,epoch:visualEpoch,ticket:++entryTicket,
      phase:motion?'expand':'cover-wait',peak:!motion,prepared:null};
    entryLoading=entry;
    if(!motion){uniforms.uLoading.value=0;return;}
    if(uniforms.uAlpha.value<.8){loadingAlphaTarget=.96;continueLoadingAlpha();}
    // Reuse the original track's .78 peak, 90ms gather and its shader trajectory.
    tweenLoading(.78,90,function(){
      if(!entryStillCurrent(entry))return;
      entry.peak=true;entry.phase='cover-wait';finishEntryCover(entry);
    });
  }
  function requestStillCurrent(request){
    return !disposed&&visible&&!document.hidden&&coverRequest===request&&current&&current.key===request.key&&visualEpoch===request.epoch;
  }
  function missingCommit(request){
    var committed=false;
    return function(){
      if(committed||!requestStillCurrent(request))return false;
      committed=true;clearCover();return true;
    };
  }
  function acceptPrepared(request,commit,token){
    if(!requestStillCurrent(request))return;
    var once=false;
    function commitWinning(){
      if(once||!requestStillCurrent(request))return false;
      if(commit()===false)return false;
      once=true;request.committed=true;
      restoreParticleSampling(false);
      loadedCover={key:request.key,revision:request.revision,missing:request.missing,epoch:request.epoch,token:token};
      return true;
    }
    if(request.transaction){
      if(!trackVisual||trackVisual.identity!==request.transaction)return;
      EmilyTransitions.onCoverPrepared({identity:request.transaction,commit:commitWinning});
    }else if(request.entry){
      if(!entryStillCurrent(request.entry))return;
      request.entry.prepared=commitWinning;finishEntryCover(request.entry);
    }else commitWinning();
  }
  function applyCover(){
    if(!ready||!visible||document.hidden||!current||!current.key||!coverValue||coverValue.key!==current.key)return;
    ensureEntryLoading();
    var packet=coverValue;
    if(packet.usedEpoch!=null&&packet.usedEpoch!==visualEpoch)return;
    var signature=packet.key+'\n'+packet.revision+'\n'+(packet.url||'')+'\n'+!!packet.missing;
    if(coverRequest&&coverRequest.signature===signature)return;
    if(loadedCover&&loadedCover.key===packet.key&&loadedCover.revision===packet.revision&&
      (!trackVisual||!EmilyTransitions.state().trackActive))return;
    invalidateCover();packet.usedEpoch=visualEpoch;
    var trackState=EmilyTransitions.state();
    var inTrack=trackVisual&&trackVisual.key===packet.key&&trackState.trackActive;
    var transaction=inTrack&&!trackState.coverCommitted?trackVisual.identity:null;
    var request={key:packet.key,revision:packet.revision,epoch:visualEpoch,signature:signature,transaction:transaction,
      entry:!inTrack?entryLoading:null,missing:!!packet.missing,committed:false};
    coverRequest=request;
    if(packet.missing){acceptPrepared(request,missingCommit(request),emilyCoverToken);return;}
    // A pending image retains the previous texture only while it gathers.
    if(!packet.url)return;
    EmilyScene.setCover(packet.url,{transaction:!!inTrack||!!request.entry,
      onPrepared:function(commit,token){acceptPrepared(request,commit,token);},
      onError:function(token){request.missing=true;acceptPrepared(request,missingCommit(request),token);}});
  }
  function cover(value){
    if(value==null){if(!current||!current.key){coverValue=null;if(ready)clearCover();}return;}
    var packet=typeof value==='string'?{key:current?current.key:'',revision:++legacyCoverRevision,url:value,missing:false}:
      {key:String(value.key||''),revision:Number(value.revision)||0,url:value.url?String(value.url):null,missing:!!value.missing};
    if(packet.revision<coverLatestRevision)return;
    if(coverValue&&packet.revision===coverValue.revision){
      if(coverValue.key!==packet.key)return;
      if(coverValue.url&&(!packet.url||coverValue.url!==packet.url))return;
      if(coverValue.missing&&!packet.url&&!packet.missing)return;
      if(coverValue.url===packet.url&&coverValue.missing===packet.missing){applyCover();return;}
    }
    coverLatestRevision=packet.revision;coverValue=packet;applyCover();
  }
  function transport(value){
    if(!value||disposed)return;
    if(preparingPresentation){applyPreparationSnapshot(value);return;}
    if(window.EmilySongClock&&!EmilySongClock.acceptTransport(value))return;
    if(!ready){current=value;return;}
    var previous=current;
    var trackChanged=!!previous&&previous.key!==value.key;
    if(trackChanged)presentedKey='';
    var sourceChanged=sourceUrl!==(value.mediaUrl||'');
    var seekChanged=lastSeek!==-1&&lastSeek!==value.seekRevision;
    if(!previous||trackChanged||seekChanged||previous.generation!==value.generation||previous.playing!==value.playing)pcmPausedDrained=false;
    if(!previous||trackChanged||seekChanged||previous.generation!==value.generation)resetPcmWire();
    var seed=hostSeed||!!value.seed||!previous;
    current=value;lastSeek=value.seekRevision;
    if(!previous)EmilyAudio.bindExternal(external(value));
    else EmilyAudio.updateExternal(external(value));
    if(!value.key){
      cancelEntryLoading(false);
      visualEpoch++;trackVisual=null;loadedCover=null;invalidateCover();clearCover();
      EmilyTransitions.cancel();intent=false;resumePending=false;resumePendingOwner=null;hostSeed=true;return;
    }
    if(!visible||document.hidden){
      // Hidden state is a clock snapshot, never an interaction event. Keep the
      // next visible snapshot seeded even if many background notices arrive.
      hostSeed=true;resumePending=false;resumePendingOwner=null;intent=!!value.playWhenReady&&!value.error&&value.state!==4;
      EmilyAudio.updateExternal(Object.assign(external(value),{playing:false}));
      return;
    }
    if(sourceChanged){
      sourceUrl=value.mediaUrl||'';
      EmilyBeatMap.reset();
      if(sourceUrl)EmilyBeatMap.load(sourceUrl,value.generation,{mediaKey:value.key,durationMs:value.durationMs,generation:value.generation,analysisEpoch:value.analysisEpoch});
    }
    if(seekChanged)EmilyLyrics.previewSeek(Math.max(0,value.positionMs||0)/1000,false);
    var nextIntent=!!value.playWhenReady&&!value.error&&value.state!==4;
    if(value.error){
      cancelEntryLoading(false);
      resumePending=false;resumePendingOwner=null;hostSeed=false;
      // Keep the requested play level: clearing an error alone is not a new
      // user resume. A subsequent pause -> play edge can produce its own ripple.
      intent=!!value.playWhenReady&&value.state!==4;
      visualEpoch++;trackVisual=null;invalidateCover();
      if(coverValue)coverValue.usedEpoch=null;
      if(!loadedCover||loadedCover.key!==value.key)clearCover();
      EmilyTransitions.cancel();EmilyTransitions.seedPlayback(false);
      return;
    }
    if(seed){
      hostSeed=false;intent=nextIntent;resumePending=false;resumePendingOwner=null;
      trackVisual=null;
      if(!loadedCover||loadedCover.key!==value.key)clearCover();
      if(!entryLoading||!entryStillCurrent(entryLoading)){
        cancelEntryLoading(false);EmilyTransitions.cancel();
      }
      EmilyTransitions.seedPlayback(!!value.playing);
      ensureEntryLoading();
      continueLoadingAlpha();
      applyCover();
      return;
    }
    if(trackChanged&&value.key){
      cancelEntryLoading(true);
      resumePending=false;resumePendingOwner=null;
      visualEpoch++;invalidateCover();
      trackVisual={key:value.key,identity:value.key+'#'+visualEpoch};
      EmilyStageMotion.reset();
      EmilyTransitions.onTrackChange({assembleImmediately:true,waitForCover:true,identity:trackVisual.identity});
      continueLoadingAlpha();
      EmilyTransitions.seedPlayback(!!value.playing);
      if(nextIntent&&!value.playing){resumePending=true;resumePendingOwner=trackVisual.identity;}
      applyCover();
    }else if(intent&&!nextIntent){
      resumePending=false;resumePendingOwner=null;
      // Resource preparation is not playback. A pause must not steal its shared
      // loading tween; a later real resume still uses the original ripple event.
      if(entryLoading)EmilyTransitions.seedPlayback(false);
      else EmilyTransitions.onPlaybackPause();
    }else if(!intent&&nextIntent){
      resumePending=true;
      var playOwner=EmilyTransitions.state();
      resumePendingOwner=playOwner.trackActive?playOwner.trackIdentity:null;
    }
    // Buffering and duplicate READY notices cannot create a new play event.
    if(resumePending&&value.playing&&!value.error){
      var owner=resumePendingOwner;
      resumePending=false;resumePendingOwner=null;
      EmilyTransitions.onPlaybackResume({ownerTrack:owner});
    }
    applyCover();
    intent=nextIntent;
  }
  function suspendScene(){
    preparingPresentation=false;preparationDrawn=false;preparationDeadline=0;
    nativeRequested=false;
    suspendEffective();
  }
  function suspendEffective(){
    resetPcmWire();
    if(raf){cancelAnimationFrame(raf);raf=0;}
    // Background lyric workers have their own timers; stopping only the host RAF is insufficient.
    if(ready)cleanupStep(function(){lyricHostActive(false);},'cleanup-lyric-workers');
    clockHostActive(false);
    if(!visible)return;
    cancelEntryLoading(false);
    visible=false;hostSeed=true;resumePending=false;resumePendingOwner=null;last=0;
    visualEpoch++;trackVisual=null;invalidateCover();
    if(coverValue)coverValue.usedEpoch=null;
    if(ready){
      cleanupStep(function(){EmilyTransitions.cancel();},'cleanup-transition');
      // This scene is already hidden. Settle only the last committed real
      // texture, silently, so loadedCover still describes the visible endpoint
      // on return instead of retaining a cancelled half-blended field.
      cleanupStep(function(){if(EmilyScene.endCoverFlow)EmilyScene.endCoverFlow(true);},'cleanup-cover-flow');
      cleanupStep(function(){EmilyStageMotion.reset();},'cleanup-stage-motion');
      cleanupStep(function(){EmilyGestures.cancel();},'cleanup-gesture');
      if(window.EmilySongLayout)cleanupStep(function(){EmilySongLayout.restore();},'cleanup-layout');
      var map=EmilyBeatMap.state();
      if(map&&(map.phase==='analyzing'||map.phase==='buffering'))EmilyBeatMap.reset();
      if(current)cleanupStep(function(){EmilyAudio.updateExternal(Object.assign(external(current),{playing:false}));},'cleanup-audio-clock');
      cleanupStep(function(){EmilyAudio.resetExternal(current?current.generation:0);},'cleanup-audio');
    }
  }
  function resume(presentationEpoch){
    if(disposed)return;
    if(!requireDrawingBufferForPresentation())return;
    var wasPreparing=preparingPresentation;
    preparingPresentation=false;preparationDrawn=false;preparationDeadline=0;
    var epoch=Number(presentationEpoch);
    if(isFinite(epoch)&&epoch!==nativePresentationEpoch){nativePresentationEpoch=epoch;presentedKey='';}
    nativeRequested=true;
    if(wasPreparing&&visible){
      hostSeed=true;clockHostActive(true);if(ready)lyricHostActive(true);
      if(ready&&current)transport(Object.assign({},current,{seed:true}));
      requestFrame();return;
    }
    resumeEffective();
  }
  function applyPreparationSnapshot(snapshot){
    if(!snapshot||!snapshot.key||disposed)return false;
    if(window.EmilySongClock&&!EmilySongClock.acceptTransport(snapshot))return false;
    // Keep the authoritative native snapshot intact. Only this explicitly held
    // visual clock is paused; no audio graph, PCM or analysis is started here.
    current=snapshot;lastSeek=snapshot.seekRevision;
    var visualPaused=Object.assign(external(snapshot),{playing:false});
    // Bootstrap has already bound the external clock before ready becomes true.
    EmilyAudio.updateExternal(visualPaused);
    EmilyLyrics.previewSeek(Math.max(0,snapshot.positionMs||0)/1000,false);
    intent=false;resumePending=false;resumePendingOwner=null;hostSeed=true;trackVisual=null;
    if(!loadedCover||loadedCover.key!==snapshot.key)clearCover();
    cancelEntryLoading(false);EmilyTransitions.cancel();EmilyTransitions.seedPlayback(false);
    ensureEntryLoading();continueLoadingAlpha();applyCover();
    return true;
  }
  function prepare(value){
    if(disposed||!ready||!value||value.visualPaused!==true||!value.snapshot||!value.snapshot.key)return;
    var epoch=Number(value.epoch),limit=Number(value.limitMs);
    if(!isFinite(epoch)||!isFinite(limit)||limit<=0)return;
    if(!requireDrawingBufferForPresentation())return;
    preparingPresentation=true;preparationDrawn=false;
    preparationDeadline=performance.now()+Math.min(1000,limit);
    nativePresentationEpoch=epoch;presentedKey='';nativeRequested=true;
    visible=!document.hidden;last=0;
    if(!visible){current=value.snapshot;return;}
    clockHostActive(true);lyricHostActive(true);
    if(!applyPreparationSnapshot(value.snapshot)){suspendScene();return;}
    requestFrame();
  }
  function requestPresentation(presentationEpoch){
    if(disposed||Number(presentationEpoch)!==nativePresentationEpoch)return;
    // Native may reject a safe B draw while Compose still confirms A. Once the
    // expected UI identity catches up, acknowledge a fresh draw without replaying
    // playback, cover loading, transition or ripple events.
    presentedKey='';requestFrame();
  }
  function resumeEffective(){
    if(preparingPresentation&&(preparationDrawn||performance.now()>=preparationDeadline))return;
    if(disposed||visible||!nativeRequested||document.hidden)return;
    if(!requireDrawingBufferForPresentation())return;
    presentedKey='';
    visible=true;hostSeed=true;last=0;fpsStart=0;fpsFrames=0;pcmPausedDrained=false;
    clockHostActive(true);
    if(ready)lyricHostActive(true);
    if(ready&&current){
      transport(Object.assign({},current,{seed:true}));
      var map=EmilyBeatMap.state();
      if(!preparingPresentation&&sourceUrl&&map&&(map.phase==='idle'||map.phase==='unavailable'))EmilyBeatMap.load(sourceUrl,current.generation,{mediaKey:current.key,durationMs:current.durationMs,generation:current.generation,analysisEpoch:current.analysisEpoch});
    }
    requestFrame();
  }
  function requestFrame(){
    if(preparingPresentation&&preparationDrawn)return;
    if(!raf&&ready&&nativeRequested&&visible&&!disposed&&!document.hidden)raf=requestAnimationFrame(step);
  }
  function presentationReady(){
    if(!visible||document.hidden||disposed||!current||!current.key||presentedKey===current.key)return;
    // A new native lease may still hold a compositor buffer from another song.
    // Release it only after a real spiral peak/current cover draw, never the flat
    // neutral particle grid at the start of the unchanged gathering trajectory.
    var entry=entryLoading&&entryStillCurrent(entryLoading)&&(!motion||entryLoading.peak);
    var transition=EmilyTransitions.state();
    var track=trackVisual&&trackVisual.key===current.key&&transition.trackActive&&transition.phase!=='expand';
    var prepared=loadedCover&&loadedCover.key===current.key&&(!coverRequest||coverRequest.committed);
    var neutral=neutralPresentedKey===current.key;
    // This reports a rendered particle presentation, including the actual
    // loading spiral. It no longer gates a static artwork overlay.
    if(!entry&&!track&&!(prepared&&(uniforms.uHasCover.value>.5||neutral)))return;
    if(!(uniforms.uAlpha.value>.02))return;
    if(window.Android&&Android.onPresentationReady){
      presentedKey=current.key;
      Android.onPresentationReady(current.key,nativePresentationEpoch);
    }
  }
  function state(){
    var s=EmilyAudio.state();
    s.host={ready:ready,requested:nativeRequested,visible:visible,stateSubscribed:stateSubscribed,mediaKey:current?current.key:'',seekRevision:lastSeek,
      rafScheduled:!!raf,solePlayer:'ExoPlayer'};
    s.host.play={requested:intent,pending:resumePending,owner:resumePendingOwner};
    s.host.entryLoading=entryLoading?{key:entryLoading.key,phase:entryLoading.phase,peak:entryLoading.peak}:null;
    s.host.cover={epoch:visualEpoch,pending:!!(coverRequest&&!coverRequest.committed),
      requestedKey:coverRequest?coverRequest.key:'',revision:coverRequest?coverRequest.revision:-1,
      loadedKey:loadedCover?loadedCover.key:'',missing:!!(loadedCover&&loadedCover.missing)};
    s.fps=fps;s.particles=typeof PCOUNT==='number'?PCOUNT:22201;s.renderer=EmilyScene.getState();
    s.transition=EmilyTransitions.state();s.lyrics=EmilyLyrics.state();s.stageMotion=EmilyStageMotion.state();
    s.beatmap=EmilyBeatMap.state();
    s.visual={intensity:fx.intensity,cinemaShake:fx.cinemaShake,depth:fx.depth,
      stageJumpStrength:fx.songStageJumpStrength,stageJumpExtraGain:fx.stageJumpStrength};
    if(EmilyAudio.externalState)s.pcm=EmilyAudio.externalState();
    s.pcmWire={mode:pcmWire&&!pcmWireDisabled?'binary':'text',pending:!!pcmWirePending,
      received:pcmWireReceived,bytes:pcmWireBytes,rejected:pcmWireRejected,fallbacks:pcmWireFallbacks};
    if(window.EmilySongClock)s.clock=EmilySongClock.state();
    if(window.EmilySongLayout)s.layout=EmilySongLayout.state();
    if(window.EmilySongPose)s.pose=EmilySongPose.state();
    s.diagnostics=diagnosticErrors.slice();
    return s;
  }
  function step(now){
    raf=0;
    if(disposed)return;
    if(!ready||!visible||document.hidden)return;
    if(preparingPresentation&&now>=preparationDeadline){suspendScene();return;}
    requestFrame();
    // Pace WebGL frames when an explicit target FPS cap is configured, OR smoothly pace down to 24fps
    // while paused and idle (no playback, transition, loading, or recent touch) to cut GPU/CPU by ~80%.
    var pausedIdle=!preparingPresentation&&current&&!current.playing&&!entryLoading&&
      !(EmilyTransitions.state().trackActive)&&(now-lastUserTouchMs)>1500;
    var effectiveFps=pausedIdle?(targetFps>0?Math.min(targetFps,24):24):targetFps;
    if(effectiveFps>0&&last&&!preparingPresentation&&(now-last)<(1000.0/effectiveFps-1.5))return;
    // Advance from elapsed time on every available display callback.
    var dt=last?Math.max(.001,Math.min(.05,(now-last)/1000)):1/60;
    last=now;
    try{
      if(window.EmilySongClock)EmilySongClock.sync(false);
      framePhase='pcm';
      if(!preparingPresentation)pollPcm(now);
      // Keep the exact 0.3.2 order: restore base projection before both layers,
      // then apply the one shared beat scale once immediately before rendering.
      EmilyStageMotion.restore();
      if(window.EmilySongLayout)EmilySongLayout.restore();
      framePhase='audio';
      if(!preparingPresentation)EmilyAudio.step(dt,false);
      framePhase='particles';
      EmilyScene.step(dt);
      framePhase='transition';
      EmilyTransitions.step(dt);
      framePhase='camera';
      if(motion)EmilyCamera.step(dt);
      framePhase='gesture';
      EmilyGestures.step(dt);
      framePhase='lyrics';
      EmilyLyrics.step(dt);
      framePhase='layout';
      if(window.EmilySongLayout)EmilySongLayout.apply();
      framePhase='stage-motion';
      if(motion)EmilyStageMotion.step(dt);
      framePhase='render';
      if(glContextLost())throw new Error('WebGLContextLost');
      var neutralDraw=prepareParticleSampling();
      try{EmilyScene.render();}
      finally{restoreParticleSampling(false);}
      if(neutralDraw)neutralPresentedKey=current?current.key:'';
      presentationReady();
      if(preparingPresentation&&current&&presentedKey===current.key){
        preparationDrawn=true;
        suspendEffective();
      }
      framePhase='idle';
      fpsFrames++;if(!fpsStart)fpsStart=now;
      if(now-fpsStart>1000){fps=fpsFrames*1000/(now-fpsStart);fpsFrames=0;fpsStart=now;}
      if(stateSubscribed&&window.Android&&Android.onState&&now-lastState>500){lastState=now;notify(state());}
    }catch(error){renderFailure(error,framePhase);}
  }
  function dispose(){
    if(disposed)return;
    if(lyricOptionsTimer){clearTimeout(lyricOptionsTimer);lyricOptionsTimer=0;}
    pendingLyricOptions=null;
    suspendScene();disposed=true;cancelAnimationFrame(raf);
    parkedDrawingBuffer=null;parkedResizePending=false;
    if(window.EmilySongClock)EmilySongClock.dispose();
    restoreParticleSampling(true);
    if(!ready)return;
    cleanupStep(function(){if(EmilyScene.disposeCoverFlow)EmilyScene.disposeCoverFlow();},'dispose-cover-flow');
    EmilyStageMotion.restore();EmilyTransitions.cancel();EmilyBeatMap.reset();if(EmilyBeatMap.clearCache)EmilyBeatMap.clearCache();EmilyLyrics.dispose();EmilyAudio.releaseExternal();
    if(window.EmilySongLayout)EmilySongLayout.reset();
    if(scene)scene.traverse(function(obj){
      if(obj.geometry)obj.geometry.dispose();
      var mats=obj.material?(Array.isArray(obj.material)?obj.material:[obj.material]):[];
      mats.forEach(function(mat){if(mat.uniforms)Object.keys(mat.uniforms).forEach(function(k){var v=mat.uniforms[k].value;if(v&&v.isTexture)v.dispose();});mat.dispose();});
    });
    if(renderer){renderer.dispose();renderer.forceContextLoss();}
    ready=false;
  }
  function analysisInvalidated(){
    EmilyBeatMap.reset();if(EmilyBeatMap.clearCache)EmilyBeatMap.clearCache();sourceUrl='';
  }
  function setTargetFps(value){
    var n=Number(value);
    targetFps=isFinite(n)&&n>0?n:0;
  }
  window.EmilyHost={transport:transport,settings:settings,lyrics:lyrics,cover:cover,resume:resume,prepare:prepare,suspend:suspendScene,analysisInvalidated:analysisInvalidated,
    setTargetFps:setTargetFps,
    dispose:dispose,state:state,subscribeState:subscribeState,requestPresentation:requestPresentation,
    parkDrawingBuffer:parkDrawingBuffer,restoreParkedDrawingBuffer:restoreParkedDrawingBuffer,
    recenter:function(){if(ready){if(window.EmilySongPose)EmilySongPose.recenter();else EmilyGestures.recenter();}}};
  // Read-only diagnostics for benchmark WebView inspection; no playback controls.
  window.Emily={state:state};
  fetch('upstream-defaults.json').then(function(r){if(!r.ok)throw new Error('Emily默认参数读取失败');return r.json();}).then(function(data){
    if(disposed)return;
    Object.assign(fx,data.snapshot);fx.preset=0;fx.aiDepth=false;
    applyStageMotionSettings(settingsValue||{});
    EmilyScene.init(document.getElementById('canvas-container'));
    // Circular presentation waves belong to the explicit play/track protocol.
    // Real music keeps driving particle relief, camera, lyrics and stage motion.
    if(EmilyScene.setMusicRipplesEnabled)EmilyScene.setMusicRipplesEnabled(false);
    if(renderer.domElement&&typeof renderer.domElement.addEventListener==='function')renderer.domElement.addEventListener('webglcontextlost',function(event){
      event.preventDefault();
      if(!disposed)renderFailure(new Error('WebGLContextLost'),'context-lost');
    });
    EmilyLyrics.init();lyricHostActive(nativeRequested&&visible&&!document.hidden);
    EmilyScene.onCoverReady=function(){EmilyLyrics.setCoverCanvas(coverTex.image);};
    EmilyGestures.init(renderer.domElement);EmilyTransitions.init();
    if(renderer.domElement&&typeof renderer.domElement.addEventListener==='function'){
      var markTouch=function(){lastUserTouchMs=performance.now();};
      renderer.domElement.addEventListener('pointerdown',markTouch,{passive:true});
      renderer.domElement.addEventListener('pointermove',markTouch,{passive:true});
      renderer.domElement.addEventListener('touchstart',markTouch,{passive:true});
    }
    if(window.EmilySongPose)EmilySongPose.init();
    clockHostActive(nativeRequested&&visible&&!document.hidden);
    EmilyAudio.bindExternal(current?external(current):{generation:0,mediaKey:'',playing:false,positionMs:0,durationMs:0});
    var pending=current;current=null;ready=true;
    if(settingsValue)settings(settingsValue);
    cover(coverValue);lyrics(lyricValue);
    if(pending)transport(pending);
    if(window.Android&&Android.onReady)Android.onReady();
    requestFrame();
  }).catch(function(error){renderFailure(error,'bootstrap');});
  window.addEventListener('resize',function(){
    if(parkedDrawingBuffer){parkedResizePending=true;return;}
    if(ready)resizeHostCanvas();
  });
  document.addEventListener('visibilitychange',function(){
    // DOM visibility may arrive after Native resume. It suspends rendering, not
    // Native intent; a parked/disposed host still cannot revive on this event.
    if(document.hidden)suspendEffective();
    else resumeEffective();
  });
})();

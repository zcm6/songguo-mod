/* Emily 3D lyric stage: direct Mineradio source port, GPL-3.0-only.
 * Copyright (C) 2026 XxHuberrr. Upstream XxHuberrr/Mineradio-paused.
 * Revision d43de565acabfdc1a9c9820a27e81a98ccbebcef.
 * The original lyric state, fonts, palette, display profiles, payloads, masks,
 * GLSL, row layers, cooperative mesh builder and stage update functions follow.
 * Host-only changes: defer font warmup until init; supply disabled desktop/shelf
 * boundaries; add standalone import/control API. While the first mesh is absent,
 * the Android host also advances the original cooperative builder within its
 * original 4.2ms budget (up to 8 phases), avoiding 281 blank display frames.
 * Visual/builder coefficients are retained. The 2026-11-16 host adaptation
 * scales per-frame response weights by elapsed time with the same 60 Hz feel.
 * SONG caches static layout keys and pauses independent warmup scheduling
 * while its host lease is inactive.
 * Native audio owns lyricSun*.
 */
if (typeof fxDefaults === 'undefined') window.fxDefaults = {};
if (typeof playQueue === 'undefined') window.playQueue = [];
if (typeof playlist === 'undefined') window.playlist = [];
if (typeof currentIdx === 'undefined') window.currentIdx = -1;
if (typeof shelfManager === 'undefined') window.shelfManager = null;
if (typeof shelfPinnedOpen === 'undefined') window.shelfPinnedOpen = false;
if (typeof shelfVisibility === 'undefined') window.shelfVisibility = 0;
if (typeof shelfHoverCue === 'undefined') window.shelfHoverCue = {value:0};
if (typeof skullParticleGroup === 'undefined') window.skullParticleGroup = null;
if (typeof customLyricFonts === 'undefined') window.customLyricFonts = [];
var CUSTOM_LYRIC_FONT_STORE_KEY='mineradio-custom-lyric-fonts-v1';
var CUSTOM_LYRIC_FONT_MAX_COUNT=6;
var lyricsLines=[],lyricsTranslationLines=[],lyricsVisible=false,lyricsHasNativeKaraoke=false;
var lyricsTimingSource='none',lyricsTranslationSource='none',lyricSourceMode='original';
var emilyLyricGeneration=0,emilyLyricOffset=0,emilyLyricTitle='',emilyLyricsInitialized=false;
var emilyLyricPreviewRequested=false;
var emilyLyricSeekPreviewActive=false,emilyLyricSeekPreviewSeconds=0;
// Worker handles are local lease records, independent of the host render RAF.
// Suspending preserves builders, generations, meshes and queued callbacks.
var emilyLyricHostActive=true,emilyLyricScheduleClosed=false,emilyLyricScheduleId=0;
var emilyLyricSchedules=Object.create(null);
var emilyLyricNativeTimer=setTimeout,emilyLyricNativeClearTimer=clearTimeout;
var emilyLyricNativeFrame=requestAnimationFrame,emilyLyricNativeCancelFrame=cancelAnimationFrame;
var emilyLyricNativeIdle=typeof requestIdleCallback==='function'?requestIdleCallback:null;
var emilyLyricNativeCancelIdle=typeof cancelIdleCallback==='function'?cancelIdleCallback:null;
function emilyLyricCancelNative(record){
  if(!record.handle)return;
  if(record.kind==='frame')emilyLyricNativeCancelFrame.call(window,record.handle);
  else if(record.kind==='idle'&&emilyLyricNativeCancelIdle)emilyLyricNativeCancelIdle.call(window,record.handle);
  else emilyLyricNativeClearTimer.call(window,record.handle);
  record.handle=0;record.arm++;
}
function emilyLyricArm(record){
  if(!emilyLyricHostActive||emilyLyricScheduleClosed)return;
  var arm=++record.arm;
  function fire(value){
    if(emilyLyricSchedules[record.id]!==record||record.arm!==arm)return;
    record.handle=0;
    if(!emilyLyricHostActive)return;
    delete emilyLyricSchedules[record.id];
    record.callback(value);
  }
  if(record.kind==='frame')record.handle=emilyLyricNativeFrame.call(window,fire);
  else if(record.kind==='idle'&&emilyLyricNativeIdle)record.handle=emilyLyricNativeIdle.call(window,fire,record.options);
  else{record.due=performance.now()+record.remaining;record.handle=emilyLyricNativeTimer.call(window,fire,record.remaining);}
}
function emilyLyricSchedule(kind,callback,delay,options){
  if(emilyLyricScheduleClosed)return 0;
  var record={id:--emilyLyricScheduleId,kind:kind,callback:callback,remaining:Math.max(0,Number(delay)||0),
    due:0,handle:0,arm:0,options:options};
  emilyLyricSchedules[record.id]=record;emilyLyricArm(record);return record.id;
}
function emilyLyricSetTimeout(callback,delay){return emilyLyricSchedule('timer',callback,delay);}
function emilyLyricRequestAnimationFrame(callback){return emilyLyricSchedule('frame',callback,0);}
function emilyLyricRequestIdleCallback(callback,options){return emilyLyricSchedule('idle',callback,0,options);}
function emilyLyricCancelSchedule(id){
  var record=emilyLyricSchedules[id];
  if(!record)return false;
  emilyLyricCancelNative(record);delete emilyLyricSchedules[id];return true;
}
function emilyLyricClearTimeout(id){if(!emilyLyricCancelSchedule(id))emilyLyricNativeClearTimer.call(window,id);}
function emilyLyricCancelAnimationFrame(id){if(!emilyLyricCancelSchedule(id))emilyLyricNativeCancelFrame.call(window,id);}
function emilyLyricCancelIdleCallback(id){if(!emilyLyricCancelSchedule(id)&&emilyLyricNativeCancelIdle)emilyLyricNativeCancelIdle.call(window,id);}
function emilyLyricSetHostActive(active){
  active=!!active;
  if(emilyLyricScheduleClosed||active===emilyLyricHostActive)return;
  emilyLyricHostActive=active;
  Object.keys(emilyLyricSchedules).forEach(function(id){
    var record=emilyLyricSchedules[id];
    if(active)emilyLyricArm(record);
    else{if(record.kind==='timer'&&record.handle)record.remaining=Math.max(0,record.due-performance.now());emilyLyricCancelNative(record);}
  });
}
function emilyLyricCloseSchedules(){
  emilyLyricHostActive=false;emilyLyricScheduleClosed=true;
  Object.keys(emilyLyricSchedules).forEach(emilyLyricCancelSchedule);
}
function currentLyricFallbackText(){return emilyLyricTitle;}
function currentAppliedLyricRenderSignature(){return emilyLyricGeneration+'|'+lyricLinesSignature(lyricsLines)+'|'+lyricLinesSignature(lyricsTranslationLines);}
function isProgressDragPreviewActive(){return emilyLyricSeekPreviewActive;}
function getProgressDragPreviewSeconds(){return emilyLyricSeekPreviewActive?emilyLyricSeekPreviewSeconds:(audio?Number(audio.currentTime)||0:0);}
function getAdjustedLyricPlaybackTime(rawTime){return Math.max(0,(Number(rawTime)||0)+emilyLyricOffset);}
function shelfAlwaysVisible(){return false;}
function shouldUseWallpaperSafeShelfCamera(){return !!(fx&&Number(fx.preset)===5);}
function rgbToHsl(r, g, b) {
  r /= 255; g /= 255; b /= 255;
  var max = Math.max(r, g, b), min = Math.min(r, g, b);
  var h = 0, s = 0, l = (max + min) / 2;
  if (max !== min) {
    var d = max - min;
    s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
    if (max === r) h = (g - b) / d + (g < b ? 6 : 0);
    else if (max === g) h = (b - r) / d + 2;
    else h = (r - g) / d + 4;
    h /= 6;
  }
  return { h: h, s: s, l: l };
}
function hslToRgb(h, s, l) {
  function hue2rgb(p, q, t) {
    if (t < 0) t += 1;
    if (t > 1) t -= 1;
    if (t < 1 / 6) return p + (q - p) * 6 * t;
    if (t < 1 / 2) return q;
    if (t < 2 / 3) return p + (q - p) * (2 / 3 - t) * 6;
    return p;
  }
  var r, g, b;
  if (s === 0) r = g = b = l;
  else {
    var q = l < 0.5 ? l * (1 + s) : l + s - l * s;
    var p = 2 * l - q;
    r = hue2rgb(p, q, h + 1 / 3);
    g = hue2rgb(p, q, h);
    b = hue2rgb(p, q, h - 1 / 3);
  }
  return { r: Math.round(r * 255), g: Math.round(g * 255), b: Math.round(b * 255) };
}
function rgbCss(c, a) {
  if (a == null) return 'rgb(' + c.r + ',' + c.g + ',' + c.b + ')';
  return 'rgba(' + c.r + ',' + c.g + ',' + c.b + ',' + a + ')';
}
function normalizeHexColor(value, fallback) {
  var hex = String(value || '').trim();
  if (/^#[0-9a-f]{3}$/i.test(hex)) {
    hex = '#' + hex.charAt(1) + hex.charAt(1) + hex.charAt(2) + hex.charAt(2) + hex.charAt(3) + hex.charAt(3);
  }
  fallback = /^#[0-9a-f]{6}$/i.test(String(fallback || '')) ? String(fallback).toLowerCase() : '#a9b8c8';
  return /^#[0-9a-f]{6}$/i.test(hex) ? hex.toLowerCase() : fallback;
}
function rgbToHexColor(r, g, b) {
  function part(v) {
    return Math.max(0, Math.min(255, Math.round(v || 0))).toString(16).padStart(2, '0');
  }
  return '#' + part(r) + part(g) + part(b);
}
function shouldUseWallpaperLyricCameraLock() {
  return !!(fx && Number(fx.preset) === 5 && fx.lyricCameraLock);
}
function requestStageLyricCameraSnap(frames) {
  if (typeof stageLyrics === 'undefined' || !stageLyrics) return;
  stageLyrics.snapCameraLockFrames = Math.max(stageLyrics.snapCameraLockFrames || 0, frames || 8);
}
function shouldDimWallpaperForShelf() {
  if (!shouldUseWallpaperSafeShelfCamera()) return false;
  if (!shelfManager || !shelfManager.getMode || shelfManager.getMode() !== 'side') return false;
  if (shelfPinnedOpen) return true;
  return !!(shelfManager.hasOpenContent && shelfManager.hasOpenContent());
}
function shouldOffsetLyricsForShelfDetail() {
  if (!shelfManager || !shelfManager.getMode || shelfManager.getMode() !== 'side') return false;
  return !!(shelfManager.hasOpenContent && shelfManager.hasOpenContent());
}
function shouldAvoidStageLyricsForShelf() {
  if (!shelfManager || !shelfManager.getMode || shelfManager.getMode() !== 'side') return false;
  if (shelfAlwaysVisible()) return true;
  if (shelfPinnedOpen) return true;
  if (shelfManager.hasOpenContent && shelfManager.hasOpenContent()) return true;
  return !!(shelfVisibility > 0.24 || (shelfHoverCue && shelfHoverCue.value > 0.28));
}
function cloneLyricLine(line) {
  var copy = Object.assign({}, line || {});
  if (line && Array.isArray(line.words)) copy.words = line.words.map(function (w) { return Object.assign({}, w); });
  return copy;
}
function cloneLyricLines(lines) {
  return (Array.isArray(lines) ? lines : []).map(cloneLyricLine);
}
function lyricLineSignaturePart(line) {
  line = line || {};
  var words = Array.isArray(line.words) ? line.words : [];
  var firstWord = words[0] || {};
  var lastWord = words[words.length - 1] || {};
  return [
    Math.round((Number(line.t) || 0) * 1000),
    Math.round((Number(line.duration) || 0) * 1000),
    String(line.text || ''),
    line.fallback ? 1 : 0,
    String(line.source || ''),
    words.length,
    Math.round((Number(firstWord.t) || 0) * 1000),
    Math.round((Number(firstWord.d) || 0) * 1000),
    Math.round((Number(lastWord.t) || 0) * 1000),
    Math.round((Number(lastWord.d) || 0) * 1000),
    String(line.translation || '')
  ].join('\u001f');
}
function lyricLinesSignature(lines) {
  return (Array.isArray(lines) ? lines : []).map(lyricLineSignaturePart).join('\u001e');
}

/* ===== BEGIN UPSTREAM 02-lyrics-state-layout.js ===== */
// ============================================================
var stageLyrics = {
  group: null,
  current: null,
  outgoing: [],
  currentIdx: -1,
  currentText: '',
  highBloom: 0,
  beatGlow: 0,
  glowFollowX: 0,
  glowFollowY: 0,
  glowFollowRoll: 0,
  palette: {
    primary: '#d6f8ff',
    secondary: '#9cffdf',
    highlight: '#eef7ff',
    shadow: 'rgba(2,8,12,0.42)',
    glow: 'rgba(143,233,255,0.34)',
  },
  coverPalette: {
    primary: '#d6f8ff',
    secondary: '#9cffdf',
    highlight: '#eef7ff',
    shadow: 'rgba(2,8,12,0.42)',
    glow: 'rgba(143,233,255,0.34)',
  },
  starRiver: null,
  starRiverWidth: 4.2,
  starRiverHeight: 0.58,
  lockFitScale: 1,
  snapCameraLockFrames: 0,
  transitionLineStep: 0,
  currentDisplayKey: '',
  currentPayload: null,
};
var lyricSunColor = new THREE.Color(0xffe6a4);
var lyricSunHotColor = new THREE.Color(0xfff4cc);
var lyricCameraDir = new THREE.Vector3();
var lyricCameraRight = new THREE.Vector3();
var lyricCameraUp = new THREE.Vector3();
var lyricCameraTarget = new THREE.Vector3();
var lyricLayoutBase = new THREE.Vector3();
var lyricLayoutTarget = new THREE.Vector3();
var lyricCoverWorldPos = new THREE.Vector3();
var lyricCoverWorldQuat = new THREE.Quaternion();
var lyricCoverWorldScale = new THREE.Vector3();
function songUpdateLyricCoverWorldTransform(particles, lyricCoverWorldPos, lyricCoverWorldQuat) {
  var bench = window.__songJsEquivalenceBench;
  if (bench && bench.baseline === true) {
    particles.updateMatrixWorld(true);
    particles.getWorldPosition(lyricCoverWorldPos);
    particles.getWorldQuaternion(lyricCoverWorldQuat);
    bench.matrixLegacyCalls = (bench.matrixLegacyCalls || 0) + 1;
  } else {
    // Preserve the eager subtree update, then refresh the full parent chain once.
    // Three's own decompose retains negative/nonuniform-scale quaternion behavior.
    particles.updateMatrixWorld(true);
    particles.updateWorldMatrix(true, false);
    particles.matrixWorld.decompose(lyricCoverWorldPos, lyricCoverWorldQuat, lyricCoverWorldScale);
    if (bench) bench.matrixOptimizedCalls = (bench.matrixOptimizedCalls || 0) + 1;
  }
}
var lyricBaseEuler = new THREE.Euler(0, 0, 0, 'YXZ');
var lyricTiltEuler = new THREE.Euler(0, 0, 0, 'YXZ');
var lyricBaseQuat = new THREE.Quaternion();
var lyricTiltQuat = new THREE.Quaternion();
var lyricTargetQuat = new THREE.Quaternion();
var LYRIC_CAMERA_LOCK_MAX_SCALE = 0.80;
function setStageLyricViewBasisFromCameraOrQuaternion(fallbackQuat) {
  if (fallbackQuat) {
    lyricCameraDir.set(0, 0, 1).applyQuaternion(fallbackQuat);
    lyricCameraRight.set(1, 0, 0).applyQuaternion(fallbackQuat);
    lyricCameraUp.set(0, 1, 0).applyQuaternion(fallbackQuat);
  } else if (camera) {
    camera.getWorldDirection(lyricCameraDir);
    lyricCameraRight.set(1, 0, 0).applyQuaternion(camera.quaternion);
    lyricCameraUp.set(0, 1, 0).applyQuaternion(camera.quaternion);
  } else {
    lyricCameraDir.set(0, 0, 1);
    lyricCameraRight.set(1, 0, 0);
    lyricCameraUp.set(0, 1, 0);
  }
  lyricCameraDir.normalize();
  lyricCameraRight.normalize();
  lyricCameraUp.normalize();
}
function applyStageLyricLayoutOffset(target, x, y, z) {
  return target
    .addScaledVector(lyricCameraRight, x || 0)
    .addScaledVector(lyricCameraUp, y || 0)
    .addScaledVector(lyricCameraDir, z || 0);
}
function stageLyricTargetQuaternion(baseQuat, tiltX, tiltY) {
  lyricTiltEuler.set((tiltX || 0) * Math.PI / 180, (tiltY || 0) * Math.PI / 180, 0, 'YXZ');
  lyricTiltQuat.setFromEuler(lyricTiltEuler);
  return lyricTargetQuat.copy(baseQuat || lyricBaseQuat).multiply(lyricTiltQuat);
}
function getStageLyricLockBounds() {
  var maxW = 0, maxH = 0;
  function take(mesh) {
    if (!mesh || !mesh.userData || !mesh.userData.lyric) return;
    var d = mesh.userData.lyric;
    var meshScale = Math.max(mesh.scale && isFinite(mesh.scale.x) ? mesh.scale.x : 1, mesh.scale && isFinite(mesh.scale.y) ? mesh.scale.y : 1);
    maxW = Math.max(maxW, (d.textWorldW || d.worldW || 6.1) * meshScale);
    maxH = Math.max(maxH, (d.textWorldH || d.worldH || 1.0) * meshScale);
  }
  take(stageLyrics.current);
  for (var i = 0; i < stageLyrics.outgoing.length; i++) take(stageLyrics.outgoing[i]);
  return { w: maxW || 5.4, h: maxH || 0.78 };
}
function lyricCameraLockFit(layoutScale, layoutX, layoutY, distance) {
  if (!camera || !camera.isPerspectiveCamera) return 1;
  layoutScale = Math.max(0.1, layoutScale || 1);
  var fov = (camera.fov || 45) * Math.PI / 180;
  var dist = Math.max(1.4, distance || 4.85);
  var visibleH = 2 * Math.tan(fov * 0.5) * dist;
  var visibleW = visibleH * (camera.aspect || (innerWidth / Math.max(1, innerHeight)) || 1.78);
  var bounds = getStageLyricLockBounds();
  var skullSafe = !!(fx && fx.preset === SKULL_PRESET_INDEX);
  var safeW = Math.max(visibleW * (skullSafe ? 0.36 : 0.42), visibleW * (skullSafe ? 0.70 : 0.84) - Math.abs(layoutX || 0) * (skullSafe ? 1.36 : 1.22));
  var safeH = Math.max(visibleH * (skullSafe ? 0.16 : 0.18), visibleH * (skullSafe ? 0.34 : 0.44) - Math.abs(layoutY || 0) * (skullSafe ? 0.98 : 0.82));
  var scaledW = Math.max(0.01, bounds.w * layoutScale);
  var scaledH = Math.max(0.01, bounds.h * layoutScale);
  var viewportFit = Math.min(1, safeW / scaledW, safeH / scaledH);
  var lockScaleCap = Math.min(1, (skullSafe ? 0.94 : LYRIC_CAMERA_LOCK_MAX_SCALE) / layoutScale);
  return clampRange(Math.min(viewportFit, lockScaleCap), skullSafe ? 0.36 : 0.42, 1);
}
// 兼容旧变量名以便其它代码不破坏

/* ===== END UPSTREAM 02-lyrics-state-layout.js ===== */


/* ===== BEGIN UPSTREAM 03-lyrics-star-river.js ===== */
var lyricsParticles = null;
var lyricsGeo = null;

// 三个 attribute: 源位置(随机扩散态), 目标位置(组成字), color, brightness
var lyricsAttrTargetA = null;
var lyricsAttrTargetB = null;
var lyricsAttrSeed = null;

function createLyricsParticles() {
  if (stageLyrics.group) {
    ensureLyricStarRiver();
    return;
  }
  stageLyrics.group = new THREE.Group();
  stageLyrics.group.renderOrder = 38;
  scene.add(stageLyrics.group);
  ensureLyricStarRiver();
}

function ensureLyricStarRiver() {
  if (!stageLyrics.group || stageLyrics.starRiver) return stageLyrics.starRiver;
  var count = 420;
  var geo = new THREE.BufferGeometry();
  var seeds = new Float32Array(count);
  var lanes = new Float32Array(count);
  var depths = new Float32Array(count);
  for (var i = 0; i < count; i++) {
    seeds[i] = Math.random() * 1000;
    lanes[i] = Math.random();
    depths[i] = Math.random();
  }
  geo.setAttribute('seed', new THREE.BufferAttribute(seeds, 1));
  geo.setAttribute('lane', new THREE.BufferAttribute(lanes, 1));
  geo.setAttribute('depthSeed', new THREE.BufferAttribute(depths, 1));
  var mat = new THREE.ShaderMaterial({
    uniforms: {
      uMap: { value: dotTexture },
      uTime: uniforms.uTime,
      uPixel: uniforms.uPixel,
      uBass: uniforms.uBass,
      uBeat: uniforms.uBeat,
      uWidth: { value: stageLyrics.starRiverWidth || 4.2 },
      uHeight: { value: stageLyrics.starRiverHeight || 0.58 },
      uOpacity: { value: 0 },
      uColorA: { value: lyricThreeColor(stageLyrics.palette.secondary, '#9cffdf', 0.42) },
      uColorB: { value: lyricThreeColor(stageLyrics.palette.highlight, '#fff7d2', 0.44) }
    },
    vertexShader: [
      'precision highp float;',
      'attribute float seed,lane,depthSeed;',
      'uniform float uTime,uPixel,uBass,uBeat,uWidth,uHeight;',
      'varying float vSeed,vLane,vGlow;',
      'float hash(float n){return fract(sin(n)*43758.5453123);}',
      'void main(){',
      '  float laneBand = floor(lane * 5.0);',
      '  float laneLocal = fract(lane * 5.0);',
      '  float speed = 0.030 + hash(seed * 1.71) * 0.055 + laneBand * 0.005;',
      '  float flow = fract(hash(seed * 2.13) + uTime * speed);',
      '  float x = (flow - 0.5) * uWidth * (1.08 + hash(seed * 5.1) * 0.18);',
      '  float curve = sin(flow * 6.2831853 * (0.92 + hash(seed * 4.0) * 0.46) + seed * 0.071 + uTime * 0.34);',
      '  float breath = sin(uTime * (0.42 + hash(seed * 6.9) * 0.42) + seed * 0.093);',
      '  float y = (laneBand - 2.0) * uHeight * 0.135 + curve * uHeight * (0.20 + hash(seed * 9.0) * 0.18) + (laneLocal - 0.5) * uHeight * 0.16 + breath * uHeight * 0.10;',
      '  float z = -0.08 + (depthSeed - 0.5) * 0.44 + sin(uTime * (0.18 + hash(seed) * 0.24) + seed) * 0.08;',
      '  vec3 pos = vec3(x, y, z);',
      '  float edge = smoothstep(0.0, 0.18, flow) * (1.0 - smoothstep(0.82, 1.0, flow));',
      '  vSeed = seed;',
      '  vLane = lane;',
      '  vGlow = edge * (0.62 + 0.38 * sin(uTime * (0.9 + hash(seed * 8.0) * 0.7) + seed));',
      '  vec4 mv = modelViewMatrix * vec4(pos, 1.0);',
      '  float dist = max(0.45, -mv.z);',
      '  float size = (0.030 + hash(seed * 12.0) * 0.040 + vGlow * 0.024 + uBeat * 0.010) * (1.0 + uBass * 0.18);',
      '  gl_PointSize = clamp(size * uPixel * 120.0 / dist, 1.0, 7.2);',
      '  gl_Position = projectionMatrix * mv;',
      '}'
    ].join('\n'),
    fragmentShader: [
      'precision highp float;',
      'uniform sampler2D uMap;',
      'uniform vec3 uColorA,uColorB;',
      'uniform float uOpacity,uTime,uBeat;',
      'varying float vSeed,vLane,vGlow;',
      'void main(){',
      '  vec4 tex = texture2D(uMap, gl_PointCoord);',
      '  if(tex.a < 0.02) discard;',
      '  float tw = pow(0.5 + 0.5 * sin(uTime * (0.55 + fract(vSeed) * 0.35) + vSeed), 4.0);',
      '  vec3 col = mix(uColorA, uColorB, smoothstep(0.12, 0.92, vLane) * 0.45 + tw * 0.42 + vGlow * 0.26);',
      '  float alpha = tex.a * uOpacity * (0.20 + vGlow * 0.78 + tw * 0.32 + uBeat * 0.10);',
      '  gl_FragColor = vec4(col * (0.82 + vGlow * 0.72 + tw * 0.32), alpha);',
      '}'
    ].join('\n'),
    transparent: true,
    depthWrite: false,
    depthTest: false,
    blending: THREE.AdditiveBlending
  });
  var points = new THREE.Points(geo, mat);
  points.renderOrder = 45;
  points.frustumCulled = false;
  points.position.set(0, 0.20, 1.53);
  stageLyrics.group.add(points);
  stageLyrics.starRiver = points;
  return points;
}

function disposeLyricStarRiver() {
  var river = stageLyrics && stageLyrics.starRiver;
  if (!river) return;
  if (river.parent) river.parent.remove(river);
  if (river.geometry) river.geometry.dispose();
  if (river.material) river.material.dispose();
  stageLyrics.starRiver = null;
}

function updateLyricStarRiver(dt) {
  var river = ensureLyricStarRiver();
  if (!river || !river.material || !river.material.uniforms) return;
  var u = river.material.uniforms;
  if (fx && fx.preset === SKULL_PRESET_INDEX) {
    river.visible = false;
    u.uOpacity.value += (0 - u.uOpacity.value) * emilyFrameBlend(0.18, dt);
    return;
  }
  river.visible = true;
  var data = stageLyrics.current && stageLyrics.current.userData ? stageLyrics.current.userData.lyric : null;
  var targetW = data ? clampRange((data.textWorldW || data.worldW || 4.2) * 1.12 + 0.80, 2.25, 7.20) : 3.4;
  var targetH = data ? clampRange((data.textWorldH || data.worldH || 0.58) * 1.85 + 0.18, 0.52, 1.35) : 0.58;
  stageLyrics.starRiverWidth += (targetW - stageLyrics.starRiverWidth) * emilyFrameBlend(5.2 / 60, dt);
  stageLyrics.starRiverHeight += (targetH - stageLyrics.starRiverHeight) * emilyFrameBlend(4.6 / 60, dt);
  u.uWidth.value = stageLyrics.starRiverWidth;
  u.uHeight.value = stageLyrics.starRiverHeight;
  var lyricGlowStrength = fx.lyricGlow ? Math.min(0.85, Math.max(0, fx.lyricGlowStrength)) : 0;
  var targetOpacity = (stageLyrics.current && fx.lyricGlowParticles)
    ? clampRange(0.22 + lyricGlowStrength * 0.58 + stageLyrics.highBloom * 0.16 + stageLyrics.beatGlow * 0.12, 0.16, 0.86)
    : 0;
  u.uOpacity.value += (targetOpacity - u.uOpacity.value) * emilyFrameBlend((targetOpacity > u.uOpacity.value ? 0.10 : 0.055), dt);
  u.uColorA.value.copy(lyricThreeColor(stageLyrics.palette.secondary || stageLyrics.palette.primary, '#9cffdf', 0.42));
  u.uColorB.value.copy(lyricThreeColor(stageLyrics.palette.highlight || stageLyrics.palette.primary, '#fff7d2', 0.46));
  river.visible = u.uOpacity.value > 0.01 || !!stageLyrics.current;
  var t = uniforms.uTime.value;
  river.position.y += ((0.18 + Math.sin(t * 0.44) * 0.035 + Math.sin(t * 0.91 + 1.7) * 0.018) - river.position.y) * emilyFrameBlend(0.08, dt);
  river.position.z += ((1.54 + Math.cos(t * 0.31) * 0.060) - river.position.z) * emilyFrameBlend(0.08, dt);
  river.rotation.z = Math.sin(t * 0.22) * 0.012;
}

var lyricDisposeQueue = [];
var lyricDisposeTimer = 0;

function disposeOwnedLyricTexture(texture) {
  if (!texture || !texture.userData || !texture.userData.__mineradioLyricOwned || texture.userData.__mineradioDisposed) return;
  texture.userData.__mineradioDisposed = true;
  texture.dispose();
}

function disposeLyricMaterial(material) {
  if (!material) return;
  disposeOwnedLyricTexture(material.map);
  if (material.uniforms && material.uniforms.uMap) disposeOwnedLyricTexture(material.uniforms.uMap.value);
  material.dispose();
}

function flushLyricDisposeQueue() {
  lyricDisposeTimer = 0;
  var startedAt = typeof performance !== 'undefined' && performance.now ? performance.now() : Date.now();
  var processed = 0;
  while (lyricDisposeQueue.length && processed < 12) {
    var job = lyricDisposeQueue[0];
    if (job.index < job.objects.length) {
      var obj = job.objects[job.index++];
      if (obj && obj.material) {
        if (Array.isArray(obj.material)) obj.material.forEach(disposeLyricMaterial);
        else disposeLyricMaterial(obj.material);
      }
      if (obj && obj.geometry) obj.geometry.dispose();
      processed += 1;
    } else {
      (job.masks || []).forEach(function (mask) {
        if (mask && mask.texture) disposeOwnedLyricTexture(mask.texture);
      });
      lyricDisposeQueue.shift();
    }
    var now = typeof performance !== 'undefined' && performance.now ? performance.now() : Date.now();
    if (processed > 0 && now - startedAt >= 4.5) break;
  }
  if (typeof window !== 'undefined') {
    window.__mineradioLyricDisposeStats = {
      pendingMeshes: lyricDisposeQueue.length,
      lastChunkObjects: processed,
      lastChunkMs: Math.max(0, (typeof performance !== 'undefined' && performance.now ? performance.now() : Date.now()) - startedAt)
    };
  }
  if (lyricDisposeQueue.length) lyricDisposeTimer = setTimeout(flushLyricDisposeQueue, 8);
}

function disposeLyricMesh(mesh) {
  if (!mesh || mesh.userData && mesh.userData.__mineradioDisposeQueued) return;
  mesh.userData = mesh.userData || {};
  mesh.userData.__mineradioDisposeQueued = true;
  var lyricData = mesh.userData.lyric;
  if (lyricData && typeof disposeLyricQualityOwner === 'function') {
    disposeLyricQualityOwner(lyricData);
  } else if (lyricData && Array.isArray(lyricData.rowLayers) && typeof releaseLyricRowQuality === 'function') {
    lyricData.rowLayers.forEach(function (row) { releaseLyricRowQuality(row, true); });
    if (typeof pruneLyricQualityQueue === 'function') pruneLyricQualityQueue(typeof lyricQualityNowMs === 'function' ? lyricQualityNowMs() : Date.now());
  }
  if (mesh.parent) mesh.parent.remove(mesh);
  var objects = [];
  mesh.traverse(function (obj) { objects.push(obj); });
  lyricDisposeQueue.push({
    objects: objects,
    index: 0,
    masks: lyricData ? [lyricData.mask, lyricData.activeMask, lyricData.contextMask] : []
  });
  if (!lyricDisposeTimer) lyricDisposeTimer = setTimeout(flushLyricDisposeQueue, 0);
}

/* ===== END UPSTREAM 03-lyrics-star-river.js ===== */


/* ===== BEGIN UPSTREAM 05-lyrics-fonts-texture.js ===== */
function builtinLyricFontKeyPattern() {
  return /^(sans|hei|song|bold-song|stone-song|kai-song|serif-en|gothic|editorial|humanist|round|mono|display)$/;
}
function customLyricFontKey(id) {
  id = String(id || '').replace(/[^a-z0-9_-]/gi, '').slice(0, 32);
  return id ? ('custom:' + id) : '';
}
function customLyricFontIdFromKey(key) {
  var match = /^custom:([a-z0-9_-]{1,32})$/i.exec(String(key || ''));
  return match ? match[1] : '';
}
function customLyricFontRecordForKey(key) {
  var id = customLyricFontIdFromKey(key);
  if (!id || !Array.isArray(customLyricFonts)) return null;
  for (var i = 0; i < customLyricFonts.length; i++) {
    if (customLyricFonts[i] && customLyricFonts[i].id === id) return customLyricFonts[i];
  }
  return null;
}
function normalizeCustomLyricFontName(name) {
  name = String(name || '').replace(/\.[^.]+$/, '').replace(/[_-]+/g, ' ').replace(/\s+/g, ' ').trim();
  return (name || '自定义字体').slice(0, 18);
}
function normalizeCustomLyricFontRecord(raw) {
  if (!raw || typeof raw !== 'object') return null;
  var id = String(raw.id || '').replace(/[^a-z0-9_-]/gi, '').slice(0, 32);
  var dataUrl = String(raw.dataUrl || '');
  if (!id || !/^data:(font\/(ttf|otf|woff2?|sfnt)|application\/(font-woff|x-font-ttf|x-font-otf|octet-stream)|application\/vnd\.ms-fontobject);base64,/i.test(dataUrl)) return null;
  return {
    id: id,
    name: normalizeCustomLyricFontName(raw.name),
    family: String(raw.family || ('MineradioCustomLyricFont-' + id)).replace(/["\\]/g, '').slice(0, 72) || ('MineradioCustomLyricFont-' + id),
    dataUrl: dataUrl,
    size: Math.max(0, Number(raw.size) || 0),
    savedAt: Math.max(0, Number(raw.savedAt) || Date.now())
  };
}
function readCustomLyricFonts() {
  try {
    var raw = JSON.parse(localStorage.getItem(CUSTOM_LYRIC_FONT_STORE_KEY) || '[]');
    if (!Array.isArray(raw)) return [];
    return raw.map(normalizeCustomLyricFontRecord).filter(Boolean).slice(0, CUSTOM_LYRIC_FONT_MAX_COUNT);
  } catch (e) {
    return [];
  }
}
function saveCustomLyricFonts() {
  try {
    localStorage.setItem(CUSTOM_LYRIC_FONT_STORE_KEY, JSON.stringify(customLyricFonts || []));
    return true;
  } catch (e) {
    console.warn('[LyricFont] save failed', e);
    return false;
  }
}
function quotedCssFontFamily(name) {
  return '"' + String(name || '').replace(/\\/g, '\\\\').replace(/"/g, '\\"') + '"';
}
function registerCustomLyricFont(record) {
  var source = record;
  record = normalizeCustomLyricFontRecord(record);
  if (!record || typeof FontFace !== 'function' || !document.fonts) return Promise.resolve(false);
  if (source && source.loaded && source.id === record.id) return Promise.resolve(true);
  try {
    var face = new FontFace(record.family, 'url("' + record.dataUrl + '")');
    return face.load().then(function (loadedFace) {
      document.fonts.add(loadedFace);
      clearLyricTextMeasureCache();
      scheduleLyricTextMeasureWarmup(0);
      record.loaded = true;
      if (source && source.id === record.id) source.loaded = true;
      return true;
    }).catch(function (err) {
      console.warn('[LyricFont] load failed', err);
      return false;
    });
  } catch (e) {
    console.warn('[LyricFont] register failed', e);
    return Promise.resolve(false);
  }
}
function registerSavedCustomLyricFonts() {
  if (!Array.isArray(customLyricFonts) || !customLyricFonts.length) return;
  customLyricFonts.forEach(function (record) { registerCustomLyricFont(record); });
}
function normalizeLyricFontKey(value) {
  value = String(value || 'sans');
  if (builtinLyricFontKeyPattern().test(value)) return value;
  if (customLyricFontRecordForKey(value)) return value;
  return 'sans';
}
function lyricFontStackForKey(key) {
  key = normalizeLyricFontKey(key);
  var customFont = customLyricFontRecordForKey(key);
  if (customFont) return quotedCssFontFamily(customFont.family) + ',"Noto Sans SC","Microsoft YaHei","PingFang SC",sans-serif';
  if (key === 'hei') return '"Noto Sans SC","Microsoft YaHei",SimHei,"PingFang SC",sans-serif';
  if (key === 'song') return '"Noto Serif SC","Source Han Serif SC",SimSun,"Songti SC",serif';
  if (key === 'bold-song') return '"Source Han Serif SC Heavy","Source Han Serif SC","Noto Serif SC Black","Noto Serif SC","STZhongsong","SimSun",serif';
  if (key === 'stone-song') return '"FZYaSongS-B-GB","FZCuSong-B09S","Source Han Serif SC Heavy","Noto Serif SC Black","STZhongsong","SimSun",serif';
  if (key === 'kai-song') return '"Kaiti SC","STKaiti","KaiTi","Source Han Serif SC","Noto Serif SC",serif';
  if (key === 'serif-en') return 'Georgia,"Times New Roman","Noto Serif SC","Source Han Serif SC",serif';
  if (key === 'gothic') return '"UnifrakturCook","UnifrakturMaguntia","Old English Text MT","Blackletter","Cinzel Decorative","Noto Serif SC",serif';
  if (key === 'editorial') return '"Didot","Bodoni 72","Libre Baskerville",Georgia,"Noto Serif SC",serif';
  if (key === 'humanist') return '"Avenir Next","Segoe UI","Inter","Noto Sans SC","PingFang SC",sans-serif';
  if (key === 'round') return '"HarmonyOS Sans SC","Microsoft YaHei UI","PingFang SC","Noto Sans SC",sans-serif';
  if (key === 'mono') return '"JetBrains Mono",Consolas,"Noto Sans SC","Microsoft YaHei",monospace';
  if (key === 'display') return '"Alibaba PuHuiTi","Noto Sans SC","PingFang SC","Microsoft YaHei",sans-serif';
  return 'Inter,"Noto Sans SC","PingFang SC","Microsoft YaHei",Arial,sans-serif';
}
function lyricFontWeightValue() {
  if (normalizeLyricFontKey(fx && fx.lyricFont) === 'stone-song') return 900;
  return Math.round(clampRange(Number(fx && fx.lyricWeight) || 900, 500, 900) / 50) * 50;
}
function lyricFontCss(fontSize, weight) {
  var w = weight == null ? lyricFontWeightValue() : Math.round(clampRange(Number(weight) || lyricFontWeightValue(), 500, 900) / 50) * 50;
  return w + ' ' + fontSize + 'px ' + lyricFontStackForKey(fx && fx.lyricFont);
}
function lyricLetterSpacingPx(fontSize) {
  return clampRange(Number(fx && fx.lyricLetterSpacing) || 0, -0.04, 0.18) * Math.max(1, fontSize || 1);
}
function lyricLineHeightFactor() {
  return clampRange(Number(fx && fx.lyricLineHeight) || 1, 0.72, 1.80);
}
var lyricTextMeasureCache = { fonts: {}, order: [], maxFonts: 64, maxCharsPerFont: 512 };
function clearLyricTextMeasureCache() {
  lyricTextMeasureCache = { fonts: {}, order: [], maxFonts: 64, maxCharsPerFont: 512 };
}
function lyricTextMeasureFontCache(ctx) {
  var key = String(ctx && ctx.font || '');
  var cache = lyricTextMeasureCache.fonts[key];
  if (cache) return cache;
  while (lyricTextMeasureCache.order.length >= lyricTextMeasureCache.maxFonts) {
    delete lyricTextMeasureCache.fonts[lyricTextMeasureCache.order.shift()];
  }
  cache = { values: {}, order: [] };
  lyricTextMeasureCache.fonts[key] = cache;
  lyricTextMeasureCache.order.push(key);
  return cache;
}
function lyricMeasuredCharacterWidth(ctx, character) {
  character = String(character || '');
  var cache = lyricTextMeasureFontCache(ctx);
  if (Object.prototype.hasOwnProperty.call(cache.values, character)) return cache.values[character];
  while (cache.order.length >= lyricTextMeasureCache.maxCharsPerFont) delete cache.values[cache.order.shift()];
  var width = ctx.measureText(character).width;
  cache.values[character] = width;
  cache.order.push(character);
  return width;
}
var lyricTextMeasureWarmupTimer = 0;
function warmLyricTextMeasureCache() {
  lyricTextMeasureWarmupTimer = 0;
  if (typeof document === 'undefined') return;
  var canvas = document.createElement('canvas');
  var ctx = canvas.getContext('2d');
  if (!ctx) return;
  ctx.font = lyricFontCss(128);
  measureTextWithLetterSpacing(ctx, '歌词 Lyrics 0123456789', lyricLetterSpacingPx(128));
}
function scheduleLyricTextMeasureWarmup(delay) {
  if (lyricTextMeasureWarmupTimer) emilyLyricClearTimeout(lyricTextMeasureWarmupTimer);
  var run = warmLyricTextMeasureCache;
  delay = Math.max(0, Number(delay) || 0);
  lyricTextMeasureWarmupTimer = emilyLyricSetTimeout(function () {
    lyricTextMeasureWarmupTimer = 0;
    if (typeof requestIdleCallback === 'function') emilyLyricRequestIdleCallback(run, { timeout: 800 });
    else run();
  }, delay);
}
if (typeof document !== 'undefined' && document.fonts && document.fonts.addEventListener) {
  document.fonts.addEventListener('loadingdone', function () {
    clearLyricTextMeasureCache();
    scheduleLyricTextMeasureWarmup(0);
  });
}
/* Android: started by EmilyLyrics.init after the default archive has loaded. */
function measureTextWithLetterSpacing(ctx, text, spacing) {
  text = String(text || '');
  spacing = Number(spacing) || 0;
  if (!spacing || text.length < 2) return ctx.measureText(text).width;
  var chars = Array.from(text);
  if ('fontKerning' in ctx && 'letterSpacing' in ctx) {
    var previousKerning = ctx.fontKerning;
    var previousLetterSpacing = ctx.letterSpacing;
    var probeSpacing = 0.001;
    try {
      ctx.fontKerning = 'none';
      ctx.letterSpacing = probeSpacing + 'px';
      var glyphWidth = ctx.measureText(text).width - probeSpacing * chars.length;
      if (isFinite(glyphWidth)) return Math.max(1, glyphWidth + spacing * (chars.length - 1));
    } finally {
      ctx.fontKerning = previousKerning;
      ctx.letterSpacing = previousLetterSpacing;
    }
  }
  var w = 0;
  for (var i = 0; i < chars.length; i++) {
    w += lyricMeasuredCharacterWidth(ctx, chars[i]);
    if (i < chars.length - 1) w += spacing;
  }
  return Math.max(1, w);
}
function lyricMeasureText(ctx, text, fontSize) {
  return measureTextWithLetterSpacing(ctx, text, lyricLetterSpacingPx(fontSize));
}
function lyricMeasureTextAtSize(ctx, text, fontSize, weight) {
  var prevFont = ctx.font;
  ctx.font = lyricFontCss(fontSize, weight);
  var width = lyricMeasureText(ctx, text, fontSize);
  ctx.font = prevFont;
  return width;
}
function drawTextWithLetterSpacing(ctx, text, x, y, spacing, stroke) {
  text = String(text || '');
  spacing = Number(spacing) || 0;
  if (!spacing || text.length < 2) {
    if (stroke) ctx.strokeText(text, x, y);
    else ctx.fillText(text, x, y);
    return;
  }
  var chars = Array.from(text);
  var align = ctx.textAlign || 'left';
  var width = measureTextWithLetterSpacing(ctx, text, spacing);
  var start = x;
  if (align === 'center') start = x - width / 2;
  else if (align === 'right' || align === 'end') start = x - width;
  ctx.textAlign = 'left';
  var cursor = start;
  for (var i = 0; i < chars.length; i++) {
    if (stroke) ctx.strokeText(chars[i], cursor, y);
    else ctx.fillText(chars[i], cursor, y);
    cursor += lyricMeasuredCharacterWidth(ctx, chars[i]) + (i < chars.length - 1 ? spacing : 0);
  }
  ctx.textAlign = align;
}
function lyricFillText(ctx, text, x, y, fontSize) {
  drawTextWithLetterSpacing(ctx, text, x, y, lyricLetterSpacingPx(fontSize), false);
}
function lyricStrokeText(ctx, text, x, y, fontSize) {
  drawTextWithLetterSpacing(ctx, text, x, y, lyricLetterSpacingPx(fontSize), true);
}
function applyStonePrintTexture(ctx, W, H, fontSize, randomFn) {
  if (normalizeLyricFontKey(fx && fx.lyricFont) !== 'stone-song') return;
  var random = typeof randomFn === 'function' ? randomFn : Math.random;
  var size = clampRange(fontSize || 128, 42, 180);
  var bandTop = H * 0.10;
  var bandH = H * 0.80;
  ctx.save();
  ctx.globalCompositeOperation = 'destination-out';

  var noiseW = 300, noiseH = 110;
  var noise = document.createElement('canvas');
  noise.width = noiseW; noise.height = noiseH;
  var nctx = noise.getContext('2d');
  var img = nctx.createImageData(noiseW, noiseH);
  for (var p = 0; p < noiseW * noiseH; p++) {
    var x0 = p % noiseW;
    var y0 = Math.floor(p / noiseW);
    var vein = Math.sin(x0 * 0.19 + y0 * 0.043) * 0.10 + Math.sin(y0 * 0.31) * 0.06;
    var r = random() + vein;
    var a = 0;
    if (r > 0.82) a = 78 + random() * 92;
    else if (r > 0.62) a = 22 + random() * 54;
    else if (r > 0.48) a = 4 + random() * 24;
    img.data[p * 4] = 255;
    img.data[p * 4 + 1] = 255;
    img.data[p * 4 + 2] = 255;
    img.data[p * 4 + 3] = a;
  }
  nctx.putImageData(img, 0, 0);
  ctx.imageSmoothingEnabled = false;
  ctx.globalAlpha = 0.34;
  ctx.drawImage(noise, 0, bandTop, W, bandH);

  var chips = Math.round(size * 7.2);
  for (var i = 0; i < chips; i++) {
    var x = random() * W;
    var y = bandTop + random() * bandH;
    var w = 0.7 + random() * (size * 0.052);
    var h = 0.45 + random() * (size * 0.026);
    ctx.globalAlpha = 0.16 + random() * 0.36;
    ctx.save();
    ctx.translate(x, y);
    ctx.rotate((random() - 0.5) * 0.38);
    ctx.fillRect(-w / 2, -h / 2, w, h);
    ctx.restore();
  }

  ctx.lineCap = 'round';
  for (var s = 0; s < 44; s++) {
    var sx = random() * W;
    var sy = bandTop + random() * bandH;
    ctx.globalAlpha = 0.09 + random() * 0.16;
    ctx.lineWidth = 0.45 + random() * 1.2;
    ctx.beginPath();
    ctx.moveTo(sx, sy);
    ctx.lineTo(sx + 10 + random() * 86, sy + (random() - 0.5) * 4.8);
    ctx.stroke();
  }

  for (var c = 0; c < 26; c++) {
    var cx = random() * W;
    var cy = bandTop + random() * bandH;
    var radius = 1.8 + random() * (size * 0.060);
    ctx.globalAlpha = 0.08 + random() * 0.18;
    ctx.beginPath();
    ctx.ellipse(cx, cy, radius * (0.7 + random() * 1.4), radius * (0.25 + random() * 0.55), random() * Math.PI, 0, Math.PI * 2);
    ctx.fill();
  }
  ctx.restore();
}
function hexToRgb(hex) {
  hex = normalizeHexColor(hex).slice(1);
  return {
    r: parseInt(hex.slice(0, 2), 16),
    g: parseInt(hex.slice(2, 4), 16),
    b: parseInt(hex.slice(4, 6), 16)
  };
}

/* ===== END UPSTREAM 05-lyrics-fonts-texture.js ===== */


/* ===== BEGIN UPSTREAM 07-lyrics-palette-text-utils.js ===== */
function uiAccentHex(fallback) {
  var defaultAccent = normalizeHexColor(fxDefaults.uiAccentColor || '#ffffff', '#ffffff');
  var fallbackAccent = normalizeHexColor(fallback || defaultAccent, defaultAccent);
  return normalizeHexColor((fx && fx.uiAccentColor) || fallbackAccent, fallbackAccent);
}
function uiAccentRgba(alpha, fallback) {
  var c = hexToRgb(uiAccentHex(fallback));
  return 'rgba(' + c.r + ',' + c.g + ',' + c.b + ',' + (alpha == null ? 1 : alpha) + ')';
}
function readableInkForHex(hex) {
  var c = hexToRgb(hex || '#00f5d4');
  var lum = (c.r * 0.299 + c.g * 0.587 + c.b * 0.114) / 255;
  return lum > 0.54 ? '#06100f' : '#f8fbff';
}
function lyricHighImpactTextHsl(hsl, opts) {
  opts = opts || {};
  hsl = hsl || { h: 0.52, s: 0.72, l: 0.72 };
  var avgL = opts.avgL == null ? hsl.l : Number(opts.avgL);
  var neutral = hsl.s < (opts.neutralCutoff == null ? 0.035 : opts.neutralCutoff);
  var sampledBright = hsl.l >= 0.62 || avgL >= 0.64 || opts.sampledBright === true;
  var minS = opts.minS == null ? 0.88 : Number(opts.minS);
  var s = neutral ? 0 : (sampledBright
    ? clampRange(Math.max(hsl.s, minS), 0, 1)
    : clampRange(Math.max(hsl.s * 1.20, minS), 0, 1));
  var l = sampledBright
    ? clampRange(Math.max(hsl.l, 0.70), 0.66, 0.94)
    : clampRange(Math.max(hsl.l + 0.30, 0.74), 0.70, 0.90);
  return {
    h: hsl.h,
    s: s,
    l: l,
    neutral: neutral,
    sampledBright: sampledBright
  };
}
function lyricPaletteFromHex(hex) {
  var c = hexToRgb(hex);
  var hsl = rgbToHsl(c.r, c.g, c.b);
  var tone = lyricHighImpactTextHsl(hsl, { minS: 0.86 });
  var primary = hslToRgb(tone.h, tone.s, tone.l);
  var secondary = hslToRgb((tone.h + 0.055) % 1, tone.neutral ? 0 : clampRange(Math.max(tone.s * 0.92, 0.80), 0, 1), clampRange(tone.l - 0.10, 0.58, 0.86));
  var highlight = hslToRgb((tone.h + 0.018) % 1, tone.neutral ? 0 : clampRange(Math.max(tone.s * 0.82, 0.74), 0, 1), clampRange(tone.l + 0.12, 0.80, 0.96));
  return {
    primary: rgbCss(primary),
    secondary: rgbCss(secondary),
    highlight: rgbCss(highlight),
    shadow: 'rgba(0,6,10,0.48)',
    glow: rgbCss(primary, 0.30),
  };
}
function silverBlueLyricPalette() {
  return {
    primary: '#d8f1ff',
    secondary: '#9db8cf',
    highlight: '#eef7ff',
    shadow: 'rgba(0,7,12,0.48)',
    glow: 'rgba(138,190,255,0.26)',
  };
}
function setLyricSparkOpacity(data, value) {
  if (!data || !data.sparkMat) return;
  value = clampRange(Number(value) || 0, 0, 1);
  if (data.sparkMat.uniforms && data.sparkMat.uniforms.uOpacity) data.sparkMat.uniforms.uOpacity.value = value;
  else data.sparkMat.opacity = value;
}
function getLyricSparkOpacity(data) {
  if (!data || !data.sparkMat) return 0;
  if (data.sparkMat.uniforms && data.sparkMat.uniforms.uOpacity) return Number(data.sparkMat.uniforms.uOpacity.value) || 0;
  return Number(data.sparkMat.opacity) || 0;
}
function setLyricSparkSize(data, value) {
  if (!data || !data.sparkMat) return;
  value = Math.max(0.002, Number(value) || 0.035);
  if (data.sparkMat.uniforms && data.sparkMat.uniforms.uSize) data.sparkMat.uniforms.uSize.value = value;
  else data.sparkMat.size = value;
}
function getLyricSparkSize(data) {
  if (!data || !data.sparkMat) return 0.035;
  if (data.sparkMat.uniforms && data.sparkMat.uniforms.uSize) return Number(data.sparkMat.uniforms.uSize.value) || 0.035;
  return Number(data.sparkMat.size) || 0.035;
}
function lyricMultiLineGlowDetached() {
  var displayMode = typeof normalizeLyricDisplayMode === 'function' ? normalizeLyricDisplayMode(fx && fx.lyricDisplayMode) : String(fx && fx.lyricDisplayMode || 'single');
  var translationMode = typeof normalizeLyricTranslationMode === 'function' ? normalizeLyricTranslationMode(fx && fx.lyricTranslationMode) : String(fx && fx.lyricTranslationMode || 'off');
  return displayMode !== 'single' || translationMode === 'multi' || translationMode === 'dual';
}
function lyricDetachedGlowThreeColor(fallback, minLum) {
  return lyricThreeColor((fx && fx.lyricGlowColor) || (fxDefaults && fxDefaults.lyricGlowColor) || '#008aff', fallback || '#008aff', minLum == null ? 0.36 : minLum);
}
function lyricResolvedGlowColor(pal, fallback) {
  pal = pal || {};
  return pal.glowColor || pal.secondary || pal.highlight || pal.primary || fallback || '#9cffdf';
}
function lyricStageGlowThreeColor(pal, fallback, minLum) {
  pal = pal || {};
  return lyricThreeColor(lyricResolvedGlowColor(pal, fallback || '#9cffdf'), fallback || '#9cffdf', minLum == null ? 0.36 : minLum);
}
function lyricBeatGlowThreeColor(pal, fallback, minLum) {
  pal = pal || {};
  return lyricThreeColor(lyricResolvedGlowColor(pal, fallback || '#fff0b8'), fallback || '#fff0b8', minLum == null ? 0.50 : minLum);
}
function lyricRowGlowThreeColor(pal, isTranslation) {
  pal = pal || {};
  if (fx && fx.lyricGlowLinked === false) return lyricDetachedGlowThreeColor(isTranslation ? '#fff2bf' : '#9cffdf', isTranslation ? 0.34 : 0.40);
  return isTranslation
    ? lyricThreeColor(lyricResolvedGlowColor(pal, '#fff2bf'), '#fff2bf', 0.34)
    : lyricThreeColor(lyricResolvedGlowColor(pal, '#9cffdf'), '#9cffdf', 0.40);
}
function setLyricSparkColor(data, color) {
  if (!data || !data.sparkMat) return;
  if (data.sparkMat.uniforms && data.sparkMat.uniforms.uColor) data.sparkMat.uniforms.uColor.value.copy(color);
  else if (data.sparkMat.color) data.sparkMat.color.copy(color);
}
function setLyricMaterialColor(mat, color) {
  if (!mat || !color) return;
  if (mat.uniforms && mat.uniforms.uColor) mat.uniforms.uColor.value.copy(color);
  else if (mat.color) mat.color.copy(color);
  mat.needsUpdate = true;
}
function applyLyricPaletteToMesh(mesh) {
  if (!mesh || !mesh.userData || !mesh.userData.lyric) return;
  var pal = stageLyrics.palette || {};
  var data = mesh.userData.lyric;
  if (data.textMat && data.textMat.uniforms) {
    var u = data.textMat.uniforms;
    if (u.uBaseColor) u.uBaseColor.value.copy(lyricThreeColor(pal.primary, '#d6f8ff', 0.38));
    if (u.uHiColor) u.uHiColor.value.copy(lyricThreeColor(pal.highlight || pal.primary, '#fff0b8', 0.48));
    if (u.uGlowColor) u.uGlowColor.value.copy(lyricStageGlowThreeColor(pal, '#9cffdf', 0.36));
    if (u.uSolarColor) u.uSolarColor.value.copy(lyricBeatGlowThreeColor(pal, '#fff0b8', 0.50));
    if (u.uSolar && !isFinite(u.uSolar.value)) u.uSolar.value = 0;
    if (u.uOpacity && !isFinite(u.uOpacity.value)) u.uOpacity.value = 0;
    data.textMat.needsUpdate = true;
  }
  if (data.glowMat) data.glowMat.color.copy(lyricStageGlowThreeColor(pal, '#9cffdf', 0.36));
  if (data.contextMat) data.contextMat.color.copy(lyricThreeColor(pal.primary || pal.secondary, '#d6f8ff', 0.34));
  if (data.rowLayers) {
    data.rowLayers.forEach(function (row) {
      if (!row || !row.mat) return;
      if (row.glowMat) setLyricMaterialColor(row.glowMat, lyricRowGlowThreeColor(pal, !!row.isTranslation));
      if (row.mat.uniforms) {
        var ru = row.mat.uniforms;
        if (ru.uBaseColor) ru.uBaseColor.value.copy(lyricThreeColor(pal.primary, '#d6f8ff', 0.38));
        if (ru.uHiColor) ru.uHiColor.value.copy(lyricThreeColor(pal.highlight || pal.primary, '#fff0b8', 0.48));
        if (ru.uGlowColor) ru.uGlowColor.value.copy(lyricStageGlowThreeColor(pal, '#9cffdf', 0.36));
        if (ru.uSolarColor) ru.uSolarColor.value.copy(lyricBeatGlowThreeColor(pal, '#fff0b8', 0.50));
        if (ru.uColor) ru.uColor.value.copy(row.isTranslation
          ? lyricThreeColor(pal.highlight || pal.primary, '#eaf6ff', 0.42)
          : lyricThreeColor(pal.primary || pal.secondary, '#d6f8ff', 0.34));
        row.mat.needsUpdate = true;
        return;
      }
      if (row.mat.color) {
        row.mat.color.copy(row.isTranslation
          ? lyricThreeColor(pal.highlight || pal.primary, '#eaf6ff', 0.42)
          : lyricThreeColor(pal.primary || pal.secondary, '#d6f8ff', 0.34));
      }
    });
  }
  if (data.sparkMat) setLyricSparkColor(data, lyricBeatGlowThreeColor(pal, '#fff0b8', 0.46));
  if (data.sunMat) data.sunMat.color.copy(lyricBeatGlowThreeColor(pal, '#fff0b8', 0.50));
}
function effectiveLyricPalette(pal) {
  var src = pal || stageLyrics.coverPalette || stageLyrics.palette || {};
  var out = {
    primary: src.primary || '#d6f8ff',
    secondary: src.secondary || '#9cffdf',
    highlight: src.highlight || '#eef7ff',
    shadow: src.shadow || 'rgba(2,8,12,0.42)',
    glow: src.glow || 'rgba(143,233,255,0.34)'
  };
  if (fx.lyricHighlightMode === 'custom') {
    var hi = lyricPaletteFromHex(fx.lyricHighlightColor);
    out.highlight = hi.primary;
    if (fx.lyricGlowLinked !== false) {
      out.glowColor = hi.secondary || hi.primary;
      out.glow = hi.glow || out.glow;
    }
  }
  if (fx.lyricGlowLinked === false) {
    var glowPal = lyricPaletteFromHex(fx.lyricGlowColor || '#9db8cf');
    out.glowColor = glowPal.primary;
    out.glow = glowPal.glow || out.glow;
  }
  if (!out.glowColor) out.glowColor = out.secondary;
  return out;
}
var lyricPaletteTween = null;
function lerpStageLyricPaletteColor(fromCss, toCss, t, fallback, minLum) {
  var from = lyricThreeColor(fromCss, fallback, minLum);
  var to = lyricThreeColor(toCss, fallback, minLum);
  from.lerp(to, clampRange(Number(t) || 0, 0, 1));
  return '#' + from.getHexString();
}
function mixStageLyricPalette(from, to, t) {
  from = from || {};
  to = to || {};
  return {
    primary: lerpStageLyricPaletteColor(from.primary, to.primary, t, '#d6f8ff', 0.38),
    secondary: lerpStageLyricPaletteColor(from.secondary, to.secondary, t, '#9cffdf', 0.36),
    highlight: lerpStageLyricPaletteColor(from.highlight, to.highlight, t, '#fff0b8', 0.48),
    shadow: t >= 0.999 ? (to.shadow || from.shadow || 'rgba(2,8,12,0.42)') : (from.shadow || to.shadow || 'rgba(2,8,12,0.42)'),
    glow: t >= 0.999 ? (to.glow || from.glow || 'rgba(143,233,255,0.34)') : (from.glow || to.glow || 'rgba(143,233,255,0.34)'),
    glowColor: lerpStageLyricPaletteColor(from.glowColor || from.secondary, to.glowColor || to.secondary, t, '#9cffdf', 0.36)
  };
}
function applyStageLyricPaletteNow(pal) {
  stageLyrics.palette = pal || effectiveLyricPalette(null);
  lyricSunColor.copy(lyricStageGlowThreeColor(stageLyrics.palette, '#ffe6a4', 0.44));
  lyricSunHotColor.copy(lyricBeatGlowThreeColor(stageLyrics.palette, '#fff4cc', 0.54));
  applyLyricPaletteToMesh(stageLyrics.current);
  stageLyrics.outgoing.forEach(applyLyricPaletteToMesh);
  if (typeof stageLyricPrewarm !== 'undefined' && stageLyricPrewarm && stageLyricPrewarm.mesh) {
    applyLyricPaletteToMesh(stageLyricPrewarm.mesh);
  }
  syncSkullParticleColors();
}
function setStageLyricPalette(pal, opts) {
  var target = effectiveLyricPalette(pal);
  var current = effectiveLyricPalette(stageLyrics.palette || target);
  var duration = opts && opts.durationMs != null ? Number(opts.durationMs) : 520;
  var hidden = (typeof isHiddenForBackgroundOptimization === 'function' && isHiddenForBackgroundOptimization()) || (typeof isDeepBackgroundMode === 'function' && isDeepBackgroundMode());
  var hasVisibleLyrics = !!(stageLyrics && (stageLyrics.current || (stageLyrics.outgoing && stageLyrics.outgoing.length)));
  if (lyricPaletteTween && lyricPaletteTween.raf) emilyLyricCancelAnimationFrame(lyricPaletteTween.raf);
  lyricPaletteTween = null;
  if ((opts && opts.immediate) || hidden || !hasVisibleLyrics || duration <= 1) {
    applyStageLyricPaletteNow(target);
    return;
  }
  var start = performance.now();
  duration = clampRange(duration, 120, 1200);
  function step(now) {
    var raw = clampRange((now - start) / duration, 0, 1);
    var eased = (typeof visualEase === 'function') ? visualEase(raw) : (raw * raw * (3 - 2 * raw));
    applyStageLyricPaletteNow(mixStageLyricPalette(current, target, eased));
    if (raw < 1) {
      lyricPaletteTween = { raf: requestAnimationFrame(step) };
    } else {
      applyStageLyricPaletteNow(target);
      lyricPaletteTween = null;
    }
  }
  lyricPaletteTween = { raf: requestAnimationFrame(step) };
}
function lyricTextPaletteFromHsl(hsl, avgL, chroma, opts) {
  opts = opts || {};
  hsl = hsl || { h: 0.52, s: 0, l: 0.7 };
  var sampleChroma = isFinite(Number(chroma)) ? Number(chroma) : 0;
  var avgChroma = isFinite(Number(opts.avgChroma)) ? Number(opts.avgChroma) : sampleChroma;
  var maxChroma = isFinite(Number(opts.maxChroma)) ? Number(opts.maxChroma) : sampleChroma;
  var colorfulRatio = isFinite(Number(opts.colorfulRatio)) ? Number(opts.colorfulRatio) : (sampleChroma > 0.055 ? 1 : 0);
  if (opts.monochrome === true || avgL < 0.16 || sampleChroma < 0.055 || avgChroma < 0.026 || maxChroma < 0.095 || colorfulRatio < 0.014 || hsl.s < 0.060) {
    return silverBlueLyricPalette();
  }
  var hue = hsl.h;
  if (avgL < 0.30 && (hue < 0.06 || hue > 0.86 || (hue > 0.75 && hue < 0.86))) return silverBlueLyricPalette();
  var tone = lyricHighImpactTextHsl(hsl, { avgL: avgL, minS: 0.90, sampledBright: avgL > 0.66 || hsl.l > 0.62 });
  var c1 = hslToRgb(tone.h, tone.s, tone.l);
  var c2 = hslToRgb((tone.h + 0.08) % 1, clampRange(Math.max(tone.s * 0.90, 0.78), 0, 1), clampRange(tone.l - 0.10, 0.58, 0.86));
  return {
    primary: rgbCss(c1),
    secondary: rgbCss(c2),
    highlight: rgbCss(hslToRgb((tone.h + 0.03) % 1, clampRange(Math.max(tone.s * 0.82, 0.72), 0, 1), clampRange(tone.l + 0.12, 0.80, 0.96))),
    shadow: 'rgba(0,6,10,0.48)',
    glow: rgbCss(c1, 0.30),
  };
}
function lyricCoverSampleCss(sample, fallback) {
  if (!sample || !isFinite(Number(sample.score)) || Number(sample.score) < 0) return fallback || '#d6f8ff';
  return rgbCss({
    r: Math.round(clampRange(Number(sample.r) || 0, 0, 255)),
    g: Math.round(clampRange(Number(sample.g) || 0, 0, 255)),
    b: Math.round(clampRange(Number(sample.b) || 0, 0, 255))
  });
}
function lyricCoverSample(r, g, b, score, lum, chroma, hsl) {
  return {
    score: score,
    r: r,
    g: g,
    b: b,
    lum: lum,
    chroma: chroma,
    hsl: hsl || rgbToHsl(r, g, b)
  };
}
function lyricCoverLooksMonochrome(stats) {
  stats = stats || {};
  var avgChroma = Number(stats.avgChroma) || 0;
  var maxChroma = Number(stats.maxChroma) || 0;
  var colorfulRatio = Number(stats.colorfulRatio) || 0;
  var usableColorfulRatio = Number(stats.usableColorfulRatio) || 0;
  return maxChroma < 0.095 || avgChroma < 0.026 || colorfulRatio < 0.014 || usableColorfulRatio < 0.006;
}
function lyricCoverPushUniqueColor(list, value) {
  value = String(value || '').trim();
  if (!value) return;
  var key = value.replace(/\s+/g, '').toLowerCase();
  for (var i = 0; i < list.length; i++) {
    if (String(list[i] || '').replace(/\s+/g, '').toLowerCase() === key) return;
  }
  list.push(value);
}
function lyricCoverAreaDistance(a, b) {
  if (!a || !b) return 1;
  var dr = ((Number(a.r) || 0) - (Number(b.r) || 0)) / 255;
  var dg = ((Number(a.g) || 0) - (Number(b.g) || 0)) / 255;
  var db = ((Number(a.b) || 0) - (Number(b.b) || 0)) / 255;
  return Math.sqrt(dr * dr + dg * dg + db * db);
}
function lyricCoverAddAreaBucket(buckets, r, g, b) {
  var step = 24;
  var key = [
    Math.round(r / step),
    Math.round(g / step),
    Math.round(b / step)
  ].join(':');
  var item = buckets[key];
  if (!item) item = buckets[key] = { r: 0, g: 0, b: 0, count: 0 };
  item.r += r;
  item.g += g;
  item.b += b;
  item.count += 1;
}
function lyricCoverAreaBucketList(buckets) {
  return Object.keys(buckets || {}).map(function (key) {
    var item = buckets[key];
    var count = Math.max(1, Number(item.count) || 1);
    var sample = {
      r: Math.round(item.r / count),
      g: Math.round(item.g / count),
      b: Math.round(item.b / count),
      count: count,
      score: count
    };
    sample.lum = (sample.r * 0.299 + sample.g * 0.587 + sample.b * 0.114) / 255;
    sample.hsl = rgbToHsl(sample.r, sample.g, sample.b);
    sample.chroma = (Math.max(sample.r, sample.g, sample.b) - Math.min(sample.r, sample.g, sample.b)) / 255;
    return sample;
  }).sort(function (a, b) {
    if (b.count !== a.count) return b.count - a.count;
    return b.chroma - a.chroma;
  });
}
function lyricCoverPickAreaColor(list, test, fallback, avoid, minDistance) {
  list = Array.isArray(list) ? list : [];
  for (var i = 0; i < list.length; i++) {
    var item = list[i];
    if (test && !test(item)) continue;
    if (avoid && lyricCoverAreaDistance(item, avoid) < (minDistance || 0.06)) continue;
    return item;
  }
  return fallback || list[0] || null;
}
function lyricCoverAreaPaletteFromBuckets(buckets) {
  var list = lyricCoverAreaBucketList(buckets);
  if (!list.length) return null;
  var primary = lyricCoverPickAreaColor(list, function (item) {
    return item.lum > 0.035 && item.lum < 0.965;
  }, list[0]);
  var base = lyricCoverPickAreaColor(list, function (item) {
    return item.lum < Math.min(0.46, (primary && primary.lum || 0.5) + 0.10);
  }, primary);
  var warm = lyricCoverPickAreaColor(list, function (item) {
    return item.chroma > 0.055 && item.hsl.s > 0.08 && (item.hsl.h < 0.18 || item.hsl.h > 0.90);
  }, primary);
  var cool = lyricCoverPickAreaColor(list, function (item) {
    return item.chroma > 0.055 && item.hsl.s > 0.08 && item.hsl.h > 0.42 && item.hsl.h < 0.78;
  }, primary, warm, 0.055);
  var light = lyricCoverPickAreaColor(list, function (item) {
    return item.lum > 0.52;
  }, primary);
  var accent = lyricCoverPickAreaColor(list, function (item) {
    return item.chroma > 0.075 && item.hsl.s > 0.10 && item.lum > 0.10 && item.lum < 0.92;
  }, light || primary, primary, 0.075);
  return {
    primary: primary,
    base: base,
    warm: warm,
    cool: cool,
    light: light,
    accent: accent,
    colors: list.slice(0, 10).map(function (item) { return lyricCoverSampleCss(item, ''); }).filter(Boolean)
  };
}
function lyricCurrentCoverPaletteKey() {
  try {
    var song = null;
    if (Array.isArray(playQueue) && currentIdx >= 0 && currentIdx < playQueue.length) song = playQueue[currentIdx];
    else if (Array.isArray(playlist) && currentIdx >= 0 && currentIdx < playlist.length) song = playlist[currentIdx];
    if (!song) return '';
    if (typeof songCoverSrc === 'function') return String(songCoverSrc(song, 400) || song.cover || song.id || '');
    return String(song.cover || song.customCover || song.id || song.name || '');
  } catch (e) {
    return '';
  }
}
function updateLyricPaletteFromCover(coverCanvas) {
  if (!coverCanvas) return;
  try {
    var ctx = coverCanvas.getContext('2d');
    var img = ctx.getImageData(0, 0, coverCanvas.width, coverCanvas.height).data;
    var w = coverCanvas.width, h = coverCanvas.height;
    var sumR = 0, sumG = 0, sumB = 0, count = 0;
    var sumChroma = 0, maxChroma = 0, colorfulCount = 0, usableColorfulCount = 0;
    var best = { score: -1, r: 143, g: 233, b: 255 };
    var warm = { score: -1, r: 203, g: 108, b: 137 };
    var cool = { score: -1, r: 102, g: 217, b: 255 };
    var light = { score: -1, r: 238, g: 247, b: 255 };
    var dark = { score: -1, r: 18, g: 22, b: 30 };
    var accent = { score: -1, r: 255, g: 154, b: 190 };
    var areaBuckets = {};
    for (var y = 0; y < h; y += 8) {
      for (var x = 0; x < w; x += 8) {
        var di = (y * w + x) * 4;
        var r = img[di], g = img[di + 1], b = img[di + 2], a = img[di + 3] / 255;
        if (a < 0.5) continue;
        var lum = (r * 0.299 + g * 0.587 + b * 0.114) / 255;
        var maxC = Math.max(r, g, b), minC = Math.min(r, g, b);
        var chroma = (maxC - minC) / 255;
        var edgePenalty = Math.abs(lum - 0.5);
        var score = chroma * 1.6 + (0.5 - edgePenalty) * 0.45;
        var hsl = rgbToHsl(r, g, b);
        var warmHue = hsl.h < 0.18 || hsl.h > 0.90 ? 1 : Math.max(0, 1 - Math.min(Math.abs(hsl.h - 0.08), Math.abs(hsl.h - 0.98)) / 0.26);
        var coolHue = hsl.h > 0.42 && hsl.h < 0.78 ? 1 : Math.max(0, 1 - Math.abs(hsl.h - 0.58) / 0.30);
        var satScore = chroma * (0.72 + a * 0.28);
        sumR += r; sumG += g; sumB += b; count++;
        sumChroma += chroma;
        if (chroma > maxChroma) maxChroma = chroma;
        if (chroma > 0.055 && hsl.s > 0.075) colorfulCount++;
        if (chroma > 0.080 && hsl.s > 0.10 && lum > 0.08 && lum < 0.92) usableColorfulCount++;
        lyricCoverAddAreaBucket(areaBuckets, r, g, b);
        if (lum > 0.08 && lum < 0.92 && score > best.score) best = lyricCoverSample(r, g, b, score, lum, chroma, hsl);
        if (lum > 0.10 && lum < 0.92 && chroma > 0.045 && score + warmHue * 0.88 + satScore * 0.45 > warm.score) warm = lyricCoverSample(r, g, b, score + warmHue * 0.88 + satScore * 0.45, lum, chroma, hsl);
        if (lum > 0.10 && lum < 0.92 && chroma > 0.045 && score + coolHue * 0.88 + satScore * 0.45 > cool.score) cool = lyricCoverSample(r, g, b, score + coolHue * 0.88 + satScore * 0.45, lum, chroma, hsl);
        if (lum > 0.46 && score + lum * 0.82 + satScore * 0.28 > light.score) light = lyricCoverSample(r, g, b, score + lum * 0.82 + satScore * 0.28, lum, chroma, hsl);
        if (lum < 0.48 && score + (1 - lum) * 0.68 + satScore * 0.24 > dark.score) dark = lyricCoverSample(r, g, b, score + (1 - lum) * 0.68 + satScore * 0.24, lum, chroma, hsl);
        if (lum > 0.12 && lum < 0.88 && chroma > 0.060 && score + satScore * 0.88 > accent.score) accent = lyricCoverSample(r, g, b, score + satScore * 0.88, lum, chroma, hsl);
      }
    }
    if (!count) return;
    var avgR = Math.round(sumR / count);
    var avgG = Math.round(sumG / count);
    var avgB = Math.round(sumB / count);
    var avgL = (sumR / count * 0.299 + sumG / count * 0.587 + sumB / count * 0.114) / 255;
    var avgChroma = sumChroma / count;
    var colorfulRatio = colorfulCount / count;
    var usableColorfulRatio = usableColorfulCount / count;
    var avgSample = lyricCoverSample(avgR, avgG, avgB, count, avgL, avgChroma, rgbToHsl(avgR, avgG, avgB));
    if (best.score < 0) best = avgSample;
    var monoCover = lyricCoverLooksMonochrome({
      avgChroma: avgChroma,
      maxChroma: maxChroma,
      colorfulRatio: colorfulRatio,
      usableColorfulRatio: usableColorfulRatio
    });
    if (monoCover) {
      warm = avgSample;
      cool = avgSample;
      accent = avgSample;
    }
    var hsl = best.hsl || rgbToHsl(best.r, best.g, best.b);
    var palette = lyricTextPaletteFromHsl(hsl, avgL, Math.max(0, best.chroma || 0), {
      avgChroma: avgChroma,
      maxChroma: maxChroma,
      colorfulRatio: colorfulRatio,
      usableColorfulRatio: usableColorfulRatio,
      monochrome: monoCover
    });
    var areaPalette = lyricCoverAreaPaletteFromBuckets(areaBuckets);
    palette.rawPrimary = lyricCoverSampleCss(best, palette.primary);
    palette.rawWarm = lyricCoverSampleCss(warm, palette.secondary);
    palette.rawCool = lyricCoverSampleCss(cool, palette.primary);
    palette.rawLight = lyricCoverSampleCss(light, palette.highlight);
    palette.rawDark = lyricCoverSampleCss(dark, palette.secondary);
    palette.rawAccent = lyricCoverSampleCss(accent, palette.highlight);
    palette.rawAverage = rgbCss(avgSample);
    palette.coverIsMonochrome = monoCover;
    palette.coverAverageChroma = avgChroma;
    palette.coverMaxChroma = maxChroma;
    palette.coverColorfulRatio = colorfulRatio;
    if (areaPalette) {
      palette.rawAreaPrimary = lyricCoverSampleCss(areaPalette.primary, palette.rawPrimary);
      palette.rawAreaBase = lyricCoverSampleCss(areaPalette.base, palette.rawDark || palette.rawAverage);
      palette.rawAreaWarm = lyricCoverSampleCss(areaPalette.warm, palette.rawWarm || palette.rawPrimary);
      palette.rawAreaCool = lyricCoverSampleCss(areaPalette.cool, palette.rawCool || palette.rawPrimary);
      palette.rawAreaLight = lyricCoverSampleCss(areaPalette.light, palette.rawLight || palette.rawPrimary);
      palette.rawAreaAccent = lyricCoverSampleCss(areaPalette.accent, palette.rawAccent || palette.rawLight);
      palette.sonicWorkshopColors = areaPalette.colors || [];
    }
    palette.coverSourceKey = lyricCurrentCoverPaletteKey();
    palette.sonicWorkshopCoverKey = palette.coverSourceKey;
    palette.coverColors = [];
    [
      palette.rawAreaPrimary,
      palette.rawAreaBase,
      palette.rawAreaWarm,
      palette.rawAreaCool,
      palette.rawAreaLight,
      palette.rawAreaAccent,
      palette.rawPrimary,
      palette.rawWarm,
      palette.rawCool,
      palette.rawLight,
      palette.rawDark,
      palette.rawAccent,
      palette.rawAverage,
      palette.primary,
      palette.secondary,
      palette.highlight
    ].forEach(function (color) { lyricCoverPushUniqueColor(palette.coverColors, color); });
    stageLyrics.coverPalette = palette;
    if (fx.lyricColorMode !== 'custom') setStageLyricPalette(stageLyrics.coverPalette);
    if (typeof updateSonicGroundColorControls === 'function') updateSonicGroundColorControls();
    if (typeof updateSonicWorkshopColorControls === 'function') updateSonicWorkshopColorControls();
    if (window.MineradioSonicWorkshop && typeof MineradioSonicWorkshop.pushProperties === 'function') MineradioSonicWorkshop.pushProperties(true);
  } catch (e) { }
}

function wrapLyricText(ctx, text, maxWidth, maxLines, fontSize) {
  text = String(text || '').trim();
  var useWords = /\s/.test(text) && /[A-Za-z0-9]/.test(text);
  var units = useWords ? text.split(/(\s+)/).filter(Boolean) : text.split('');
  var lines = [], line = '';
  for (var i = 0; i < units.length; i++) {
    var test = line + units[i];
    if (lyricMeasureText(ctx, test, fontSize) > maxWidth && line) {
      lines.push(line.trim());
      line = units[i].trimStart ? units[i].trimStart() : units[i].replace(/^\s+/, '');
      if (lines.length >= maxLines) {
        var rest = units.slice(i).join('').trim();
        if (rest) lines[lines.length - 1] = lines[lines.length - 1].replace(/[.。,…，、\s]*$/, '') + '...';
        return lines;
      }
    } else {
      line = test;
    }
  }
  if (line && lines.length < maxLines) lines.push(line.trim());
  return lines.length ? lines : [''];
}

function cssColorToThreeColor(css, fallback) {
  var c = new THREE.Color(fallback || '#d6f8ff');
  var value = String(css || fallback || '#d6f8ff').trim();
  try {
    if (/^#[0-9a-f]{3}$/i.test(value) || /^#[0-9a-f]{6}$/i.test(value)) {
      c.set(normalizeHexColor(value));
      return c;
    }
    var m = value.match(/^rgba?\(\s*([.\d]+)\s*,\s*([.\d]+)\s*,\s*([.\d]+)/i);
    if (m) {
      c.setRGB(
        Math.max(0, Math.min(255, parseFloat(m[1]))) / 255,
        Math.max(0, Math.min(255, parseFloat(m[2]))) / 255,
        Math.max(0, Math.min(255, parseFloat(m[3]))) / 255
      );
      return c;
    }
    c.setStyle(value);
  } catch (e) {
    try { c.set(normalizeHexColor(fallback || '#d6f8ff')); } catch (e2) { }
  }
  return c;
}
function lyricThreeColor(css, fallback, minLum) {
  var c = cssColorToThreeColor(css, fallback || '#d6f8ff');
  var lum = c.r * 0.299 + c.g * 0.587 + c.b * 0.114;
  var floor = minLum == null ? 0.34 : minLum;
  if (lum < floor) {
    var lift = floor - lum;
    c.r = Math.min(1, c.r + lift);
    c.g = Math.min(1, c.g + lift);
    c.b = Math.min(1, c.b + lift);
  }
  return c;
}

/* ===== END UPSTREAM 07-lyrics-palette-text-utils.js ===== */


/* ===== BEGIN UPSTREAM 08-lyrics-display-modes.js ===== */
var STAGE_LYRIC_MAX_LINES = 1;
var STAGE_LYRIC_DISPLAY_MODES = { single: 1, dual: 1, triple: 1, cinema: 1, custom: 1 };
var STAGE_LYRIC_TRANSLATION_MODES = { off: 1, current: 1, dual: 1, multi: 1 };
var STAGE_LYRIC_MOTION_STYLES = { glass: 1, smooth: 1, float: 1, quick: 1, shine: 1, glitch: 1 };

function normalizeLyricDisplayMode(mode) {
  mode = String(mode || 'single');
  return STAGE_LYRIC_DISPLAY_MODES[mode] ? mode : 'single';
}
function normalizeLyricTranslationMode(mode) {
  mode = String(mode || 'off');
  return STAGE_LYRIC_TRANSLATION_MODES[mode] ? mode : 'off';
}
function lyricCustomLineCountValue() {
  var raw = fx && fx.lyricCustomLineCount != null ? Number(fx.lyricCustomLineCount) : fxDefaults.lyricCustomLineCount;
  if (!isFinite(raw)) raw = fxDefaults.lyricCustomLineCount;
  return clampRange(Math.round(raw), 1, 10);
}
function lyricDisplayLineCountForMode(mode) {
  mode = normalizeLyricDisplayMode(mode);
  if (mode === 'single') return 1;
  if (mode === 'dual') return 2;
  if (mode === 'triple') return 3;
  if (mode === 'cinema') return 5;
  return lyricCustomLineCountValue();
}
function lyricDisplayOffsetsForMode(mode) {
  mode = normalizeLyricDisplayMode(mode);
  if (mode === 'single') return [0];
  if (mode === 'dual') return [0, 1];
  var count = lyricDisplayLineCountForMode(mode);
  var activeSlot = Math.floor(count / 2);
  var offsets = [];
  for (var i = 0; i < count; i++) offsets.push(i - activeSlot);
  return offsets;
}
function normalizeLyricMotionStyle(style) {
  style = String(style || 'float');
  return STAGE_LYRIC_MOTION_STYLES[style] ? style : 'float';
}
function lyricContextOpacityValue() {
  return clampRange(fx && fx.lyricContextOpacity == null ? fxDefaults.lyricContextOpacity : Number(fx && fx.lyricContextOpacity), 0.25, 1);
}
function lyricContextSpreadValue() {
  return clampRange(fx && fx.lyricContextSpread == null ? fxDefaults.lyricContextSpread : Number(fx && fx.lyricContextSpread), 0.60, 2.40);
}
function lyricTranslationGapValue() {
  return clampRange(fx && fx.lyricTranslationGap == null ? fxDefaults.lyricTranslationGap : Number(fx && fx.lyricTranslationGap), 0.28, 2.20);
}
function lyricTranslationVisualGapValue() {
  var gap = lyricTranslationGapValue();
  var scale = lyricTranslationScaleValue();
  return clampRange(0.98 + (gap - 0.28) * 0.36 + Math.max(0, scale - 0.66) * 0.12, 0.92, 2.20);
}
function lyricTranslationLayoutActive() {
  return normalizeLyricTranslationMode(fx && fx.lyricTranslationMode) !== 'off';
}
function lyricPrimarySlotStepValue() {
  if (!lyricTranslationLayoutActive()) return 1;
  return clampRange(lyricTranslationVisualGapValue() + 0.82 + lyricTranslationScaleValue() * 0.14, 1.78, 2.88);
}
function lyricLineHasTranslationAt(index) {
  if (!lyricTranslationLayoutActive()) return false;
  var n = Math.max(0, Math.round(Number(index) || 0));
  return !!lyricLineTranslationTextAt(n);
}
function lyricLineSlotStepValue(index) {
  if (!lyricTranslationLayoutActive()) return 1;
  var n = Math.round(Number(index) || 0);
  var needsTranslationSlot = lyricLineHasTranslationAt(n) || (n >= 0 && lyricLineHasTranslationAt(n + 1));
  return needsTranslationSlot ? lyricPrimarySlotStepValue() : clampRange(1.04 + (lyricContextSpreadValue() - 1) * 0.10, 0.96, 1.24);
}
var lyricPrimaryVirtualPrefixCache = { key: '', values: [0] };
var lyricPrimaryVirtualKeyMemo = null;
function lyricPrimaryVirtualPrefixKey() {
  var first = lyricsLines && lyricsLines[0];
  var last = lyricsLines && lyricsLines.length ? lyricsLines[lyricsLines.length - 1] : null;
  var mode = fx && fx.lyricTranslationMode;
  var gap = Math.round(lyricTranslationGapValue() * 1000);
  var scale = Math.round(lyricTranslationScaleValue() * 1000);
  var spread = Math.round(lyricContextSpreadValue() * 1000);
  var lineCount = lyricsLines ? lyricsLines.length : 0;
  var translationCount = lyricsTranslationLines ? lyricsTranslationLines.length : 0;
  var firstTranslation = first && first.translation, lastTranslation = last && last.translation;
  var memo = lyricPrimaryVirtualKeyMemo;
  if (memo && memo.generation === emilyLyricGeneration && memo.lines === lyricsLines && memo.translations === lyricsTranslationLines &&
      memo.mode === mode && memo.gap === gap && memo.scale === scale && memo.spread === spread &&
      memo.lineCount === lineCount && memo.translationCount === translationCount &&
      memo.first === firstTranslation && memo.last === lastTranslation) return memo.key;
  var key = [
    lyricTranslationLayoutActive() ? 1 : 0,
    gap, scale, spread, lineCount, translationCount,
    first ? normalizeLyricTranslationText(first.translation).slice(0, 12) : '',
    last ? normalizeLyricTranslationText(last.translation).slice(0, 12) : ''
  ].join('|');
  lyricPrimaryVirtualKeyMemo = { generation: emilyLyricGeneration, lines: lyricsLines, translations: lyricsTranslationLines,
    mode: mode, gap: gap, scale: scale, spread: spread, lineCount: lineCount, translationCount: translationCount,
    first: firstTranslation, last: lastTranslation, key: key };
  return key;
}
function lyricPrimaryVirtualIndex(index) {
  var n = Math.round(Number(index) || 0);
  if (!isFinite(n) || n === 0) return 0;
  if (!lyricTranslationLayoutActive()) return n;
  if (n < 0) return n * lyricPrimarySlotStepValue();
  var key = lyricPrimaryVirtualPrefixKey();
  if (!lyricPrimaryVirtualPrefixCache || lyricPrimaryVirtualPrefixCache.key !== key) {
    lyricPrimaryVirtualPrefixCache = { key: key, values: [0] };
  }
  var values = lyricPrimaryVirtualPrefixCache.values;
  for (var i = values.length; i <= n; i++) values[i] = values[i - 1] + lyricLineSlotStepValue(i - 1);
  return values[n] || 0;
}
function lyricTranslationVirtualIndex(parentIndex) {
  return lyricPrimaryVirtualIndex(parentIndex) + lyricTranslationVisualGapValue();
}
function lyricTranslationScaleValue() {
  return clampRange(fx && fx.lyricTranslationScale == null ? fxDefaults.lyricTranslationScale : Number(fx && fx.lyricTranslationScale), 0.46, 1.12);
}
function lyricTranslationOpacityValue() {
  return clampRange(fx && fx.lyricTranslationOpacity == null ? fxDefaults.lyricTranslationOpacity : Number(fx && fx.lyricTranslationOpacity), 0.20, 1);
}
function lyricEdgeFadeValue() {
  return clampRange(fx && fx.lyricEdgeFade == null ? fxDefaults.lyricEdgeFade : Number(fx && fx.lyricEdgeFade), 0, 1);
}
function lyricMotionSoftnessValue() {
  return clampRange(fx && fx.lyricMotionSoftness == null ? fxDefaults.lyricMotionSoftness : Number(fx && fx.lyricMotionSoftness), 0.15, 1.2);
}
function lyricGlitchIntensityValue() {
  return clampRange(fx && fx.lyricGlitchIntensity == null ? fxDefaults.lyricGlitchIntensity : Number(fx && fx.lyricGlitchIntensity), 0, 1.5);
}
function lyricGlitchSliceValue() {
  return clampRange(fx && fx.lyricGlitchSlice == null ? fxDefaults.lyricGlitchSlice : Number(fx && fx.lyricGlitchSlice), 0, 1.4);
}
function lyricGlitchChromaValue() {
  return clampRange(fx && fx.lyricGlitchChroma == null ? fxDefaults.lyricGlitchChroma : Number(fx && fx.lyricGlitchChroma), 0, 1.6);
}
function lyricGlitchRateValue() {
  return clampRange(fx && fx.lyricGlitchRate == null ? fxDefaults.lyricGlitchRate : Number(fx && fx.lyricGlitchRate), 0.45, 2.2);
}
function lyricGlitchJitterValue() {
  return clampRange(fx && fx.lyricGlitchJitter == null ? fxDefaults.lyricGlitchJitter : Number(fx && fx.lyricGlitchJitter), 0, 1.8);
}
function lyricMotionProfile() {
  var style = normalizeLyricMotionStyle(fx && fx.lyricMotionStyle);
  var soft = lyricMotionSoftnessValue();
  var profile = {
    style: style,
    enter: 0.54,
    exit: 0.46,
    slide: 0.34,
    progressEase: lyricsHasNativeKaraoke ? 0.34 : 0.18,
    contextDrift: 0.060,
    edgeBoost: 1.0,
    sweep: 0.62,
    shimmer: 0.24,
    glitch: 0.0,
    glitchSlice: 0.0,
    glitchChroma: 0.0,
    glitchRate: 1.0,
    glitchJitter: 0.0,
    glitchCameraBind: false,
    glowLift: 1.0,
    floatAmp: 1.0
  };
  if (style === 'smooth') {
    profile.enter = 0.72; profile.exit = 0.62; profile.slide = 0.24; profile.progressEase *= 0.72; profile.contextDrift = 0.030; profile.edgeBoost = 0.62; profile.sweep = 0.18; profile.shimmer = 0.05; profile.glowLift = 0.74; profile.floatAmp = 0.55;
  } else if (style === 'float') {
    profile.enter = 0.86; profile.exit = 0.76; profile.slide = 0.54; profile.progressEase *= 0.66; profile.contextDrift = 0.120; profile.edgeBoost = 1.04; profile.sweep = 0.36; profile.shimmer = 0.14; profile.glowLift = 1.16; profile.floatAmp = 1.45;
  } else if (style === 'shine') {
    profile.enter = 0.50; profile.exit = 0.44; profile.slide = 0.34; profile.progressEase *= 1.02; profile.contextDrift = 0.052; profile.edgeBoost = 1.42; profile.sweep = 1.22; profile.shimmer = 0.34; profile.glowLift = 1.30; profile.floatAmp = 0.82;
  } else if (style === 'glitch') {
    profile.enter = 0.40; profile.exit = 0.36; profile.slide = 0.30; profile.progressEase *= 1.24; profile.contextDrift = 0.035; profile.edgeBoost = 1.18; profile.sweep = 0.54; profile.shimmer = 0.28; profile.glitch = lyricGlitchIntensityValue(); profile.glitchSlice = lyricGlitchSliceValue(); profile.glitchChroma = lyricGlitchChromaValue(); profile.glitchRate = lyricGlitchRateValue(); profile.glitchJitter = lyricGlitchJitterValue(); profile.glitchCameraBind = !!(fx && fx.lyricGlitchCameraBind); profile.glowLift = 1.08 + profile.glitch * 0.10; profile.floatAmp = 0.70;
  } else if (style === 'quick') {
    profile.enter = 0.36; profile.exit = 0.32; profile.slide = 0.22; profile.progressEase *= 1.34; profile.contextDrift = 0.034; profile.edgeBoost = 0.70; profile.sweep = 0.28; profile.shimmer = 0.10; profile.glowLift = 0.86; profile.floatAmp = 0.62;
  } else {
    profile.enter = 0.62; profile.exit = 0.52; profile.slide = 0.38; profile.progressEase *= 0.90; profile.contextDrift = 0.066; profile.edgeBoost = 1.18; profile.sweep = 0.72; profile.shimmer = 0.22; profile.glowLift = 1.0; profile.floatAmp = 1.0;
  }
  profile.enter *= soft;
  profile.exit *= soft;
  profile.slide *= clampRange(0.80 + soft * 0.35, 0.75, 1.28);
  profile.progressEase = clampRange(profile.progressEase / clampRange(soft, 0.35, 1.2), 0.08, 0.72);
  return profile;
}

/* ===== END UPSTREAM 08-lyrics-display-modes.js ===== */


/* ===== BEGIN UPSTREAM 09-lyrics-payloads.js ===== */
function normalizeStageLyricText(text) {
  return String(text || '').replace(/\s+/g, ' ').trim();
}
function normalizeStageLyricEntry(entry, fallbackRole) {
  if (typeof entry === 'string') entry = { text: entry };
  entry = entry || {};
  var text = normalizeStageLyricText(entry.text);
  if (!text) return null;
  var role = /^(current|prev|next|context|translation)$/.test(String(entry.role || '')) ? entry.role : (fallbackRole || 'context');
  var alpha = entry.alpha == null ? (role === 'current' ? 1 : 0.42) : clampRange(Number(entry.alpha), 0, 1);
  var scale = entry.scale == null ? (role === 'current' ? 1 : (role === 'translation' ? 0.48 : 0.86)) : clampRange(Number(entry.scale), 0.30, 1.08);
  var out = { text: text, role: role, alpha: alpha, scale: scale };
  var weightValue = Number(entry.weight);
  var lineOffsetValue = Number(entry.lineOffset);
  if (entry.weight != null && isFinite(weightValue)) out.weight = clampRange(weightValue, 500, 900);
  if (entry.lineOffset != null && isFinite(lineOffsetValue)) out.lineOffset = clampRange(lineOffsetValue, -0.58, 0.20);
  if (entry.translation) out.translation = normalizeLyricTranslationText(entry.translation);
  if (entry.translationLine) out.translationLine = true;
  if (entry.parentRole) out.parentRole = entry.parentRole;
  if (entry.parentIndex != null && isFinite(Number(entry.parentIndex))) out.parentIndex = Number(entry.parentIndex);
  if (entry.lineIndex != null && isFinite(Number(entry.lineIndex))) out.lineIndex = Number(entry.lineIndex);
  if (entry.virtualIndex != null && isFinite(Number(entry.virtualIndex))) out.virtualIndex = Number(entry.virtualIndex);
  return out;
}
function lyricEntryWeight(entry) {
  var weight = entry && entry.weight != null ? Number(entry.weight) : NaN;
  if (isFinite(weight)) return clampRange(weight, 500, 900);
  return lyricFontWeightValue();
}
function lyricEntryLineOffset(entry) {
  if (!entry || entry.lineOffset == null) return 0;
  return clampRange(Number(entry.lineOffset) || 0, -0.58, 0.20);
}
function normalizeStageLyricPayload(input) {
  var entries = [];
  var mode = normalizeLyricDisplayMode(fx && fx.lyricDisplayMode);
  var activeLine = 0;
  var key = '';
  var contextLayer = false;
  var activeLayer = false;
  var trackIndex = null;
  var trackKey = '';
  var trackEntries = null;
  var trackStart = null;
  var trackEnd = null;
  var trackLightweight = false;
  var trackTextOnly = false;
  if (input && typeof input === 'object' && Array.isArray(input.entries)) {
    mode = normalizeLyricDisplayMode(input.mode || mode);
    activeLine = Math.max(0, Number(input.activeLine) || 0);
    contextLayer = input.contextLayer === true;
    activeLayer = input.activeLayer === true;
    trackLightweight = input.trackLightweight === true;
    trackTextOnly = input.trackTextOnly === true;
    if (input.trackIndex != null && isFinite(Number(input.trackIndex))) trackIndex = Number(input.trackIndex);
    trackKey = input.trackKey || '';
    if (input.trackStart != null && isFinite(Number(input.trackStart))) trackStart = Number(input.trackStart);
    if (input.trackEnd != null && isFinite(Number(input.trackEnd))) trackEnd = Number(input.trackEnd);
    for (var i = 0; i < input.entries.length; i++) {
      var entry = normalizeStageLyricEntry(input.entries[i], i === activeLine ? 'current' : 'context');
      if (entry) entries.push(entry);
    }
    if (Array.isArray(input.trackEntries) && input.trackEntries.length) {
      trackEntries = [];
      for (var ti = 0; ti < input.trackEntries.length; ti++) {
        var trackEntry = normalizeStageLyricEntry(input.trackEntries[ti], 'context');
        if (trackEntry) trackEntries.push(trackEntry);
      }
      if (!trackEntries.length) trackEntries = null;
    }
    activeLine = Math.max(0, Math.min(entries.length - 1, activeLine));
    key = input.key || '';
  } else {
    var text = normalizeStageLyricText(input);
    if (text) entries.push({ text: text, role: 'current', alpha: 1, scale: 1 });
  }
  if (!entries.length) return null;
  var active = entries[activeLine] || entries[0];
  if (!key) key = mode + '|' + activeLine + '|' + entries.map(function (entry) { return entry.role + ':' + entry.text; }).join('\n');
  return {
    mode: mode,
    key: key,
    entries: entries,
    activeLine: activeLine,
    contextLayer: contextLayer,
    activeLayer: activeLayer,
    trackIndex: trackIndex,
    trackKey: trackKey,
    trackEntries: trackEntries,
    trackStart: trackStart,
    trackEnd: trackEnd,
    trackLightweight: trackLightweight,
    trackTextOnly: trackTextOnly,
    text: active && active.text || entries[0].text,
    combinedText: entries.map(function (entry) { return entry.text; }).join(' / ')
  };
}

function cloneStageLyricEntryForLayer(entry, overrides) {
  entry = entry || {};
  var copy = {
    text: entry.text,
    role: entry.role,
    alpha: entry.alpha,
    scale: entry.scale,
    weight: entry.weight,
    lineOffset: entry.lineOffset,
    translation: entry.translation,
    translationLine: entry.translationLine,
    parentRole: entry.parentRole,
    parentIndex: entry.parentIndex,
    lineIndex: entry.lineIndex,
    virtualIndex: entry.virtualIndex
  };
  overrides = overrides || {};
  for (var key in overrides) copy[key] = overrides[key];
  return copy;
}

function activeStageLyricPayload(payload) {
  payload = normalizeStageLyricPayload(payload);
  if (!payload) return null;
  var active = payload.entries[payload.activeLine] || payload.entries[0];
  if (!active) return null;
  var entries = [];
  if (payload.entries.length > 1) {
    for (var i = 0; i < payload.entries.length; i++) {
      var entry = payload.entries[i];
      entries.push(cloneStageLyricEntryForLayer(entry, {
        role: i === payload.activeLine ? 'current' : (entry.role || 'context'),
        alpha: i === payload.activeLine ? 1 : 0,
        scale: i === payload.activeLine ? 1 : (entry.scale || 0.86)
      }));
    }
  } else {
    entries = [cloneStageLyricEntryForLayer(active, { role: 'current', alpha: 1, scale: 1 })];
  }
  return {
    mode: payload.mode,
    key: payload.key + '|active',
    activeLine: payload.entries.length > 1 ? payload.activeLine : 0,
    activeLayer: true,
    entries: entries
  };
}

function rowBaseStageLyricPayload(payload) {
  payload = normalizeStageLyricPayload(payload);
  if (!payload || !payload.entries || !payload.entries.length) return null;
  var active = payload.entries[payload.activeLine] || payload.entries[0];
  if (active && active.translationLine) {
    for (var i = payload.activeLine - 1; i >= 0; i--) {
      if (payload.entries[i] && !payload.entries[i].translationLine) {
        active = payload.entries[i];
        break;
      }
    }
  }
  if (!active || active.translationLine) {
    for (var j = 0; j < payload.entries.length; j++) {
      if (payload.entries[j] && !payload.entries[j].translationLine) {
        active = payload.entries[j];
        break;
      }
    }
  }
  if (!active) return null;
  return {
    mode: 'single',
    key: (payload.key || '') + '|row-base',
    activeLine: 0,
    entries: [cloneStageLyricEntryForLayer(active, {
      role: 'current',
      alpha: 1,
      scale: 1,
      lineOffset: 0,
      translationLine: false,
      parentRole: '',
      parentIndex: undefined,
      virtualIndex: 0
    })]
  };
}

function contextStageLyricPayload(payload) {
  payload = normalizeStageLyricPayload(payload);
  if (!payload || !payload.entries || payload.entries.length < 2) return null;
  var entries = [];
  var hasContext = false;
  for (var i = 0; i < payload.entries.length; i++) {
    var entry = payload.entries[i];
    if (i === payload.activeLine) {
      entries.push(cloneStageLyricEntryForLayer(entry, { alpha: 0 }));
      continue;
    }
    hasContext = true;
    if (entry.translationLine) {
      entries.push(cloneStageLyricEntryForLayer(entry, {
        alpha: clampRange(entry.alpha == null ? lyricContextOpacityValue() * 0.58 : entry.alpha, 0, 0.72),
        scale: clampRange(entry.scale == null ? lyricTranslationScaleValue() * 0.88 : entry.scale, 0.42, 1.12),
        weight: entry.weight == null ? 650 : entry.weight,
        lineOffset: entry.lineOffset == null ? -0.20 : entry.lineOffset
      }));
      continue;
    }
    entries.push(cloneStageLyricEntryForLayer(entry, {
      alpha: clampRange(entry.alpha == null ? lyricContextOpacityValue() : entry.alpha, 0, 1),
      scale: clampRange(entry.scale == null ? 0.86 : entry.scale, 0.72, 0.98)
    }));
  }
  if (!hasContext) return null;
  return {
    mode: payload.mode,
    key: payload.key + '|context',
    activeLine: payload.activeLine,
    contextLayer: true,
    entries: entries
  };
}

/* ===== END UPSTREAM 09-lyrics-payloads.js ===== */


/* ===== BEGIN UPSTREAM 10-lyrics-mask-textures.js ===== */
function applyLyricVerticalEdgeFade(ctx, W, H, strength, activeLine, lineCount) {
  strength = clampRange(Number(strength) || 0, 0, 1);
  if (!strength || lineCount < 2) return;
  var topBand = clampRange(0.08 + strength * 0.16, 0.06, 0.26);
  var bottomBand = clampRange(0.08 + strength * 0.18, 0.06, 0.28);
  var midBoost = activeLine > 0 && activeLine < lineCount - 1 ? 0.018 * strength : 0;
  ctx.save();
  ctx.globalCompositeOperation = 'destination-in';
  var fade = ctx.createLinearGradient(0, 0, 0, H);
  fade.addColorStop(0, 'rgba(255,255,255,0)');
  fade.addColorStop(topBand * 0.45, 'rgba(255,255,255,' + (0.34 + strength * 0.20).toFixed(3) + ')');
  fade.addColorStop(topBand + midBoost, 'rgba(255,255,255,1)');
  fade.addColorStop(1 - bottomBand - midBoost, 'rgba(255,255,255,1)');
  fade.addColorStop(1 - bottomBand * 0.45, 'rgba(255,255,255,' + (0.34 + strength * 0.20).toFixed(3) + ')');
  fade.addColorStop(1, 'rgba(255,255,255,0)');
  ctx.fillStyle = fade;
  ctx.fillRect(0, 0, W, H);
  ctx.restore();
}

function configureLyricTextureSampling(texture) {
  if (!texture) return texture;
  var image = texture.image || {};
  var width = Math.max(1, Math.round(Number(image.width) || 1));
  var height = Math.max(1, Math.round(Number(image.height) || 1));
  var isPowerOfTwo = function (value) { return value > 0 && (value & (value - 1)) === 0; };
  var webgl2 = !!(renderer && renderer.capabilities && renderer.capabilities.isWebGL2);
  var mipmapsAllowed = webgl2 || (isPowerOfTwo(width) && isPowerOfTwo(height));
  var maxAnisotropy = renderer && renderer.capabilities && renderer.capabilities.getMaxAnisotropy
    ? Math.max(1, Number(renderer.capabilities.getMaxAnisotropy()) || 1) : 1;
  var profile = typeof runtimeHardwareProfile !== 'undefined' ? runtimeHardwareProfile : null;
  var anisotropyBudget = profile && profile.lowSpec ? 4 : (profile && profile.balancedSpec ? 8 : 16);
  texture.magFilter = THREE.LinearFilter;
  texture.minFilter = mipmapsAllowed && THREE.LinearMipmapLinearFilter != null
    ? THREE.LinearMipmapLinearFilter : THREE.LinearFilter;
  texture.generateMipmaps = mipmapsAllowed;
  texture.anisotropy = Math.min(anisotropyBudget, maxAnisotropy);
  texture.needsUpdate = true;
  texture.userData = texture.userData || {};
  texture.userData.__mineradioLyricMipmapped = mipmapsAllowed;
  return texture;
}

function beginLyricMaskLayoutBuild(input, layoutOverride) {
  layoutOverride = layoutOverride || {};
  var payload = normalizeStageLyricPayload(input);
  if (!payload) payload = { entries: [{ text: '', role: 'current', alpha: 1, scale: 1 }], activeLine: 0, text: '', combinedText: '' };
  var baseCanvasW = 2048;
  var rendererMaxTexture = renderer && renderer.capabilities && renderer.capabilities.maxTextureSize ? renderer.capabilities.maxTextureSize : 4096;
  var maxCanvasW = Math.max(baseCanvasW, Math.min(6144, rendererMaxTexture || 4096));
  var entries = payload && payload.entries && payload.entries.length ? payload.entries : [{ text: '', role: 'current', alpha: 1, scale: 1 }];
  var desiredLines = Math.max(1, entries.length);
  var H = desiredLines > 9 ? 1344 : (desiredLines > 8 ? 1216 : (desiredLines > 7 ? 1088 : (desiredLines > 6 ? 960 : (desiredLines > 5 ? 832 : (desiredLines > 4 ? 704 : (desiredLines > 3 ? 608 : (desiredLines > 2 ? 512 : 384)))))));
  var measureCanvas = document.createElement('canvas');
  var ctx = measureCanvas.getContext('2d');
  var maxLines = Math.max(STAGE_LYRIC_MAX_LINES, entries.length);
  var lockedFontSize = Number(layoutOverride.fontSize);
  var lines = entries.map(function (entry) { return entry.text; });
  var activeLine = Math.max(0, Math.min(lines.length - 1, payload.activeLine || 0));
  var fitMeasureIndexes = [];
  for (var fi = 0; fi < entries.length; fi++) {
    var fitAlpha = entries[fi] && entries[fi].alpha == null ? 1 : Number(entries[fi] && entries[fi].alpha);
    if (payload.activeLayer) {
      if (fi === activeLine) fitMeasureIndexes.push(fi);
    } else if (!isFinite(fitAlpha) || fitAlpha > 0.001) {
      fitMeasureIndexes.push(fi);
    }
  }
  if (!fitMeasureIndexes.length) fitMeasureIndexes.push(activeLine);
  return {
    payload: payload,
    layoutOverride: layoutOverride,
    baseCanvasW: baseCanvasW,
    maxCanvasW: maxCanvasW,
    entries: entries,
    lines: lines,
    activeLine: activeLine,
    canvasHeight: H,
    ctx: ctx,
    maxLines: maxLines,
    lockedFontSize: lockedFontSize,
    fitMeasureIndexes: fitMeasureIndexes,
    layoutMeasureBaseSize: 128,
    layoutBaseWidthCache: {},
    measureCursor: 0,
    completedPhases: 0,
    totalPhases: fitMeasureIndexes.length + 1,
    lastPhase: '',
    result: null,
    done: false
  };
}

function lyricMaskLayoutCacheKey(text, weight) {
  return lyricEntryWeight({ weight: weight }) + '|' + String(text || '');
}

function measureLyricMaskLayoutBaseEntry(state, index) {
  var entry = state.entries[index] || {};
  var text = state.lines[index] || '';
  var weight = lyricEntryWeight(entry);
  var cacheKey = lyricMaskLayoutCacheKey(text, weight);
  var baseWidth = state.layoutBaseWidthCache[cacheKey];
  if (!isFinite(baseWidth)) {
    baseWidth = lyricMeasureTextAtSize(state.ctx, text, state.layoutMeasureBaseSize, weight);
    state.layoutBaseWidthCache[cacheKey] = baseWidth;
  }
  return baseWidth;
}

function scaledLyricMaskLayoutWidth(state, index, size) {
  var entry = state.entries[index] || {};
  var cacheKey = lyricMaskLayoutCacheKey(state.lines[index] || '', lyricEntryWeight(entry));
  var baseWidth = state.layoutBaseWidthCache[cacheKey];
  if (!isFinite(baseWidth)) baseWidth = measureLyricMaskLayoutBaseEntry(state, index);
  return baseWidth * (Math.max(0.01, Number(size) || state.layoutMeasureBaseSize) * (entry.scale || 1) / state.layoutMeasureBaseSize);
}

function finishLyricMaskLayoutBuild(state) {
  if (!state || !state.done) return null;
  return state.result;
}

function finalizeLyricMaskLayoutBuild(state) {
  var layoutOverride = state.layoutOverride;
  var payload = state.payload;
  var entries = state.entries;
  var lines = state.lines;
  var activeLine = state.activeLine;
  var fitMeasureIndexes = state.fitMeasureIndexes;
  var baseCanvasW = state.baseCanvasW;
  var maxCanvasW = state.maxCanvasW;
  var H = state.canvasHeight;
  var ctx = state.ctx;
  var maxWidth = baseCanvasW - 88;
  var fontSize = isFinite(state.lockedFontSize) && state.lockedFontSize > 0 ? clampRange(state.lockedFontSize, 42, 160) : 128;
  var widest = 1;
  function measureWidestAtSize(size) {
    var measured = 1;
    for (var li = 0; li < fitMeasureIndexes.length; li++) {
      measured = Math.max(measured, scaledLyricMaskLayoutWidth(state, fitMeasureIndexes[li], size));
    }
    return measured;
  }
  function lyricMaskLayoutFits(size, measuredWidth) {
    var testLineHeight = size * (lines.length > 1 ? 0.98 : 1.0) * lyricLineHeightFactor();
    var testBlockH = size + (lines.length - 1) * testLineHeight;
    return measuredWidth <= maxWidth && testBlockH <= H - 76;
  }
  if (!isFinite(state.lockedFontSize) || state.lockedFontSize <= 0) {
    var minFont = state.maxLines > 2 ? 46 : 42;
    var fitBaseSize = 128;
    var minimumStepFont = fitBaseSize;
    while (minimumStepFont > minFont) minimumStepFont -= 4;
    var baseWidest = measureWidestAtSize(fitBaseSize);
    var baseLineHeight = fitBaseSize * (lines.length > 1 ? 0.98 : 1.0) * lyricLineHeightFactor();
    var baseBlockH = fitBaseSize + (lines.length - 1) * baseLineHeight;
    var fitRatio = Math.min(1, maxWidth / Math.max(1, baseWidest), (H - 76) / Math.max(1, baseBlockH));
    var estimatedFont = Math.floor((fitBaseSize * Math.max(0.01, fitRatio)) / 4) * 4;
    fontSize = Math.max(minimumStepFont, Math.min(fitBaseSize, estimatedFont || minimumStepFont));
    widest = measureWidestAtSize(fontSize);
    while (fontSize + 4 <= fitBaseSize) {
      var nextFontSize = fontSize + 4;
      var nextWidest = measureWidestAtSize(nextFontSize);
      if (!lyricMaskLayoutFits(nextFontSize, nextWidest)) break;
      fontSize = nextFontSize;
      widest = nextWidest;
    }
    while (fontSize > minimumStepFont && !lyricMaskLayoutFits(fontSize, widest)) {
      fontSize -= 4;
      widest = measureWidestAtSize(fontSize);
    }
  }
  ctx.font = lyricFontCss(fontSize);
  widest = 1;
  var widestMeasureIndex = fitMeasureIndexes[0];
  for (var mi = 0; mi < fitMeasureIndexes.length; mi++) {
    var measureIndex = fitMeasureIndexes[mi];
    var measuredLineWidth = scaledLyricMaskLayoutWidth(state, measureIndex, fontSize);
    if (measuredLineWidth > widest) {
      widest = measuredLineWidth;
      widestMeasureIndex = measureIndex;
    }
  }
  var widestEntry = entries[widestMeasureIndex] || {};
  widest = Math.max(1, lyricMeasureTextAtSize(ctx, lines[widestMeasureIndex] || '', fontSize * (widestEntry.scale || 1), lyricEntryWeight(widestEntry)));
  var canvasWidthPad = Math.max(220, fontSize * 2.2);
  var neededCanvasW = Math.ceil(Math.min(maxCanvasW, Math.max(baseCanvasW, widest + canvasWidthPad)));
  var W = neededCanvasW;
  var drawMaxWidth = W - 48;
  ctx.font = lyricFontCss(fontSize);
  var width = Math.min(drawMaxWidth, widest);
  var fitScaleX = widest > drawMaxWidth ? Math.max(0.01, drawMaxWidth / widest) : 1;
  if (fitScaleX < 1) width = Math.min(drawMaxWidth, widest * fitScaleX);
  var lockedLineHeight = Number(layoutOverride.lineHeight);
  var lineHeight = isFinite(lockedLineHeight) && lockedLineHeight > 0
    ? lockedLineHeight
    : fontSize * (lines.length > 1 ? 0.98 : 1.0) * lyricLineHeightFactor() * (lines.length > 1 ? lyricContextSpreadValue() : 1);
  var activeEntry = entries[activeLine] || {};
  var activeTextWidth = activeLine === widestMeasureIndex
    ? widest
    : Math.max(1, lyricMeasureTextAtSize(ctx, lines[activeLine] || '', fontSize * (activeEntry.scale || 1), lyricEntryWeight(activeEntry)));
  var activeWidth = Math.min(drawMaxWidth, activeTextWidth * fitScaleX);
  var blockH = fontSize + (lines.length - 1) * lineHeight;
  var activeBaseline = H / 2 + fontSize * 0.36;
  var y0 = activeBaseline - activeLine * lineHeight;
  var blockTop = y0 - fontSize * 0.84;
  var blockBottom = y0 + (lines.length - 1) * lineHeight + fontSize * 0.24;
  var padY = 22;
  if (blockTop < padY) y0 += padY - blockTop;
  if (blockBottom > H - padY) y0 -= blockBottom - (H - padY);
  state.result = {
    payload: payload,
    entries: entries,
    lines: lines,
    activeLine: activeLine,
    canvasWidth: W,
    canvasHeight: H,
    fontSize: fontSize,
    lineHeight: lineHeight,
    fitScaleX: fitScaleX,
    textWidth: width,
    activeTextWidth: activeWidth,
    textHeight: blockH,
    lineY0: y0,
    textMin: (W / 2 - activeWidth / 2) / W,
    textMax: (W / 2 + activeWidth / 2) / W
  };
  state.done = true;
  state.lastPhase = 'finalize';
  state.completedPhases += 1;
  return state.result;
}

function stepLyricMaskLayoutBuild(state, maxEntries) {
  if (!state || state.done) return true;
  var limit = Math.max(1, Number(maxEntries) || 1);
  var measured = 0;
  while (state.measureCursor < state.fitMeasureIndexes.length && measured < limit) {
    measureLyricMaskLayoutBaseEntry(state, state.fitMeasureIndexes[state.measureCursor]);
    state.measureCursor += 1;
    state.completedPhases += 1;
    state.lastPhase = 'entry';
    measured += 1;
  }
  if (measured > 0) return false;
  finalizeLyricMaskLayoutBuild(state);
  return true;
}

function measureLyricMaskLayout(input, layoutOverride) {
  var state = beginLyricMaskLayoutBuild(input, layoutOverride);
  while (!stepLyricMaskLayoutBuild(state, 1024)) { /* synchronous compatibility path */ }
  return finishLyricMaskLayoutBuild(state);
}

function lyricMaskLayoutMetricsFromLayout(layout) {
  var payload = layout.payload;
  return {
    texture: null,
    width: layout.canvasWidth,
    height: layout.canvasHeight,
    textWidth: layout.textWidth,
    activeTextWidth: layout.activeTextWidth,
    textHeight: layout.textHeight,
    fontSize: layout.fontSize,
    lineHeight: layout.lineHeight,
    lineY0: layout.lineY0,
    lineCount: layout.lines.length,
    lines: layout.lines,
    entries: layout.entries,
    activeLine: layout.activeLine,
    contextLayer: payload.contextLayer,
    activeLayer: payload.activeLayer,
    fitScaleX: layout.fitScaleX,
    textMin: layout.textMin,
    textMax: layout.textMax
  };
}

function beginLyricMaskLayoutMetricsBuild(input, layoutOverride) {
  return beginLyricMaskLayoutBuild(input, layoutOverride);
}

function stepLyricMaskLayoutMetricsBuild(state, maxEntries) {
  return stepLyricMaskLayoutBuild(state, maxEntries);
}

function finishLyricMaskLayoutMetricsBuild(state) {
  var layout = finishLyricMaskLayoutBuild(state);
  return layout ? lyricMaskLayoutMetricsFromLayout(layout) : null;
}

function makeLyricMaskLayoutMetrics(input, layoutOverride) {
  var state = beginLyricMaskLayoutMetricsBuild(input, layoutOverride);
  while (!stepLyricMaskLayoutMetricsBuild(state, 1024)) { /* synchronous compatibility path */ }
  return finishLyricMaskLayoutMetricsBuild(state);
}

function lyricStableHash(text) {
  text = String(text == null ? '' : text);
  var hash = 2166136261;
  for (var i = 0; i < text.length; i++) {
    hash ^= text.charCodeAt(i);
    hash = Math.imul(hash, 16777619);
  }
  return hash >>> 0;
}

function lyricSeededRandom(seed) {
  var state = (Number(seed) >>> 0) || 0x6d2b79f5;
  return function () {
    state += 0x6d2b79f5;
    var value = state;
    value = Math.imul(value ^ (value >>> 15), value | 1);
    value ^= value + Math.imul(value ^ (value >>> 7), value | 61);
    return ((value ^ (value >>> 14)) >>> 0) / 4294967296;
  };
}

function lyricMaskStoneSeed(lines, entries, fontSize) {
  var signature = (lines || []).join('\u241e') + '|' + Math.round(Number(fontSize) || 0) + '|';
  for (var i = 0; i < (entries || []).length; i++) {
    var entry = entries[i] || {};
    signature += (entry.translationLine ? 't' : 'p') + ':' + lyricEntryWeight(entry) + ':' + Math.round((Number(entry.scale) || 1) * 1000) + '|';
  }
  return lyricStableHash(signature);
}

function makeLyricMask(input, layoutOverride) {
  var layout = measureLyricMaskLayout(input, layoutOverride);
  var payload = layout.payload;
  var entries = layout.entries;
  var lines = layout.lines;
  var activeLine = layout.activeLine;
  var W = layout.canvasWidth;
  var H = layout.canvasHeight;
  var fontSize = layout.fontSize;
  var lineHeight = layout.lineHeight;
  var fitScaleX = layout.fitScaleX;
  var width = layout.textWidth;
  var activeWidth = layout.activeTextWidth;
  var blockH = layout.textHeight;
  var y0 = layout.lineY0;
  var canvas = document.createElement('canvas');
  canvas.width = W; canvas.height = H;
  var ctx = canvas.getContext('2d');
  var x = W / 2;
  ctx.clearRect(0, 0, W, H);
  ctx.textAlign = 'center';
  ctx.textBaseline = 'alphabetic';
  ctx.fillStyle = '#fff';
  for (var di = 0; di < lines.length; di++) {
    var entry = entries[di] || {};
    var lineFontSize = fontSize * (entry.scale || 1);
    ctx.globalAlpha = entry.alpha == null ? 1 : entry.alpha;
    var lineY = y0 + di * lineHeight + lyricEntryLineOffset(entry) * lineHeight;
    ctx.font = lyricFontCss(lineFontSize, lyricEntryWeight(entry));
    if (fitScaleX < 1) {
      ctx.save();
      ctx.translate(x, 0);
      ctx.scale(fitScaleX, 1);
      lyricFillText(ctx, lines[di], 0, lineY, lineFontSize);
      ctx.restore();
    } else {
      lyricFillText(ctx, lines[di], x, lineY, lineFontSize);
    }
  }
  ctx.globalAlpha = 1;
  ctx.font = lyricFontCss(fontSize);
  var stoneSeed = lyricMaskStoneSeed(lines, entries, fontSize);
  applyStonePrintTexture(ctx, W, H, fontSize, lyricSeededRandom(stoneSeed));
  applyLyricVerticalEdgeFade(ctx, W, H, lyricEdgeFadeValue() * (payload.contextLayer ? 1.15 : 0.74), activeLine, lines.length);
  var tex = new THREE.CanvasTexture(canvas);
  tex.userData = tex.userData || {};
  tex.userData.__mineradioLyricOwned = true;
  configureLyricTextureSampling(tex);
  return { texture: tex, width: W, height: H, textWidth: width, activeTextWidth: activeWidth, textHeight: blockH, fontSize: fontSize, lineHeight: lineHeight, lineY0: y0, lineCount: lines.length, lines: lines, entries: entries, activeLine: activeLine, contextLayer: payload.contextLayer, activeLayer: payload.activeLayer, fitScaleX: fitScaleX, textMin: layout.textMin, textMax: layout.textMax, stoneSeed: stoneSeed };
}

function lyricTextureClarityScale() {
  if (typeof normalizeLyricTextureClarity === 'function') return normalizeLyricTextureClarity(fx && fx.lyricTextureClarity);
  var value = Number(fx && fx.lyricTextureClarity);
  if (!isFinite(value)) return 1;
  if (Math.abs(value - 1.25) < 0.001) return 2;
  if (Math.abs(value - 1.5) < 0.001) return 4;
  return clampRange(Math.round(value), 1, 4);
}

function lyricRowTextureWidthBudget() {
  var canvasWidth = renderer && renderer.domElement ? Number(renderer.domElement.width) : 0;
  if (!isFinite(canvasWidth) || canvasWidth <= 0) {
    var dpr = typeof window !== 'undefined' ? Math.max(1, Number(window.devicePixelRatio) || 1) : 1;
    canvasWidth = (typeof window !== 'undefined' ? Math.max(1, Number(window.innerWidth) || 1280) : 1280) * dpr;
  }
  var budget = Math.ceil(clampRange(canvasWidth, 1024, 3072) / 64) * 64;
  var profile = typeof runtimeHardwareProfile !== 'undefined' ? runtimeHardwareProfile : null;
  if (profile && profile.lowSpec) budget = Math.min(budget, 1024);
  else if (profile && profile.balancedSpec) budget = Math.min(budget, 1536);
  var rendererMaxTexture = renderer && renderer.capabilities ? Number(renderer.capabilities.maxTextureSize) : 0;
  if (isFinite(rendererMaxTexture) && rendererMaxTexture > 0) budget = Math.min(budget, rendererMaxTexture);
  return Math.max(768, Math.round(budget));
}

function lyricQualityPoolBudgetBytes(tier) {
  tier = clampRange(Math.round(Number(tier) || 1), 1, 4);
  if (tier <= 1) return 0;
  var profile = typeof runtimeHardwareProfile !== 'undefined' ? runtimeHardwareProfile : null;
  var mib = tier === 2 ? 64 : (tier === 3 ? 128 : 192);
  if (profile && profile.lowSpec) mib = tier === 2 ? 32 : (tier === 3 ? 64 : 96);
  else if (profile && profile.balancedSpec) mib = tier === 2 ? 48 : (tier === 3 ? 96 : 144);
  return mib * 1024 * 1024;
}

function lyricQualityMaxResidentRows() {
  var profile = typeof runtimeHardwareProfile !== 'undefined' ? runtimeHardwareProfile : null;
  return profile && profile.lowSpec ? 4 : (profile && profile.balancedSpec ? 6 : 8);
}

function lyricQualityTargetMetrics(mask, tier) {
  if (!mask) return null;
  tier = clampRange(Math.round(Number(tier) || 1), 1, 4);
  if (tier <= 1) return null;
  var logicalW = Math.max(1, Number(mask.logicalWidth) || Number(mask.width) || 1);
  var logicalH = Math.max(1, Number(mask.logicalHeight) || Number(mask.height) || 1);
  var baseW = Math.max(1, Number(mask.width) || logicalW);
  var baseScale = baseW / logicalW;
  var scale = baseScale * tier;
  var rendererMax = renderer && renderer.capabilities ? Number(renderer.capabilities.maxTextureSize) : 0;
  var maxDimension = Math.min(6144, isFinite(rendererMax) && rendererMax > 0 ? rendererMax : 4096);
  scale = Math.min(scale, maxDimension / logicalW, maxDimension / logicalH);
  var width = Math.max(1, Math.floor(logicalW * scale));
  var height = Math.max(1, Math.floor(logicalH * scale));
  var poolBudget = lyricQualityPoolBudgetBytes(tier);
  var itemBudget = Math.min(64 * 1024 * 1024, poolBudget * 0.55);
  var bytes = Math.ceil(width * height * 8.8);
  if (itemBudget > 0 && bytes > itemBudget) {
    scale *= Math.sqrt(itemBudget / bytes);
    width = Math.max(1, Math.floor(logicalW * scale));
    height = Math.max(1, Math.floor(logicalH * scale));
    bytes = Math.ceil(width * height * 8.8);
  }
  if (width <= baseW + 8 || height <= Math.max(1, Number(mask.height) || logicalH) + 4) return null;
  return { tier: tier, scale: scale, width: width, height: height, bytes: bytes, logicalWidth: logicalW, logicalHeight: logicalH };
}

function makeLyricQualityTexture(mask, tier) {
  var target = lyricQualityTargetMetrics(mask, tier);
  if (!target) return null;
  var lines = Array.isArray(mask.lines) && mask.lines.length ? mask.lines : [''];
  var entries = Array.isArray(mask.entries) ? mask.entries : [];
  var logicalW = target.logicalWidth;
  var logicalH = target.logicalHeight;
  var fontSize = Math.max(1, Number(mask.logicalFontSize) || (Number(mask.fontSize) || 128) / Math.max(0.01, Number(mask.rasterScale) || 1));
  var lineHeight = Math.max(1, Number(mask.logicalLineHeight) || (Number(mask.lineHeight) || fontSize) / Math.max(0.01, Number(mask.rasterScale) || 1));
  var lineY0 = isFinite(Number(mask.logicalLineY0)) ? Number(mask.logicalLineY0) : (Number(mask.lineY0) || logicalH / 2 + fontSize * 0.36) / Math.max(0.01, Number(mask.rasterScale) || 1);
  var fitScaleX = Number(mask.fitScaleX) || 1;
  var activeLine = Math.max(0, Math.min(lines.length - 1, Number(mask.activeLine) || 0));
  var canvas = document.createElement('canvas');
  canvas.width = target.width;
  canvas.height = target.height;
  var ctx = canvas.getContext('2d');
  ctx.clearRect(0, 0, canvas.width, canvas.height);
  ctx.setTransform(target.scale, 0, 0, target.scale, 0, 0);
  ctx.textAlign = 'center';
  ctx.textBaseline = 'alphabetic';
  ctx.fillStyle = '#fff';
  for (var i = 0; i < lines.length; i++) {
    var entry = entries[i] || {};
    var lineFontSize = fontSize * (entry.scale || 1);
    var lineY = lineY0 + i * lineHeight + lyricEntryLineOffset(entry) * lineHeight;
    ctx.globalAlpha = entry.alpha == null ? 1 : entry.alpha;
    ctx.font = lyricFontCss(lineFontSize, lyricEntryWeight(entry));
    if (fitScaleX < 1) {
      ctx.save();
      ctx.translate(logicalW / 2, 0);
      ctx.scale(fitScaleX, 1);
      lyricFillText(ctx, lines[i], 0, lineY, lineFontSize);
      ctx.restore();
    } else {
      lyricFillText(ctx, lines[i], logicalW / 2, lineY, lineFontSize);
    }
  }
  ctx.globalAlpha = 1;
  var stoneSeed = Number(mask.stoneSeed) || lyricMaskStoneSeed(lines, entries, fontSize);
  applyStonePrintTexture(ctx, logicalW, logicalH, fontSize, lyricSeededRandom(stoneSeed));
  applyLyricVerticalEdgeFade(ctx, logicalW, logicalH, lyricEdgeFadeValue() * (mask.contextLayer ? 1.15 : 0.74), activeLine, lines.length);
  ctx.setTransform(1, 0, 0, 1, 0, 0);
  var texture = new THREE.CanvasTexture(canvas);
  texture.userData = texture.userData || {};
  texture.userData.__mineradioLyricOwned = true;
  texture.userData.__mineradioLyricQuality = true;
  texture.userData.__mineradioLyricQualityBytes = target.bytes;
  configureLyricTextureSampling(texture);
  return { texture: texture, tier: target.tier, width: target.width, height: target.height, bytes: target.bytes, key: target.tier + 'x|' + target.width + 'x' + target.height + '|' + stoneSeed };
}

function lyricGlowTextureWidthBudget() {
  var canvasWidth = renderer && renderer.domElement ? Number(renderer.domElement.width) : 0;
  if (!isFinite(canvasWidth) || canvasWidth <= 0) {
    var dpr = typeof window !== 'undefined' ? Math.max(1, Number(window.devicePixelRatio) || 1) : 1;
    canvasWidth = (typeof window !== 'undefined' ? Math.max(1, Number(window.innerWidth) || 1280) : 1280) * dpr;
  }
  var profile = typeof runtimeHardwareProfile !== 'undefined' ? runtimeHardwareProfile : null;
  var qualityScale = profile && profile.lowSpec ? 1.00 : (profile && profile.balancedSpec ? 1.12 : 1.25);
  var minimum = profile && profile.lowSpec ? 1536 : (profile && profile.balancedSpec ? 1792 : 2048);
  var maximum = profile && profile.lowSpec ? 2048 : (profile && profile.balancedSpec ? 2560 : 3072);
  var budget = Math.ceil(clampRange(canvasWidth * qualityScale, minimum, maximum) / 64) * 64;
  var rendererMaxTexture = renderer && renderer.capabilities ? Number(renderer.capabilities.maxTextureSize) : 0;
  if (isFinite(rendererMaxTexture) && rendererMaxTexture > 0) budget = Math.min(budget, rendererMaxTexture);
  return Math.max(1024, Math.round(budget));
}

function lyricGlowRasterMetrics(mask) {
  mask = mask || {};
  var sourceScale = clampRange(Number(mask.rasterScale) || 1, 0.01, 1);
  var logicalFontSize = Math.max(1, Number(mask.logicalFontSize) || (Number(mask.fontSize) || 128) / sourceScale);
  var logicalTextWidth = Math.max(1, Number(mask.logicalActiveTextWidth) || Number(mask.logicalTextWidth) || (Number(mask.activeTextWidth) || Number(mask.textWidth) || 1) / sourceScale);
  var logicalLineHeight = Math.max(1, Number(mask.logicalLineHeight) || (Number(mask.lineHeight) || logicalFontSize * lyricLineHeightFactor()) / sourceScale);
  var logicalPadX = Math.max(160, logicalFontSize * 1.45);
  var logicalGlowWidth = logicalTextWidth + logicalPadX * 2;
  var widthBudget = lyricGlowTextureWidthBudget();
  var profile = typeof runtimeHardwareProfile !== 'undefined' ? runtimeHardwareProfile : null;
  // The main text can safely use the low-memory row budget, but a glow made
  // from a 20-40 px glyph raster exposes every glyph as a scalloped light
  // blob when it is expanded back to the logical long-line plane.  Keep the
  // visible glow near screen resolution without restoring every row to 6K.
  var minimumRasterFont = profile && profile.lowSpec ? 64 : (profile && profile.balancedSpec ? 72 : 80);
  var budgetScale = widthBudget / Math.max(1, logicalGlowWidth);
  var fontScale = minimumRasterFont / logicalFontSize;
  var scale = clampRange(Math.max(sourceScale, budgetScale, fontScale), 0.01, 1);
  return {
    scale: scale,
    fontSize: logicalFontSize * scale,
    textWidth: logicalTextWidth * scale,
    lineHeight: logicalLineHeight * scale,
    widthBudget: widthBudget,
    sourceScale: sourceScale
  };
}

function compactLyricLineMaskTexture(mask) {
  if (!mask || !mask.texture || !mask.texture.image) return mask;
  var sourceCanvas = mask.texture.image;
  var sourceWidth = Math.max(1, Number(sourceCanvas.width) || Number(mask.width) || 1);
  var sourceHeight = Math.max(1, Number(sourceCanvas.height) || Number(mask.height) || 1);
  // Raster compaction is only a GPU-memory optimization.  Preserve the
  // pre-compaction layout metrics so later resident rows never inherit an
  // already-downscaled font, and so wider anti-crop canvases do not make the
  // same 128 px lyric glyphs appear physically smaller in world space.
  if (!isFinite(Number(mask.logicalWidth)) || Number(mask.logicalWidth) <= 0) mask.logicalWidth = sourceWidth;
  if (!isFinite(Number(mask.logicalHeight)) || Number(mask.logicalHeight) <= 0) mask.logicalHeight = sourceHeight;
  if (!isFinite(Number(mask.logicalFontSize)) || Number(mask.logicalFontSize) <= 0) mask.logicalFontSize = Number(mask.fontSize) || 128;
  if (!isFinite(Number(mask.logicalLineHeight)) || Number(mask.logicalLineHeight) <= 0) mask.logicalLineHeight = Number(mask.lineHeight) || Number(mask.logicalFontSize) * 1.08;
  if (!isFinite(Number(mask.logicalLineY0))) mask.logicalLineY0 = Number(mask.lineY0) || 0;
  if (!isFinite(Number(mask.logicalTextWidth)) || Number(mask.logicalTextWidth) <= 0) mask.logicalTextWidth = Number(mask.textWidth) || sourceWidth;
  if (!isFinite(Number(mask.logicalActiveTextWidth)) || Number(mask.logicalActiveTextWidth) <= 0) mask.logicalActiveTextWidth = Number(mask.activeTextWidth) || Number(mask.logicalTextWidth);
  if (!isFinite(Number(mask.logicalTextHeight)) || Number(mask.logicalTextHeight) <= 0) mask.logicalTextHeight = Number(mask.textHeight) || Number(mask.logicalFontSize);
  var widthBudget = lyricRowTextureWidthBudget();
  if (sourceWidth <= widthBudget + 8) return mask;
  var scale = widthBudget / sourceWidth;
  var compactCanvas = document.createElement('canvas');
  compactCanvas.width = Math.max(1, Math.round(sourceWidth * scale));
  compactCanvas.height = Math.max(1, Math.round(sourceHeight * scale));
  var compactCtx = compactCanvas.getContext('2d');
  compactCtx.imageSmoothingEnabled = true;
  compactCtx.imageSmoothingQuality = 'high';
  compactCtx.drawImage(sourceCanvas, 0, 0, compactCanvas.width, compactCanvas.height);
  var compactTexture = new THREE.CanvasTexture(compactCanvas);
  compactTexture.userData = compactTexture.userData || {};
  compactTexture.userData.__mineradioLyricOwned = true;
  configureLyricTextureSampling(compactTexture);
  var originalTexture = mask.texture;
  originalTexture.userData = originalTexture.userData || {};
  originalTexture.userData.__mineradioDisposed = true;
  originalTexture.dispose();
  sourceCanvas.width = 1;
  sourceCanvas.height = 1;
  mask.texture = compactTexture;
  mask.width = compactCanvas.width;
  mask.height = compactCanvas.height;
  mask.textWidth *= scale;
  mask.activeTextWidth *= scale;
  mask.textHeight *= scale;
  mask.fontSize *= scale;
  mask.lineHeight *= scale;
  mask.lineY0 *= scale;
  mask.rasterScale = (Number(mask.rasterScale) || 1) * scale;
  return mask;
}

var LYRIC_READABILITY_BUILD_PHASES = 4;
var LYRIC_GLOW_BUILD_PHASES = 12;

function beginLyricReadabilityTextureBuild(mask) {
  var canvas = document.createElement('canvas');
  var W = mask && mask.width || 2048;
  var H = mask && mask.height || 384;
  var fontSize = mask && mask.fontSize || 128;
  var lines = mask && Array.isArray(mask.lines) && mask.lines.length ? mask.lines : [''];
  var entries = mask && Array.isArray(mask.entries) ? mask.entries : [];
  var lineHeight = mask && mask.lineHeight || fontSize * lyricLineHeightFactor();
  var fitScaleX = mask && mask.fitScaleX || 1;
  canvas.width = W; canvas.height = H;
  var ctx = canvas.getContext('2d');
  ctx.clearRect(0, 0, W, H);
  ctx.font = lyricFontCss(fontSize);
  ctx.textAlign = 'center';
  ctx.textBaseline = 'alphabetic';
  ctx.lineJoin = 'round';
  ctx.lineCap = 'round';
  ctx.miterLimit = 2;
  var activeLine = Math.max(0, Math.min(lines.length - 1, Number(mask && mask.activeLine) || 0));
  var hasLineY0 = mask && isFinite(Number(mask.lineY0));
  var y0 = hasLineY0 ? Number(mask.lineY0) : (H / 2 + fontSize * 0.36 - activeLine * lineHeight);
  return {
    mask: mask,
    canvas: canvas,
    ctx: ctx,
    W: W,
    H: H,
    fontSize: fontSize,
    lines: lines,
    entries: entries,
    lineHeight: lineHeight,
    fitScaleX: fitScaleX,
    activeLine: activeLine,
    y0: y0,
    pixelScale: clampRange(Number(mask && mask.rasterScale) || 1, 0.20, 1),
    phase: 0,
    lastPhase: '',
    texture: null,
    done: false
  };
}

function drawLyricReadabilityStrokeLines(state, dx, dy) {
  var ctx = state.ctx;
  for (var i = 0; i < state.lines.length; i++) {
    var entry = state.entries[i] || {};
    var lineFontSize = state.fontSize * (entry.scale || 1);
    var y = state.y0 + i * state.lineHeight + lyricEntryLineOffset(entry) * state.lineHeight + (dy || 0);
    var prevAlpha = ctx.globalAlpha;
    var prevLineWidth = ctx.lineWidth;
    var alpha = entry.alpha == null ? 1 : clampRange(Number(entry.alpha), entry.translationLine ? 0.10 : 0.22, 1);
    ctx.font = lyricFontCss(lineFontSize, lyricEntryWeight(entry));
    ctx.globalAlpha = prevAlpha * alpha * (entry.translationLine ? 0.62 : 1);
    if (entry.translationLine) ctx.lineWidth = Math.max(1.8 * state.pixelScale, prevLineWidth * 0.52);
    if (state.fitScaleX < 1) {
      ctx.save();
      ctx.translate(state.W / 2 + (dx || 0), 0);
      ctx.scale(state.fitScaleX, 1);
      lyricStrokeText(ctx, state.lines[i], 0, y, lineFontSize);
      ctx.restore();
    } else {
      lyricStrokeText(ctx, state.lines[i], state.W / 2 + (dx || 0), y, lineFontSize);
    }
    ctx.lineWidth = prevLineWidth;
    ctx.globalAlpha = prevAlpha;
  }
}

function stepLyricReadabilityTextureBuild(state) {
  if (!state || state.done) return true;
  var ctx = state.ctx;
  var fontSize = state.fontSize;
  var pixelScale = state.pixelScale;
  // Black/white readability layer: text-shaped only, no rectangular backing.
  if (state.phase === 0) {
    ctx.save();
    ctx.filter = 'blur(' + Math.max(1, 14 * pixelScale).toFixed(2) + 'px)';
    ctx.globalAlpha = 0.18;
    ctx.lineWidth = Math.max(18 * pixelScale, fontSize * 0.16);
    ctx.strokeStyle = 'rgba(0,0,0,1)';
    drawLyricReadabilityStrokeLines(state, 0, fontSize * 0.018);
    ctx.restore();
    state.phase = 1;
    state.lastPhase = 'shadow-wide';
    return false;
  }
  if (state.phase === 1) {
    ctx.save();
    ctx.filter = 'blur(' + Math.max(0.8, 5 * pixelScale).toFixed(2) + 'px)';
    ctx.globalAlpha = 0.32;
    ctx.lineWidth = Math.max(9 * pixelScale, fontSize * 0.075);
    ctx.strokeStyle = 'rgba(0,0,0,1)';
    drawLyricReadabilityStrokeLines(state, 0, fontSize * 0.012);
    ctx.restore();
    state.phase = 2;
    state.lastPhase = 'shadow-mid';
    return false;
  }
  if (state.phase === 2) {
    ctx.save();
    ctx.filter = 'blur(' + Math.max(0.7, 4 * pixelScale).toFixed(2) + 'px)';
    ctx.globalAlpha = 0.15;
    ctx.lineWidth = Math.max(9 * pixelScale, fontSize * 0.070);
    ctx.strokeStyle = 'rgba(255,255,255,1)';
    drawLyricReadabilityStrokeLines(state, 0, 0);
    ctx.restore();
    state.phase = 3;
    state.lastPhase = 'outline-wide';
    return false;
  }
  ctx.save();
  ctx.filter = 'blur(' + Math.max(0.45, 1.2 * pixelScale).toFixed(2) + 'px)';
  ctx.globalAlpha = 0.26;
  ctx.lineWidth = Math.max(3.2 * pixelScale, fontSize * 0.030);
  ctx.strokeStyle = 'rgba(255,255,255,1)';
  drawLyricReadabilityStrokeLines(state, 0, 0);
  ctx.restore();
  applyLyricVerticalEdgeFade(ctx, state.W, state.H, lyricEdgeFadeValue() * (state.mask && state.mask.contextLayer ? 1.08 : 0.62), state.activeLine, state.lines.length);
  var tex = new THREE.CanvasTexture(state.canvas);
  tex.userData = tex.userData || {};
  tex.userData.__mineradioLyricOwned = true;
  configureLyricTextureSampling(tex);
  state.texture = tex;
  state.phase = LYRIC_READABILITY_BUILD_PHASES;
  state.lastPhase = 'outline-fine';
  state.done = true;
  return true;
}

function finishLyricReadabilityTextureBuild(state) {
  if (!state) return null;
  while (!stepLyricReadabilityTextureBuild(state)) { /* synchronous compatibility path */ }
  return state.texture;
}

function makeLyricReadabilityTexture(mask) {
  return finishLyricReadabilityTextureBuild(beginLyricReadabilityTextureBuild(mask));
}

function beginLyricGlowTextureBuild(text, fontSize, textWidth, lines, lineHeight, fitScaleX, entries, activeLine, sourceMask, rasterScale) {
  text = String(text || '').replace(/\s+/g, ' ').trim();
  var drawLines = Array.isArray(lines) && lines.length ? lines : [text];
  entries = Array.isArray(entries) ? entries : [];
  var useMaskFrame = !!(sourceMask && isFinite(Number(sourceMask.width)) && isFinite(Number(sourceMask.height)));
  var canvas = document.createElement('canvas');
  var measureCanvas = document.createElement('canvas');
  var measureCtx = measureCanvas.getContext('2d');
  measureCtx.font = lyricFontCss(fontSize);
  fitScaleX = fitScaleX || 1;
  var measuredWidth = Math.max(1, textWidth || lyricMeasureTextAtSize(measureCtx, text, fontSize) * fitScaleX);
  for (var li = 0; li < drawLines.length; li++) {
    var lineFontSize = fontSize * ((entries[li] && entries[li].scale) || 1);
    measuredWidth = Math.max(measuredWidth, lyricMeasureTextAtSize(measureCtx, drawLines[li], lineFontSize, lyricEntryWeight(entries[li])) * fitScaleX);
  }
  var pixelScale = clampRange(Number(sourceMask && sourceMask.rasterScale) || Number(rasterScale) || 1, 0.20, 1);
  var padX = Math.max(160 * pixelScale, fontSize * 1.45);
  var padY = Math.max(86 * pixelScale, fontSize * 0.78);
  var lh = lineHeight || fontSize * 1.04;
  var blockH = fontSize + (drawLines.length - 1) * lh;
  activeLine = Math.max(0, Math.min(drawLines.length - 1, Number(activeLine) || 0));
  var W = useMaskFrame ? Math.round(sourceMask.width) : Math.ceil(measuredWidth + padX * 2);
  var H = useMaskFrame ? Math.round(sourceMask.height) : Math.ceil(blockH + padY * 2);
  canvas.width = W; canvas.height = H;
  var ctx = canvas.getContext('2d');
  ctx.clearRect(0, 0, W, H);
  ctx.textAlign = 'center';
  ctx.textBaseline = 'alphabetic';
  ctx.font = lyricFontCss(fontSize);
  var y0 = useMaskFrame && isFinite(Number(sourceMask.lineY0)) ? Number(sourceMask.lineY0) : (H / 2 + fontSize * 0.36 - activeLine * lh);
  return {
    text: text,
    fontSize: fontSize,
    drawLines: drawLines,
    entries: entries,
    useMaskFrame: useMaskFrame,
    sourceMask: sourceMask,
    canvas: canvas,
    ctx: ctx,
    W: W,
    H: H,
    measuredWidth: measuredWidth,
    lineHeight: lh,
    fitScaleX: fitScaleX,
    activeLine: activeLine,
    y0: y0,
    pixelScale: pixelScale,
    phase: 0,
    lastPhase: '',
    texture: null,
    done: false
  };
}

function drawLyricGlowText(state, dx, dy) {
  var ctx = state.ctx;
  for (var i = 0; i < state.drawLines.length; i++) {
    var entry = state.entries[i] || {};
    var lineFontSize = state.fontSize * (entry.scale || 1);
    var alpha = entry.alpha == null ? 1 : clampRange(Number(entry.alpha), entry.translationLine ? 0.08 : 0.22, 1);
    var y = state.y0 + i * state.lineHeight + lyricEntryLineOffset(entry) * state.lineHeight + (dy || 0);
    var prevAlpha = ctx.globalAlpha;
    var prevLineWidth = ctx.lineWidth;
    var glowFactor = entry.translationLine ? 0.34 : 1;
    ctx.font = lyricFontCss(lineFontSize, lyricEntryWeight(entry));
    ctx.globalAlpha = prevAlpha * alpha * glowFactor;
    if (entry.translationLine) ctx.lineWidth = Math.max(1.8 * state.pixelScale, prevLineWidth * 0.48);
    if (state.fitScaleX < 1) {
      ctx.save();
      ctx.translate(state.W / 2 + (dx || 0), 0);
      ctx.scale(state.fitScaleX, 1);
      if (ctx.lineWidth > 0) lyricStrokeText(ctx, state.drawLines[i], 0, y, lineFontSize);
      lyricFillText(ctx, state.drawLines[i], 0, y, lineFontSize);
      ctx.restore();
    } else {
      if (ctx.lineWidth > 0) lyricStrokeText(ctx, state.drawLines[i], state.W / 2 + (dx || 0), y, lineFontSize);
      lyricFillText(ctx, state.drawLines[i], state.W / 2 + (dx || 0), y, lineFontSize);
    }
    ctx.lineWidth = prevLineWidth;
    ctx.globalAlpha = prevAlpha;
  }
}

function drawLyricGlowBlurPass(state, filter, alpha, lineWidth) {
  var ctx = state.ctx;
  ctx.save();
  ctx.filter = filter;
  ctx.globalAlpha = alpha;
  ctx.fillStyle = '#fff';
  ctx.lineWidth = lineWidth;
  ctx.strokeStyle = '#fff';
  drawLyricGlowText(state, 0, 0);
  ctx.restore();
}

function drawLyricGlowRadialPass(state, start, end) {
  var ctx = state.ctx;
  var pixelScale = state.pixelScale;
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.filter = 'blur(' + Math.max(0.8, 8 * pixelScale).toFixed(2) + 'px)';
  ctx.globalAlpha = 0.26;
  ctx.fillStyle = '#fff';
  for (var ri = start; ri < end; ri++) {
    var ang = ri / 8 * Math.PI * 2;
    drawLyricGlowText(state, Math.cos(ang) * 7 * pixelScale, Math.sin(ang) * 4 * pixelScale);
  }
  ctx.restore();
}

function finishLyricGlowTexturePixels(state) {
  var ctx = state.ctx;
  ctx.save();
  ctx.globalCompositeOperation = 'destination-in';
  var xMask = ctx.createLinearGradient(0, 0, state.W, 0);
  xMask.addColorStop(0.00, 'rgba(255,255,255,0)');
  xMask.addColorStop(0.10, 'rgba(255,255,255,1)');
  xMask.addColorStop(0.90, 'rgba(255,255,255,1)');
  xMask.addColorStop(1.00, 'rgba(255,255,255,0)');
  ctx.fillStyle = xMask;
  ctx.fillRect(0, 0, state.W, state.H);
  var yMask = ctx.createLinearGradient(0, 0, 0, state.H);
  yMask.addColorStop(0.00, 'rgba(255,255,255,0)');
  yMask.addColorStop(0.16, 'rgba(255,255,255,1)');
  yMask.addColorStop(0.84, 'rgba(255,255,255,1)');
  yMask.addColorStop(1.00, 'rgba(255,255,255,0)');
  ctx.fillStyle = yMask;
  ctx.fillRect(0, 0, state.W, state.H);
  ctx.restore();
  var tex = new THREE.CanvasTexture(state.canvas);
  tex.userData = tex.userData || {};
  tex.userData.__mineradioLyricOwned = true;
  configureLyricTextureSampling(tex);
  Object.assign(tex.userData, {
    width: state.W,
    height: state.H,
    textWidth: state.useMaskFrame ? (state.sourceMask.activeTextWidth || state.sourceMask.textWidth || state.measuredWidth) : state.measuredWidth,
    matchMask: state.useMaskFrame,
    lineY0: state.y0,
    rasterScale: state.pixelScale,
    fontSize: state.fontSize
  });
  state.texture = tex;
  state.done = true;
}

function stepLyricGlowTextureBuild(state) {
  if (!state || state.done) return true;
  var fontSize = state.fontSize;
  var pixelScale = state.pixelScale;
  if (state.phase === 0) {
    drawLyricGlowBlurPass(state, 'blur(' + Math.max(1, 14 * pixelScale).toFixed(2) + 'px)', 0.46, Math.max(10 * pixelScale, fontSize * 0.10));
    state.lastPhase = 'blur-14';
  } else if (state.phase === 1) {
    drawLyricGlowBlurPass(state, 'blur(' + Math.max(1.5, 34 * pixelScale).toFixed(2) + 'px)', 0.34, Math.max(18 * pixelScale, fontSize * 0.18));
    state.lastPhase = 'blur-34';
  } else if (state.phase === 2) {
    drawLyricGlowBlurPass(state, 'blur(' + Math.max(2, 78 * pixelScale).toFixed(2) + 'px)', 0.22, Math.max(28 * pixelScale, fontSize * 0.26));
    state.lastPhase = 'blur-78';
  } else if (state.phase === 3) {
    drawLyricGlowBlurPass(state, 'blur(' + Math.max(3, 116 * pixelScale).toFixed(2) + 'px)', 0.13, Math.max(42 * pixelScale, fontSize * 0.40));
    state.lastPhase = 'blur-116';
  } else {
    var radialIndex = Math.max(0, Math.min(7, state.phase - 4));
    drawLyricGlowRadialPass(state, radialIndex, radialIndex + 1);
    state.lastPhase = 'radial-' + (radialIndex + 1);
    if (state.phase === LYRIC_GLOW_BUILD_PHASES - 1) finishLyricGlowTexturePixels(state);
  }
  state.phase += 1;
  if (state.phase >= LYRIC_GLOW_BUILD_PHASES) state.done = true;
  return state.done;
}

function finishLyricGlowTextureBuild(state) {
  if (!state) return null;
  while (!stepLyricGlowTextureBuild(state)) { /* synchronous compatibility path */ }
  return state.texture;
}

function makeLyricGlowTexture(text, fontSize, textWidth, lines, lineHeight, fitScaleX, entries, activeLine, sourceMask, rasterScale) {
  return finishLyricGlowTextureBuild(beginLyricGlowTextureBuild(text, fontSize, textWidth, lines, lineHeight, fitScaleX, entries, activeLine, sourceMask, rasterScale));
}

/* ===== END UPSTREAM 10-lyrics-mask-textures.js ===== */


/* ===== BEGIN UPSTREAM 11-lyrics-shaders.js ===== */
var lyricSunBloomTexture = null;
function getLyricSunBloomTexture() {
  if (lyricSunBloomTexture) return lyricSunBloomTexture;
  var canvas = document.createElement('canvas');
  canvas.width = 1024; canvas.height = 512;
  var ctx = canvas.getContext('2d');
  ctx.clearRect(0, 0, canvas.width, canvas.height);
  var cx = canvas.width * 0.50, cy = canvas.height * 0.50;
  ctx.save();
  ctx.translate(cx, cy);
  ctx.scale(2.05, 1);
  var radial = ctx.createRadialGradient(0, 0, 0, 0, 0, canvas.height * 0.43);
  radial.addColorStop(0.00, 'rgba(255,246,186,0.92)');
  radial.addColorStop(0.18, 'rgba(255,219,126,0.44)');
  radial.addColorStop(0.46, 'rgba(255,186,82,0.15)');
  radial.addColorStop(1.00, 'rgba(255,186,82,0)');
  ctx.fillStyle = radial;
  ctx.fillRect(-canvas.width, -canvas.height, canvas.width * 2, canvas.height * 2);
  ctx.restore();
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.filter = 'blur(34px)';
  ctx.fillStyle = 'rgba(255,235,168,0.18)';
  ctx.beginPath();
  ctx.ellipse(cx, cy, canvas.width * 0.33, canvas.height * 0.14, -0.06, 0, Math.PI * 2);
  ctx.fill();
  ctx.filter = 'blur(58px)';
  ctx.fillStyle = 'rgba(255,214,122,0.11)';
  ctx.beginPath();
  ctx.ellipse(cx, cy, canvas.width * 0.45, canvas.height * 0.19, -0.05, 0, Math.PI * 2);
  ctx.fill();
  ctx.filter = 'blur(18px)';
  var core = ctx.createRadialGradient(cx, cy, 0, cx, cy, canvas.width * 0.16);
  core.addColorStop(0.00, 'rgba(255,252,220,0.38)');
  core.addColorStop(0.34, 'rgba(255,230,158,0.20)');
  core.addColorStop(1.00, 'rgba(255,210,116,0)');
  ctx.fillStyle = core;
  ctx.fillRect(0, 0, canvas.width, canvas.height);
  ctx.restore();
  ctx.save();
  ctx.globalCompositeOperation = 'destination-in';
  var xMask = ctx.createLinearGradient(0, 0, canvas.width, 0);
  xMask.addColorStop(0.00, 'rgba(255,255,255,0)');
  xMask.addColorStop(0.11, 'rgba(255,255,255,1)');
  xMask.addColorStop(0.89, 'rgba(255,255,255,1)');
  xMask.addColorStop(1.00, 'rgba(255,255,255,0)');
  ctx.fillStyle = xMask;
  ctx.fillRect(0, 0, canvas.width, canvas.height);
  var yMask = ctx.createLinearGradient(0, 0, 0, canvas.height);
  yMask.addColorStop(0.00, 'rgba(255,255,255,0)');
  yMask.addColorStop(0.18, 'rgba(255,255,255,1)');
  yMask.addColorStop(0.82, 'rgba(255,255,255,1)');
  yMask.addColorStop(1.00, 'rgba(255,255,255,0)');
  ctx.fillStyle = yMask;
  ctx.fillRect(0, 0, canvas.width, canvas.height);
  ctx.restore();
  lyricSunBloomTexture = new THREE.CanvasTexture(canvas);
  lyricSunBloomTexture.minFilter = THREE.LinearFilter;
  lyricSunBloomTexture.magFilter = THREE.LinearFilter;
  lyricSunBloomTexture.generateMipmaps = false;
  return lyricSunBloomTexture;
}

function makeLyricShaderMaterial(mask, pal, motionProfile) {
  motionProfile = motionProfile || lyricMotionProfile();
  return new THREE.ShaderMaterial({
    uniforms: {
      uMap: { value: mask.texture },
      uTime: uniforms.uTime,
      uProgress: { value: 0 },
      uTextMin: { value: mask.textMin },
      uTextMax: { value: mask.textMax },
      uOpacity: { value: 0 },
      uBaseColor: { value: lyricThreeColor(pal.primary, '#d6f8ff', 0.38) },
      uHiColor: { value: lyricThreeColor(pal.highlight || pal.primary, '#fff0b8', 0.48) },
      uGlowColor: { value: lyricStageGlowThreeColor(pal, '#9cffdf', 0.36) },
      uSolarColor: { value: lyricBeatGlowThreeColor(pal, '#fff0b8', 0.50) },
      uFeather: { value: lyricsHasNativeKaraoke ? 0.030 : 0.055 },
      uSolar: { value: 0 },
      uSweep: { value: motionProfile.sweep || 0 },
      uShimmer: { value: motionProfile.shimmer || 0 },
      uGlitch: { value: motionProfile.glitch || 0 },
      uGlitchSlice: { value: motionProfile.glitchSlice || 0 },
      uGlitchChroma: { value: motionProfile.glitchChroma || 0 },
      uGlitchRate: { value: motionProfile.glitchRate || 1 },
      uGlitchSeed: { value: Math.random() * 997.0 },
      uGlitchBurst: { value: 0 },
      uEdgeBoost: { value: motionProfile.edgeBoost || 1 },
      uActiveMix: { value: 1 },
    },
    vertexShader: 'varying vec2 vUv; void main(){ vUv=uv; gl_Position=projectionMatrix*modelViewMatrix*vec4(position,1.0); }',
    fragmentShader: [
      'precision highp float;',
      'uniform sampler2D uMap;',
      'uniform float uTime,uProgress,uTextMin,uTextMax,uOpacity,uFeather,uSolar,uSweep,uShimmer,uGlitch,uGlitchSlice,uGlitchChroma,uGlitchRate,uGlitchSeed,uGlitchBurst,uEdgeBoost,uActiveMix;',
      'uniform vec3 uBaseColor,uHiColor,uGlowColor,uSolarColor;',
      'varying vec2 vUv;',
      'float hash(float n){ return fract(sin(n) * 43758.5453123); }',
      'float hash2(vec2 p){ return fract(sin(dot(p, vec2(127.1,311.7))) * 43758.5453123); }',
      'void main(){',
      '  vec2 uv = gl_FrontFacing ? vUv : vec2(1.0 - vUv.x, vUv.y);',
      '  float sliceRows = mix(16.0, 38.0, clamp(uGlitchSlice / 1.4, 0.0, 1.0));',
      '  float row = floor((uv.y + hash(uGlitchSeed) * 0.035) * sliceRows);',
      '  float timeSlot = floor(uTime * mix(7.0, 24.0, clamp(uGlitchRate / 2.2, 0.0, 1.0)) + hash(uGlitchSeed * 1.37) * 5.0);',
      '  float rowRnd = hash2(vec2(row + uGlitchSeed, timeSlot));',
      '  float phaseRnd = hash2(vec2(timeSlot + uGlitchSeed * 0.71, row * 3.17));',
      '  float glitchGate = smoothstep(0.74, 0.99, rowRnd + uGlitchBurst * 0.28) * step(0.001, uGlitch);',
      '  float glitchDir = hash2(vec2(row * 5.11, timeSlot + uGlitchSeed)) < 0.5 ? -1.0 : 1.0;',
      '  float micro = hash2(vec2(floor(uv.x * 19.0) + row, timeSlot * 1.31 + uGlitchSeed));',
      '  float glitchWave = (phaseRnd * 2.0 - 1.0) * (0.55 + micro * 0.95);',
      '  float glitchWidth = (0.0020 + rowRnd * rowRnd * 0.0085) * (0.55 + uGlitchBurst * 1.85);',
      '  vec2 sampleUv = uv + vec2(glitchGate * glitchDir * glitchWave * uGlitch * uGlitchSlice * glitchWidth, 0.0);',
      '  float mask = texture2D(uMap, sampleUv).a;',
      '  if(mask < 0.01) discard;',
      '  float activeMix = clamp(uActiveMix, 0.0, 1.0);',
      '  float denom = max(0.001, uTextMax - uTextMin);',
      '  float p = clamp((uv.x - uTextMin) / denom, 0.0, 1.0);',
      '  float filled = (1.0 - smoothstep(uProgress, uProgress + uFeather, p)) * activeMix;',
      '  float edge = (1.0 - smoothstep(0.0, uFeather * 2.8, abs(p - uProgress))) * activeMix;',
      '  float sweepPhase = fract(uTime * (0.28 + uSweep * 0.10));',
      '  float sweepLine = (1.0 - smoothstep(0.0, 0.080, abs((uv.x + uv.y * 0.42) - (sweepPhase * 1.42 - 0.18)))) * activeMix;',
      '  float fineLine = pow(max(0.0, sin((uv.x - uv.y * 0.18 + uTime * 0.82) * 42.0)), 24.0) * uShimmer * activeMix;',
      '  float chromaOffset = (0.0028 + phaseRnd * 0.0048 + uGlitchBurst * 0.0038) * uGlitch * uGlitchChroma;',
      '  float chromaR = texture2D(uMap, sampleUv + vec2(chromaOffset * glitchDir, 0.0)).a;',
      '  float chromaB = texture2D(uMap, sampleUv - vec2(chromaOffset * glitchDir, 0.0)).a;',
      '  vec3 color = mix(uBaseColor, uHiColor, filled * 0.88);',
      '  color += uGlowColor * edge * 0.14 * uEdgeBoost;',
      '  color += uSolarColor * sweepLine * uSweep * (0.12 + filled * 0.30);',
      '  color += uGlowColor * fineLine * (0.08 + filled * 0.18);',
      '  color += vec3(chromaR, mask * 0.18, chromaB) * glitchGate * uGlitch * uGlitchChroma * activeMix * (0.20 + uGlitchBurst * 0.22);',
      '  vec3 solar = uSolarColor;',
      '  color = mix(color, color + solar * 0.34, uSolar * activeMix * (0.25 + filled * 0.45));',
      '  color += solar * edge * uSolar * 0.22;',
      '  float lum = dot(color, vec3(0.299, 0.587, 0.114));',
      '  color += vec3(max(0.0, 0.30 - lum));',
      '  float alpha = max(mask, max(chromaR, chromaB) * glitchGate * uGlitch * (0.30 + uGlitchBurst * 0.32));',
      '  gl_FragColor = vec4(color, alpha * uOpacity);',
      '}',
    ].join('\n'),
    transparent: true, depthWrite: false, depthTest: false, side: THREE.DoubleSide,
  });
}

/* ===== END UPSTREAM 11-lyrics-shaders.js ===== */


/* ===== BEGIN UPSTREAM 12-lyrics-row-layers.js ===== */
function lyricLineCenterWorldY(mask, entry, lineIndex, worldH) {
  mask = mask || {};
  entry = entry || {};
  var h = Math.max(1, Number(mask.height) || 384);
  var fontSize = Number(mask.fontSize) || 128;
  var lineHeight = Number(mask.lineHeight) || fontSize;
  var lineFontSize = fontSize * (entry.scale || 1);
  var y0 = isFinite(Number(mask.lineY0)) ? Number(mask.lineY0) : (h / 2 + fontSize * 0.36);
  var baseline = y0 + lineIndex * lineHeight + lyricEntryLineOffset(entry) * lineHeight;
  var centerY = baseline - lineFontSize * 0.36;
  return (0.5 - clampRange(centerY / h, 0, 1)) * worldH;
}

function lyricRowVirtualIndex(entry, fallbackIndex) {
  entry = entry || {};
  if (entry.translationLine && entry.parentIndex != null && isFinite(Number(entry.parentIndex))) return lyricTranslationVirtualIndex(entry.parentIndex);
  if (entry.lineIndex != null && isFinite(Number(entry.lineIndex))) return lyricPrimaryVirtualIndex(entry.lineIndex);
  if (entry.virtualIndex != null && isFinite(Number(entry.virtualIndex))) return Number(entry.virtualIndex);
  return Number(fallbackIndex) || 0;
}

function lyricLayerVirtualIndex(entry, fallbackIndex, activeLine, usesTrack) {
  entry = entry || {};
  if (!usesTrack) {
    var localActive = activeLine != null && isFinite(Number(activeLine)) ? Number(activeLine) : 0;
    if (entry.translationLine && entry.parentRole === 'current') return localActive + lyricTranslationVisualGapValue();
    return Number(fallbackIndex) || 0;
  }
  return lyricRowVirtualIndex(entry, fallbackIndex);
}

function lyricTrackLineStepWorld(mask, worldH) {
  mask = mask || {};
  var h = Math.max(1, Number(mask.height) || 384);
  var lineHeight = Number(mask.lineHeight) || Number(mask.fontSize) || 128;
  var step = worldH * (lineHeight / h);
  step *= clampRange(1 + (lyricContextSpreadValue() - 1) * 0.32, 0.86, 1.45);
  if (lyricTranslationLayoutActive()) step *= 1.06;
  return clampRange(step, 0.22, 0.94);
}

function lyricTranslationLineStepWorld(mask, worldH) {
  mask = mask || {};
  var h = Math.max(1, Number(mask.height) || 384);
  var lineHeight = Number(mask.lineHeight) || Number(mask.fontSize) || 128;
  var step = worldH * (lineHeight / h);
  if (lyricTranslationLayoutActive()) step *= 1.04;
  return clampRange(step, 0.20, 0.78);
}

function lyricTranslationAnchoredY(entry, fallbackIndex, activeLine, lineStepWorld, translationLineStepWorld, scrollOffset, rowDrift, currentTranslation, usesTrack) {
  entry = entry || {};
  if (!usesTrack) {
    var rowVirtualLocal = entry.virtualIndex != null && isFinite(Number(entry.virtualIndex))
      ? Number(entry.virtualIndex)
      : lyricLayerVirtualIndex(entry, fallbackIndex, activeLine, false);
    var localOffset = scrollOffset == null || !isFinite(Number(scrollOffset)) ? activeLine : Number(scrollOffset);
    var localDelta = rowVirtualLocal - localOffset;
    var localSign = localDelta >= 0 ? 1 : -1;
    var parentDeltaLocal = localDelta - localSign * lyricTranslationVisualGapValue();
    var parentAbsLocal = Math.abs(parentDeltaLocal);
    var parentDriftLocal = currentTranslation ? 0 : ((Number(rowDrift) || 0) * clampRange(0.70 + parentAbsLocal * 0.10, 0.65, 1.20));
    return -parentDeltaLocal * lineStepWorld + parentDriftLocal - localSign * lyricTranslationVisualGapValue() * translationLineStepWorld;
  }
  var parentIndex = entry.parentIndex != null && isFinite(Number(entry.parentIndex))
    ? Number(entry.parentIndex)
    : (entry.lineIndex != null && isFinite(Number(entry.lineIndex)) ? Number(entry.lineIndex) : null);
  var parentVirtual = parentIndex != null ? lyricPrimaryVirtualIndex(parentIndex) : activeLine;
  var rowVirtual = entry.virtualIndex != null && isFinite(Number(entry.virtualIndex))
    ? Number(entry.virtualIndex)
    : lyricLayerVirtualIndex(entry, fallbackIndex, activeLine, true);
  var baseOffset = scrollOffset == null || !isFinite(Number(scrollOffset)) ? activeLine : Number(scrollOffset);
  var parentDelta = parentVirtual - baseOffset;
  var parentAbs = Math.abs(parentDelta);
  var parentDrift = currentTranslation ? 0 : ((Number(rowDrift) || 0) * clampRange(0.70 + parentAbs * 0.10, 0.65, 1.20));
  var sign = rowVirtual >= parentVirtual ? 1 : -1;
  return -parentDelta * lineStepWorld + parentDrift - sign * lyricTranslationVisualGapValue() * translationLineStepWorld;
}

function lyricLineAllowedForDisplayMode(lineIndex, targetLineIndex, mode) {
  if (lineIndex == null || !isFinite(Number(lineIndex))) return true;
  var delta = Math.round(Number(lineIndex) - Number(targetLineIndex || 0));
  var offsets = lyricDisplayOffsetsForMode(mode);
  for (var i = 0; i < offsets.length; i++) {
    if (Math.round(Number(offsets[i]) || 0) === delta) return true;
  }
  return false;
}

function lyricNearestPrimaryLineIndexForVirtual(virtualIndex, fallbackLineIndex) {
  var count = typeof lyricsLines !== 'undefined' && lyricsLines ? lyricsLines.length : 0;
  if (!count || !isFinite(Number(virtualIndex))) return Math.max(0, Math.round(Number(fallbackLineIndex) || 0));
  var value = Number(virtualIndex);
  var low = 0;
  var high = count - 1;
  while (low < high) {
    var middle = Math.floor((low + high) / 2);
    if (lyricPrimaryVirtualIndex(middle) < value) low = middle + 1;
    else high = middle;
  }
  var upper = low;
  var lower = Math.max(0, upper - 1);
  return Math.abs(lyricPrimaryVirtualIndex(lower) - value) <= Math.abs(lyricPrimaryVirtualIndex(upper) - value)
    ? lower
    : upper;
}

function lyricRowVisualDelta(entry, index, activeLine) {
  entry = entry || {};
  var raw = index - activeLine;
  if (entry.virtualIndex != null || entry.lineIndex != null || entry.parentIndex != null) {
    var trackIndex = activeLine != null && isFinite(Number(activeLine)) ? Number(activeLine) : 0;
    raw = lyricRowVirtualIndex(entry, index) - trackIndex;
  }
  if (entry.translationLine && entry.parentRole === 'current' && !(entry.virtualIndex != null || entry.lineIndex != null || entry.parentIndex != null)) {
    var gap = lyricTranslationGapValue();
    return raw >= 0 ? gap : -gap;
  }
  return raw;
}

function lyricRowDepthZ(entry, index, activeLine) {
  var delta = lyricRowVisualDelta(entry, index, activeLine);
  var abs = Math.min(5.5, Math.abs(delta));
  return 0.055 - Math.pow(abs, 1.06) * 0.145;
}

function lyricRowDepthScale(entry, index, activeLine) {
  var abs = Math.min(5.5, Math.abs(lyricRowVisualDelta(entry, index, activeLine)));
  return clampRange(1 - abs * 0.026, 0.84, 1.02);
}

function makeLyricBackfaceReadableMaterial(opts) {
  opts = opts || {};
  var color = opts.color && opts.color.isColor ? opts.color.clone() : new THREE.Color(opts.color == null ? 0xffffff : opts.color);
  return new THREE.ShaderMaterial({
    uniforms: {
      uMap: { value: opts.map || null },
      uColor: { value: color },
      uOpacity: { value: opts.opacity == null ? 0 : clampRange(Number(opts.opacity) || 0, 0, 1) }
    },
    vertexShader: [
      'varying vec2 vUv;',
      'void main(){',
      '  vUv = uv;',
      '  gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);',
      '}'
    ].join('\n'),
    fragmentShader: [
      'precision highp float;',
      'uniform sampler2D uMap;',
      'uniform vec3 uColor;',
      'uniform float uOpacity;',
      'varying vec2 vUv;',
      'void main(){',
      '  vec2 uv = gl_FrontFacing ? vUv : vec2(1.0 - vUv.x, vUv.y);',
      '  vec4 tex = texture2D(uMap, uv);',
      '  gl_FragColor = vec4(uColor, tex.a * uOpacity);',
      '}'
    ].join('\n'),
    transparent: true,
    depthWrite: false,
    depthTest: false,
    side: THREE.DoubleSide,
    blending: opts.blending || THREE.NormalBlending
  });
}
function setLyricTextureMaterialOpacity(mat, value) {
  value = clampRange(Number(value) || 0, 0, 1);
  if (mat && mat.uniforms && mat.uniforms.uOpacity) mat.uniforms.uOpacity.value = value;
  else if (mat) mat.opacity = value;
}
function getLyricTextureMaterialOpacity(mat) {
  if (mat && mat.uniforms && mat.uniforms.uOpacity) return Number(mat.uniforms.uOpacity.value) || 0;
  return mat && isFinite(Number(mat.opacity)) ? Number(mat.opacity) : 0;
}
function setLyricTextureMaterialColor(mat, color) {
  if (!mat || !color) return;
  if (mat.uniforms && mat.uniforms.uColor && mat.uniforms.uColor.value && mat.uniforms.uColor.value.copy) mat.uniforms.uColor.value.copy(color);
  else if (mat.color && mat.color.copy) mat.color.copy(color);
}
var lyricReadabilityLightColor = null;
var lyricReadabilityDarkColor = null;
var lyricReadabilityMixColor = null;
function lyricBackgroundAdaptStrengthValue() {
  var fallback = fxDefaults && isFinite(Number(fxDefaults.lyricBackgroundAdapt)) ? Number(fxDefaults.lyricBackgroundAdapt) : 0;
  var value = fx && fx.lyricBackgroundAdapt != null ? Number(fx.lyricBackgroundAdapt) : fallback;
  return clampRange(value, 0, 1);
}
function lyricBackdropAdaptActive() {
  return (!fx || fx.lyricBackdropAdapt !== false) && lyricBackgroundAdaptStrengthValue() > 0.001;
}
function lyricReadabilityColorForBrightBackdrop(strength) {
  if (typeof THREE === 'undefined') return null;
  if (!lyricReadabilityLightColor) lyricReadabilityLightColor = new THREE.Color(0xffffff);
  if (!lyricReadabilityDarkColor) lyricReadabilityDarkColor = new THREE.Color(0x04070c);
  if (!lyricReadabilityMixColor) lyricReadabilityMixColor = new THREE.Color(0xffffff);
  return lyricReadabilityMixColor.copy(lyricReadabilityLightColor).lerp(lyricReadabilityDarkColor, clampRange(strength * 0.92, 0, 0.92));
}

function makeLyricLineMask(entry, baseMask, asActive) {
  entry = entry || {};
  var primaryLine = !entry.translationLine;
  var drawEntry = cloneStageLyricEntryForLayer(entry, {
    role: asActive ? 'current' : (entry.role || 'context'),
    alpha: 1,
    scale: primaryLine ? 1 : (entry.scale || lyricTranslationScaleValue())
  });
  return compactLyricLineMaskTexture(makeLyricMask({
    mode: 'single',
    key: 'line|' + (drawEntry.role || '') + '|' + Math.round((drawEntry.scale || 1) * 1000) + '|' + drawEntry.text,
    activeLine: 0,
    entries: [drawEntry]
  }, {
    fontSize: baseMask && (baseMask.logicalFontSize || baseMask.fontSize),
    lineHeight: baseMask && (baseMask.logicalLineHeight || baseMask.lineHeight)
  }));
}

function lyricTranslationMeshScale(entry) {
  if (!entry || !entry.translationLine) return 1;
  var scale = isFinite(Number(entry.scale)) ? Number(entry.scale) : lyricTranslationScaleValue();
  var defaultScale = fxDefaults && isFinite(Number(fxDefaults.lyricTranslationScale)) ? Number(fxDefaults.lyricTranslationScale) : 0.78;
  var roleBoost = entry.parentRole === 'current' ? 1.08 : 0.92;
  var defaultEntryScale = clampRange(defaultScale * roleBoost, entry.parentRole === 'current' ? 0.70 : 0.50, entry.parentRole === 'current' ? 1.12 : 0.96);
  return clampRange(scale / Math.max(0.01, defaultEntryScale), 0.72, 1.34);
}

function lyricRowLogicalWorldWidth(mask, baseWorldW) {
  mask = mask || {};
  baseWorldW = Math.max(0.1, Number(baseWorldW) || 6.10);
  var logicalWidth = Math.max(1, Number(mask.logicalWidth) || Number(mask.width) || 2048);
  // 2048 is the visual-size baseline used by the original continuous track.
  // A larger logical canvas prevents clipping; it must widen the plane rather
  // than squeeze the same-size glyphs into the old plane.
  return baseWorldW * clampRange(logicalWidth / 2048, 1, 3);
}

function lyricViewportSafeMarginPx(viewportWidth) {
  return clampRange(Math.max(1, Number(viewportWidth) || 1) * 0.045, 42, 92);
}

function lyricViewportFitRatio(viewportWidth, centerX, projectedUnitTextWidth, intendedScale, marginPx) {
  viewportWidth = Math.max(1, Number(viewportWidth) || 1);
  centerX = Number(centerX);
  projectedUnitTextWidth = Math.max(0, Number(projectedUnitTextWidth) || 0);
  intendedScale = Math.max(0.001, Number(intendedScale) || 1);
  marginPx = clampRange(Number(marginPx) || lyricViewportSafeMarginPx(viewportWidth), 0, viewportWidth * 0.25);
  if (!isFinite(centerX) || projectedUnitTextWidth <= 0.001) return 1;
  var leftSpace = Math.max(0, centerX - marginPx);
  var rightSpace = Math.max(0, viewportWidth - marginPx - centerX);
  // The lyric stays centred on its authored world position, so the shorter
  // side is the real limit. This deliberately does not force every long line
  // to one fixed width: a centred row may use nearly the entire viewport,
  // while an intentionally offset row respects the smaller free side.
  var availableWidth = Math.max(1, Math.min(leftSpace, rightSpace) * 2);
  var intendedWidth = projectedUnitTextWidth * intendedScale;
  if (intendedWidth <= availableWidth) return 1;
  return clampRange(availableWidth / intendedWidth, 0.22, 1);
}

var lyricViewportFitLeft = typeof THREE !== 'undefined' ? new THREE.Vector3() : null;
var lyricViewportFitRight = typeof THREE !== 'undefined' ? new THREE.Vector3() : null;

function lyricRowLiveViewportScale(row, intendedScale) {
  if (!row || !row.mesh || !row.lineMask || !lyricViewportFitLeft || !lyricViewportFitRight || typeof camera === 'undefined' || !camera) return 1;
  var documentWidth = typeof document !== 'undefined' && document.documentElement
    ? Number(document.documentElement.clientWidth) || 0
    : 0;
  var viewportWidth = typeof window !== 'undefined'
    ? Math.max(1, Number(window.innerWidth) || documentWidth || 1)
    : Math.max(1, documentWidth || 1);
  if (viewportWidth <= 1) return 1;
  var currentScale = Math.max(0.001, Math.abs(Number(row.mesh.scale && row.mesh.scale.x) || 1));
  var maskWidth = Math.max(1, Number(row.lineMask.width) || 1);
  var textWidth = Math.max(1, Number(row.lineMask.activeTextWidth) || Number(row.lineMask.textWidth) || maskWidth);
  var localTextWidth = Math.max(0.001, Number(row.lineWorldW) || 0.001) * clampRange(textWidth / maskWidth, 0.02, 1);
  try {
    row.mesh.updateWorldMatrix(true, false);
    lyricViewportFitLeft.set(-localTextWidth * 0.5, 0, 0);
    lyricViewportFitRight.set(localTextWidth * 0.5, 0, 0);
    row.mesh.localToWorld(lyricViewportFitLeft);
    row.mesh.localToWorld(lyricViewportFitRight);
    lyricViewportFitLeft.project(camera);
    lyricViewportFitRight.project(camera);
  } catch (error) {
    return 1;
  }
  if (!isFinite(lyricViewportFitLeft.x) || !isFinite(lyricViewportFitRight.x)) return 1;
  var leftPx = (lyricViewportFitLeft.x + 1) * viewportWidth * 0.5;
  var rightPx = (lyricViewportFitRight.x + 1) * viewportWidth * 0.5;
  var centerX = (leftPx + rightPx) * 0.5;
  var currentProjectedWidth = Math.abs(rightPx - leftPx);
  var projectedUnitTextWidth = currentProjectedWidth / currentScale;
  var safeMargin = lyricViewportSafeMarginPx(viewportWidth);
  var ratio = lyricViewportFitRatio(
    viewportWidth,
    centerX,
    projectedUnitTextWidth,
    intendedScale,
    safeMargin
  );
  row.viewportFitScale = ratio;
  row.viewportFitAvailableLeft = Math.max(0, centerX - safeMargin);
  row.viewportFitAvailableRight = Math.max(0, viewportWidth - safeMargin - centerX);
  return ratio;
}

function makeLyricRowGlowMesh(row, pal, worldW, preparedGlowTexture) {
  if (!row || !row.lineMask) return null;
  pal = pal || {};
  worldW = Math.max(0.1, Number(worldW) || 6.10);
  var lineMask = row.lineMask;
  var lineWorldH = Math.max(0.05, Number(row.lineWorldH) || worldW * ((lineMask.height || 1) / Math.max(1, lineMask.width || 1)));
  var lineTextWorldW = worldW * ((lineMask.activeTextWidth || lineMask.textWidth || lineMask.width) / Math.max(1, lineMask.width || 1));
  lineTextWorldW = clampRange(lineTextWorldW, worldW * 0.10, worldW * 1.00);
  var glowRaster = lyricGlowRasterMetrics(lineMask);
  var rowGlowTex = preparedGlowTexture || makeLyricGlowTexture(row.text || '', glowRaster.fontSize, glowRaster.textWidth, lineMask.lines, glowRaster.lineHeight, lineMask.fitScaleX, lineMask.entries, lineMask.activeLine, null, glowRaster.scale);
  var rowGlowMeta = rowGlowTex.userData || {};
  var rowGlowTextPx = Math.max(1, rowGlowMeta.textWidth || lineMask.activeTextWidth || lineMask.textWidth || lineMask.width || 1);
  var rowGlowTextureRatio = Math.max(1, (rowGlowMeta.width || rowGlowTextPx) / rowGlowTextPx);
  var rowGlowPad = lineWorldH * (row.isTranslation ? 0.42 : 0.62);
  var rowGlowWorldW = clampRange(
    Math.max(
      lineTextWorldW + rowGlowPad,
      lineTextWorldW * Math.max(rowGlowTextureRatio, row.isTranslation ? 1.04 : 1.08)
    ),
    lineTextWorldW + rowGlowPad * 0.62,
    worldW * (row.isTranslation ? 1.00 : 1.08)
  );
  // Preserve the texture's real aspect ratio.  A fixed 0.12 floor makes a
  // very wide lyric glow plane much too tall, so maximum strength turns long
  // lines into a thick scalloped band while short lines remain correct.
  var rowGlowAspect = Math.max(0.001, (rowGlowMeta.height || lineMask.height || 1) / Math.max(1, rowGlowMeta.width || lineMask.width || 1));
  var rowGlowWorldH = clampRange(rowGlowWorldW * rowGlowAspect, lineWorldH * (row.isTranslation ? 0.56 : 0.66), lineWorldH * (row.isTranslation ? 1.12 : 1.36));
  var glowMat = makeLyricBackfaceReadableMaterial({
    map: rowGlowTex,
    opacity: 0,
    blending: THREE.AdditiveBlending,
    color: lyricRowGlowThreeColor(pal, !!row.isTranslation)
  });
  var glowGeo = new THREE.PlaneGeometry(rowGlowWorldW, rowGlowWorldH, 1, 1);
  var glow = new THREE.Mesh(glowGeo, glowMat);
  glow.renderOrder = row.isTranslation ? 42.98 : 42.48;
  glow.position.set(row.baseX || 0, row.baseY || 0, (row.baseZ || 0) - 0.030);
  glow.scale.setScalar(row.baseScale || 1);
  return { glow: glow, glowMat: glowMat };
}

function beginLyricRowLayerGroupBuild(payload, mask, worldW, worldH, pal, motionProfile) {
  payload = normalizeStageLyricPayload(payload);
  var root = new THREE.Group();
  root.renderOrder = 43;
  var contextGroup = new THREE.Group();
  var readabilityGroup = new THREE.Group();
  var rows = [];
  var usesTrack = !!(payload && payload.mode !== 'single' && Array.isArray(payload.trackEntries) && payload.trackEntries.length && payload.trackIndex != null && isFinite(Number(payload.trackIndex)));
  var activeLineIndex = usesTrack ? Number(payload.trackIndex) : (payload ? payload.activeLine : 0);
  var activeLine = usesTrack ? lyricPrimaryVirtualIndex(activeLineIndex) : activeLineIndex;
  var entries = usesTrack ? payload.trackEntries : (payload && payload.entries || []);
  var lineStepWorld = lyricTrackLineStepWorld(mask, worldH);
  var translationLineStepWorld = lyricTranslationLineStepWorld(mask, worldH);
  var displayLineCount = lyricDisplayLineCountForMode(payload && payload.mode);
  var visibleRadius = Math.max(0.85, displayLineCount * 0.50 * lyricPrimarySlotStepValue());
  var textOnly = !!(payload && payload.trackTextOnly);
  var activeMesh = null;
  var activeMat = null;
  var activeWorldH = 0.72;
  var activeTargetLineIndex = activeLineIndex;
  var readabilityPhaseCount = typeof LYRIC_READABILITY_BUILD_PHASES === 'number' ? LYRIC_READABILITY_BUILD_PHASES : 3;
  var glowPhaseCount = typeof LYRIC_GLOW_BUILD_PHASES === 'number' ? LYRIC_GLOW_BUILD_PHASES : 6;
  var totalPhases = 0;
  for (var pi = 0; pi < entries.length; pi++) {
    var phaseEntry = entries[pi] || {};
    var phaseHasGlow = !phaseEntry.translationLine || phaseEntry.parentRole === 'current' || usesTrack;
    totalPhases += textOnly ? 1 : (1 + readabilityPhaseCount + (phaseHasGlow ? glowPhaseCount : 1));
  }
  root.add(contextGroup);
  root.add(readabilityGroup);
  return {
    payload: payload,
    mask: mask,
    worldW: worldW,
    worldH: worldH,
    pal: pal,
    motionProfile: motionProfile,
    root: root,
    contextGroup: contextGroup,
    readabilityGroup: readabilityGroup,
    rows: rows,
    usesTrack: usesTrack,
    activeLineIndex: activeLineIndex,
    activeLine: activeLine,
    entries: entries,
    lineStepWorld: lineStepWorld,
    translationLineStepWorld: translationLineStepWorld,
    visibleRadius: visibleRadius,
    textOnly: textOnly,
    activeMesh: activeMesh,
    activeMat: activeMat,
    activeWorldH: activeWorldH,
    activeTargetLineIndex: activeTargetLineIndex,
    cursor: 0,
    totalPhases: totalPhases,
    completedPhases: 0,
    pendingRow: null,
    pendingPhase: 'line',
    lastPhase: '',
    done: entries.length === 0
  };
}

function beginLyricRowLayerBuildEntry(state) {
  if (!state || state.done) return false;
  var i = state.cursor;
  if (i >= state.entries.length) {
    state.done = true;
    return false;
  }
  var entry = state.entries[i] || {};
  var virtualIndex = lyricLayerVirtualIndex(entry, i, state.activeLine, state.usesTrack);
  var delta = virtualIndex - state.activeLine;
  var entryLineIndex = entry.lineIndex != null && isFinite(Number(entry.lineIndex)) ? Number(entry.lineIndex) : null;
  var isActive = !entry.translationLine && (state.usesTrack ? entryLineIndex === state.activeLineIndex : Math.abs(delta) < 0.001);
  var lineMask = makeLyricLineMask(entry, state.mask, isActive);
  var lineWorldW = lyricRowLogicalWorldWidth(lineMask, state.worldW);
  var lineWorldH = lineWorldW * (lineMask.height / lineMask.width);
  var lineY = -delta * state.lineStepWorld;
  if (entry.translationLine) {
    var translationLayoutEntry = !state.usesTrack
      ? cloneStageLyricEntryForLayer(entry, { virtualIndex: virtualIndex })
      : entry;
    lineY = lyricTranslationAnchoredY(translationLayoutEntry, i, state.activeLine, state.lineStepWorld, state.translationLineStepWorld, state.activeLine, 0, Math.abs(delta) < 0.001, state.usesTrack);
  }
  var lineAbs = Math.min(5.5, Math.abs(delta));
  var lineZ = 0.055 - Math.pow(lineAbs, 1.06) * 0.145;
  var lineScale = clampRange(1 - lineAbs * 0.026, 0.84, 1.02);
  var fontScale = lyricTranslationMeshScale(entry);
  if (entry.translationLine) lineScale *= fontScale;
  var lineGeo = new THREE.PlaneGeometry(lineWorldW, lineWorldH, 1, 1);
  var material;
  if (!entry.translationLine) {
    material = makeLyricShaderMaterial(lineMask, state.pal, state.motionProfile);
    material.uniforms.uOpacity.value = 0;
    if (material.uniforms.uActiveMix) material.uniforms.uActiveMix.value = isActive ? 1 : 0;
  } else {
    material = makeLyricBackfaceReadableMaterial({
      map: lineMask.texture,
      opacity: 0,
      color: entry.translationLine
        ? lyricThreeColor(state.pal.highlight || state.pal.primary, '#eaf6ff', 0.42)
        : lyricThreeColor(state.pal.primary || state.pal.secondary, '#d6f8ff', 0.34)
    });
  }
  var mesh = new THREE.Mesh(lineGeo, material);
  mesh.renderOrder = isActive ? 43.4 : (42.6 - lineAbs * 0.015);
  mesh.position.set(0, lineY, lineZ);
  mesh.scale.setScalar(lineScale);
  mesh.visible = false;
  if (isActive) state.root.add(mesh);
  else state.contextGroup.add(mesh);

  var targetAlpha = entry.alpha == null ? 1 : clampRange(Number(entry.alpha), 0, 1);
  if (isActive) targetAlpha = 1;
  state.pendingRow = {
    mesh: mesh,
    mat: material,
    readability: null,
    readabilityMat: null,
    glow: null,
    glowMat: null,
    readabilityBuild: null,
    glowBuild: null,
    lineMask: lineMask,
    baseLineTexture: lineMask.texture,
    qualityTexture: null,
    qualityPendingTexture: null,
    qualityTier: 1,
    qualityPendingTier: 0,
    qualityRasterKey: '',
    qualityPendingKey: '',
    qualityQueuedKey: '',
    qualityBytes: 0,
    qualityPendingBytes: 0,
    qualityGeneration: 0,
    qualityLastUsedAt: 0,
    qualityHotUntil: 0,
    qualityWanted: false,
    qualityFallbackUntil: 0,
    qualitySelectionFrame: 0,
    qualityProjectedPoolBytes: 0,
    qualityProjectedTier: 0,
    lineWorldW: lineWorldW,
    lineWorldH: lineWorldH,
    text: entry.text || '',
    isActive: isActive,
    isPrimary: !entry.translationLine,
    isTranslation: !!entry.translationLine,
    targetAlpha: targetAlpha,
    baseY: lineY,
    baseZ: lineZ,
    baseScale: lineScale,
    viewportFitScale: 1,
    fontScale: fontScale,
    virtualIndex: virtualIndex,
    lineIndex: entryLineIndex,
    parentIndex: entry.parentIndex != null && isFinite(Number(entry.parentIndex)) ? Number(entry.parentIndex) : undefined,
    parentRole: entry.parentRole || '',
    delta: delta,
    renderWindowActive: false,
    renderRevealAt: 0,
    renderLineUploaded: false,
    renderReadabilityUploaded: false,
    renderGlowUploaded: false
  };
  state.pendingPhase = state.textOnly ? 'complete' : 'readability';
  state.lastPhase = 'row-line';
  state.completedPhases += 1;
  if (state.textOnly) {
    state.rows.push(state.pendingRow);
    if (isActive) {
      state.activeMesh = mesh;
      state.activeMat = material;
      state.activeWorldH = lineWorldH;
      if (entryLineIndex != null) state.activeTargetLineIndex = entryLineIndex;
    }
    state.cursor += 1;
    state.pendingRow = null;
    state.pendingPhase = 'line';
    state.done = state.cursor >= state.entries.length;
  }
  return true;
}

function appendLyricRowReadabilityLayer(state) {
  var row = state && state.pendingRow;
  if (!row || state.pendingPhase !== 'readability') return false;
  if (!row.readabilityBuild) row.readabilityBuild = beginLyricReadabilityTextureBuild(row.lineMask);
  var readabilityDone = stepLyricReadabilityTextureBuild(row.readabilityBuild);
  state.lastPhase = 'row-readability-' + (row.readabilityBuild.lastPhase || 'step');
  state.completedPhases += 1;
  if (!readabilityDone) return true;
  var readabilityTex = finishLyricReadabilityTextureBuild(row.readabilityBuild);
  var readabilityMat = makeLyricBackfaceReadableMaterial({
    map: readabilityTex,
    opacity: 0,
    color: 0xffffff
  });
  var readability = new THREE.Mesh(new THREE.PlaneGeometry(row.lineWorldW || state.worldW, row.lineWorldH, 1, 1), readabilityMat);
  readability.renderOrder = row.mesh.renderOrder - 0.05;
  readability.position.set(0, row.baseY, row.baseZ - 0.012);
  readability.scale.setScalar(row.baseScale);
  readability.visible = false;
  state.readabilityGroup.add(readability);
  row.readability = readability;
  row.readabilityMat = readabilityMat;
  row.readabilityBuild = null;
  state.pendingPhase = 'glow';
  return true;
}

function finishLyricRowLayerBuildEntry(state) {
  var row = state && state.pendingRow;
  if (!row || state.pendingPhase !== 'glow') return false;
  var glow = null;
  var glowMat = null;
  var shouldCreateRowGlow = !row.isTranslation || row.parentRole === 'current' || state.usesTrack;
  if (shouldCreateRowGlow) {
    if (!row.glowBuild) {
      var glowRaster = lyricGlowRasterMetrics(row.lineMask);
      row.glowBuild = beginLyricGlowTextureBuild(row.text || '', glowRaster.fontSize, glowRaster.textWidth, row.lineMask.lines, glowRaster.lineHeight, row.lineMask.fitScaleX, row.lineMask.entries, row.lineMask.activeLine, null, glowRaster.scale);
    }
    var glowDone = stepLyricGlowTextureBuild(row.glowBuild);
    state.lastPhase = 'row-glow-' + (row.glowBuild.lastPhase || 'step');
    state.completedPhases += 1;
    if (!glowDone) return true;
    var preparedGlowTexture = finishLyricGlowTextureBuild(row.glowBuild);
    var rowGlow = makeLyricRowGlowMesh({
      text: row.text,
      lineMask: row.lineMask,
      lineWorldH: row.lineWorldH,
      isTranslation: row.isTranslation,
      baseY: row.baseY,
      baseZ: row.baseZ,
      baseScale: row.baseScale
    }, state.pal, row.lineWorldW || state.worldW, preparedGlowTexture);
    if (rowGlow) {
      glow = rowGlow.glow;
      glowMat = rowGlow.glowMat;
      glow.visible = false;
      state.readabilityGroup.add(glow);
    }
    row.glowBuild = null;
  } else {
    state.lastPhase = 'row-glow-skip';
    state.completedPhases += 1;
  }
  row.glow = glow;
  row.glowMat = glowMat;
  state.rows.push(row);
  if (row.isActive) {
    state.activeMesh = row.mesh;
    state.activeMat = row.mat;
    state.activeWorldH = row.lineWorldH;
    if (row.lineIndex != null) state.activeTargetLineIndex = row.lineIndex;
  }
  state.cursor += 1;
  state.pendingRow = null;
  state.pendingPhase = 'line';
  state.done = state.cursor >= state.entries.length;
  return true;
}

function appendLyricRowLayerBuildPhase(state) {
  if (!state || state.done) return false;
  if (!state.pendingRow) return beginLyricRowLayerBuildEntry(state);
  if (state.pendingPhase === 'readability') return appendLyricRowReadabilityLayer(state);
  return finishLyricRowLayerBuildEntry(state);
}

function appendLyricRowLayerBuildEntry(state) {
  if (!state || state.done) return false;
  var startCursor = state.cursor;
  while (!state.done && state.cursor === startCursor) appendLyricRowLayerBuildPhase(state);
  return state.cursor > startCursor;
}

function stepLyricRowLayerGroupBuild(state, maxPhases, budgetMs) {
  if (!state || state.done) return true;
  var limit = Math.max(1, Number(maxPhases) || 1);
  var budget = Number(budgetMs);
  if (!isFinite(budget) || budget <= 0) budget = Infinity;
  var startedAt = typeof performance !== 'undefined' && performance.now ? performance.now() : Date.now();
  var completed = 0;
  while (!state.done && completed < limit) {
    appendLyricRowLayerBuildPhase(state);
    completed += 1;
    if (completed > 0 && budget !== Infinity) {
      var now = typeof performance !== 'undefined' && performance.now ? performance.now() : Date.now();
      if (now - startedAt >= budget) break;
    }
  }
  return !!state.done;
}

function finishLyricRowLayerGroupBuild(state) {
  if (!state) return null;
  return {
    group: state.root,
    contextGroup: state.contextGroup,
    readabilityGroup: state.readabilityGroup,
    rows: state.rows,
    activeMesh: state.activeMesh,
    activeMat: state.activeMat,
    activeWorldH: state.activeWorldH,
    usesTrack: state.usesTrack,
    displayMode: state.payload && state.payload.mode,
    trackKey: state.payload && state.payload.trackKey || '',
    trackStart: state.payload && state.payload.trackStart,
    trackEnd: state.payload && state.payload.trackEnd,
    trackLightweight: !!(state.payload && state.payload.trackLightweight),
    trackTextOnly: !!(state.payload && state.payload.trackTextOnly),
    trackTargetIndex: state.activeLine,
    trackTargetLineIndex: state.activeTargetLineIndex,
    trackTargetVirtualIndex: state.activeLine,
    trackVisibleRadius: state.visibleRadius,
    lineStepWorld: state.lineStepWorld,
    translationLineStepWorld: state.translationLineStepWorld
  };
}

function releaseLyricRowLayerBuildCanvas(build) {
  if (!build) return;
  if (build.texture && build.texture.dispose) build.texture.dispose();
  build.texture = null;
  if (build.canvas) {
    build.canvas.width = 1;
    build.canvas.height = 1;
  }
  build.ctx = null;
  build.canvas = null;
  build.sourceMask = null;
  build.mask = null;
  build.entries = null;
  build.lines = null;
  build.drawLines = null;
}

function cancelLyricRowLayerGroupBuild(state) {
  if (!state) return;
  var pendingRow = state.pendingRow;
  if (pendingRow) {
    releaseLyricRowLayerBuildCanvas(pendingRow.readabilityBuild);
    releaseLyricRowLayerBuildCanvas(pendingRow.glowBuild);
    pendingRow.readabilityBuild = null;
    pendingRow.glowBuild = null;
  }
  if (state.root) disposeLyricMesh(state.root);
  state.pendingRow = null;
  state.entries = null;
  state.rows = null;
  state.root = null;
  state.contextGroup = null;
  state.readabilityGroup = null;
  state.done = true;
}

function makeLyricRowLayerGroup(payload, mask, worldW, worldH, pal, motionProfile) {
  var state = beginLyricRowLayerGroupBuild(payload, mask, worldW, worldH, pal, motionProfile);
  while (!stepLyricRowLayerGroupBuild(state, 1024, Infinity)) { /* synchronous compatibility path */ }
  return finishLyricRowLayerGroupBuild(state);
}

var lyricRenderUploadFrameBudget = { frame: 0, remaining: 1, consumed: 0, maxConsumed: 0 };

var lyricQualityState = {
  queue: [],
  timer: 0,
  idle: 0,
  generation: 1,
  residents: [],
  bytes: 0,
  lastBuildMs: 0,
  frameCandidates: [],
  frameCommits: [],
  selectionFrame: 0,
  deferFinalize: false,
  transitionBudgetUntil: 0,
  transitionBaseBytes: 0
};

function lyricQualityNowMs() {
  return typeof performance !== 'undefined' && performance.now ? performance.now() : Date.now();
}

function lyricQualityDisposeTexture(texture) {
  if (!texture) return;
  if (typeof disposeOwnedLyricTexture === 'function') disposeOwnedLyricTexture(texture);
  else if (!texture.userData || !texture.userData.__mineradioDisposed) {
    texture.userData = texture.userData || {};
    texture.userData.__mineradioDisposed = true;
    if (texture.dispose) texture.dispose();
  }
  if (texture.image && texture.image.tagName === 'CANVAS') {
    texture.image.width = 1;
    texture.image.height = 1;
  }
}

function lyricQualityResidentIndex(row) {
  return lyricQualityState.residents.indexOf(row);
}

function lyricQualityRememberRow(row) {
  if (row && lyricQualityResidentIndex(row) < 0) lyricQualityState.residents.push(row);
}

function lyricQualityForgetRow(row) {
  var index = lyricQualityResidentIndex(row);
  if (index >= 0) lyricQualityState.residents.splice(index, 1);
}

function lyricQualityOwnerActive(data, row) {
  return !!(
    data && data.__mineradioLyricQualityDisposed !== true &&
    Array.isArray(data.rowLayers) && (!row || data.rowLayers.indexOf(row) >= 0)
  );
}

function lyricQualityHasPendingTexture() {
  for (var i = 0; i < lyricQualityState.residents.length; i++) {
    if (lyricQualityState.residents[i] && lyricQualityState.residents[i].qualityPendingTexture) return true;
  }
  return false;
}

function lyricQualityCurrentMap(row) {
  return row && row.mat && row.mat.uniforms && row.mat.uniforms.uMap
    ? row.mat.uniforms.uMap.value
    : (row && row.mat ? row.mat.map : null);
}

function setLyricRowTextureMap(row, texture) {
  if (!row || !row.mat || !texture) return false;
  if (row.mat.uniforms && row.mat.uniforms.uMap) row.mat.uniforms.uMap.value = texture;
  else row.mat.map = texture;
  return true;
}

function lyricQualityRecount() {
  var bytes = 0;
  for (var i = lyricQualityState.residents.length - 1; i >= 0; i--) {
    var row = lyricQualityState.residents[i];
    if (!row || (!row.qualityTexture && !row.qualityPendingTexture)) {
      lyricQualityState.residents.splice(i, 1);
      continue;
    }
    bytes += Math.max(0, Number(row.qualityBytes) || 0) + Math.max(0, Number(row.qualityPendingBytes) || 0);
  }
  lyricQualityState.bytes = bytes;
  return bytes;
}

function updateLyricQualityStats(tier) {
  lyricQualityRecount();
  if (typeof window === 'undefined') return;
  var pending = 0;
  var targetWidth = 0;
  for (var i = 0; i < lyricQualityState.residents.length; i++) {
    var row = lyricQualityState.residents[i];
    if (row && row.qualityPendingTexture) pending += 1;
    var texture = row && (row.qualityPendingTexture || row.qualityTexture);
    if (texture && texture.image) targetWidth = Math.max(targetWidth, Number(texture.image.width) || 0);
  }
  window.__mineradioLyricQualityStats = {
    tier: clampRange(Math.round(Number(tier) || lyricTextureClarityScale()), 1, 4),
    bytes: lyricQualityState.bytes,
    budget: lyricQualityPoolBudgetBytes(tier || lyricTextureClarityScale()),
    rows: lyricQualityState.residents.length,
    pending: pending + lyricQualityState.queue.length,
    targetW: targetWidth,
    lastBuildMs: Math.round(lyricQualityState.lastBuildMs * 100) / 100
  };
}

function releaseLyricRowQuality(row, restoreBase) {
  if (!row) return;
  row.qualityGeneration = (Number(row.qualityGeneration) || 0) + 1;
  row.qualityQueuedKey = '';
  row.qualityPendingKey = '';
  if (restoreBase !== false && row.baseLineTexture && lyricQualityCurrentMap(row) !== row.baseLineTexture) {
    setLyricRowTextureMap(row, row.baseLineTexture);
  }
  var qualityTexture = row.qualityTexture;
  var pendingTexture = row.qualityPendingTexture;
  row.qualityTexture = null;
  row.qualityPendingTexture = null;
  row.qualityTier = 1;
  row.qualityPendingTier = 0;
  row.qualityRasterKey = '';
  row.qualityBytes = 0;
  row.qualityPendingBytes = 0;
  row.qualityWanted = false;
  row.qualityFallbackUntil = 0;
  row.qualitySelectionFrame = 0;
  row.qualityProjectedPoolBytes = 0;
  row.qualityProjectedTier = 0;
  lyricQualityForgetRow(row);
  if (qualityTexture && qualityTexture !== row.baseLineTexture) lyricQualityDisposeTexture(qualityTexture);
  if (pendingTexture && pendingTexture !== row.baseLineTexture && pendingTexture !== qualityTexture) lyricQualityDisposeTexture(pendingTexture);
  lyricQualityRecount();
}

function discardLyricRowPendingQuality(row) {
  if (!row) return;
  var pendingTexture = row.qualityPendingTexture;
  row.qualityPendingTexture = null;
  row.qualityPendingTier = 0;
  row.qualityPendingKey = '';
  row.qualityPendingBytes = 0;
  if (pendingTexture && pendingTexture !== row.baseLineTexture && pendingTexture !== row.qualityTexture) lyricQualityDisposeTexture(pendingTexture);
}

function invalidateLyricQualityTextures(reason, options) {
  options = options || {};
  var releaseCommitted = options.release === true || /clear-stage-lyrics|hard-release/i.test(String(reason || ''));
  lyricQualityState.generation += 1;
  if (lyricQualityState.timer) {
    emilyLyricClearTimeout(lyricQualityState.timer);
    lyricQualityState.timer = 0;
  }
  if (lyricQualityState.idle) {
    if (typeof cancelIdleCallback === 'function') emilyLyricCancelIdleCallback(lyricQualityState.idle);
    lyricQualityState.idle = 0;
  }
  for (var queuedIndex = 0; queuedIndex < lyricQualityState.queue.length; queuedIndex++) {
    var queuedRow = lyricQualityState.queue[queuedIndex] && lyricQualityState.queue[queuedIndex].row;
    if (!queuedRow) continue;
    queuedRow.qualityGeneration = (Number(queuedRow.qualityGeneration) || 0) + 1;
    queuedRow.qualityQueuedKey = '';
    queuedRow.qualityWanted = false;
  }
  lyricQualityState.queue.length = 0;
  var rows = lyricQualityState.residents.slice();
  var fallbackHotUntil = lyricQualityNowMs() + 3200;
  for (var i = 0; i < rows.length; i++) {
    var row = rows[i];
    if (!row) continue;
    if (releaseCommitted) {
      releaseLyricRowQuality(row, true);
      continue;
    }
    // Keep the currently displayed quality texture as a visual fallback.
    // The new tier replaces it atomically after its own upload budget turn,
    // so changing quality or starting a track crossfade never flashes 1x.
    row.qualityGeneration = (Number(row.qualityGeneration) || 0) + 1;
    row.qualityQueuedKey = '';
    row.qualityWanted = !!row.qualityTexture;
    row.qualityHotUntil = Math.max(Number(row.qualityHotUntil) || 0, fallbackHotUntil);
    row.qualityFallbackUntil = Math.max(Number(row.qualityFallbackUntil) || 0, fallbackHotUntil);
    discardLyricRowPendingQuality(row);
    if (!row.qualityTexture) lyricQualityForgetRow(row);
  }
  lyricQualityRecount();
  if (releaseCommitted) {
    lyricQualityState.transitionBudgetUntil = 0;
    lyricQualityState.transitionBaseBytes = 0;
  } else {
    lyricQualityState.transitionBudgetUntil = fallbackHotUntil;
    lyricQualityState.transitionBaseBytes = lyricQualityState.bytes;
  }
  updateLyricQualityStats(lyricTextureClarityScale());
}

function lyricQualityInputPending() {
  var scheduling = typeof navigator !== 'undefined' && navigator.scheduling;
  return !!(scheduling && typeof scheduling.isInputPending === 'function' && scheduling.isInputPending());
}

function lyricQualityEffectiveBudgetBytes(tier, oneReplacementBytes) {
  var budget = lyricQualityPoolBudgetBytes(tier);
  var now = lyricQualityNowMs();
  if (Number(lyricQualityState.transitionBudgetUntil) > now) {
    budget = Math.max(budget, Math.max(0, Number(lyricQualityState.transitionBaseBytes) || 0) + Math.max(0, Number(oneReplacementBytes) || 0));
  } else if (lyricQualityState.transitionBudgetUntil) {
    lyricQualityState.transitionBudgetUntil = 0;
    lyricQualityState.transitionBaseBytes = 0;
  }
  return budget;
}

function lyricQualityEffectiveMaxRows() {
  return lyricQualityMaxResidentRows() + (Number(lyricQualityState.transitionBudgetUntil) > lyricQualityNowMs() ? 1 : 0);
}

function lyricQualityEnsureCapacity(extraBytes, pinnedRow, tier) {
  var budget = lyricQualityEffectiveBudgetBytes(tier, extraBytes);
  var maxRows = lyricQualityEffectiveMaxRows();
  lyricQualityRecount();
  if (!budget || extraBytes > budget) return false;
  // A quality build keeps the committed texture alive until the next upload
  // turn.  Permit that one atomic replacement even when an old 4x pool is
  // temporarily larger than the new 2x/3x pool, but never let a second
  // pending texture accumulate behind it.
  if (lyricQualityHasPendingTexture()) return false;
  var now = lyricQualityNowMs();
  var pinnedResident = lyricQualityResidentIndex(pinnedRow) >= 0;
  var atomicReplacement = !!(
    pinnedResident && pinnedRow && pinnedRow.qualityTexture &&
    Number(pinnedRow.qualitySelectionFrame) === lyricQualityState.selectionFrame &&
    Number(pinnedRow.qualityProjectedTier) === Number(tier) &&
    Number(pinnedRow.qualityProjectedPoolBytes) > 0
  );
  var candidates = lyricQualityState.residents.filter(function (row) {
    return row && row !== pinnedRow && row.qualityWanted !== true && Number(row.qualityFallbackUntil) <= now;
  });
  candidates.sort(function (a, b) {
    return (Number(a.qualityLastUsedAt) || 0) - (Number(b.qualityLastUsedAt) || 0);
  });
  while ((lyricQualityState.bytes + extraBytes > budget || (!pinnedResident && lyricQualityState.residents.length >= maxRows)) && candidates.length) {
    releaseLyricRowQuality(candidates.shift(), true);
  }
  lyricQualityRecount();
  if (atomicReplacement) {
    return pinnedResident && Number(pinnedRow.qualityProjectedPoolBytes) <= budget;
  }
  return lyricQualityState.bytes + extraBytes <= budget && (pinnedResident || lyricQualityState.residents.length < maxRows);
}

function scheduleLyricQualityBuild(delay) {
  if (lyricQualityState.timer || lyricQualityState.idle || !lyricQualityState.queue.length) return;
  if (delay > 0) {
    lyricQualityState.timer = emilyLyricSetTimeout(function () {
      lyricQualityState.timer = 0;
      scheduleLyricQualityBuild(0);
    }, delay);
    return;
  }
  var run = function (deadline) {
    lyricQualityState.idle = 0;
    if (!lyricQualityState.queue.length) return;
    if ((typeof isProgressDragPreviewActive === 'function' && isProgressDragPreviewActive()) || lyricQualityInputPending()) {
      scheduleLyricQualityBuild(72);
      return;
    }
    if (deadline && !deadline.didTimeout && typeof deadline.timeRemaining === 'function' && deadline.timeRemaining() < 5) {
      scheduleLyricQualityBuild(24);
      return;
    }
    lyricQualityState.queue.sort(function (a, b) { return a.priority - b.priority; });
    var job = lyricQualityState.queue.shift();
    var row = job && job.row;
    var now = lyricQualityNowMs();
    if (!row || job.globalGeneration !== lyricQualityState.generation || job.rowGeneration !== row.qualityGeneration || row.qualityQueuedKey !== job.key || row.qualityWanted !== true || Number(row.qualityHotUntil) <= now || !lyricQualityOwnerActive(job.data, row)) {
      if (row && row.qualityQueuedKey === (job && job.key)) row.qualityQueuedKey = '';
      scheduleLyricQualityBuild(0);
      return;
    }
    row.qualityQueuedKey = '';
    // Capacity is checked before the expensive canvas render. Hot rows are
    // never evicted merely to satisfy another hot row; when two lyric roots
    // briefly overlap, the newcomer waits instead of causing build/dispose
    // oscillation every frame.
    if (!lyricQualityEnsureCapacity(job.bytes, row, job.tier)) {
      scheduleLyricQualityBuild(0);
      return;
    }
    var startedAt = lyricQualityNowMs();
    var built = makeLyricQualityTexture(row.lineMask, job.tier);
    lyricQualityState.lastBuildMs = lyricQualityNowMs() - startedAt;
    if (!built || job.globalGeneration !== lyricQualityState.generation || job.rowGeneration !== row.qualityGeneration || row.qualityWanted !== true || Number(row.qualityHotUntil) <= lyricQualityNowMs() || !lyricQualityOwnerActive(job.data, row)) {
      if (built && built.texture) lyricQualityDisposeTexture(built.texture);
      scheduleLyricQualityBuild(0);
      return;
    }
    if (!lyricQualityEnsureCapacity(built.bytes, row, job.tier)) {
      lyricQualityDisposeTexture(built.texture);
      scheduleLyricQualityBuild(48);
      return;
    }
    if (row.qualityPendingTexture && row.qualityPendingTexture !== row.qualityTexture) lyricQualityDisposeTexture(row.qualityPendingTexture);
    row.qualityPendingTexture = built.texture;
    row.qualityPendingTier = built.tier;
    row.qualityPendingKey = built.key;
    row.qualityPendingBytes = built.bytes;
    row.qualityLastUsedAt = lyricQualityNowMs();
    lyricQualityRememberRow(row);
    updateLyricQualityStats(job.tier);
    scheduleLyricQualityBuild(0);
  };
  if (typeof requestIdleCallback === 'function') {
    lyricQualityState.idle = emilyLyricRequestIdleCallback(run, { timeout: 180 });
  } else {
    lyricQualityState.timer = emilyLyricSetTimeout(function () {
      lyricQualityState.timer = 0;
      run({ didTimeout: true, timeRemaining: function () { return 8; } });
    }, 18);
  }
}

function queueLyricRowQuality(data, row, tier, priority) {
  if (!lyricQualityOwnerActive(data, row) || !row.lineMask || tier <= 1 || row.qualityWanted !== true || Number(row.qualityHotUntil) <= lyricQualityNowMs()) return;
  var target = lyricQualityTargetMetrics(row.lineMask, tier);
  if (!target) return;
  var key = target.tier + 'x|' + target.width + 'x' + target.height + '|' + (Number(row.lineMask.stoneSeed) || 0);
  if ((row.qualityTexture && row.qualityTier === tier && row.qualityRasterKey === key) || (row.qualityPendingTexture && row.qualityPendingTier === tier && row.qualityPendingKey === key) || row.qualityQueuedKey === key) return;
  row.qualityGeneration = (Number(row.qualityGeneration) || 0) + 1;
  row.qualityQueuedKey = key;
  lyricQualityState.queue.push({
    data: data,
    row: row,
    tier: tier,
    key: key,
    priority: Number(priority) || 50,
    bytes: target.bytes,
    rowGeneration: row.qualityGeneration,
    globalGeneration: lyricQualityState.generation
  });
  scheduleLyricQualityBuild(0);
}

function pruneLyricQualityQueue(now) {
  now = Number(now) || lyricQualityNowMs();
  if (!lyricQualityState.queue.length) return;
  lyricQualityState.queue = lyricQualityState.queue.filter(function (job) {
    var row = job && job.row;
    var valid = !!(row && job.globalGeneration === lyricQualityState.generation && job.rowGeneration === row.qualityGeneration && row.qualityQueuedKey === job.key && row.qualityWanted === true && Number(row.qualityHotUntil) > now && lyricQualityOwnerActive(job.data, row));
    if (!valid && row && row.qualityQueuedKey === (job && job.key)) row.qualityQueuedKey = '';
    return valid;
  });
}

function disposeLyricQualityOwner(data) {
  if (!data) return;
  data.__mineradioLyricQualityDisposed = true;
  var rows = Array.isArray(data.rowLayers) ? data.rowLayers.slice() : [];
  lyricQualityState.frameCandidates = lyricQualityState.frameCandidates.filter(function (candidate) {
    return candidate && candidate.data !== data && rows.indexOf(candidate.row) < 0;
  });
  lyricQualityState.frameCommits = lyricQualityState.frameCommits.filter(function (candidate) {
    return candidate && candidate.data !== data && rows.indexOf(candidate.row) < 0;
  });
  lyricQualityState.queue = lyricQualityState.queue.filter(function (job) {
    var remove = !!(job && (job.data === data || rows.indexOf(job.row) >= 0));
    if (remove && job.row && job.row.qualityQueuedKey === job.key) job.row.qualityQueuedKey = '';
    return !remove;
  });
  for (var i = 0; i < rows.length; i++) releaseLyricRowQuality(rows[i], true);
  pruneLyricQualityQueue(lyricQualityNowMs());
  updateLyricQualityStats(lyricTextureClarityScale());
}

function commitLyricRowQuality(row) {
  if (!row || lyricQualityState.deferFinalize || row.qualityWanted !== true) return false;
  if (row.qualityPendingTexture) {
    var previous = row.qualityTexture;
    row.qualityTexture = row.qualityPendingTexture;
    row.qualityTier = row.qualityPendingTier;
    row.qualityRasterKey = row.qualityPendingKey;
    row.qualityBytes = row.qualityPendingBytes;
    row.qualityPendingTexture = null;
    row.qualityPendingTier = 0;
    row.qualityPendingKey = '';
    row.qualityPendingBytes = 0;
    setLyricRowTextureMap(row, row.qualityTexture);
    row.qualityFallbackUntil = 0;
    if (previous && previous !== row.qualityTexture && previous !== row.baseLineTexture) lyricQualityDisposeTexture(previous);
  } else if (row.qualityTexture) {
    setLyricRowTextureMap(row, row.qualityTexture);
  } else return false;
  row.qualityLastUsedAt = lyricQualityNowMs();
  lyricQualityRememberRow(row);
  lyricQualityRecount();
  return true;
}

function beginLyricQualitySelectionFrame(deferFinalize) {
  lyricQualityState.selectionFrame += 1;
  lyricQualityState.frameCandidates.length = 0;
  lyricQualityState.frameCommits.length = 0;
  lyricQualityState.deferFinalize = deferFinalize === true;
  for (var residentIndex = 0; residentIndex < lyricQualityState.residents.length; residentIndex++) {
    var residentRow = lyricQualityState.residents[residentIndex];
    if (residentRow) residentRow.qualityWanted = false;
  }
  for (var queueIndex = 0; queueIndex < lyricQualityState.queue.length; queueIndex++) {
    var queuedRow = lyricQualityState.queue[queueIndex] && lyricQualityState.queue[queueIndex].row;
    if (queuedRow) queuedRow.qualityWanted = false;
  }
}

function registerLyricQualityCandidates(data, candidates, tier, rootPriority, buildDeferred) {
  if (!lyricQualityOwnerActive(data) || !Array.isArray(candidates) || !candidates.length || tier <= 1) return;
  rootPriority = Number(rootPriority) || 0;
  for (var i = 0; i < candidates.length; i++) {
    var candidate = candidates[i];
    if (!candidate || !candidate.row) continue;
    lyricQualityState.frameCandidates.push({
      data: data,
      row: candidate.row,
      tier: tier,
      priority: rootPriority + (Number(candidate.priority) || 50),
      hotMs: Number(candidate.hotMs) || 620,
      buildDeferred: buildDeferred === true
    });
  }
}

function registerLyricQualityCommitCandidate(data, row, priority) {
  if (!lyricQualityOwnerActive(data, row) || !row || (!row.qualityPendingTexture && (!row.qualityTexture || lyricQualityCurrentMap(row) === row.qualityTexture))) return;
  lyricQualityState.frameCommits.push({
    data: data,
    row: row,
    priority: Number(priority) || 50
  });
}

function commitDeferredLyricQualityRows() {
  if (!lyricQualityState.frameCommits.length) return false;
  var commits = lyricQualityState.frameCommits.slice().sort(function (a, b) { return a.priority - b.priority; });
  var seen = [];
  for (var i = 0; i < commits.length; i++) {
    var candidate = commits[i];
    var row = candidate && candidate.row;
    if (!row || seen.indexOf(row) >= 0 || !lyricQualityOwnerActive(candidate.data, row)) continue;
    seen.push(row);
    if (row.qualityWanted !== true) continue;
    if (!row.qualityPendingTexture && (!row.qualityTexture || lyricQualityCurrentMap(row) === row.qualityTexture)) continue;
    if (!consumeLyricRenderUploadFrameBudget()) return false;
    return commitLyricRowQuality(row);
  }
  return false;
}

function lyricQualityCandidateTarget(candidate) {
  if (!candidate || !candidate.row || !candidate.row.lineMask) return null;
  var target = lyricQualityTargetMetrics(candidate.row.lineMask, candidate.tier);
  if (!target) return null;
  return {
    metrics: target,
    key: target.tier + 'x|' + target.width + 'x' + target.height + '|' + (Number(candidate.row.lineMask.stoneSeed) || 0)
  };
}

function lyricQualityRowMatchesTarget(row, targetInfo) {
  if (!row || !targetInfo) return false;
  var tier = targetInfo.metrics.tier;
  var key = targetInfo.key;
  return !!(
    (row.qualityTexture && row.qualityTier === tier && row.qualityRasterKey === key) ||
    (row.qualityPendingTexture && row.qualityPendingTier === tier && row.qualityPendingKey === key)
  );
}

function finalizeLyricQualitySelectionFrame() {
  lyricQualityState.deferFinalize = false;
  var tier = lyricTextureClarityScale();
  var now = lyricQualityNowMs();
  if (tier <= 1) {
    var baseRows = lyricQualityState.residents.slice();
    for (var baseIndex = 0; baseIndex < baseRows.length; baseIndex++) releaseLyricRowQuality(baseRows[baseIndex], true);
    pruneLyricQualityQueue(now);
    updateLyricQualityStats(tier);
    return;
  }
  var sorted = lyricQualityState.frameCandidates.slice().sort(function (a, b) { return a.priority - b.priority; });
  var candidates = [];
  var candidateRows = [];
  for (var sortedIndex = 0; sortedIndex < sorted.length; sortedIndex++) {
    var sortedCandidate = sorted[sortedIndex];
    if (!sortedCandidate || !lyricQualityOwnerActive(sortedCandidate.data, sortedCandidate.row) || candidateRows.indexOf(sortedCandidate.row) >= 0) continue;
    var targetInfo = lyricQualityCandidateTarget(sortedCandidate);
    if (!targetInfo) continue;
    sortedCandidate.targetInfo = targetInfo;
    candidates.push(sortedCandidate);
    candidateRows.push(sortedCandidate.row);
  }
  var maxRows = lyricQualityEffectiveMaxRows();
  var desiredRows = [];
  var desiredRowProjectedBytes = [];
  var desiredProjectedBytes = 0;
  var largestSelectionItem = 0;
  function rememberDesired(row, projectedBytes) {
    if (!row || desiredRows.indexOf(row) >= 0 || desiredRows.length >= maxRows) return false;
    desiredRows.push(row);
    var safeProjectedBytes = Math.max(0, Number(projectedBytes) || 0);
    desiredRowProjectedBytes.push(safeProjectedBytes);
    desiredProjectedBytes += safeProjectedBytes;
    return true;
  }
  var fallbackRows = lyricQualityState.residents.filter(function (row) {
    return row && (row.qualityTexture || row.qualityPendingTexture) && Number(row.qualityFallbackUntil) > now;
  }).sort(function (a, b) {
    return (Number(b.qualityLastUsedAt) || 0) - (Number(a.qualityLastUsedAt) || 0);
  });
  for (var fallbackIndex = 0; fallbackIndex < fallbackRows.length; fallbackIndex++) {
    var fallbackRow = fallbackRows[fallbackIndex];
    rememberDesired(fallbackRow, Math.max(0, Number(fallbackRow.qualityBytes) || 0) + Math.max(0, Number(fallbackRow.qualityPendingBytes) || 0));
  }
  // Select the current root first, then its nearest rows, using both the row
  // count and byte pool. Existing low-priority textures never get to reserve
  // the whole pool ahead of a newly active line merely because they already
  // happen to be resident.
  for (var selectionIndex = 0; selectionIndex < candidates.length; selectionIndex++) {
    var selectionCandidate = candidates[selectionIndex];
    if (desiredRows.indexOf(selectionCandidate.row) >= 0) continue;
    if (desiredRows.length >= maxRows) break;
    var selectionBytes = selectionCandidate.targetInfo.metrics.bytes;
    var nextLargestSelectionItem = Math.max(largestSelectionItem, selectionBytes);
    if (desiredProjectedBytes + selectionBytes > lyricQualityEffectiveBudgetBytes(tier, nextLargestSelectionItem)) continue;
    if (rememberDesired(selectionCandidate.row, selectionBytes)) largestSelectionItem = nextLargestSelectionItem;
  }
  var residentRows = lyricQualityState.residents.slice();
  for (var releaseIndex = 0; releaseIndex < residentRows.length; releaseIndex++) {
    var releaseRow = residentRows[releaseIndex];
    if (desiredRows.indexOf(releaseRow) < 0) releaseLyricRowQuality(releaseRow, true);
  }
  lyricQualityRecount();
  var buildCandidates = [];
  for (var candidateIndex = 0; candidateIndex < candidates.length; candidateIndex++) {
    var candidate = candidates[candidateIndex];
    var row = candidate.row;
    if (desiredRows.indexOf(row) < 0) continue;
    row.qualityWanted = true;
    row.qualityHotUntil = Math.max(Number(row.qualityHotUntil) || 0, now + candidate.hotMs);
    row.qualityLastUsedAt = now;
    var targetBytes = candidate.targetInfo.metrics.bytes;
    var desiredRowIndex = desiredRows.indexOf(row);
    var selectedProjectedBytes = desiredRowIndex >= 0 ? desiredRowProjectedBytes[desiredRowIndex] : targetBytes;
    var replacementProjectedPoolBytes = Math.max(0, desiredProjectedBytes - selectedProjectedBytes + targetBytes);
    row.qualitySelectionFrame = lyricQualityState.selectionFrame;
    row.qualityProjectedPoolBytes = replacementProjectedPoolBytes;
    row.qualityProjectedTier = tier;
    if (lyricQualityRowMatchesTarget(row, candidate.targetInfo)) continue;
    if (replacementProjectedPoolBytes > lyricQualityEffectiveBudgetBytes(tier, targetBytes)) continue;
    if (!candidate.buildDeferred) buildCandidates.push(candidate);
  }
  for (var desiredIndex = 0; desiredIndex < desiredRows.length; desiredIndex++) {
    var desiredRow = desiredRows[desiredIndex];
    if (!desiredRow) continue;
    desiredRow.qualityWanted = true;
    if (Number(desiredRow.qualityFallbackUntil) > now) desiredRow.qualityHotUntil = Math.max(Number(desiredRow.qualityHotUntil) || 0, Number(desiredRow.qualityFallbackUntil));
  }
  for (var buildIndex = 0; buildIndex < buildCandidates.length; buildIndex++) {
    var buildCandidate = buildCandidates[buildIndex];
    queueLyricRowQuality(buildCandidate.data, buildCandidate.row, buildCandidate.tier, buildCandidate.priority);
  }
  pruneLyricQualityQueue(now);
  commitDeferredLyricQualityRows();
  updateLyricQualityStats(tier);
}

function resetLyricRenderUploadFrameBudget(deferQualityFinalize) {
  lyricRenderUploadFrameBudget.frame += 1;
  lyricRenderUploadFrameBudget.remaining = 1;
  lyricRenderUploadFrameBudget.consumed = 0;
  beginLyricQualitySelectionFrame(deferQualityFinalize);
  if (typeof window !== 'undefined') {
    window.__mineradioLyricUploadBudgetStats = {
      frame: lyricRenderUploadFrameBudget.frame,
      consumed: 0,
      remaining: 1,
      maxConsumed: lyricRenderUploadFrameBudget.maxConsumed
    };
  }
}

function consumeLyricRenderUploadFrameBudget() {
  if (lyricRenderUploadFrameBudget.remaining <= 0) return false;
  lyricRenderUploadFrameBudget.remaining -= 1;
  lyricRenderUploadFrameBudget.consumed += 1;
  lyricRenderUploadFrameBudget.maxConsumed = Math.max(lyricRenderUploadFrameBudget.maxConsumed, lyricRenderUploadFrameBudget.consumed);
  if (typeof window !== 'undefined') {
    window.__mineradioLyricUploadBudgetStats = {
      frame: lyricRenderUploadFrameBudget.frame,
      consumed: lyricRenderUploadFrameBudget.consumed,
      remaining: lyricRenderUploadFrameBudget.remaining,
      maxConsumed: lyricRenderUploadFrameBudget.maxConsumed
    };
  }
  return true;
}

// A resident text-only row still contributes to the continuous track's
// displayed-scroll median. Keep its authored easing even while it is far out
// of the render/prewarm windows; only the window/effect/material work can sleep.
function advanceLyricRowTextMotion(row, xTarget, yTarget, zTarget, scaleTarget, ease, xEase, maxYStep) {
  var mesh = row.mesh;
  mesh.position.x += (xTarget - mesh.position.x) * xEase;
  var yStep = (yTarget - mesh.position.y) * ease;
  if (maxYStep != null) yStep = clampRange(yStep, -maxYStep, maxYStep);
  mesh.position.y += yStep;
  mesh.position.z += (zTarget - mesh.position.z) * ease;
  mesh.scale.setScalar(mesh.scale.x + (scaleTarget - mesh.scale.x) * ease);
}

function updateLyricRowLayers(data, opts) {
  if (!data || !data.rowLayers || !data.rowLayers.length) return;
  opts = opts || {};
  var opacity = clampRange(Number(opts.opacity) || 0, 0, 1);
  var readability = clampRange(Number(opts.readability) || 0.58, 0, 1);
  var contextIntro = opts.contextIntro == null ? 1 : clampRange(Number(opts.contextIntro) || 0, 0, 1);
  var shownProgress = clampRange(Number(opts.shownProgress) || 0, 0, 1);
  var contextDrift = Number(opts.contextDrift) || 0;
  var style = opts.style || 'glass';
  var t = Number(opts.time) || 0;
  var seed = Number(opts.seed) || 0;
  var renderBase = opts.renderBase == null ? 43 : Number(opts.renderBase);
  if (!isFinite(renderBase)) renderBase = 43;
  if (data.rowLayerGroup) data.rowLayerGroup.renderOrder = renderBase;
  if (data.contextGroup) data.contextGroup.renderOrder = renderBase;
  if (data.readabilityGroup) data.readabilityGroup.renderOrder = renderBase;
  var translationMode = normalizeLyricTranslationMode(fx && fx.lyricTranslationMode);
  var displayMode = normalizeLyricDisplayMode(data.displayMode || (fx && fx.lyricDisplayMode));
  var singleLineStaticSwap = displayMode === 'single' && !data.usesTrack;
  var currentTranslationOpacity = lyricTranslationOpacityValue();
  var previewMotionLock = opts.previewMotionLock === true;
  var motionBlend = previewMotionLock ? 0 : clampRange(opts.motionBlend == null ? 1 : Number(opts.motionBlend) || 0, 0, 1);
  var jitterX = (Number(opts.jitterX) || 0) * motionBlend;
  var jitterY = (Number(opts.jitterY) || 0) * motionBlend;
  var verticalFloatOn = !previewMotionLock && motionBlend > 0.001 && (typeof lyricVerticalFloatEnabled === 'function' ? lyricVerticalFloatEnabled() : true);
  var baseEase = opts.ease == null ? 0.16 : clampRange(Number(opts.ease) || 0.16, 0.04, 1);
  var frameDelta = Number(opts.deltaTime);
  var frameScale = emilyFrameScale(frameDelta);
  // Preserve the 60 Hz feel while keeping the same motion duration when a
  // display changes refresh rate or briefly misses a frame.
  var ease = 1 - Math.pow(1 - baseEase, frameScale);
  var pendingPayload = data.trackPersistent && data.trackPendingPayload ? data.trackPendingPayload : null;
  var pendingTargetLineIndex = pendingPayload && pendingPayload.trackIndex != null && isFinite(Number(pendingPayload.trackIndex))
    ? Number(pendingPayload.trackIndex)
    : null;
  // Loading may postpone the material/progress commit, but it must not
  // postpone the motion target.  Feeding every preview target into the same
  // track is what preserves the private build's continuous two-stage scroll.
  var targetLineIndex = pendingTargetLineIndex != null
    ? pendingTargetLineIndex
    : (opts.targetLineIndex != null && isFinite(Number(opts.targetLineIndex))
      ? Number(opts.targetLineIndex)
      : (isFinite(Number(data.trackTargetLineIndex)) ? Number(data.trackTargetLineIndex) : 0));
  var targetIndex = pendingTargetLineIndex != null
    ? lyricPrimaryVirtualIndex(targetLineIndex)
    : (opts.targetVirtualIndex != null && isFinite(Number(opts.targetVirtualIndex))
      ? Number(opts.targetVirtualIndex)
      : (isFinite(Number(data.trackTargetVirtualIndex)) ? Number(data.trackTargetVirtualIndex) : lyricPrimaryVirtualIndex(targetLineIndex)));
  var baseTrackEase = opts.trackEase == null ? clampRange(baseEase * 1.16, 0.08, 0.34) : clampRange(Number(opts.trackEase) || 0.18, 0.04, 0.60);
  var trackEase = 1 - Math.pow(1 - baseTrackEase, frameScale);
  var nowMs = (typeof performance !== 'undefined' && performance.now) ? performance.now() : Date.now();
  var trackTargetJustCommitted = !!(data.trackPersistent && isFinite(Number(data.trackTargetCommittedAt)) && nowMs - Number(data.trackTargetCommittedAt) <= 34);
  var initialTextRevealPending = !!(data.usesTrack && data.renderInitialTextReady !== true);
  var textureEffectsAllowed = !initialTextRevealPending;
  var persistentTrackTransparentPrewarm = !!(data.usesTrack && data.trackPersistent && !initialTextRevealPending);
  var visibleRadiusForSnap = Math.max(1.2, Number(data.trackVisibleRadius) || 3);
  var currentScrollOffset = Number(data.trackScrollOffset);
  // Progress preview only suppresses decorative drift.  It must never turn
  // the shared lyric track into an integer, per-line snap.  Once the track is
  // primed, keep the same two-stage easing used by normal playback even when
  // the pointer moves a long distance.
  var persistentPrimedTrack = !!(data.trackPersistent && data.trackScrollPrimed);
  var continuousTrackSlotStep = 1;
  if (data.usesTrack && persistentPrimedTrack) {
    var trackLineCount = typeof lyricsLines !== 'undefined' && lyricsLines ? lyricsLines.length : 0;
    var neighborLineIndex = targetLineIndex < Math.max(0, trackLineCount - 1)
      ? targetLineIndex + 1
      : Math.max(0, targetLineIndex - 1);
    continuousTrackSlotStep = Math.abs(lyricPrimaryVirtualIndex(neighborLineIndex) - lyricPrimaryVirtualIndex(targetLineIndex));
    if (!isFinite(continuousTrackSlotStep) || continuousTrackSlotStep < 0.25) continuousTrackSlotStep = 1;
  }
  var needsScrollSnap = !isFinite(currentScrollOffset) || (!persistentPrimedTrack && !previewMotionLock && (
    (isFinite(Number(data.trackScrollSnapUntil)) && nowMs <= Number(data.trackScrollSnapUntil)) ||
    Math.abs(targetIndex - currentScrollOffset) > Math.max(3.2, visibleRadiusForSnap * 1.85)
  ));
  if (needsScrollSnap) {
    data.trackScrollOffset = targetIndex;
    data.trackScrollPrimed = true;
  } else {
    var trackStep = (targetIndex - data.trackScrollOffset) * trackEase;
    if (data.usesTrack && persistentPrimedTrack) {
      // Bound the shared phase, not individual meshes: no rendered frame may
      // skip across a complete primary lyric row, while normal adjacent-line
      // easing keeps exactly the same timing as before.
      var continuousTrackMaxRowsPerFrame = 0.68;
      var continuousTrackMaxStep = continuousTrackSlotStep * continuousTrackMaxRowsPerFrame * Math.min(1, frameScale);
      trackStep = clampRange(trackStep, -continuousTrackMaxStep, continuousTrackMaxStep);
    }
    data.trackScrollOffset += trackStep;
  }
  var scrollOffset = data.trackScrollOffset;
  var lineStepWorld = clampRange(Number(data.lineWorldStep) || 0.38, 0.20, 0.94);
  var translationLineStepWorld = clampRange(Number(data.translationLineStepWorld) || lineStepWorld, 0.20, 0.78);
  var displayedTrackOffset = previewMotionLock && data.usesTrack && data.trackPersistent &&
    typeof stageLyricResidentDisplayedScrollOffset === 'function'
    ? stageLyricResidentDisplayedScrollOffset(data, scrollOffset)
    : scrollOffset;
  var previewTrackCorridor = !!(
    previewMotionLock && data.usesTrack && data.trackPersistent &&
    isFinite(Number(displayedTrackOffset)) && Math.abs(targetIndex - Number(displayedTrackOffset)) > 0.20
  );
  var presentationLineIndex = previewTrackCorridor
    ? lyricNearestPrimaryLineIndexForVirtual(displayedTrackOffset, targetLineIndex)
    : targetLineIndex;
  var presentationIndex = previewTrackCorridor ? lyricPrimaryVirtualIndex(presentationLineIndex) : targetIndex;
  var visibilityScrollOffset = previewTrackCorridor ? Number(displayedTrackOffset) : scrollOffset;
  data.trackPreviewCorridorActive = previewTrackCorridor;
  data.trackPresentationLineIndex = presentationLineIndex;
  var rowDrift = previewMotionLock ? 0 : (0.5 - shownProgress) * contextDrift * motionBlend;
  var rowGlow = clampRange(Number(opts.rowGlow) || 0, 0, 1);
  var rowGlowBeat = clampRange(Number(opts.rowGlowBeat) || 0, 0, 1.5);
  var backdropAdapt = lyricBackdropAdaptActive() ? lyricBackgroundAdaptStrengthValue() : 0;
  var readabilityBackdropColor = backdropAdapt > 0.001 ? lyricReadabilityColorForBrightBackdrop(backdropAdapt) : null;
  var activeRow = null;
  var renderRevealCandidates = [];
  var lyricQualityTier = lyricTextureClarityScale();
  var contextHighQualityEnabled = !fx || fx.lyricContextHighQuality !== false;
  var qualityBuildDeferred = typeof isProgressDragPreviewActive === 'function' && isProgressDragPreviewActive();
  var lyricQualityCandidates = [];
  var revealOffsets = lyricDisplayOffsetsForMode(displayMode);
  var revealPrewarmMinOffset = 0;
  var revealPrewarmMaxOffset = 0;
  for (var offsetIndex = 0; offsetIndex < revealOffsets.length; offsetIndex++) {
    var revealOffset = Math.round(Number(revealOffsets[offsetIndex]) || 0);
    revealPrewarmMinOffset = Math.min(revealPrewarmMinOffset, revealOffset);
    revealPrewarmMaxOffset = Math.max(revealPrewarmMaxOffset, revealOffset);
  }
  var dormantRowsAllowed = !!(data.usesTrack && data.trackPersistent && persistentPrimedTrack && !initialTextRevealPending);
  var continuousRowMaxStep = dormantRowsAllowed ? continuousTrackSlotStep * lineStepWorld * 0.66 * Math.min(1, frameScale) : null;
  var dormantZTarget = 0.055 - Math.pow(5.5, 1.06) * 0.145 - Math.abs(rowDrift) * 0.18;
  var dormantScaleBase = clampRange(1 - 5.5 * 0.026, 0.84, 1.02);
  for (var i = 0; i < data.rowLayers.length; i++) {
    var row = data.rowLayers[i];
    var dormantLine = row.isTranslation ? row.parentIndex : row.lineIndex;
    var dormantLineOffset = Math.round(Number(dormantLine) - presentationLineIndex);
    if (dormantRowsAllowed && row.mesh && !row.mesh.visible && !row.renderWindowActive && row.renderLineUploaded &&
        !row.readability && !row.glow && !row.readabilityMat && !row.glowMat &&
        !row.qualityTexture && !row.qualityPendingTexture && !row.qualityQueuedKey &&
        row.mat !== data.textMat && row.viewportFitScale === 1 &&
        dormantLine != null && isFinite(Number(dormantLine)) && row.virtualIndex != null && isFinite(Number(row.virtualIndex)) &&
        (dormantLineOffset < revealPrewarmMinOffset - 1 || dormantLineOffset > revealPrewarmMaxOffset + 1) &&
        (pendingTargetLineIndex == null ||
          Number(dormantLine) < pendingTargetLineIndex + revealPrewarmMinOffset - 1 ||
          Number(dormantLine) > pendingTargetLineIndex + revealPrewarmMaxOffset + 1) &&
        Math.abs(Number(row.virtualIndex) - scrollOffset) > 6 &&
        Math.abs(Number(row.virtualIndex) - visibilityScrollOffset) > 6 &&
        (!row.isTranslation || (Math.abs(lyricPrimaryVirtualIndex(Number(dormantLine)) - scrollOffset) > 6 &&
          Math.abs(lyricPrimaryVirtualIndex(Number(dormantLine)) - visibilityScrollOffset) > 6))) {
      var dormantDelta = Number(row.virtualIndex) - scrollOffset;
      row.delta = dormantDelta;
      if (row.isActive) row.isActive = false;
      var dormantYTarget = -dormantDelta * lineStepWorld + rowDrift * 1.20;
      if (row.isTranslation) dormantYTarget = lyricTranslationAnchoredY(row, i, presentationIndex,
        lineStepWorld, translationLineStepWorld, scrollOffset, rowDrift, false, true);
      var dormantScaleTarget = dormantScaleBase;
      if (row.isTranslation) dormantScaleTarget *= clampRange(Number(row.fontScale) || 1, 0.72, 1.34);
      dormantScaleTarget *= !verticalFloatOn ? 1 :
        (1 + Math.sin(t * 0.68 + seed + Number(row.virtualIndex) * 0.71) * (style === 'float' ? 0.012 : 0.004) * motionBlend);
      advanceLyricRowTextMotion(row, jitterX * 0.28,
        dormantYTarget + (verticalFloatOn ? jitterY * 0.24 : 0), dormantZTarget, dormantScaleTarget,
        ease, emilyFrameBlend(opts.glitchPulse ? 0.48 : 0.13, frameDelta), continuousRowMaxStep);
      var dormantOrder = row.isTranslation ? renderBase + 0.05 : renderBase - 0.40 - 5.5 * 0.015;
      if (row.mesh.renderOrder !== dormantOrder) row.mesh.renderOrder = dormantOrder;
      var dormantUniforms = row.mat && row.mat.uniforms;
      if (dormantUniforms) {
        if (dormantUniforms.uOpacity && dormantUniforms.uOpacity.value !== 0)
          dormantUniforms.uOpacity.value += (0 - dormantUniforms.uOpacity.value) * ease;
        if (dormantUniforms.uProgress && dormantUniforms.uProgress.value !== 0) dormantUniforms.uProgress.value = 0;
        if (dormantUniforms.uActiveMix && dormantUniforms.uActiveMix.value !== 0) {
          dormantUniforms.uActiveMix.value += (0 - dormantUniforms.uActiveMix.value) * emilyFrameBlend(0.62, frameDelta);
          if (dormantUniforms.uActiveMix.value < 0.015) dormantUniforms.uActiveMix.value = 0;
        }
        if (dormantUniforms.uSolar && dormantUniforms.uSolar.value !== 0) {
          dormantUniforms.uSolar.value += (0 - dormantUniforms.uSolar.value) * emilyFrameBlend(0.48, frameDelta);
          if (dormantUniforms.uSolar.value < 0.003) dormantUniforms.uSolar.value = 0;
        }
        if (dormantUniforms.uGlitchBurst && opts.glitchPulse && dormantUniforms.uGlitchBurst.value !== opts.glitchPulse * 0.35)
          dormantUniforms.uGlitchBurst.value = opts.glitchPulse * 0.35;
      } else if (row.mat && row.mat.opacity !== 0) row.mat.opacity += (0 - row.mat.opacity) * ease;
      continue;
    }
    var liveDelta = (row.virtualIndex != null && isFinite(Number(row.virtualIndex)) ? Number(row.virtualIndex) : i) - scrollOffset;
    var targetDelta = (row.virtualIndex != null && isFinite(Number(row.virtualIndex)) ? Number(row.virtualIndex) : i) - presentationIndex;
    var abs = Math.abs(liveDelta);
    var targetAbs = Math.abs(targetDelta);
    var visibilityAbs = Math.abs((row.virtualIndex != null && isFinite(Number(row.virtualIndex)) ? Number(row.virtualIndex) : i) - visibilityScrollOffset);
    var rowLineIndex = row.lineIndex != null && isFinite(Number(row.lineIndex)) ? Number(row.lineIndex) : null;
    var isActive = !!row.isPrimary && (rowLineIndex != null ? rowLineIndex === presentationLineIndex : targetAbs < 0.015);
    row.delta = liveDelta;
    row.isActive = isActive;
    if (isActive) activeRow = row;
    var translationFocus = 0;
    var contextAlpha = row.isTranslation
      ? clampRange(row.targetAlpha * (1 - Math.max(0, targetAbs - 0.65) * 0.12), 0.08, 0.62)
      : clampRange(row.targetAlpha * (1 - Math.max(0, targetAbs - 0.25) * 0.070), 0.16, 0.92);
    var parentIndex = null;
    var parentDistance = Infinity;
    var currentTranslation = false;
    var singleLineTranslationSwap = false;
    var rowWindowLineIndex = rowLineIndex;
    if (row.isTranslation) {
      parentIndex = row.parentIndex != null && isFinite(Number(row.parentIndex))
        ? Number(row.parentIndex)
        : (row.virtualIndex != null ? Number(row.virtualIndex) - lyricTranslationVisualGapValue() : presentationLineIndex);
      rowWindowLineIndex = parentIndex;
      parentDistance = Math.abs(parentIndex - presentationLineIndex);
      currentTranslation = parentDistance < 0.001;
      var parentFade = clampRange((0.82 - parentDistance) / 0.34, 0, 1);
      parentFade = parentFade * parentFade * (3 - 2 * parentFade);
      if (translationMode === 'dual') {
        var currentParent = Math.abs(parentIndex - presentationLineIndex) < 0.001;
        var nextParent = Math.abs(parentIndex - (presentationLineIndex + 1)) < 0.001;
        parentFade = currentParent ? 1 : (nextParent ? 0.56 : 0);
      }
      if (translationMode !== 'multi') {
        translationFocus = parentFade;
        contextAlpha = clampRange(currentTranslationOpacity * parentFade, 0, currentTranslationOpacity);
      } else {
        translationFocus = parentFade;
        var contextTranslationAlpha = clampRange(row.targetAlpha * (1 - Math.max(0, parentDistance - 0.35) * 0.16), 0.08, 0.58);
        contextAlpha = clampRange(
          contextTranslationAlpha * (1 - parentFade) + currentTranslationOpacity * parentFade,
          0.08,
          Math.max(0.58, currentTranslationOpacity)
        );
      }
      if (data.usesTrack && parentIndex != null && isFinite(Number(parentIndex))) {
        var parentVirtualForVisibility = lyricPrimaryVirtualIndex(parentIndex);
        visibilityAbs = Math.abs(parentVirtualForVisibility - visibilityScrollOffset);
      } else if (currentTranslation || row.parentRole === 'current') {
        visibilityAbs = 0;
      }
      singleLineTranslationSwap = singleLineStaticSwap && (currentTranslation || row.parentRole === 'current');
    }
    var lineWindowAllowed = lyricLineAllowedForDisplayMode(rowWindowLineIndex, presentationLineIndex, displayMode);
    var rowLineOffset = rowWindowLineIndex != null && isFinite(Number(rowWindowLineIndex))
      ? Math.round(Number(rowWindowLineIndex) - presentationLineIndex)
      : 0;
    var lineUploadPrewarm = !!(
      data.usesTrack && !initialTextRevealPending && !lineWindowAllowed &&
      rowWindowLineIndex != null && isFinite(Number(rowWindowLineIndex)) &&
      rowLineOffset >= revealPrewarmMinOffset - 1 && rowLineOffset <= revealPrewarmMaxOffset + 1
    );
    var pendingWindowAllowed = pendingTargetLineIndex != null && lyricLineAllowedForDisplayMode(rowWindowLineIndex, pendingTargetLineIndex, displayMode);
    if (!lineWindowAllowed) {
      contextAlpha = 0;
      translationFocus = 0;
    }
    var motionAnchor = isActive || currentTranslation;
    var rowIntro = motionAnchor ? 1 : contextIntro;
    var visibleRadius = Math.max(0.85, Number(data.trackVisibleRadius) || 3);
    var visibleFade = lineWindowAllowed ? (motionAnchor ? 1 : clampRange((visibleRadius + 1.10 - visibilityAbs) / 1.10, 0, 1)) : 0;
    visibleFade = visibleFade * visibleFade * (3 - 2 * visibleFade);
    var renderWindowActive = !!(lineWindowAllowed && (motionAnchor || visibleFade > 0.002));
    if (renderWindowActive && !row.renderWindowActive) {
      var revealLane = Math.min(5, Math.max(0, Math.round(visibilityAbs)));
      row.renderWindowActive = true;
      row.renderRevealAt = nowMs + (motionAnchor || row.renderLineUploaded ? 0 : 10 + revealLane * 14) + (row.renderLineUploaded ? 0 : (row.isTranslation ? 8 : 0));
    } else if (!renderWindowActive && row.renderWindowActive) {
      row.renderWindowActive = false;
      row.renderRevealAt = 0;
    }
    var rowHighQualityAllowed = contextHighQualityEnabled || isActive || currentTranslation;
    if (lyricQualityTier <= 1 || !rowHighQualityAllowed) {
      if (row.qualityTexture || row.qualityPendingTexture || row.qualityQueuedKey) releaseLyricRowQuality(row, true);
    } else if (!initialTextRevealPending && (renderWindowActive || lineUploadPrewarm || pendingWindowAllowed)) {
      var qualityPriority = isActive ? 10 : (currentTranslation ? 11 : (row.isTranslation ? 22 : (lineUploadPrewarm ? 34 : 24 + Math.min(8, visibilityAbs))));
      lyricQualityCandidates.push({
        row: row,
        priority: qualityPriority,
        hotMs: renderWindowActive ? 1100 : 620
      });
    }
    var rowRevealAt = Number(row.renderRevealAt) || nowMs;
    var lineLayerVisible = renderWindowActive && (initialTextRevealPending || nowMs >= rowRevealAt);
    var readabilityLayerVisible = textureEffectsAllowed && lineLayerVisible && readability > 0.001 && nowMs >= rowRevealAt + 18;
    var existingGlowOpacity = row.glowMat ? getLyricTextureMaterialOpacity(row.glowMat) : 0;
    var glowLayerWanted = rowGlow > 0.001 || rowGlowBeat > 0.001 || existingGlowOpacity > 0.004;
    var glowLayerVisible = textureEffectsAllowed && lineLayerVisible && glowLayerWanted && nowMs >= rowRevealAt + 40;
    var anchorRevealPriority = isActive ? 0 : (currentTranslation ? 1 : null);
    var contextRevealPriority = 20 + Math.min(8, visibilityAbs) * 6 + (row.isTranslation ? 1 : 0);
    if (row.mesh) {
      row.mesh.visible = lineLayerVisible && !!row.renderLineUploaded;
      if ((lineLayerVisible || lineUploadPrewarm) && !row.renderLineUploaded) {
        var lineRevealPriority = lineUploadPrewarm
          ? 80 + Math.abs(rowLineOffset) + (row.isTranslation ? 1 : 0)
          : (anchorRevealPriority == null ? contextRevealPriority : anchorRevealPriority);
        renderRevealCandidates.push({ row: row, mesh: row.mesh, flag: 'renderLineUploaded', priority: lineRevealPriority });
      }
      if (row.renderLineUploaded && renderWindowActive && (row.qualityPendingTexture || (row.qualityTexture && lyricQualityCurrentMap(row) !== row.qualityTexture))) {
        renderRevealCandidates.push({ row: row, quality: true, priority: 50 + (isActive ? 0 : (currentTranslation ? 1 : Math.min(8, visibilityAbs))) });
      }
    }
    if (row.readability) {
      row.readability.visible = readabilityLayerVisible && !!row.renderReadabilityUploaded;
      if (readabilityLayerVisible && !row.renderReadabilityUploaded) {
        renderRevealCandidates.push({ row: row, mesh: row.readability, flag: 'renderReadabilityUploaded', priority: 100 + (anchorRevealPriority == null ? contextRevealPriority : anchorRevealPriority) });
      }
    }
    if (row.glow) {
      row.glow.visible = glowLayerVisible && !!row.renderGlowUploaded;
      if (glowLayerVisible && !row.renderGlowUploaded) {
        renderRevealCandidates.push({ row: row, mesh: row.glow, flag: 'renderGlowUploaded', priority: 200 + (anchorRevealPriority == null ? contextRevealPriority : anchorRevealPriority) });
      }
    }
    if (pendingWindowAllowed) {
      var pendingDistance = Math.abs(Number(rowWindowLineIndex) - pendingTargetLineIndex);
      var pendingPriority = pendingDistance * 4 + (row.isTranslation ? 1 : 0);
      if (row.mesh && !row.renderLineUploaded) {
        renderRevealCandidates.push({ row: row, mesh: row.mesh, flag: 'renderLineUploaded', priority: 4 + pendingPriority, transparentPrewarm: true });
      } else if (row.readability && !row.renderReadabilityUploaded) {
        renderRevealCandidates.push({ row: row, mesh: row.readability, flag: 'renderReadabilityUploaded', priority: 104 + pendingPriority, transparentPrewarm: true });
      } else if (row.glow && !row.renderGlowUploaded) {
        renderRevealCandidates.push({ row: row, mesh: row.glow, flag: 'renderGlowUploaded', priority: 204 + pendingPriority, transparentPrewarm: true });
      }
    }
    if (persistentTrackTransparentPrewarm) {
      var trackPrewarmOrder = Math.max(0, rowLineIndex == null ? i : Math.round(rowLineIndex)) * 2 + (row.isTranslation ? 1 : 0);
      if (row.mesh && !row.renderLineUploaded) {
        renderRevealCandidates.push({ row: row, mesh: row.mesh, flag: 'renderLineUploaded', priority: 300 + trackPrewarmOrder * 0.01, transparentPrewarm: true });
      } else if (row.readability && !row.renderReadabilityUploaded) {
        renderRevealCandidates.push({ row: row, mesh: row.readability, flag: 'renderReadabilityUploaded', priority: 400 + trackPrewarmOrder * 0.01, transparentPrewarm: true });
      } else if (row.glow && !row.renderGlowUploaded) {
        renderRevealCandidates.push({ row: row, mesh: row.glow, flag: 'renderGlowUploaded', priority: 500 + trackPrewarmOrder * 0.01, transparentPrewarm: true });
      }
    }
    var target = opacity * (isActive ? 1 : contextAlpha) * rowIntro * visibleFade;
    var depthFade = motionAnchor ? 1 : clampRange(1 - visibilityAbs * 0.055, 0.54, 1) * visibleFade;
    var yTarget = -liveDelta * lineStepWorld + (motionAnchor ? 0 : rowDrift * clampRange(0.70 + abs * 0.10, 0.65, 1.20));
    if (row.isTranslation) {
      yTarget = singleLineTranslationSwap && isFinite(Number(row.baseY))
        ? Number(row.baseY)
        : lyricTranslationAnchoredY(row, i, presentationIndex, lineStepWorld, translationLineStepWorld, scrollOffset, rowDrift, currentTranslation, !!data.usesTrack);
    }
    var zBase = 0.055 - Math.pow(Math.min(5.5, visibilityAbs), 1.06) * 0.145;
    var zTarget = zBase - (motionAnchor ? 0 : Math.abs(rowDrift) * 0.18) + (row.isTranslation ? translationFocus * 0.065 : 0);
    // Keep the focused lyric at its authored size even while the scroll
    // offset is still easing toward the newly committed line.
    var scaleDistance = motionAnchor ? 0 : visibilityAbs;
    var baseScale = clampRange(1 - Math.min(5.5, scaleDistance) * 0.026, 0.84, 1.02);
    if (row.isTranslation) baseScale *= clampRange(Number(row.fontScale) || 1, 0.72, 1.34);
    if (singleLineTranslationSwap) {
      if (isFinite(Number(row.baseZ))) zTarget = Number(row.baseZ);
      if (isFinite(Number(row.baseScale))) baseScale = Number(row.baseScale);
    } else {
      if (row.isTranslation) baseScale *= 1.00 + translationFocus * 0.16;
    }
    if ((row.isPrimary || row.isTranslation) && renderWindowActive && (!fx || fx.lyricLiveViewportFit !== false)) {
      baseScale *= lyricRowLiveViewportScale(row, baseScale);
    } else if (row.viewportFitScale !== 1) {
      row.viewportFitScale = 1;
    }
    var stableMotionIndex = row.virtualIndex != null && isFinite(Number(row.virtualIndex))
      ? Number(row.virtualIndex)
      : (rowLineIndex != null ? rowLineIndex : i);
    var scaleTarget = baseScale * (motionAnchor || !verticalFloatOn ? 1 : (1 + Math.sin(t * 0.68 + seed + stableMotionIndex * 0.71) * (style === 'float' ? 0.012 : 0.004) * motionBlend));
    var translationGlowFocus = row.isTranslation ? translationFocus : 0;
    if (row.mesh) {
      var rowYTarget = yTarget + (verticalFloatOn ? (isActive ? jitterY : (currentTranslation ? jitterY * 0.78 : jitterY * 0.24)) : 0);
      advanceLyricRowTextMotion(row, isActive ? jitterX : (currentTranslation ? jitterX * 0.82 : jitterX * 0.28),
        rowYTarget, zTarget, scaleTarget, ease, emilyFrameBlend(opts.glitchPulse ? 0.48 : 0.13, frameDelta),
        data.usesTrack && persistentPrimedTrack ? continuousTrackSlotStep * lineStepWorld * 0.66 * Math.min(1, frameScale) : null);
      row.mesh.renderOrder = isActive ? (renderBase + 0.40) : (row.isTranslation ? (renderBase + 0.05 + (currentTranslation ? 0.34 : translationFocus * 0.30)) : (renderBase - 0.40 - Math.min(5.5, abs) * 0.015));
    }
    if (row.mat && row.mat.uniforms) {
      if (row.mat.uniforms.uOpacity) {
        var lineOpacityTarget = data.usesTrack && (initialTextRevealPending || !lineLayerVisible || !row.renderLineUploaded) ? 0 : target * depthFade;
        if (initialTextRevealPending) row.mat.uniforms.uOpacity.value = 0;
        else {
          row.mat.uniforms.uOpacity.value += (lineOpacityTarget - row.mat.uniforms.uOpacity.value) * ease;
          if (trackTargetJustCommitted && lineOpacityTarget > 0.001 && row.renderLineUploaded && row.mat.uniforms.uOpacity.value < 0.004) {
            row.mat.uniforms.uOpacity.value = Math.min(lineOpacityTarget, 0.004);
          }
        }
      }
      if (row.mat.uniforms.uProgress) row.mat.uniforms.uProgress.value = isActive ? shownProgress : 0;
      if (row.mat.uniforms.uActiveMix) {
        var activeMixTarget = isActive ? 1 : 0;
        row.mat.uniforms.uActiveMix.value += (activeMixTarget - row.mat.uniforms.uActiveMix.value) * emilyFrameBlend((isActive ? 0.34 : 0.62), frameDelta);
        if (!isActive && row.mat.uniforms.uActiveMix.value < 0.015) row.mat.uniforms.uActiveMix.value = 0;
      }
      if (row.mat.uniforms.uSolar && !isActive) {
        row.mat.uniforms.uSolar.value += (0 - row.mat.uniforms.uSolar.value) * emilyFrameBlend(0.48, frameDelta);
        if (row.mat.uniforms.uSolar.value < 0.003) row.mat.uniforms.uSolar.value = 0;
      }
      if (row.mat.uniforms.uGlitchBurst && opts.glitchPulse) row.mat.uniforms.uGlitchBurst.value = isActive ? opts.glitchPulse : opts.glitchPulse * 0.35;
    } else if (row.mat) {
      var fallbackLineOpacityTarget = data.usesTrack && (initialTextRevealPending || !lineLayerVisible || !row.renderLineUploaded) ? 0 : target * depthFade;
      if (initialTextRevealPending) row.mat.opacity = 0;
      else {
        row.mat.opacity += (fallbackLineOpacityTarget - row.mat.opacity) * ease;
        if (trackTargetJustCommitted && fallbackLineOpacityTarget > 0.001 && row.renderLineUploaded && row.mat.opacity < 0.004) {
          row.mat.opacity = Math.min(fallbackLineOpacityTarget, 0.004);
        }
      }
    }
    if (row.readability) {
      row.readability.position.x += ((isActive ? jitterX * 0.46 : (currentTranslation ? jitterX * 0.40 : jitterX * 0.16)) - row.readability.position.x) * emilyFrameBlend((opts.glitchPulse ? 0.42 : 0.12), frameDelta);
      if (data.usesTrack && persistentPrimedTrack && row.mesh) row.readability.position.y = row.mesh.position.y;
      else row.readability.position.y += (yTarget + (verticalFloatOn ? (isActive ? jitterY * 0.40 : (currentTranslation ? jitterY * 0.34 : jitterY * 0.12)) : 0) - row.readability.position.y) * ease;
      row.readability.position.z += (zTarget - 0.012 - row.readability.position.z) * ease;
      row.readability.scale.setScalar(row.readability.scale.x + (scaleTarget - row.readability.scale.x) * ease);
      row.readability.renderOrder = row.mesh ? row.mesh.renderOrder - 0.04 : (row.isTranslation ? renderBase : renderBase - 0.45);
    }
    if (row.readabilityMat) {
      var readabilityMix = row.isTranslation ? (0.46 + translationFocus * 0.18) : (isActive ? 0.74 : 0.52);
      if (backdropAdapt > 0.001) {
        readabilityMix = Math.max(readabilityMix, row.isTranslation
          ? (0.54 + backdropAdapt * 0.10)
          : (0.60 + backdropAdapt * 0.12));
      }
      if (readabilityBackdropColor) setLyricTextureMaterialColor(row.readabilityMat, readabilityBackdropColor);
      else if (lyricReadabilityLightColor) setLyricTextureMaterialColor(row.readabilityMat, lyricReadabilityLightColor);
      var readabilityBoost = 1 + backdropAdapt * (row.isTranslation ? 0.66 : 0.78);
      var readabilityOpacity = getLyricTextureMaterialOpacity(row.readabilityMat);
      var readabilityOpacityTarget = !data.usesTrack || (readabilityLayerVisible && row.renderReadabilityUploaded)
        ? target * readability * readabilityMix * readabilityBoost * depthFade
        : 0;
      setLyricTextureMaterialOpacity(row.readabilityMat, initialTextRevealPending ? 0 : readabilityOpacity + (readabilityOpacityTarget - readabilityOpacity) * ease);
    }
    if (row.glow) {
      var glowJitterX = isActive ? jitterX : (currentTranslation ? jitterX * 0.72 : (translationGlowFocus > 0.001 ? jitterX * 0.34 * translationGlowFocus : 0));
      var glowJitterY = verticalFloatOn ? (isActive ? jitterY * 0.92 : (currentTranslation ? jitterY * 0.64 : (translationGlowFocus > 0.001 ? jitterY * 0.30 * translationGlowFocus : 0))) : 0;
      var glowEase = emilyFrameBlend(motionAnchor ? Math.max(baseEase, 0.46) : Math.max(baseEase, 0.22), frameDelta);
      var glowTargetX = row.mesh ? row.mesh.position.x : glowJitterX;
      var glowTargetY = row.mesh ? row.mesh.position.y : (yTarget + glowJitterY);
      var glowTargetZ = row.mesh ? (row.mesh.position.z - 0.030) : (zTarget - 0.030);
      var glowTargetScale = row.mesh ? row.mesh.scale.x : scaleTarget;
      var glowLockedToText = !!row.mesh && (isActive || currentTranslation || translationGlowFocus > 0.001);
      if ((data.usesTrack && persistentPrimedTrack) || previewMotionLock || glowLockedToText) {
        row.glow.position.set(glowTargetX, glowTargetY, glowTargetZ);
        row.glow.scale.setScalar(glowTargetScale);
      } else {
        row.glow.position.x += (glowTargetX - row.glow.position.x) * (opts.glitchPulse ? emilyFrameBlend(0.52, frameDelta) : Math.max(glowEase, emilyFrameBlend(0.26, frameDelta)));
        row.glow.position.y += (glowTargetY - row.glow.position.y) * glowEase;
        row.glow.position.z += (glowTargetZ - row.glow.position.z) * glowEase;
        row.glow.scale.setScalar(row.glow.scale.x + (glowTargetScale - row.glow.scale.x) * glowEase);
      }
      row.glow.renderOrder = row.isTranslation ? (renderBase - 0.02) : (renderBase - 0.52);
    }
    if (row.glowMat) {
      var glowOpacityTarget = isActive
        ? target * rowGlow * (1 + rowGlowBeat * 0.46) * depthFade
        : (row.isTranslation ? target * rowGlow * (currentTranslation ? (0.46 + rowGlowBeat * 0.08) : (0.30 + rowGlowBeat * 0.06) * translationGlowFocus) * depthFade : 0);
      if (backdropAdapt > 0.001) glowOpacityTarget *= (1 - backdropAdapt * 0.30);
      if (data.usesTrack && (!glowLayerVisible || !row.renderGlowUploaded)) glowOpacityTarget = 0;
      var glowOpacity = getLyricTextureMaterialOpacity(row.glowMat);
      var nextGlowOpacity = glowOpacity + (glowOpacityTarget - glowOpacity) * emilyFrameBlend(glowOpacityTarget > glowOpacity ? 0.20 : 0.34, frameDelta);
      if (!isActive && nextGlowOpacity < 0.004) nextGlowOpacity = 0;
      setLyricTextureMaterialOpacity(row.glowMat, initialTextRevealPending ? 0 : nextGlowOpacity);
    }
  }
  registerLyricQualityCandidates(data, lyricQualityCandidates, lyricQualityTier, opts.qualityRootPriority, qualityBuildDeferred);
  var deferQualityCommit = lyricQualityState.deferFinalize;
  if (deferQualityCommit && renderRevealCandidates.length) {
    for (var deferredRevealIndex = 0; deferredRevealIndex < renderRevealCandidates.length; deferredRevealIndex++) {
      var deferredReveal = renderRevealCandidates[deferredRevealIndex];
      if (!deferredReveal || !deferredReveal.quality) continue;
      registerLyricQualityCommitCandidate(data, deferredReveal.row, (Number(opts.qualityRootPriority) || 0) + deferredReveal.priority);
    }
  }
  if (deferQualityCommit && lyricQualityCandidates.length) {
    for (var deferredPrewarmIndex = 0; deferredPrewarmIndex < lyricQualityCandidates.length; deferredPrewarmIndex++) {
      var deferredPrewarm = lyricQualityCandidates[deferredPrewarmIndex];
      if (!deferredPrewarm || !deferredPrewarm.row || !deferredPrewarm.row.renderLineUploaded || !deferredPrewarm.row.qualityPendingTexture) continue;
      registerLyricQualityCommitCandidate(data, deferredPrewarm.row, (Number(opts.qualityRootPriority) || 0) + 240 + deferredPrewarm.priority);
    }
  }
  if (!deferQualityCommit) finalizeLyricQualitySelectionFrame();
  if (renderRevealCandidates.length) {
    renderRevealCandidates.sort(function (a, b) { return a.priority - b.priority; });
    for (var revealIndex = 0; revealIndex < renderRevealCandidates.length; revealIndex++) {
      var reveal = renderRevealCandidates[revealIndex];
      if (reveal.quality && deferQualityCommit) continue;
      if (!consumeLyricRenderUploadFrameBudget()) break;
      if (reveal.quality) {
        commitLyricRowQuality(reveal.row);
        continue;
      }
      reveal.row[reveal.flag] = true;
      reveal.mesh.visible = true;
    }
  }
  updateLyricQualityStats(lyricQualityTier);
  if (initialTextRevealPending) {
    var initialTextRows = 0;
    var initialTextRowsReady = true;
    for (var readyIndex = 0; readyIndex < data.rowLayers.length; readyIndex++) {
      var readyRow = data.rowLayers[readyIndex];
      if (!readyRow || !readyRow.mesh || !readyRow.renderWindowActive) continue;
      initialTextRows += 1;
      if (!readyRow.renderLineUploaded) initialTextRowsReady = false;
    }
    if (initialTextRows > 0 && initialTextRowsReady) {
      data.renderInitialTextReady = true;
      data.renderInitialTextReadyAt = nowMs;
      if (!opts.initialRevealReflow) {
        var revealOpts = {};
        for (var revealOptKey in opts) revealOpts[revealOptKey] = opts[revealOptKey];
        revealOpts.initialRevealReflow = true;
        updateLyricRowLayers(data, revealOpts);
        return;
      }
    }
  }
  if (activeRow && activeRow.mat && activeRow.mat.uniforms) {
    data.textMat = activeRow.mat;
    data.activeRowMesh = activeRow.mesh;
  }
}

/* ===== END UPSTREAM 12-lyrics-row-layers.js ===== */


/* ===== BEGIN UPSTREAM 13-lyrics-mesh-build.js ===== */
function primeLyricMeshOpacity(mesh, amount) {
  if (!mesh || !mesh.userData || !mesh.userData.lyric) return;
  var data = mesh.userData.lyric;
  amount = clampRange(Number(amount) || 0, 0, 0.72);
  data.globalOpacity = amount;
  if (data.textMat && data.textMat.uniforms && data.textMat.uniforms.uOpacity) data.textMat.uniforms.uOpacity.value = amount;
  if (data.rowLayers) {
    data.rowLayers.forEach(function (row) {
      var rowAmount = amount * (row.isActive ? 1 : row.targetAlpha * 0.62);
      if (row.mat && row.mat.uniforms && row.mat.uniforms.uOpacity) row.mat.uniforms.uOpacity.value = rowAmount;
      else if (!row.isActive && row.mat) row.mat.opacity = rowAmount;
      if (row.readabilityMat) {
        if (typeof setLyricTextureMaterialOpacity === 'function') setLyricTextureMaterialOpacity(row.readabilityMat, amount * row.targetAlpha * 0.38);
        else row.readabilityMat.opacity = amount * row.targetAlpha * 0.38;
      }
    });
  }
}

function stableStageLyricRowMaskLayout() {
  var fontSize = 128;
  var lineHeightFactor = typeof lyricLineHeightFactor === 'function' ? lyricLineHeightFactor() : 1.08;
  return { fontSize: fontSize, lineHeight: fontSize * lineHeightFactor };
}

function lyricRowLayerBundleActiveMask(bundle) {
  var rows = bundle && Array.isArray(bundle.rows) ? bundle.rows : [];
  for (var i = 0; i < rows.length; i++) {
    if (rows[i] && rows[i].isActive && rows[i].lineMask) return rows[i].lineMask;
  }
  return null;
}

function buildLyricMesh(input, preparedRowLayerBundle, preparedMasks) {
  var payload = normalizeStageLyricPayload(input);
  if (!payload) payload = normalizeStageLyricPayload('');
  var text = payload ? payload.combinedText : '';
  preparedMasks = preparedMasks || {};
  var mask = preparedMasks.mask || makeLyricMask(payload || text);
  var maskLayout = { fontSize: mask.fontSize, lineHeight: mask.lineHeight };
  var rowBaseLayout = stableStageLyricRowMaskLayout();
  var activePayload = activeStageLyricPayload(payload || text);
  var activeMask = preparedMasks.activeMask || lyricRowLayerBundleActiveMask(preparedRowLayerBundle) || makeLyricMask(activePayload || payload || text, maskLayout);
  var rowBasePayload = rowBaseStageLyricPayload(payload || text);
  var rowBaseMask = preparedMasks.rowBaseMask || makeLyricMask(rowBasePayload || activePayload || payload || text, rowBaseLayout);
  var contextMask = null;
  var pal = stageLyrics.palette;
  var worldW = 6.10;
  var worldH = worldW * (mask.height / mask.width);
  var rowWorldH = worldW * ((rowBaseMask && rowBaseMask.height || mask.height) / Math.max(1, rowBaseMask && rowBaseMask.width || mask.width));
  var textWorldW = worldW * ((activeMask.activeTextWidth || activeMask.textWidth) / activeMask.width);
  var textWorldH = worldH * ((activeMask.textHeight || activeMask.fontSize) / activeMask.height);
  var group = new THREE.Group();
  group.renderOrder = 42;
  var lineStep = clampRange(Number(stageLyrics.transitionLineStep) || 0, -2, 2);
  var singleLineSwap = payload && normalizeLyricDisplayMode(payload.mode) === 'single';
  var enterDir = singleLineSwap ? 0 : (lineStep > 0 ? -1 : (lineStep < 0 ? 1 : 0));
  var motionProfile = lyricMotionProfile();
  var singleLineStartX = singleLineSwap ? 0 : (Math.random() - 0.5) * 0.045;
  group.position.set(singleLineStartX, 0.20, 1.46 - Math.abs(enterDir) * 0.055);
  group.scale.setScalar(0.96);
  group.userData.age = 0;
  group.userData.state = 'in';
  group.userData.lastLyricProgress = -1;
  group.userData.targetLyricProgress = 0;
  group.userData.shownLyricProgress = 0;
  group.userData.enterDirection = enterDir;
  group.userData.exitDirection = 0;
  group.userData.motionStyle = motionProfile.style;
  group.userData.floatSeed = Math.random() * 100;
  group.userData.glitchSeed = Math.random() * 997;
  group.userData.glitchBurst = 0;
  group.userData.glitchHold = 0;
  group.userData.glitchNextAt = 0;
  group.userData.glitchLastBeatAt = -10;

  var context = null;
  var contextMat = null;
  var readability = null;
  var readabilityMat = null;
  var rowLayerBundle = preparedRowLayerBundle || makeLyricRowLayerGroup(payload || text, rowBaseMask || mask, worldW, rowWorldH || worldH, pal, motionProfile);
  disposeCooperativeLyricBuildMask(rowBaseMask);
  var rowLayerGroup = rowLayerBundle && rowLayerBundle.group;
  var textMat = rowLayerBundle && rowLayerBundle.activeMat;
  var textMesh = rowLayerBundle && rowLayerBundle.activeMesh;
  if (!textMat || !textMesh) {
    textMat = makeLyricShaderMaterial(activeMask, pal, motionProfile);
    textMesh = new THREE.Mesh(new THREE.PlaneGeometry(worldW, worldH, 1, 1), textMat);
    textMesh.renderOrder = 43.4;
    if (!rowLayerGroup) rowLayerGroup = new THREE.Group();
    rowLayerGroup.add(textMesh);
  }
  if (rowLayerBundle && rowLayerBundle.activeWorldH) {
    textWorldH = rowLayerBundle.activeWorldH;
  }
  if (rowLayerGroup) group.add(rowLayerGroup);
  var rowLayersActive = !!(rowLayerBundle && rowLayerBundle.rows && rowLayerBundle.rows.length);
  var sun = null;
  var sunMat = null;
  var glow = null;
  var glowMat = null;
  var glowMeta = { matchMask: false };
  if (!rowLayersActive) {
    sunMat = new THREE.MeshBasicMaterial({
      map: getLyricSunBloomTexture(), transparent: true, opacity: 0,
      depthWrite: false, depthTest: false, side: THREE.DoubleSide,
      blending: THREE.AdditiveBlending, color: lyricBeatGlowThreeColor(pal, '#ffe7a6', 0.50)
    });
    var sunWorldW = Math.max(textWorldW + worldH * 1.10, textWorldW * 1.18);
    sunWorldW = Math.min(worldW * 1.16, Math.max(worldH * 1.35, sunWorldW));
    var sunWorldH = Math.max(worldH * 1.02, Math.min(worldH * 1.54, worldH + textWorldW * 0.070));
    sun = new THREE.Mesh(new THREE.PlaneGeometry(sunWorldW, sunWorldH, 1, 1), sunMat);
    sun.renderOrder = 40;
    sun.position.set(0, 0.02, -0.030);
    sun.scale.set(0.78, 0.58, 1);
    group.add(sun);

    var glowTex = makeLyricGlowTexture(payload ? payload.text : text, activeMask.fontSize, activeMask.activeTextWidth || activeMask.textWidth, activeMask.lines, activeMask.lineHeight, activeMask.fitScaleX, activeMask.entries, activeMask.activeLine, null);
    glowMat = new THREE.MeshBasicMaterial({
      map: glowTex, transparent: true, opacity: 0, depthWrite: false, depthTest: false,
      side: THREE.DoubleSide, blending: THREE.AdditiveBlending, color: lyricStageGlowThreeColor(pal, '#9cffdf', 0.36)
    });
    glowMeta = glowTex.userData || {};
    var glowWorldW = textWorldW * ((glowMeta.width || activeMask.width) / Math.max(1, glowMeta.textWidth || activeMask.activeTextWidth || activeMask.textWidth));
    if (!glowMeta.matchMask) glowWorldW = Math.min(worldW * 1.10, Math.max(textWorldW + worldH * 0.38, glowWorldW));
    var glowWorldH = worldH * ((glowMeta.height || activeMask.height) / activeMask.height);
    if (!glowMeta.matchMask) glowWorldH = Math.min(worldH * 1.42, Math.max(worldH * 0.92, glowWorldH));
    var glowGeo = new THREE.PlaneGeometry(glowWorldW, glowWorldH, 1, 1);
    glow = new THREE.Mesh(glowGeo, glowMat);
    glow.renderOrder = 41;
    glow.scale.set(1.0, 1.06, 1);
    group.add(glow);
  }

  var sparkCount = 132;
  var pgeo = new THREE.BufferGeometry();
  var ppos = new Float32Array(sparkCount * 3);
  var pseed = new Float32Array(sparkCount);
  for (var i = 0; i < sparkCount; i++) {
    var angle = Math.random() * Math.PI * 2;
    var ring = 0.78 + Math.pow(Math.random(), 1.45) * 0.58;
    var rx = textWorldW * (0.50 + Math.random() * 0.22) + 0.10;
    var ry = worldH * (0.42 + Math.random() * 0.22) + 0.08;
    ppos[i * 3] = Math.cos(angle) * rx * ring + (Math.random() - 0.5) * textWorldW * 0.12;
    ppos[i * 3 + 1] = Math.sin(angle) * ry * ring + (Math.random() - 0.5) * worldH * 0.14;
    ppos[i * 3 + 2] = (Math.random() - 0.5) * 0.24;
    pseed[i] = Math.random() * 1000;
  }
  pgeo.setAttribute('position', new THREE.BufferAttribute(ppos, 3));
  pgeo.setAttribute('seed', new THREE.BufferAttribute(pseed, 1));
  var pmat = new THREE.ShaderMaterial({
    uniforms: {
      uMap: { value: dotTexture },
      uSize: { value: 0.052 },
      uOpacity: { value: 0 },
      uColor: { value: lyricBeatGlowThreeColor(pal, '#fff7d2', 0.30) },
      uPixel: uniforms.uPixel
    },
    vertexShader: [
      'attribute float seed;',
      'uniform float uSize;',
      'uniform float uPixel;',
      'varying float vSeed;',
      'void main(){',
      '  vSeed = seed;',
      '  vec4 mv = modelViewMatrix * vec4(position, 1.0);',
      '  float jitter = 0.58 + fract(sin(seed * 19.17) * 43758.5453) * 1.18;',
      '  float depth = clamp(2.2 / max(0.35, -mv.z), 0.54, 1.55);',
      '  gl_PointSize = uSize * jitter * depth * uPixel * 120.0;',
      '  gl_Position = projectionMatrix * mv;',
      '}'
    ].join('\n'),
    fragmentShader: [
      'precision highp float;',
      'uniform sampler2D uMap;',
      'uniform vec3 uColor;',
      'uniform float uOpacity;',
      'varying float vSeed;',
      'void main(){',
      '  vec4 tex = texture2D(uMap, gl_PointCoord);',
      '  float twinkle = 0.72 + fract(sin(vSeed * 7.31) * 91.7) * 0.28;',
      '  gl_FragColor = vec4(uColor * twinkle, tex.a * uOpacity);',
      '}'
    ].join('\n'),
    transparent: true, depthWrite: false, depthTest: false, blending: THREE.AdditiveBlending
  });
  var sparks = new THREE.Points(pgeo, pmat);
  sparks.renderOrder = 44;
  sparks.visible = !!fx.lyricGlowParticles;
  group.add(sparks);

  var lineWorldStep = rowLayerBundle && rowLayerBundle.lineStepWorld ? rowLayerBundle.lineStepWorld : worldH * ((mask.lineHeight || mask.fontSize || 1) / Math.max(1, mask.height || 1));
  lineWorldStep = clampRange(lineWorldStep, 0.20, 0.94);
  var translationLineStepWorld = rowLayerBundle && rowLayerBundle.translationLineStepWorld ? rowLayerBundle.translationLineStepWorld : lineWorldStep;
  translationLineStepWorld = clampRange(translationLineStepWorld, 0.20, 0.78);
  if (!singleLineSwap) group.position.y += enterDir * lineWorldStep;
  group.userData.lyric = {
    mask: mask, activeMask: activeMask, contextMask: contextMask, textMesh: null, context: context, readability: readability, glow: glow, sparks: sparks, sun: sun,
    textMat: textMat, contextMat: contextMat, readabilityMat: readabilityMat, glowMat: glowMat, sparkMat: pmat, sunMat: sunMat,
    rowLayerGroup: rowLayerGroup,
    rowLayers: rowLayerBundle ? rowLayerBundle.rows : null,
    activeRowMesh: textMesh,
    contextGroup: rowLayerBundle ? rowLayerBundle.contextGroup : null,
    readabilityGroup: rowLayerBundle ? rowLayerBundle.readabilityGroup : null,
    usesTrack: !!(rowLayerBundle && rowLayerBundle.usesTrack),
    displayMode: rowLayerBundle ? rowLayerBundle.displayMode : (payload && payload.mode),
    trackKey: rowLayerBundle ? rowLayerBundle.trackKey : '',
    trackStart: rowLayerBundle ? rowLayerBundle.trackStart : null,
    trackEnd: rowLayerBundle ? rowLayerBundle.trackEnd : null,
    trackLightweight: !!(rowLayerBundle && rowLayerBundle.trackLightweight),
    trackTargetIndex: rowLayerBundle ? rowLayerBundle.trackTargetIndex : (payload && payload.trackIndex),
    trackTargetLineIndex: rowLayerBundle ? rowLayerBundle.trackTargetLineIndex : (payload && payload.trackIndex),
    trackTargetVirtualIndex: rowLayerBundle ? rowLayerBundle.trackTargetVirtualIndex : (payload && payload.trackIndex),
    trackVisibleRadius: rowLayerBundle ? rowLayerBundle.trackVisibleRadius : lyricDisplayLineCountForMode(payload && payload.mode) * 0.50,
    trackScrollOffset: rowLayerBundle ? rowLayerBundle.trackTargetIndex : (payload && payload.trackIndex),
    renderInitialTextReady: !(rowLayerBundle && rowLayerBundle.usesTrack),
    renderInitialTextReadyAt: 0,
    basePositions: ppos.slice ? ppos.slice(0) : new Float32Array(ppos),
    textWorldW: textWorldW, textWorldH: textWorldH, worldW: worldW, worldH: worldH, lineWorldStep: lineWorldStep, translationLineStepWorld: translationLineStepWorld, singleLineSwap: singleLineSwap, glowFrameLocked: !!(glowMeta && glowMeta.matchMask), suppressStaticGlow: rowLayersActive
  };
  group.userData.displayKey = payload ? payload.key : text;
  group.userData.payload = payload;
  updateLyricMeshProgress(group, 0);
  return group;
}

function disposeCooperativeLyricBuildMask(mask) {
  if (!mask || !mask.texture) return;
  mask.texture.userData = mask.texture.userData || {};
  if (mask.texture.userData.__mineradioDisposed) return;
  mask.texture.userData.__mineradioDisposed = true;
  mask.texture.dispose();
}

function beginCooperativeLyricMeshBuild(input) {
  var payload = normalizeStageLyricPayload(input);
  if (!payload) payload = normalizeStageLyricPayload('');
  var text = payload ? payload.combinedText : '';
  var usesTrack = !!(payload && payload.mode !== 'single' && Array.isArray(payload.trackEntries) && payload.trackEntries.length);
  var entries = usesTrack ? payload.trackEntries : (payload && payload.entries || []);
  var totalRows = entries.length;
  var layoutState = beginLyricMaskLayoutMetricsBuild(payload || text);
  var layoutPhaseCount = Number(layoutState && layoutState.totalPhases) || 1;
  return {
    payload: payload,
    text: text,
    activePayload: activeStageLyricPayload(payload || text),
    rowBasePayload: null,
    layoutState: layoutState,
    layoutPhaseCount: layoutPhaseCount,
    layoutMask: null,
    activeMask: null,
    rowBaseMask: null,
    rowState: null,
    initPhase: 0,
    totalRows: totalRows,
    totalPhases: layoutPhaseCount + 1 + totalRows * 3 + 1,
    completedPhases: 0,
    lastPhase: '',
    cancelled: false,
    finished: false
  };
}

function stepCooperativeLyricMeshBuild(state, maxPhases, budgetMs) {
  if (!state || state.cancelled || state.finished) return true;
  if (state.initPhase === 0) {
    var layoutDone = stepLyricMaskLayoutMetricsBuild(state.layoutState, 1);
    state.completedPhases = Number(state.layoutState && state.layoutState.completedPhases) || state.completedPhases;
    state.lastPhase = 'layout-' + (state.layoutState && state.layoutState.lastPhase || 'entry');
    if (!layoutDone) return false;
    state.layoutMask = finishLyricMaskLayoutMetricsBuild(state.layoutState);
    state.layoutState = null;
    state.initPhase = 1;
    return false;
  }
  if (state.initPhase === 1) {
    var rowBaseLayout = stableStageLyricRowMaskLayout();
    state.rowBasePayload = rowBaseStageLyricPayload(state.payload || state.text);
    state.rowBaseMask = makeLyricMask(state.rowBasePayload || state.activePayload || state.payload || state.text, rowBaseLayout);
    var worldW = 6.10;
    var worldH = worldW * (state.layoutMask.height / state.layoutMask.width);
    var rowWorldH = worldW * ((state.rowBaseMask && state.rowBaseMask.height || state.layoutMask.height) / Math.max(1, state.rowBaseMask && state.rowBaseMask.width || state.layoutMask.width));
    state.rowState = beginLyricRowLayerGroupBuild(state.payload || state.text, state.rowBaseMask || state.layoutMask, worldW, rowWorldH || worldH, stageLyrics.palette, lyricMotionProfile());
    state.totalPhases = state.layoutPhaseCount + 1 + (Number(state.rowState && state.rowState.totalPhases) || state.totalRows * 3) + 1;
    state.initPhase = 2;
    state.completedPhases += 1;
    state.lastPhase = 'row-base-mask';
    return !!(state.rowState && state.rowState.done);
  }
  if (!state.rowState) return true;
  var done = stepLyricRowLayerGroupBuild(state.rowState, maxPhases, budgetMs);
  state.completedPhases = state.layoutPhaseCount + 1 + (Number(state.rowState.completedPhases) || 0);
  state.lastPhase = state.rowState.lastPhase || 'row-phase';
  return done;
}

function finishCooperativeLyricMeshBuild(state) {
  if (!state || state.cancelled || state.finished || !state.rowState || !state.rowState.done) return null;
  var rowLayerBundle = finishLyricRowLayerGroupBuild(state.rowState);
  var preparedMasks = {
    mask: state.layoutMask,
    activeMask: state.activeMask,
    rowBaseMask: state.rowBaseMask
  };
  try {
    var mesh = buildLyricMesh(state.payload, rowLayerBundle, preparedMasks);
    state.layoutMask = null;
    state.layoutState = null;
    state.activeMask = null;
    state.rowBaseMask = null;
    state.rowState = null;
    state.completedPhases = state.totalPhases;
    state.lastPhase = 'mesh-finalize';
    state.finished = true;
    return mesh;
  } catch (error) {
    if (rowLayerBundle && rowLayerBundle.group) disposeLyricMesh(rowLayerBundle.group);
    disposeCooperativeLyricBuildMask(state.layoutMask);
    disposeCooperativeLyricBuildMask(state.activeMask);
    disposeCooperativeLyricBuildMask(state.rowBaseMask);
    state.layoutMask = null;
    state.layoutState = null;
    state.activeMask = null;
    state.rowBaseMask = null;
    state.rowState = null;
    state.cancelled = true;
    throw error;
  }
}

function cancelCooperativeLyricMeshBuild(state) {
  if (!state || state.cancelled || state.finished) return;
  state.cancelled = true;
  disposeCooperativeLyricBuildMask(state.layoutMask);
  disposeCooperativeLyricBuildMask(state.activeMask);
  disposeCooperativeLyricBuildMask(state.rowBaseMask);
  state.layoutMask = null;
  state.layoutState = null;
  state.activeMask = null;
  state.rowBaseMask = null;
  if (state.rowState && state.rowState.root) disposeLyricMesh(state.rowState.root);
  state.rowState = null;
}

function scheduleLyricTrackBoundaryPrewarm(data, targetLineIndex) {
  if (!data) return;
  if (data.trackPersistent && typeof ensureStageLyricPersistentTrackRows === 'function') {
    ensureStageLyricPersistentTrackRows(stageLyrics && stageLyrics.current, targetLineIndex, { reason: 'persistent-track-ahead' });
    return;
  }
  if (typeof scheduleStageLyricPrewarmForIndex !== 'function') return;
  var start = Number(data.trackStart);
  var end = Number(data.trackEnd);
  if (!isFinite(start) || !isFinite(end)) return;
  var total = lyricsLines && lyricsLines.length ? lyricsLines.length : 0;
  if (!total) return;
  var windowSize = Math.max(1, end - start + 1);
  var margin = Math.max(4, Math.min(18, Math.ceil(windowSize * 0.18)));
  var pageAdvance = Math.max(1, Math.floor(windowSize * 0.50));
  var reasonNext = data.trackLightweight ? 'track-demand-light' : 'track-boundary-next';
  var reasonPrev = data.trackLightweight ? 'track-demand-light' : 'track-boundary-prev';
  if (targetLineIndex >= end - margin && end < total - 1) {
    scheduleStageLyricPrewarmForIndex(Math.min(total - 1, end + pageAdvance), reasonNext, 24);
  } else if (targetLineIndex <= start + margin && start > 0) {
    scheduleStageLyricPrewarmForIndex(Math.max(0, start - pageAdvance), reasonPrev, 24);
  }
  if (data.trackLightweight && typeof scheduleStageLyricFullTrackWarmup === 'function') {
    scheduleStageLyricFullTrackWarmup('lightweight-upgrade', 120);
  }
}

function shouldSnapLyricTrackScroll(data, targetIndex, targetLineIndex, payload) {
  if (!data) return false;
  var currentOffset = Number(data.trackScrollOffset);
  if (!isFinite(currentOffset)) return true;
  var visibleRadius = Math.max(1.2, Number(data.trackVisibleRadius) || 3);
  var jump = Math.abs(targetIndex - currentOffset);
  if (!data.trackScrollPrimed) return true;
  var payloadWindowKey = lyricTrackScrollWindowKey(payload);
  if (payloadWindowKey && data.trackScrollWindowKey && data.trackScrollWindowKey !== payloadWindowKey) return true;
  if (jump > Math.max(2.75, visibleRadius * 1.55)) return true;
  var prevLine = Number(data.trackTargetLineIndex);
  if (isFinite(prevLine) && Math.abs(targetLineIndex - prevLine) > Math.max(6, visibleRadius * 2.7)) return true;
  return false;
}

function lyricTrackScrollWindowKey(payload) {
  if (!payload || !payload.trackKey) return '';
  // The visual scroll identity is the song/style track, not the current
  // resident row window.  Resident rows may stream in and out without ever
  // snapping or replacing the root lyric track.
  return payload.trackKey;
}

function snapLyricTrackScroll(data, targetIndex, payload) {
  if (!data || !isFinite(Number(targetIndex))) return;
  data.trackScrollOffset = Number(targetIndex);
  data.trackScrollPrimed = true;
  data.trackScrollWindowKey = lyricTrackScrollWindowKey(payload) || data.trackScrollWindowKey || '';
  data.trackScrollSnapUntil = (typeof performance !== 'undefined' && performance.now ? performance.now() : Date.now()) + 120;
}

function updateLyricMeshProgress(mesh, progress, opts) {
  if (!mesh || !mesh.userData || !mesh.userData.lyric) return;
  opts = opts || {};
  progress = Math.max(0, Math.min(1, progress || 0));
  var d = mesh.userData.lyric;
  if (d.trackPersistent && d.trackPendingPayload) {
    d.trackPendingProgress = { value: progress, nativeKaraoke: !!opts.nativeKaraoke };
    return;
  }
  mesh.userData.targetLyricProgress = progress;
  mesh.userData.nativeKaraokeProgress = !!opts.nativeKaraoke;
  if (d.textMat && d.textMat.uniforms && d.textMat.uniforms.uProgress && !isFinite(d.textMat.uniforms.uProgress.value)) {
    d.textMat.uniforms.uProgress.value = progress;
  }
  mesh.userData.lastLyricProgress = progress;
}

function setLyricTrackTarget(mesh, payload) {
  if (!mesh || !mesh.userData || !mesh.userData.lyric || !payload) return false;
  var data = mesh.userData.lyric;
  if (!data.usesTrack || !data.rowLayers || !data.rowLayers.length) return false;
  if (!data.trackPersistent && !payload.trackLightweight && data.trackLightweight) return false;
  if (!payload.trackKey || data.trackKey !== payload.trackKey) return false;
  if (payload.trackIndex == null || !isFinite(Number(payload.trackIndex))) return false;
  var targetLineIndex = Number(payload.trackIndex);
  if (!data.trackPersistent && data.trackStart != null && isFinite(Number(data.trackStart)) && targetLineIndex < Number(data.trackStart)) return false;
  if (!data.trackPersistent && data.trackEnd != null && isFinite(Number(data.trackEnd)) && targetLineIndex > Number(data.trackEnd)) return false;
  var targetIndex = lyricPrimaryVirtualIndex(targetLineIndex);
  var snapTrackScroll = shouldSnapLyricTrackScroll(data, targetIndex, targetLineIndex, payload);
  // Once a whole-song track is primed, every target in that same coordinate
  // system stays continuous.  This also covers the short interval after the
  // pointer is released while a pending target finishes its material commit.
  if (
    data.trackPersistent && data.trackScrollPrimed && isFinite(Number(data.trackScrollOffset)) &&
    (!data.trackScrollWindowKey || data.trackScrollWindowKey === lyricTrackScrollWindowKey(payload))
  ) snapTrackScroll = false;
  var activeRow = null;
  for (var i = 0; i < data.rowLayers.length; i++) {
    var row = data.rowLayers[i];
    var rowLineIndex = row && row.lineIndex != null && isFinite(Number(row.lineIndex)) ? Number(row.lineIndex) : null;
    if (row && row.isPrimary && (rowLineIndex != null ? rowLineIndex === targetLineIndex : Math.abs((Number(row.virtualIndex) || 0) - targetIndex) < 0.015)) {
      activeRow = row;
      break;
    }
  }
  var persistentTargetReady = !data.trackPersistent || (
    typeof stageLyricPersistentTargetRowsReady === 'function' &&
    stageLyricPersistentTargetRowsReady(mesh, targetLineIndex)
  );
  if (!activeRow || !activeRow.mat || !activeRow.mat.uniforms || !persistentTargetReady) {
    if (data.trackPersistent && typeof ensureStageLyricPersistentTrackRows === 'function') {
      var previousPending = data.trackPendingPayload;
      if (!previousPending || Number(previousPending.trackIndex) !== targetLineIndex || previousPending.key !== payload.key) {
        data.trackPendingProgress = null;
      }
      data.trackPendingPayload = payload;
      ensureStageLyricPersistentTrackRows(mesh, targetLineIndex, { reason: 'persistent-track-demand', urgent: true });
      return true;
    }
    return false;
  }
  var pendingProgress = data.trackPendingProgress;
  data.trackPendingPayload = null;
  data.trackPendingProgress = null;
  data.trackTargetIndex = targetIndex;
  data.trackTargetLineIndex = targetLineIndex;
  data.trackTargetVirtualIndex = targetIndex;
  data.trackTargetCommittedAt = (typeof performance !== 'undefined' && performance.now ? performance.now() : Date.now());
  if (snapTrackScroll) snapLyricTrackScroll(data, targetIndex, payload);
  else {
    data.trackScrollPrimed = true;
    data.trackScrollWindowKey = lyricTrackScrollWindowKey(payload) || data.trackScrollWindowKey || '';
  }
  data.textMat = activeRow.mat;
  data.activeRowMesh = activeRow.mesh;
  mesh.userData.payload = payload;
  var committedProgress = pendingProgress ? Math.max(0, Math.min(1, Number(pendingProgress.value) || 0)) : 0;
  mesh.userData.targetLyricProgress = committedProgress;
  mesh.userData.shownLyricProgress = committedProgress;
  mesh.userData.nativeKaraokeProgress = !!(pendingProgress && pendingProgress.nativeKaraoke);
  mesh.userData.lastLyricProgress = committedProgress;
  if (data.textMat.uniforms.uProgress) data.textMat.uniforms.uProgress.value = committedProgress;
  scheduleLyricTrackBoundaryPrewarm(data, targetLineIndex);
  if (data.trackPersistent && typeof trimStageLyricPersistentTrackRows === 'function') {
    trimStageLyricPersistentTrackRows(mesh, targetLineIndex);
  }
  return true;
}

/* ===== END UPSTREAM 13-lyrics-mesh-build.js ===== */


/* ===== BEGIN UPSTREAM 14-stage-lyrics-rendering.js ===== */
var stageLyricPrewarm = { timer: 0, workTimer: 0, workRaf: 0, build: null, mesh: null, key: '', token: 0, targetIndex: null, lightweight: false, dueAt: 0 };
var stageLyricSingleLinePrewarm = { items: {}, order: [], max: 10 };
var stageLyricWarmup = { until: 0, reason: '' };
var stageLyricRestoreWarmup = { time: 0, token: 0, until: 0, reason: '' };
var stageLyricFullTrackWarmupTimer = 0;
var stageLyricFullTrackWarmupTargetAt = 0;
var stageLyricFullTrackWarmupIdle = 0;
var stageLyricPlaybackWarmupLastAt = 0;
var stageLyricPlaybackWarmupLastIndex = -1;
var stageLyricResumeWarmupLastAt = 0;
var stageLyricResumeWarmupLastIndex = -1;
var stageLyricResumeUpgradeDeferUntil = 0;
var stageLyricLightweightUpgradeLastAt = 0;
var stageLyricTextLoadCache = { key: '', info: null };
var stageLyricTrackSwitchBootstrapUntil = 0;
var stageLyricResidentBuild = { job: null, timer: 0, raf: 0, token: 0 };
var stageLyricResidentDemand = { timer: 0, mesh: null, targetIndex: -1, options: null };
var stageLyricTrackGeneration = 0;

function stageLyricColorSignature(value) {
  if (!value) return '';
  if (value.getHexString) return value.getHexString();
  return String(value);
}

function stageLyricPrewarmStyleKey(options) {
  var pal = stageLyrics && stageLyrics.palette || {};
  var parts = [
    normalizeLyricDisplayMode(fx && fx.lyricDisplayMode),
    normalizeLyricTranslationMode(fx && fx.lyricTranslationMode),
    Math.round(lyricContextSpreadValue() * 1000),
    Math.round(lyricContextOpacityValue() * 1000),
    Math.round(lyricTranslationGapValue() * 1000),
    Math.round(lyricTranslationScaleValue() * 1000),
    Math.round(lyricTranslationOpacityValue() * 1000),
    Math.round((Number(fx && fx.lyricLineHeight) || 1) * 1000),
    Math.round((Number(fx && fx.lyricLetterSpacing) || 0) * 1000),
    Math.round((Number(fx && fx.lyricWeight) || 700) * 10),
    Math.round((Number(fx && fx.lyricCustomLineCount) || 0) * 10),
    fx && fx.lyricMotionStyle || '',
    fx && fx.lyricColorMode || '',
    fx && fx.lyricColor || '',
    fx && fx.lyricHighlightMode || '',
    fx && fx.lyricHighlightColor || '',
    fx && fx.lyricGlowLinked !== false ? 'glow-linked' : 'glow-detached',
    fx && fx.lyricGlowColor || ''
  ];
  if (!options || !options.omitLivePalette) {
    parts.push(
      stageLyricColorSignature(pal.primary),
      stageLyricColorSignature(pal.secondary),
      stageLyricColorSignature(pal.highlight),
      stageLyricColorSignature(pal.glowColor)
    );
  }
  return parts.join('|');
}

function stageLyricPrewarmBuildGuardKey() {
  return stageLyricPrewarmStyleKey({ omitLivePalette: true });
}

function stageLyricPreparedKey(payload) {
  payload = normalizeStageLyricPayload(payload);
  if (!payload || !payload.key) return '';
  return [
    payload.key,
    payload.trackKey || '',
    payload.trackStart == null ? '' : payload.trackStart,
    payload.trackEnd == null ? '' : payload.trackEnd,
    payload.trackLightweight ? 'light' : 'full',
    Array.isArray(payload.trackEntries) ? payload.trackEntries.length : 0,
    stageLyricPrewarmStyleKey()
  ].join('::');
}

function stageLyricRenderSignatureForCurrentState() {
  var lyricSignature = typeof currentAppliedLyricRenderSignature === 'function' ? currentAppliedLyricRenderSignature() : '';
  if (!lyricSignature) return '';
  return lyricSignature + '::style::' + stageLyricPrewarmStyleKey();
}

function stageLyricCanPreserveSameRender(signature) {
  if (!signature || !stageLyrics || stageLyrics.renderSignature !== signature) return false;
  if (stageLyrics.current || stageLyrics.currentPayload || stageLyrics.currentDisplayKey) return true;
  return !!(stageLyricPrewarm && (stageLyricPrewarm.mesh || stageLyricPrewarm.timer || stageLyricPrewarm.workTimer || stageLyricPrewarm.workRaf || stageLyricPrewarm.build));
}

function stageLyricPrewarmPayload() {
  return stageLyricPrewarm && stageLyricPrewarm.mesh && stageLyricPrewarm.mesh.userData
    ? stageLyricPrewarm.mesh.userData.payload
    : null;
}

function stageLyricLightPrewarmReason(reason) {
  return /^(intro-first-line|renderLyrics|renderLyrics-title|toggleLyricsPanel|setParticleLyricsSilently|track-demand-light|startup-restore|startup-restore-lyrics|playback-resume|playback-started)$/.test(String(reason || ''))
    || /^quality-switch/i.test(String(reason || ''));
}

function clearStageLyricFullTrackWarmup() {
  if (stageLyricFullTrackWarmupTimer) {
    emilyLyricClearTimeout(stageLyricFullTrackWarmupTimer);
    stageLyricFullTrackWarmupTimer = 0;
  }
  if (stageLyricFullTrackWarmupIdle && typeof window.cancelIdleCallback === 'function') {
    window.emilyLyricCancelIdleCallback(stageLyricFullTrackWarmupIdle);
  }
  stageLyricFullTrackWarmupIdle = 0;
  stageLyricFullTrackWarmupTargetAt = 0;
}

function cancelStageLyricPrewarmBuildOnly() {
  if (stageLyricPrewarm.workTimer) {
    emilyLyricClearTimeout(stageLyricPrewarm.workTimer);
    stageLyricPrewarm.workTimer = 0;
  }
  if (stageLyricPrewarm.workRaf) {
    emilyLyricCancelAnimationFrame(stageLyricPrewarm.workRaf);
    stageLyricPrewarm.workRaf = 0;
  }
  if (stageLyricPrewarm.build && stageLyricPrewarm.build.state && typeof cancelCooperativeLyricMeshBuild === 'function') {
    cancelCooperativeLyricMeshBuild(stageLyricPrewarm.build.state);
  }
  stageLyricPrewarm.build = null;
  if (typeof window !== 'undefined' && window.__mineradioLyricBuildStats) {
    window.__mineradioLyricBuildStats.active = false;
  }
}

function disposeStageLyricPrewarmMesh() {
  if (stageLyricPrewarm.timer) {
    emilyLyricClearTimeout(stageLyricPrewarm.timer);
    stageLyricPrewarm.timer = 0;
  }
  cancelStageLyricPrewarmBuildOnly();
  if (stageLyricPrewarm.mesh) {
    disposeLyricMesh(stageLyricPrewarm.mesh);
    stageLyricPrewarm.mesh = null;
  }
  stageLyricPrewarm.key = '';
  stageLyricPrewarm.targetIndex = null;
  stageLyricPrewarm.lightweight = false;
  stageLyricPrewarm.dueAt = 0;
}

function clearStageLyricSingleLinePrewarmItem(key) {
  if (!stageLyricSingleLinePrewarm || !stageLyricSingleLinePrewarm.items || !key) return;
  var item = stageLyricSingleLinePrewarm.items[key];
  if (!item) return;
  if (item.timer) emilyLyricClearTimeout(item.timer);
  if (item.mesh) disposeLyricMesh(item.mesh);
  delete stageLyricSingleLinePrewarm.items[key];
  stageLyricSingleLinePrewarm.order = (stageLyricSingleLinePrewarm.order || []).filter(function (entryKey) { return entryKey !== key; });
}

function clearStageLyricSingleLinePrewarmCache() {
  if (!stageLyricSingleLinePrewarm || !stageLyricSingleLinePrewarm.items) return;
  Object.keys(stageLyricSingleLinePrewarm.items).forEach(clearStageLyricSingleLinePrewarmItem);
  stageLyricSingleLinePrewarm.order = [];
}

function trimStageLyricSingleLinePrewarmCache() {
  if (!stageLyricSingleLinePrewarm) return;
  var maxItems = Math.max(1, Number(stageLyricSingleLinePrewarm.max) || 4);
  while ((stageLyricSingleLinePrewarm.order || []).length > maxItems) {
    clearStageLyricSingleLinePrewarmItem(stageLyricSingleLinePrewarm.order[0]);
  }
}

function stageLyricNowMs() {
  return window.performance && performance.now ? performance.now() : Date.now();
}

function stageLyricTextLoadInfo() {
  var mode = normalizeLyricDisplayMode(fx && fx.lyricDisplayMode);
  var translationMode = normalizeLyricTranslationMode(fx && fx.lyricTranslationMode);
  var key = stageLyricTrackKeyForMode(mode) + '|native=' + (lyricsHasNativeKaraoke ? 1 : 0);
  if (stageLyricTextLoadCache && stageLyricTextLoadCache.key === key && stageLyricTextLoadCache.info) return stageLyricTextLoadCache.info;
  var total = lyricsLines && lyricsLines.length ? lyricsLines.length : 0;
  var charTotal = 0;
  var cjkTotal = 0;
  var nativeWordLines = 0;
  var translationLines = 0;
  for (var i = 0; i < total; i++) {
    var line = lyricsLines[i] || {};
    var text = normalizeStageLyricText(line.text);
    var translation = normalizeLyricTranslationText(line.translation);
    if (text) {
      charTotal += Array.from(text).length;
      cjkTotal += (text.match(/[\u3400-\u9fff\uf900-\ufaff]/g) || []).length;
    }
    if (translation) {
      translationLines += 1;
      charTotal += Array.from(translation).length;
      cjkTotal += (translation.match(/[\u3400-\u9fff\uf900-\ufaff]/g) || []).length;
    }
    if (line.words && line.words.length) nativeWordLines += 1;
  }
  var cjkRatio = charTotal > 0 ? cjkTotal / charTotal : 0;
  var multiLineLoad = mode !== 'single';
  var denseCjk = cjkTotal >= 24 && cjkRatio >= 0.18;
  var layeredRows = total * (translationMode !== 'off' ? 2 : 1);
  var preferLightweight = !!(multiLineLoad && denseCjk && (total >= 12 || nativeWordLines >= 4 || layeredRows >= 20));
  var info = {
    total: total,
    cjkTotal: cjkTotal,
    cjkRatio: cjkRatio,
    nativeWordLines: nativeWordLines,
    translationLines: translationLines,
    preferLightweight: preferLightweight
  };
  stageLyricTextLoadCache = { key: key, info: info };
  return info;
}

function stageLyricPreferLightweightTrack() {
  var info = stageLyricTextLoadInfo();
  return !!(info && info.preferLightweight);
}

function stageLyricShouldSkipFullTrackWarmup(reason) {
  if (!stageLyricPreferLightweightTrack()) return false;
  return false;
}

function clearStageLyricRestoreWarmup() {
  stageLyricRestoreWarmup.time = 0;
  stageLyricRestoreWarmup.token = 0;
  stageLyricRestoreWarmup.until = 0;
  stageLyricRestoreWarmup.reason = '';
}

function stageLyricRestoreWarmupSeconds() {
  var seconds = Number(stageLyricRestoreWarmup && stageLyricRestoreWarmup.time) || 0;
  if (seconds < 0.35) return null;
  if (stageLyricRestoreWarmup.token && typeof trackSwitchToken !== 'undefined' && stageLyricRestoreWarmup.token !== trackSwitchToken) {
    clearStageLyricRestoreWarmup();
    return null;
  }
  if ((Number(stageLyricRestoreWarmup.until) || 0) < stageLyricNowMs()) {
    clearStageLyricRestoreWarmup();
    return null;
  }
  var actual = audio && isFinite(Number(audio.currentTime)) ? Math.max(0, Number(audio.currentTime) || 0) : 0;
  if (actual > 0.35 && Math.abs(actual - seconds) <= 1.25) {
    return actual;
  }
  if (actual > seconds + 2.5) {
    clearStageLyricRestoreWarmup();
    return actual;
  }
  return seconds;
}

function stageLyricIndexForSeconds(seconds) {
  if (!lyricsLines || !lyricsLines.length) return -1;
  var lyricT = typeof getAdjustedLyricPlaybackTime === 'function' ? getAdjustedLyricPlaybackTime(seconds) : seconds;
  var idx = findStageLyricIndexAtTime(lyricT);
  if (idx < 0) idx = 0;
  return Math.max(0, Math.min(lyricsLines.length - 1, idx));
}

function scheduleStageLyricRestorePrewarm(reason, delay) {
  var seconds = stageLyricRestoreWarmupSeconds();
  if (seconds == null) return false;
  var idx = stageLyricIndexForSeconds(seconds);
  if (idx < 0) return false;
  scheduleStageLyricPrewarmForIndex(idx, reason || 'startup-restore', delay == null ? 16 : delay);
  return true;
}

function requestStageLyricRestoreWarmup(seconds, token, reason) {
  seconds = Math.max(0, Number(seconds) || 0);
  if (seconds < 0.35) return false;
  stageLyricRestoreWarmup.time = seconds;
  stageLyricRestoreWarmup.token = Number(token) || 0;
  stageLyricRestoreWarmup.until = stageLyricNowMs() + 18000;
  stageLyricRestoreWarmup.reason = reason || 'startup-restore';
  requestStageLyricWarmup(stageLyricRestoreWarmup.reason, 220);
  scheduleStageLyricRestorePrewarm(stageLyricRestoreWarmup.reason, 16);
  if (typeof scheduleStageLyricFullTrackWarmup === 'function') scheduleStageLyricFullTrackWarmup('track-ready-fast', 140);
  return true;
}

function requestStageLyricWarmup(reason, ms) {
  var duration = clampRange(Number(ms) || 120, 24, 900);
  stageLyricWarmup.until = Math.max(Number(stageLyricWarmup.until) || 0, stageLyricNowMs() + duration);
  stageLyricWarmup.reason = reason || '';
}

function clearStageLyricWarmup() {
  stageLyricWarmup.until = 0;
  stageLyricWarmup.reason = '';
}

function invalidateStageLyricPayloadForNewLyrics(reason) {
  stageLyricTrackGeneration += 1;
  if (typeof invalidateLyricQualityTextures === 'function') invalidateLyricQualityTextures(reason || 'new-lyrics');
  cancelStageLyricResidentBuild();
  clearStageLyricFullTrackWarmup();
  disposeStageLyricPrewarmMesh();
  clearStageLyricSingleLinePrewarmCache();
  if (/track-switch-pending/i.test(String(reason || ''))) {
    stageLyricTrackSwitchBootstrapUntil = stageLyricNowMs() + 4800;
  }
  stageLyricTextLoadCache = { key: '', info: null };
  if (typeof stageLyricTrackCache !== 'undefined' && stageLyricTrackCache) {
    stageLyricTrackCache = { key: '', entries: null, lineMap: null, start: 0, end: -1 };
  }
  if (!stageLyrics) return;
  if (stageLyrics.currentIdx >= 0) {
    stageLyrics.currentIdx = -1;
    stageLyrics.currentDisplayKey = '';
    stageLyrics.currentPayload = null;
  }
  stageLyrics.renderSignature = '';
  stageLyricWarmup.reason = reason || stageLyricWarmup.reason || '';
}

function stageLyricWarmupPending() {
  if (stageLyricPrewarm.mesh) return false;
  if (stageLyricPrewarm.timer || stageLyricPrewarm.workTimer || stageLyricPrewarm.workRaf || stageLyricPrewarm.build) return true;
  if (normalizeLyricDisplayMode(fx && fx.lyricDisplayMode) === 'single') {
    var singleLineIndex = stageLyricSingleLineBootstrapIndex();
    if (singleLineIndex >= 0 && stageLyricSingleLineIndexPrewarmReady(singleLineIndex)) return false;
  }
  return (Number(stageLyricWarmup.until) || 0) > stageLyricNowMs();
}

function stageLyricPayloadIsSingleLine(payload) {
  if (!payload) return false;
  return normalizeLyricDisplayMode(payload.mode || (fx && fx.lyricDisplayMode)) === 'single';
}

function lyricVerticalFloatEnabled() {
  return !fx || fx.lyricVerticalFloat !== false;
}

function stageLyricSingleLineTrackStub(index) {
  var idx = Math.max(0, Math.round(Number(index) || 0));
  return { entries: [], activeLine: 0, start: idx, end: idx, lightweight: false };
}

function stageLyricSingleLineNextIndex(index) {
  if (!lyricsLines || !lyricsLines.length || normalizeLyricDisplayMode(fx && fx.lyricDisplayMode) !== 'single') return -1;
  var start = Math.max(0, Math.round(Number(index) || 0)) + 1;
  for (var i = start; i < lyricsLines.length; i++) {
    if (lyricLineDisplayTextAt(i)) return i;
  }
  return -1;
}

function stageLyricSingleLineNextPrewarmReady(currentIndex) {
  var nextIndex = stageLyricSingleLineNextIndex(currentIndex);
  return stageLyricSingleLineIndexPrewarmReady(nextIndex);
}

function stageLyricSingleLineIndexPrewarmReady(index) {
  if (index < 0) return true;
  var payload = buildStageLyricDisplayPayload(index);
  if (!payload) return false;
  if (stageLyricSingleLinePrewarmCanServePayload(payload)) return true;
  if (!stageLyricPrewarm || stageLyricPrewarm.targetIndex !== index) return false;
  return !!(payload && stageLyricPrewarmCanServePayload(payload));
}

function stageLyricSingleLineUpcomingIndexes(index, count) {
  var out = [];
  var cursor = Math.max(0, Math.round(Number(index) || 0));
  var limit = Math.max(1, Number(count) || 4);
  while (out.length < limit) {
    cursor = stageLyricSingleLineNextIndex(cursor);
    if (cursor < 0) break;
    out.push(cursor);
  }
  return out;
}

function stageLyricSingleLinePrewarmDelay(currentIndex, targetIndex, lyricTime, slot) {
  var currentLine = lyricsLines && lyricsLines[currentIndex];
  var targetLine = lyricsLines && lyricsLines[targetIndex];
  var baseTime = Number(lyricTime || (currentLine && currentLine.t) || 0);
  var secondsUntil = targetLine && isFinite(Number(targetLine.t))
    ? Math.max(0, Number(targetLine.t) - baseTime)
    : 0;
  if (slot <= 0) return secondsUntil > 2.0 ? 32 : (secondsUntil > 1.0 ? 8 : 0);
  if (secondsUntil < 1.2) return slot * 18;
  if (secondsUntil < 2.4) return 36 + slot * 34;
  return Math.min(180, 52 + slot * 46);
}

function stageLyricSingleLinePrewarmCanServePayload(payload) {
  if (!stageLyricPayloadIsSingleLine(payload)) return false;
  var key = stageLyricPreparedKey(payload);
  var item = key && stageLyricSingleLinePrewarm && stageLyricSingleLinePrewarm.items
    ? stageLyricSingleLinePrewarm.items[key]
    : null;
  return !!(item && item.mesh);
}

function takeStageLyricSingleLinePrewarmMesh(payload) {
  if (!stageLyricPayloadIsSingleLine(payload)) return null;
  var key = stageLyricPreparedKey(payload);
  var item = key && stageLyricSingleLinePrewarm && stageLyricSingleLinePrewarm.items
    ? stageLyricSingleLinePrewarm.items[key]
    : null;
  if (!item || !item.mesh) return null;
  var mesh = item.mesh;
  item.mesh = null;
  if (item.timer) emilyLyricClearTimeout(item.timer);
  delete stageLyricSingleLinePrewarm.items[key];
  stageLyricSingleLinePrewarm.order = (stageLyricSingleLinePrewarm.order || []).filter(function (entryKey) { return entryKey !== key; });
  return mesh;
}

function scheduleStageLyricSingleLineCachePrewarm(index, reason, delay) {
  if (!fx || !fx.particleLyrics || !lyricsLines || !lyricsLines.length) return false;
  var payload = buildStageLyricDisplayPayload(index);
  if (!stageLyricPayloadIsSingleLine(payload)) return false;
  var key = stageLyricPreparedKey(payload);
  if (!key) return false;
  if (stageLyricPrewarmCanServePayload(payload)) return true;
  var wait = Math.max(0, Number(delay) || 0);
  var dueAt = stageLyricNowMs() + wait;
  var item = stageLyricSingleLinePrewarm.items[key];
  if (item) {
    if (item.mesh) return true;
    if (item.timer && (!item.dueAt || dueAt >= item.dueAt - 8)) return true;
    if (item.timer) emilyLyricClearTimeout(item.timer);
  } else {
    item = { mesh: null, timer: 0, targetIndex: index, dueAt: 0 };
    stageLyricSingleLinePrewarm.items[key] = item;
    stageLyricSingleLinePrewarm.order = (stageLyricSingleLinePrewarm.order || []).filter(function (entryKey) { return entryKey !== key; });
    stageLyricSingleLinePrewarm.order.push(key);
  }
  item.targetIndex = index;
  item.dueAt = dueAt;
  item.timer = emilyLyricSetTimeout(function () {
    item.timer = 0;
    item.dueAt = 0;
    if (!fx || !fx.particleLyrics || !lyricsLines || !lyricsLines.length) {
      clearStageLyricSingleLinePrewarmItem(key);
      return;
    }
    if (item.mesh || stageLyricPrewarmCanServePayload(payload)) return;
    try {
      var mesh = buildLyricMesh(payload);
      primeLyricMeshOpacity(mesh, 0);
      mesh.visible = false;
      item.mesh = mesh;
      item.payload = payload;
      trimStageLyricSingleLinePrewarmCache();
    } catch (e) {
      clearStageLyricSingleLinePrewarmItem(key);
    }
  }, wait);
  trimStageLyricSingleLinePrewarmCache();
  return true;
}

function scheduleStageLyricSingleLineNextPrewarm(currentIndex, lyricTime, reason) {
  if (!fx || !fx.particleLyrics) return false;
  var upcoming = stageLyricSingleLineUpcomingIndexes(currentIndex, 6);
  if (!upcoming.length) return false;
  var allReady = true;
  for (var i = 0; i < upcoming.length; i++) {
    var targetIndex = upcoming[i];
    if (stageLyricSingleLineIndexPrewarmReady(targetIndex)) continue;
    allReady = false;
    var delay = stageLyricSingleLinePrewarmDelay(currentIndex, targetIndex, lyricTime, i);
    var prewarmReason = i === 0 ? (reason || 'single-line-next') : ('single-line-lookahead-' + (i + 1));
    scheduleStageLyricSingleLineCachePrewarm(targetIndex, prewarmReason, delay);
  }
  return allReady || stageLyricSingleLineNextPrewarmReady(currentIndex);
}

function scheduleStageLyricSingleLineBootstrapPrewarm(reason, delay) {
  if (!fx || !fx.particleLyrics || !lyricsLines || !lyricsLines.length) return false;
  if (normalizeLyricDisplayMode(fx && fx.lyricDisplayMode) !== 'single') return false;
  var currentIndex = stageLyricSingleLineBootstrapIndex();
  if (currentIndex < 0) return false;
  var wait = Math.max(0, Number(delay) || 0);
  var currentCoveredBySharedPrewarm = !!(
    stageLyricPrewarm &&
    stageLyricPrewarm.targetIndex === currentIndex &&
    (stageLyricPrewarm.timer || stageLyricPrewarm.mesh)
  );
  if (!currentCoveredBySharedPrewarm && !stageLyricSingleLineIndexPrewarmReady(currentIndex)) {
    scheduleStageLyricSingleLineCachePrewarm(currentIndex, (reason || 'single-line-bootstrap') + '-current', Math.min(wait, 8));
  }
  var upcoming = stageLyricSingleLineUpcomingIndexes(currentIndex, 6);
  for (var i = 0; i < upcoming.length; i++) {
    if (stageLyricSingleLineIndexPrewarmReady(upcoming[i])) continue;
    scheduleStageLyricSingleLineCachePrewarm(upcoming[i], (reason || 'single-line-bootstrap') + '-lookahead-' + (i + 1), Math.max(0, Math.min(wait + 8 + i * 18, 96)));
  }
  return true;
}

function resetPreparedStageLyricMesh(mesh, payload, lineStep) {
  if (!mesh) return null;
  payload = normalizeStageLyricPayload(payload);
  if (mesh.parent) mesh.parent.remove(mesh);
  var singleLineSwap = payload && normalizeLyricDisplayMode(payload.mode) === 'single';
  var enterDir = singleLineSwap ? 0 : (lineStep > 0 ? -1 : (lineStep < 0 ? 1 : 0));
  mesh.visible = true;
  var singleLineStartX = singleLineSwap ? 0 : (Math.random() - 0.5) * 0.045;
  mesh.position.set(singleLineStartX, 0.20, 1.46 - Math.abs(enterDir) * 0.055);
  mesh.scale.setScalar(0.96);
  mesh.userData = mesh.userData || {};
  mesh.userData.age = 0;
  mesh.userData.state = 'in';
  mesh.userData.lastLyricProgress = -1;
  mesh.userData.targetLyricProgress = 0;
  mesh.userData.shownLyricProgress = 0;
  mesh.userData.enterDirection = enterDir;
  mesh.userData.exitDirection = 0;
  mesh.userData.glitchBurst = 0;
  mesh.userData.glitchHold = 0;
  mesh.userData.progressPreviewMotionLocked = false;
  mesh.userData.progressPreviewMotionBlend = 1;
  delete mesh.userData.progressPreviewHoldX;
  delete mesh.userData.progressPreviewHoldY;
  delete mesh.userData.progressPreviewHoldZ;
  delete mesh.userData.progressPreviewHoldScale;
  delete mesh.userData.progressPreviewHoldRotationZ;
  mesh.userData.displayKey = payload ? payload.key : '';
  mesh.userData.payload = payload;
  var data = mesh.userData.lyric || {};
  if (data.context && data.context.userData) {
    data.context.userData.progressPreviewMotionLocked = false;
    data.context.userData.progressPreviewMotionBlend = 1;
  }
  var lineWorldStep = clampRange(Number(data.lineWorldStep) || 0.38, 0.20, 0.94);
  if (!singleLineSwap) mesh.position.y += enterDir * lineWorldStep;
  if (data && isFinite(Number(data.trackTargetVirtualIndex))) {
    data.trackScrollOffset = Number(data.trackTargetVirtualIndex);
    data.trackScrollPrimed = true;
    data.trackScrollSnapUntil = (typeof performance !== 'undefined' && performance.now ? performance.now() : Date.now()) + 120;
  }
  primeLyricMeshOpacity(mesh, 0);
  updateLyricMeshProgress(mesh, 0);
  return mesh;
}

function takeStageLyricPrewarmMesh(payload) {
  var key = stageLyricPreparedKey(payload);
  if (!key || !stageLyricPrewarm.mesh) return null;
  if (stageLyricPrewarm.key === key) {
    var exactMesh = stageLyricPrewarm.mesh;
    stageLyricPrewarm.mesh = null;
    stageLyricPrewarm.key = '';
    stageLyricPrewarm.targetIndex = null;
    stageLyricPrewarm.dueAt = 0;
    return exactMesh;
  }
  var data = stageLyricPrewarm.mesh.userData && stageLyricPrewarm.mesh.userData.lyric;
  var targetLineIndex = payload && payload.trackIndex != null ? Number(payload.trackIndex) : NaN;
  if (
    data && data.usesTrack && payload && payload.trackKey && data.trackKey === payload.trackKey &&
    isFinite(targetLineIndex) &&
    data.trackStart != null && data.trackEnd != null &&
    targetLineIndex >= Number(data.trackStart) && targetLineIndex <= Number(data.trackEnd) &&
    setLyricTrackTarget(stageLyricPrewarm.mesh, payload)
  ) {
    var trackMesh = stageLyricPrewarm.mesh;
    stageLyricPrewarm.mesh = null;
    stageLyricPrewarm.key = '';
    stageLyricPrewarm.targetIndex = null;
    stageLyricPrewarm.dueAt = 0;
    return trackMesh;
  }
  if (stageLyricPrewarm.key !== key) {
    if (stageLyricPrewarm.mesh) disposeStageLyricPrewarmMesh();
    return null;
  }
  return null;
}

function stageLyricMeshCanServePayload(mesh, payload) {
  if (!mesh || !mesh.userData || !mesh.userData.lyric || !payload) return false;
  var data = mesh.userData.lyric;
  if (!data.usesTrack || !data.rowLayers || !data.rowLayers.length) return false;
  if (!payload.trackLightweight && data.trackLightweight) return false;
  if (!payload.trackKey || data.trackKey !== payload.trackKey) return false;
  if (payload.trackIndex == null || !isFinite(Number(payload.trackIndex))) return false;
  var targetLineIndex = Number(payload.trackIndex);
  if (data.trackStart != null && isFinite(Number(data.trackStart)) && targetLineIndex < Number(data.trackStart)) return false;
  if (data.trackEnd != null && isFinite(Number(data.trackEnd)) && targetLineIndex > Number(data.trackEnd)) return false;
  return true;
}

function stageLyricPrewarmCanServePayload(payload) {
  if (stageLyricSingleLinePrewarmCanServePayload(payload)) return true;
  var key = stageLyricPreparedKey(payload);
  if (!key || !stageLyricPrewarm.mesh) return false;
  return stageLyricPrewarm.key === key || stageLyricMeshCanServePayload(stageLyricPrewarm.mesh, payload);
}

function stageLyricCurrentMeshAlreadyPreparedForPayload(payload) {
  if (!stageLyrics || !stageLyrics.current || !payload) return false;
  if (payload.trackKey && payload.trackIndex != null) {
    return stageLyricMeshCanServePayload(stageLyrics.current, payload);
  }
  return !!(stageLyrics.currentDisplayKey === payload.key);
}

function stageLyricPreparedFullPayloadForIndex(index) {
  var prepared = stageLyricPrewarmPayload();
  if (!prepared || prepared.trackLightweight || !prepared.trackKey || !stageLyricPrewarm.mesh) return null;
  if (!lyricsLines || !lyricsLines.length) return null;
  index = Math.max(0, Math.min(lyricsLines.length - 1, Math.round(Number(index) || 0)));
  var payload = buildStageLyricDisplayPayload(index);
  if (!payload || payload.trackLightweight) return null;
  return stageLyricMeshCanServePayload(stageLyricPrewarm.mesh, payload) ? payload : null;
}

function stageLyricPrewarmFullCanServeIndex(index) {
  return !!stageLyricPreparedFullPayloadForIndex(index);
}

function shouldDeferStageLyricSyncBuild(payload, redrawOnly) {
  if (redrawOnly || !payload || !lyricsLines || !lyricsLines.length) return false;
  if (stageLyricPayloadIsSingleLine(payload)) return false;
  if (payload.trackLightweight) return false;
  var multiLineLoad = stageLyricMultiLineWarmupLoad();
  if (!multiLineLoad && lyricsLines.length < 24) return false;
  if (payload.trackIndex == null || !payload.trackKey) return false;
  if (stageLyrics.current && stageLyricMeshCanServePayload(stageLyrics.current, payload)) return false;
  if (stageLyricPrewarmCanServePayload(payload)) return false;
  return true;
}

function requestStageLyricDemandPrewarm(payload) {
  if (!payload) return;
  requestStageLyricWarmup('track-demand', 180);
  var singleLineDemand = stageLyricPayloadIsSingleLine(payload);
  var reason = singleLineDemand ? 'single-line-demand' : (payload.trackLightweight ? 'track-demand-light' : 'track-demand');
  var delay = singleLineDemand ? 0 : 16;
  if (payload.trackIndex != null && isFinite(Number(payload.trackIndex))) {
    if (singleLineDemand) scheduleStageLyricSingleLineCachePrewarm(Number(payload.trackIndex), reason, delay);
    else scheduleStageLyricPrewarmForIndex(Number(payload.trackIndex), reason, delay);
  } else {
    scheduleStageLyricPrewarm(reason, delay);
  }
  if (payload.trackLightweight && typeof scheduleStageLyricFullTrackWarmup === 'function') {
    scheduleStageLyricFullTrackWarmup('lightweight-upgrade', 120);
  }
}

function ensureStageLyricPlaybackWarmup(reason, delay) {
  if (!fx || !fx.particleLyrics || !lyricsLines || !lyricsLines.length) return false;
  var idx = stageLyrics && stageLyrics.currentIdx >= 0 ? stageLyrics.currentIdx : chooseStageLyricPrewarmIndex();
  if (idx < 0) return false;
  var now = stageLyricNowMs();
  if (
    stageLyricPlaybackWarmupLastIndex === idx &&
    now - stageLyricPlaybackWarmupLastAt < 680 &&
    (stageLyricPrewarm.timer || stageLyricPrewarm.workTimer || stageLyricPrewarm.workRaf || stageLyricPrewarm.build || stageLyricPrewarm.mesh || stageLyricFullTrackWarmupTimer)
  ) {
    return true;
  }
  stageLyricPlaybackWarmupLastAt = now;
  stageLyricPlaybackWarmupLastIndex = idx;
  requestStageLyricWarmup(reason || 'playback-resume', 220);
  scheduleStageLyricPrewarmForIndex(idx, reason || 'playback-resume', delay == null ? 16 : delay);
  if (typeof scheduleStageLyricFullTrackWarmup === 'function') scheduleStageLyricFullTrackWarmup('track-ready-fast', 96);
  return true;
}

function requestStageLyricLightweightUpgrade(reason, delay) {
  if (!fx || !fx.particleLyrics || !lyricsLines || !lyricsLines.length) return false;
  var now = stageLyricNowMs();
  if (
    now - stageLyricLightweightUpgradeLastAt < 900 &&
    (stageLyricFullTrackWarmupTimer || stageLyricPrewarm.timer || stageLyricPrewarm.workTimer || stageLyricPrewarm.workRaf || stageLyricPrewarm.build || stageLyricPrewarm.mesh)
  ) {
    return true;
  }
  stageLyricLightweightUpgradeLastAt = now;
  if (typeof scheduleStageLyricFullTrackWarmup === 'function') {
    scheduleStageLyricFullTrackWarmup(reason || 'lightweight-upgrade', delay == null ? 132 : delay);
    return true;
  }
  return ensureStageLyricPlaybackWarmup(reason || 'lightweight-upgrade', delay == null ? 32 : delay);
}

function stageLyricCurrentUsesPersistentTrack() {
  var data = stageLyrics && stageLyrics.current && stageLyrics.current.userData && stageLyrics.current.userData.lyric;
  return !!(data && data.trackPersistent);
}

function stageLyricResidentRowKey(row) {
  if (!row) return '';
  var lineIndex = row.isTranslation
    ? (row.parentIndex != null ? Number(row.parentIndex) : Number(row.lineIndex))
    : Number(row.lineIndex);
  if (!isFinite(lineIndex)) return '';
  return Math.round(lineIndex) + '|' + (row.isTranslation ? 'translation' : 'primary');
}

function updateStageLyricPersistentResidentBounds(data) {
  if (!data || !Array.isArray(data.rowLayers)) return;
  var start = Infinity;
  var end = -Infinity;
  var count = 0;
  for (var i = 0; i < data.rowLayers.length; i++) {
    var row = data.rowLayers[i];
    if (!row || !row.isPrimary || row.lineIndex == null || !isFinite(Number(row.lineIndex))) continue;
    var lineIndex = Math.round(Number(row.lineIndex));
    start = Math.min(start, lineIndex);
    end = Math.max(end, lineIndex);
    count += 1;
  }
  data.trackResidentStart = isFinite(start) ? start : 0;
  data.trackResidentEnd = isFinite(end) ? end : -1;
  data.trackResidentPrimaryCount = count;
}

function cancelStageLyricResidentBuild() {
  cancelStageLyricResidentDemand();
  if (stageLyricResidentBuild.timer) emilyLyricClearTimeout(stageLyricResidentBuild.timer);
  if (stageLyricResidentBuild.raf && typeof cancelAnimationFrame === 'function') emilyLyricCancelAnimationFrame(stageLyricResidentBuild.raf);
  stageLyricResidentBuild.timer = 0;
  stageLyricResidentBuild.raf = 0;
  stageLyricResidentBuild.token += 1;
  var job = stageLyricResidentBuild.job;
  stageLyricResidentBuild.job = null;
  if (job && job.state) {
    if (typeof cancelLyricRowLayerGroupBuild === 'function') cancelLyricRowLayerGroupBuild(job.state);
    else if (job.state.root) disposeLyricMesh(job.state.root);
  }
  if (typeof window !== 'undefined' && window.__mineradioLyricResidentStats) {
    window.__mineradioLyricResidentStats.active = false;
  }
}

function cancelStageLyricResidentDemand() {
  if (stageLyricResidentDemand.timer) emilyLyricClearTimeout(stageLyricResidentDemand.timer);
  stageLyricResidentDemand.timer = 0;
  stageLyricResidentDemand.mesh = null;
  stageLyricResidentDemand.targetIndex = -1;
  stageLyricResidentDemand.options = null;
}

function scheduleStageLyricResidentDemand(mesh, targetIndex, options) {
  stageLyricResidentDemand.mesh = mesh;
  stageLyricResidentDemand.targetIndex = targetIndex;
  stageLyricResidentDemand.options = options || {};
  if (stageLyricProgressPreviewActive()) stageLyricResidentDemand.options.interactive = true;
  if (stageLyricResidentDemand.timer) return true;
  stageLyricResidentDemand.timer = emilyLyricSetTimeout(function () {
    var demandMesh = stageLyricResidentDemand.mesh;
    var demandTarget = stageLyricResidentDemand.targetIndex;
    var demandOptions = stageLyricResidentDemand.options || {};
    var coalescedOptions = {};
    for (var optionKey in demandOptions) coalescedOptions[optionKey] = demandOptions[optionKey];
    coalescedOptions.urgent = false;
    coalescedOptions.coalesced = true;
    cancelStageLyricResidentDemand();
    ensureStageLyricPersistentTrackRows(demandMesh, demandTarget, coalescedOptions);
  }, 48);
  return true;
}

function buildStageLyricResidentPayload(index, start, end, options) {
  options = options || {};
  if (!lyricsLines || !lyricsLines.length) return null;
  var mode = normalizeLyricDisplayMode(fx && fx.lyricDisplayMode);
  var last = lyricsLines.length - 1;
  start = Math.max(0, Math.min(last, Math.round(Number(start) || 0)));
  end = Math.max(start, Math.min(last, Math.round(Number(end) || start)));
  index = Math.max(start, Math.min(end, Math.round(Number(index) || start)));
  var entries = [];
  var activeLine = 0;
  for (var i = start; i <= end; i++) {
    var entry = stageLyricTrackBaseEntry(i);
    if (!entry) continue;
    if (i === index) activeLine = entries.length;
    entries.push(entry);
  }
  if (!entries.length) return null;
  var translated = applyLyricTranslationModeToTrackEntries(entries, activeLine, entries.length * 2 + 2);
  return {
    mode: mode,
    key: 'resident|' + stageLyricTrackKeyForMode(mode) + '|' + start + '-' + end + '|' + index,
    activeLine: translated.activeLine,
    entries: translated.entries,
    trackIndex: index,
    trackKey: stageLyricTrackKeyForMode(mode),
    trackEntries: translated.entries,
    trackStart: start,
    trackEnd: end,
    trackLightweight: true,
    trackTextOnly: options.textOnly === true
  };
}

function disposeStageLyricResidentRow(row) {
  if (!row) return;
  if (typeof releaseLyricRowQuality === 'function') releaseLyricRowQuality(row, true);
  if (row.mesh) disposeLyricMesh(row.mesh);
  if (row.readability) disposeLyricMesh(row.readability);
  if (row.glow) disposeLyricMesh(row.glow);
}

function alignStageLyricResidentEffectToRow(row, effect, zOffset) {
  if (!row || !row.mesh || !effect) return;
  effect.position.copy(row.mesh.position);
  effect.position.z += Number(zOffset) || 0;
  effect.scale.copy(row.mesh.scale);
}

function stageLyricResidentDisplayedScrollOffset(data, fallbackOffset) {
  if (!data || !Array.isArray(data.rowLayers) || !data.rowLayers.length) return fallbackOffset;
  var lineStepWorld = clampRange(Number(data.lineWorldStep) || 0.38, 0.20, 0.94);
  var samples = [];
  for (var i = 0; i < data.rowLayers.length; i++) {
    var row = data.rowLayers[i];
    if (!row || !row.isPrimary || !row.mesh || !isFinite(Number(row.virtualIndex)) || !isFinite(Number(row.mesh.position.y))) continue;
    var visualOffset = Number(row.virtualIndex) + Number(row.mesh.position.y) / lineStepWorld;
    if (isFinite(visualOffset)) samples.push(visualOffset);
  }
  if (!samples.length) return fallbackOffset;
  samples.sort(function (a, b) { return a - b; });
  var middle = Math.floor(samples.length / 2);
  return samples.length % 2 ? samples[middle] : (samples[middle - 1] + samples[middle]) * 0.5;
}

function stageLyricResidentTransformSnapshot(data) {
  data = data || {};
  var previewMotionLock = typeof stageLyricProgressPreviewActive === 'function' && stageLyricProgressPreviewActive();
  var pendingLineIndex = data.trackPendingPayload && isFinite(Number(data.trackPendingPayload.trackIndex))
    ? Number(data.trackPendingPayload.trackIndex)
    : null;
  var targetLineIndex = previewMotionLock && pendingLineIndex != null
    ? pendingLineIndex
    : (isFinite(Number(data.trackTargetLineIndex)) ? Number(data.trackTargetLineIndex) : 0);
  var targetVirtualIndex = previewMotionLock
    ? lyricPrimaryVirtualIndex(targetLineIndex)
    : (isFinite(Number(data.trackTargetVirtualIndex)) ? Number(data.trackTargetVirtualIndex) : lyricPrimaryVirtualIndex(targetLineIndex));
  var sharedScrollOffset = isFinite(Number(data.trackScrollOffset)) ? Number(data.trackScrollOffset) : targetVirtualIndex;
  var displayedScrollOffset = stageLyricResidentDisplayedScrollOffset(data, sharedScrollOffset);
  return {
    previewMotionLock: previewMotionLock,
    targetLineIndex: targetLineIndex,
    targetVirtualIndex: targetVirtualIndex,
    // Resident rows join the coordinate system that is on screen *now*.
    // Pending/final targets only choose what to build; using them as the
    // birth coordinate makes late rows fly in from another scroll phase.
    scrollOffset: displayedScrollOffset
  };
}

function primeStageLyricResidentRowTransform(data, row, transformSnapshot) {
  if (!data || !row || !row.mesh) return;
  var snapshot = transformSnapshot || stageLyricResidentTransformSnapshot(data);
  var targetLineIndex = Number(snapshot.targetLineIndex) || 0;
  var targetVirtualIndex = isFinite(Number(snapshot.targetVirtualIndex)) ? Number(snapshot.targetVirtualIndex) : lyricPrimaryVirtualIndex(targetLineIndex);
  var scrollOffset = isFinite(Number(snapshot.scrollOffset)) ? Number(snapshot.scrollOffset) : targetVirtualIndex;
  var lineStepWorld = clampRange(Number(data.lineWorldStep) || 0.38, 0.20, 0.94);
  var translationLineStepWorld = clampRange(Number(data.translationLineStepWorld) || lineStepWorld, 0.20, 0.78);
  var rowVirtualIndex = isFinite(Number(row.virtualIndex)) ? Number(row.virtualIndex) : targetVirtualIndex;
  var rowLineIndex = isFinite(Number(row.lineIndex)) ? Number(row.lineIndex) : null;
  var isActive = !!row.isPrimary && rowLineIndex === targetLineIndex;
  var parentIndex = row.isTranslation
    ? (isFinite(Number(row.parentIndex)) ? Number(row.parentIndex) : rowLineIndex)
    : null;
  var currentTranslation = row.isTranslation && parentIndex === targetLineIndex;
  var visibilityAbs = row.isTranslation && parentIndex != null
    ? Math.abs(lyricPrimaryVirtualIndex(parentIndex) - scrollOffset)
    : Math.abs(rowVirtualIndex - scrollOffset);
  var yTarget = -(rowVirtualIndex - scrollOffset) * lineStepWorld;
  if (row.isTranslation) {
    yTarget = lyricTranslationAnchoredY(row, rowVirtualIndex, targetVirtualIndex, lineStepWorld, translationLineStepWorld, scrollOffset, 0, currentTranslation, true);
  }
  var zTarget = 0.055 - Math.pow(Math.min(5.5, visibilityAbs), 1.06) * 0.145 + (currentTranslation ? 0.065 : 0);
  var scaleDistance = isActive || currentTranslation ? 0 : visibilityAbs;
  var scaleTarget = clampRange(1 - Math.min(5.5, scaleDistance) * 0.026, 0.84, 1.02);
  if (row.isTranslation) {
    scaleTarget *= clampRange(Number(row.fontScale) || 1, 0.72, 1.34);
    if (currentTranslation) scaleTarget *= 1.16;
  }
  row.mesh.position.set(0, yTarget, zTarget);
  row.mesh.scale.setScalar(scaleTarget);
  alignStageLyricResidentEffectToRow(row, row.readability, -0.012);
  alignStageLyricResidentEffectToRow(row, row.glow, -0.030);
}

function mergeStageLyricResidentBundle(mesh, bundle) {
  var data = mesh && mesh.userData && mesh.userData.lyric;
  if (!data || !bundle || !Array.isArray(bundle.rows)) return 0;
  var existing = {};
  for (var i = 0; i < data.rowLayers.length; i++) {
    var existingKey = stageLyricResidentRowKey(data.rowLayers[i]);
    if (existingKey) existing[existingKey] = data.rowLayers[i];
  }
  var added = 0;
  var textParent = data.contextGroup || data.rowLayerGroup;
  var effectParent = data.readabilityGroup || data.rowLayerGroup;
  var transformSnapshot = stageLyricResidentTransformSnapshot(data);
  for (var ri = 0; ri < bundle.rows.length; ri++) {
    var row = bundle.rows[ri];
    var key = stageLyricResidentRowKey(row);
    var existingRow = key ? existing[key] : null;
    if (existingRow) {
      if (!existingRow.readability && row.readability) {
        if (row.readability.parent) row.readability.parent.remove(row.readability);
        effectParent.add(row.readability);
        existingRow.readability = row.readability;
        existingRow.readabilityMat = row.readabilityMat;
        existingRow.renderReadabilityUploaded = false;
        alignStageLyricResidentEffectToRow(existingRow, existingRow.readability, -0.012);
        row.readability = null;
        row.readabilityMat = null;
      }
      if (!existingRow.glow && row.glow) {
        if (row.glow.parent) row.glow.parent.remove(row.glow);
        effectParent.add(row.glow);
        existingRow.glow = row.glow;
        existingRow.glowMat = row.glowMat;
        existingRow.renderGlowUploaded = false;
        alignStageLyricResidentEffectToRow(existingRow, existingRow.glow, -0.030);
        row.glow = null;
        row.glowMat = null;
      }
      disposeStageLyricResidentRow(row);
      continue;
    }
    if (!key) {
      disposeStageLyricResidentRow(row);
      continue;
    }
    existing[key] = row;
    if (row.mesh) {
      if (row.mesh.parent) row.mesh.parent.remove(row.mesh);
      textParent.add(row.mesh);
    }
    if (row.readability) {
      if (row.readability.parent) row.readability.parent.remove(row.readability);
      effectParent.add(row.readability);
    }
    if (row.glow) {
      if (row.glow.parent) row.glow.parent.remove(row.glow);
      effectParent.add(row.glow);
    }
    row.renderWindowActive = false;
    row.renderRevealAt = 0;
    primeStageLyricResidentRowTransform(data, row, transformSnapshot);
    data.rowLayers.push(row);
    added += 1;
  }
  data.rowLayers.sort(function (a, b) {
    var av = isFinite(Number(a && a.virtualIndex)) ? Number(a.virtualIndex) : 0;
    var bv = isFinite(Number(b && b.virtualIndex)) ? Number(b.virtualIndex) : 0;
    return av - bv;
  });
  if (bundle.group) disposeLyricMesh(bundle.group);
  updateStageLyricPersistentResidentBounds(data);
  return added;
}

function finishStageLyricResidentBuild(job) {
  if (!job || stageLyricResidentBuild.job !== job) return;
  stageLyricResidentBuild.job = null;
  stageLyricResidentBuild.timer = 0;
  stageLyricResidentBuild.raf = 0;
  var bundle = finishLyricRowLayerGroupBuild(job.state);
  var data = job.mesh && job.mesh.userData && job.mesh.userData.lyric;
  if (!bundle || !data || !data.trackPersistent || stageLyrics.current !== job.mesh || data.trackKey !== job.trackKey) {
    if (bundle && bundle.group) disposeLyricMesh(bundle.group);
    return;
  }
  var added = mergeStageLyricResidentBundle(job.mesh, bundle);
  var demandIndex = data.trackPendingPayload && data.trackPendingPayload.trackIndex != null
    ? Number(data.trackPendingPayload.trackIndex)
    : Number(data.trackTargetLineIndex);
  if (!data.trackPendingPayload) trimStageLyricPersistentTrackRows(job.mesh, demandIndex);
  else if (job.interactive && job.textOnly && stageLyricProgressPreviewActive()) {
    // A long pointer drag can finish several now-stale text-only windows before
    // the newest demand is ready. Keep the committed window plus the newest
    // preview window, instead of retaining every row crossed by the pointer.
    trimStageLyricPersistentTrackRows(job.mesh, demandIndex, {
      interactive: true,
      preserveTargetIndex: data.trackTargetLineIndex
    });
  }
  // Keep extending the cheap text runway first.  Once it is complete,
  // ensureStageLyricPersistentTrackRows schedules effects only for the visible
  // window, so effect work can never split the continuous scrolling track.
  ensureStageLyricPersistentTrackRows(job.mesh, demandIndex, {
    reason: 'persistent-track-continue',
    urgent: !!data.trackPendingPayload,
    interactive: !!(job.interactive || stageLyricProgressPreviewActive())
  });
  if (typeof window !== 'undefined') {
    window.__mineradioLyricResidentStats = {
      active: !!stageLyricResidentBuild.job,
      rootId: job.mesh.id,
      trackKey: data.trackKey,
      residentStart: data.trackResidentStart,
      residentEnd: data.trackResidentEnd,
      residentPrimaryCount: data.trackResidentPrimaryCount,
      residentRows: data.rowLayers.length,
      lastAddedRows: added,
      lastBuildMs: Math.max(0, stageLyricNowMs() - job.startedAt)
    };
  }
}

function runStageLyricResidentBuild(job) {
  stageLyricResidentBuild.timer = 0;
  stageLyricResidentBuild.raf = 0;
  if (!job || stageLyricResidentBuild.job !== job || job.token !== stageLyricResidentBuild.token) return;
  var data = job.mesh && job.mesh.userData && job.mesh.userData.lyric;
  if (!data || !data.trackPersistent || stageLyrics.current !== job.mesh || data.trackKey !== job.trackKey) {
    cancelStageLyricResidentBuild();
    return;
  }
  if (stageLyricShouldYieldToPendingInput() && !job.interactive && !job.textOnly) {
    scheduleStageLyricResidentBuildWork(job, 12);
    return;
  }
  var startedAt = stageLyricNowMs();
  var phaseLimit = job.textOnly ? 8 : (job.interactive ? 5 : 2);
  var phaseBudget = job.textOnly ? 2.8 : (job.interactive ? 3.4 : 4.2);
  var done = stepLyricRowLayerGroupBuild(job.state, phaseLimit, phaseBudget);
  var chunkMs = stageLyricNowMs() - startedAt;
  job.maxChunkMs = Math.max(job.maxChunkMs, chunkMs);
  if (done) {
    finishStageLyricResidentBuild(job);
    return;
  }
  scheduleStageLyricResidentBuildWork(job, chunkMs >= 4.2 ? 8 : 0);
}

function scheduleStageLyricResidentBuildWork(job, delay) {
  if (!job || stageLyricResidentBuild.job !== job) return;
  delay = Math.max(0, Number(delay) || 0);
  var queue = function () {
    stageLyricResidentBuild.timer = 0;
    if (!job || stageLyricResidentBuild.job !== job) return;
    if (typeof requestAnimationFrame === 'function' && typeof document !== 'undefined' && document.visibilityState === 'visible') {
      stageLyricResidentBuild.raf = emilyLyricRequestAnimationFrame(function () {
        stageLyricResidentBuild.raf = 0;
        runStageLyricResidentBuild(job);
      });
    } else {
      stageLyricResidentBuild.timer = emilyLyricSetTimeout(function () { runStageLyricResidentBuild(job); }, 12);
    }
  };
  if (delay > 0) stageLyricResidentBuild.timer = emilyLyricSetTimeout(queue, delay);
  else queue();
}

function startStageLyricResidentBuild(mesh, targetIndex, start, end, options) {
  options = options || {};
  var data = mesh && mesh.userData && mesh.userData.lyric;
  if (!data || !data.trackPersistent) return false;
  cancelStageLyricResidentBuild();
  var payload = buildStageLyricResidentPayload(targetIndex, start, end, { textOnly: options.textOnly === true });
  if (!payload) return false;
  var maskLayout = data.persistentMaskLayout || { fontSize: 128, lineHeight: 138 };
  var state = beginLyricRowLayerGroupBuild(payload, maskLayout, Number(data.worldW) || 6.10, Number(data.worldH) || 1.2, stageLyrics.palette, lyricMotionProfile());
  // Resident chunks are extensions of one continuous track.  Reuse the
  // original track spacing instead of recalculating it from a compact raster.
  if (state && isFinite(Number(data.lineWorldStep))) state.lineStepWorld = Number(data.lineWorldStep);
  if (state && isFinite(Number(data.translationLineStepWorld))) state.translationLineStepWorld = Number(data.translationLineStepWorld);
  var job = {
    mesh: mesh,
    trackKey: data.trackKey,
    targetIndex: targetIndex,
    start: start,
    end: end,
    reason: options.reason || '',
    textOnly: options.textOnly === true,
    effectsOnly: options.effectsOnly === true,
    interactive: options.interactive === true,
    state: state,
    token: stageLyricResidentBuild.token,
    startedAt: stageLyricNowMs(),
    maxChunkMs: 0
  };
  stageLyricResidentBuild.job = job;
  if (typeof window !== 'undefined') {
    window.__mineradioLyricResidentStats = {
      active: true,
      rootId: mesh.id,
      trackKey: data.trackKey,
      buildStart: start,
      buildEnd: end,
      reason: job.reason,
      residentPrimaryCount: data.trackResidentPrimaryCount,
      residentRows: data.rowLayers.length
    };
  }
  scheduleStageLyricResidentBuildWork(job, 0);
  return true;
}

function stageLyricPersistentPrimaryMap(data) {
  var map = {};
  if (!data || !Array.isArray(data.rowLayers)) return map;
  for (var i = 0; i < data.rowLayers.length; i++) {
    var row = data.rowLayers[i];
    if (row && row.isPrimary && row.lineIndex != null && isFinite(Number(row.lineIndex))) map[Math.round(Number(row.lineIndex))] = true;
  }
  return map;
}

function stageLyricPersistentResidentRowMap(data) {
  var map = {};
  if (!data || !Array.isArray(data.rowLayers)) return map;
  for (var i = 0; i < data.rowLayers.length; i++) {
    var row = data.rowLayers[i];
    var key = stageLyricResidentRowKey(row);
    if (key) map[key] = row;
  }
  return map;
}

function stageLyricPersistentLineRowsResident(data, lineIndex, rowMap) {
  lineIndex = Math.round(Number(lineIndex));
  if (!isFinite(lineIndex) || !lyricsLines || lineIndex < 0 || lineIndex >= lyricsLines.length) return true;
  var entry = stageLyricTrackBaseEntry(lineIndex);
  if (!entry) return true;
  rowMap = rowMap || stageLyricPersistentResidentRowMap(data);
  if (!rowMap[lineIndex + '|primary']) return false;
  if (
    normalizeLyricTranslationMode(fx && fx.lyricTranslationMode) !== 'off' &&
    makeStageLyricTranslationEntry(entry, false) &&
    !rowMap[lineIndex + '|translation']
  ) return false;
  return true;
}

function stageLyricPersistentLineEffectsResident(data, lineIndex, rowMap) {
  lineIndex = Math.round(Number(lineIndex));
  if (!isFinite(lineIndex) || !lyricsLines || lineIndex < 0 || lineIndex >= lyricsLines.length) return true;
  var entry = stageLyricTrackBaseEntry(lineIndex);
  if (!entry) return true;
  rowMap = rowMap || stageLyricPersistentResidentRowMap(data);
  var primary = rowMap[lineIndex + '|primary'];
  if (!primary || !primary.readability || !primary.glow) return false;
  if (normalizeLyricTranslationMode(fx && fx.lyricTranslationMode) !== 'off' && makeStageLyricTranslationEntry(entry, false)) {
    var translation = rowMap[lineIndex + '|translation'];
    if (!translation || !translation.readability || !translation.glow) return false;
  }
  return true;
}

function stageLyricPersistentTargetRowsReady(mesh, targetIndex, options) {
  options = options || {};
  var data = mesh && mesh.userData && mesh.userData.lyric;
  if (!data || !data.trackPersistent || !lyricsLines || !lyricsLines.length) return false;
  targetIndex = Math.max(0, Math.min(lyricsLines.length - 1, Math.round(Number(targetIndex) || 0)));
  var offsets = lyricDisplayOffsetsForMode(data.displayMode || (fx && fx.lyricDisplayMode));
  var required = {};
  for (var oi = 0; oi < offsets.length; oi++) {
    var lineIndex = targetIndex + Math.round(Number(offsets[oi]) || 0);
    if (lineIndex < 0 || lineIndex >= lyricsLines.length) continue;
    var entry = stageLyricTrackBaseEntry(lineIndex);
    if (!entry) continue;
    required[lineIndex + '|primary'] = true;
    if (normalizeLyricTranslationMode(fx && fx.lyricTranslationMode) !== 'off' && makeStageLyricTranslationEntry(entry, lineIndex === targetIndex)) {
      required[lineIndex + '|translation'] = true;
    }
  }
  var requiredKeys = Object.keys(required);
  if (!requiredKeys.length) return false;
  var rows = stageLyricPersistentResidentRowMap(data);
  for (var ki = 0; ki < requiredKeys.length; ki++) {
    var requiredRow = rows[requiredKeys[ki]];
    if (!requiredRow || !requiredRow.mesh || !requiredRow.renderLineUploaded) return false;
    if (options.effects === true) {
      if (!requiredRow.readability || !requiredRow.renderReadabilityUploaded) return false;
      if (!requiredRow.glow || !requiredRow.renderGlowUploaded) return false;
    }
  }
  return true;
}

function stageLyricPersistentTargetEffectsReady(mesh, targetIndex) {
  return stageLyricPersistentTargetRowsReady(mesh, targetIndex, { effects: true });
}

function stageLyricPersistentNextTextRunwayRange(data, targetIndex, rowMap) {
  if (!data || !lyricsLines || !lyricsLines.length) return null;
  var last = lyricsLines.length - 1;
  targetIndex = Math.max(0, Math.min(last, Math.round(Number(targetIndex) || 0)));
  rowMap = rowMap || stageLyricPersistentResidentRowMap(data);
  var nextIndex = -1;
  var previousIndex = -1;
  for (var next = targetIndex; next <= last; next++) {
    if (lyricLineDisplayTextAt(next) && !stageLyricPersistentLineRowsResident(data, next, rowMap)) {
      nextIndex = next;
      break;
    }
  }
  for (var previous = targetIndex - 1; previous >= 0; previous--) {
    if (lyricLineDisplayTextAt(previous) && !stageLyricPersistentLineRowsResident(data, previous, rowMap)) {
      previousIndex = previous;
      break;
    }
  }
  if (nextIndex < 0 && previousIndex < 0) {
    data.trackTextRunwayComplete = true;
    data.trackTextRunwayReadyAt = stageLyricNowMs();
    return null;
  }
  data.trackTextRunwayComplete = false;
  var preferPrevious = data.trackTextRunwayDirection === 'previous';
  var usePrevious = previousIndex >= 0 && (nextIndex < 0 || preferPrevious);
  data.trackTextRunwayDirection = usePrevious ? 'next' : 'previous';
  var chunkSize = normalizeLyricTranslationMode(fx && fx.lyricTranslationMode) === 'off' ? 36 : 24;
  if (usePrevious) {
    return {
      start: Math.max(0, previousIndex - chunkSize + 1),
      end: previousIndex
    };
  }
  return {
    start: nextIndex,
    end: Math.min(last, nextIndex + chunkSize - 1)
  };
}

function commitStageLyricPersistentPendingTarget(mesh) {
  var data = mesh && mesh.userData && mesh.userData.lyric;
  var payload = data && data.trackPendingPayload;
  if (!payload || payload.trackIndex == null || !stageLyricPersistentTargetRowsReady(mesh, payload.trackIndex)) return false;
  return setLyricTrackTarget(mesh, payload);
}

function ensureStageLyricPersistentTrackRows(mesh, targetIndex, options) {
  options = options || {};
  var data = mesh && mesh.userData && mesh.userData.lyric;
  if (!data || !data.trackPersistent || !lyricsLines || !lyricsLines.length || stageLyrics.current !== mesh) return false;
  var last = lyricsLines.length - 1;
  targetIndex = Math.max(0, Math.min(last, Math.round(Number(targetIndex) || 0)));
  var residentRowMap = stageLyricPersistentResidentRowMap(data);
  var offsets = lyricDisplayOffsetsForMode(data.displayMode || (fx && fx.lyricDisplayMode));
  var minOffset = 0;
  var maxOffset = 0;
  for (var oi = 0; oi < offsets.length; oi++) {
    minOffset = Math.min(minOffset, Math.round(Number(offsets[oi]) || 0));
    maxOffset = Math.max(maxOffset, Math.round(Number(offsets[oi]) || 0));
  }
  var interactivePreview = !!(options.interactive || stageLyricProgressPreviewActive());
  // Normal playback keeps a long, text-only runway similar to the private
  // build's continuous track, without paying its 200+ row startup cost.
  var desiredStart = Math.max(0, targetIndex + minOffset - (interactivePreview ? 4 : 6));
  var desiredEnd = Math.min(last, targetIndex + maxOffset + (interactivePreview ? 10 : 24));
  var visibleStart = Math.max(0, targetIndex + minOffset);
  var visibleEnd = Math.min(last, targetIndex + maxOffset);
  var targetMissing = !stageLyricPersistentLineRowsResident(data, targetIndex, residentRowMap);
  var firstVisibleMissing = -1;
  for (var visibleIndex = visibleStart; visibleIndex <= visibleEnd; visibleIndex++) {
    if (lyricLineDisplayTextAt(visibleIndex) && !stageLyricPersistentLineRowsResident(data, visibleIndex, residentRowMap)) { firstVisibleMissing = visibleIndex; break; }
  }
  var firstMissing = firstVisibleMissing;
  if (firstMissing < 0) {
    for (var i = desiredStart; i <= desiredEnd; i++) {
      if (lyricLineDisplayTextAt(i) && !stageLyricPersistentLineRowsResident(data, i, residentRowMap)) { firstMissing = i; break; }
    }
  }
  if (firstMissing < 0) {
    var firstEffectsMissing = -1;
    for (var effectIndex = visibleStart; effectIndex <= visibleEnd; effectIndex++) {
      if (lyricLineDisplayTextAt(effectIndex) && !stageLyricPersistentLineEffectsResident(data, effectIndex, residentRowMap)) {
        firstEffectsMissing = effectIndex;
        break;
      }
    }
    cancelStageLyricResidentDemand();
    if (firstEffectsMissing >= 0) {
      var effectJob = stageLyricResidentBuild.job;
      if (effectJob && effectJob.mesh === mesh) {
        if (!effectJob.textOnly && effectJob.start <= visibleStart && effectJob.end >= visibleEnd) return true;
        cancelStageLyricResidentBuild();
      }
      return startStageLyricResidentBuild(mesh, targetIndex, visibleStart, visibleEnd, {
        reason: options.reason || 'persistent-track-visible-effects',
        effectsOnly: true,
        interactive: interactivePreview
      });
    }
    // Once the visible window is complete, keep extending the cheap text-only
    // track in the background until the whole song is resident.  This restores
    // the private build's one-piece scroll without paying for off-screen glow
    // and readability layers.
    if (!interactivePreview && !data.trackPendingPayload) {
      var activeRunwayJob = stageLyricResidentBuild.job;
      if (activeRunwayJob && activeRunwayJob.mesh === mesh) return true;
      var runwayRange = stageLyricPersistentNextTextRunwayRange(data, targetIndex, residentRowMap);
      if (runwayRange) {
        return startStageLyricResidentBuild(mesh, targetIndex, runwayRange.start, runwayRange.end, {
          reason: options.reason || 'persistent-track-full-text-runway',
          textOnly: true,
          interactive: false
        });
      }
    }
    trimStageLyricPersistentTrackRows(mesh, targetIndex);
    return true;
  }
  if (options.urgent && !options.coalesced && stageLyricProgressPreviewActive()) {
    return scheduleStageLyricResidentDemand(mesh, targetIndex, options);
  }
  cancelStageLyricResidentDemand();
  var buildStart = firstVisibleMissing >= 0 ? visibleStart : firstMissing;
  var buildEnd = firstVisibleMissing >= 0 ? visibleEnd : buildStart;
  var usable = 0;
  for (var initialIndex = buildStart; initialIndex <= buildEnd; initialIndex++) {
    if (lyricLineDisplayTextAt(initialIndex) && !stageLyricPersistentLineRowsResident(data, initialIndex, residentRowMap)) usable += 1;
  }
  var chunkLimit = interactivePreview ? Math.max(8, offsets.length) : Math.max(28, offsets.length);
  if (!interactivePreview || firstVisibleMissing < 0) {
    while (buildEnd < desiredEnd && usable < chunkLimit) {
      buildEnd += 1;
      if (lyricLineDisplayTextAt(buildEnd) && !stageLyricPersistentLineRowsResident(data, buildEnd, residentRowMap)) usable += 1;
    }
  }
  buildEnd = Math.max(buildStart, Math.min(last, buildEnd));
  var activeJob = stageLyricResidentBuild.job;
  if (activeJob && activeJob.mesh === mesh) {
    var activeCoversVisibleWindow = activeJob.start <= visibleStart && activeJob.end >= visibleEnd;
    if (firstVisibleMissing >= 0 && activeCoversVisibleWindow && (!interactivePreview || activeJob.textOnly)) return true;
    if (firstVisibleMissing < 0 && !targetMissing) return true;
    cancelStageLyricResidentBuild();
  }
  return startStageLyricResidentBuild(mesh, targetIndex, buildStart, buildEnd, {
    reason: options.reason || (targetMissing ? 'persistent-track-demand' : 'persistent-track-ahead'),
    textOnly: true,
    interactive: interactivePreview
  });
}

function trimStageLyricPersistentTrackRows(mesh, targetIndex, options) {
  options = options || {};
  var data = mesh && mesh.userData && mesh.userData.lyric;
  if (!data || !data.trackPersistent || !Array.isArray(data.rowLayers) || !data.rowLayers.length || !lyricsLines || !lyricsLines.length) return false;
  targetIndex = Math.max(0, Math.min((lyricsLines && lyricsLines.length ? lyricsLines.length - 1 : 0), Math.round(Number(targetIndex) || 0)));
  var offsets = lyricDisplayOffsetsForMode(data.displayMode || (fx && fx.lyricDisplayMode));
  var minOffset = 0;
  var maxOffset = 0;
  for (var oi = 0; oi < offsets.length; oi++) {
    minOffset = Math.min(minOffset, Math.round(Number(offsets[oi]) || 0));
    maxOffset = Math.max(maxOffset, Math.round(Number(offsets[oi]) || 0));
  }
  var interactive = options.interactive === true;
  var keepStart = Math.max(0, targetIndex + minOffset - (interactive ? 3 : 6));
  var keepEnd = Math.min(lyricsLines.length - 1, targetIndex + maxOffset + (interactive ? 5 : 24));
  var preserveTargetIndex = Number(options.preserveTargetIndex);
  var preserveStart = Infinity;
  var preserveEnd = -Infinity;
  if (interactive && isFinite(preserveTargetIndex)) {
    preserveTargetIndex = Math.max(0, Math.min(lyricsLines.length - 1, Math.round(preserveTargetIndex)));
    preserveStart = Math.max(0, preserveTargetIndex + minOffset - 2);
    preserveEnd = Math.min(lyricsLines.length - 1, preserveTargetIndex + maxOffset + 2);
  }
  var releasedEffects = 0;
  for (var i = 0; i < data.rowLayers.length; i++) {
    var row = data.rowLayers[i];
    var lineIndex = row && row.isTranslation
      ? (row.parentIndex != null ? Number(row.parentIndex) : Number(row.lineIndex))
      : Number(row && row.lineIndex);
    var roundedLineIndex = isFinite(lineIndex) ? Math.round(lineIndex) : null;
    var keepForTarget = roundedLineIndex != null && roundedLineIndex >= keepStart && roundedLineIndex <= keepEnd;
    var keepForCommittedWindow = roundedLineIndex != null && roundedLineIndex >= preserveStart && roundedLineIndex <= preserveEnd;
    var keepEffects = roundedLineIndex == null || keepForTarget || keepForCommittedWindow ||
      roundedLineIndex === targetIndex || roundedLineIndex === preserveTargetIndex;
    if (keepEffects) continue;
    // Text rows are the continuous whole-song runway.  Only their expensive
    // off-screen effect layers are evicted; deleting the text row itself would
    // reintroduce the load/merge break the user sees while seeking.
    if (row.readability) {
      disposeLyricMesh(row.readability);
      row.readability = null;
      row.readabilityMat = null;
      row.renderReadabilityUploaded = false;
      releasedEffects += 1;
    }
    if (row.glow) {
      disposeLyricMesh(row.glow);
      row.glow = null;
      row.glowMat = null;
      row.renderGlowUploaded = false;
      releasedEffects += 1;
    }
  }
  updateStageLyricPersistentResidentBounds(data);
  return releasedEffects > 0;
}

function initializeStageLyricPersistentTrack(mesh, payload) {
  var data = mesh && mesh.userData && mesh.userData.lyric;
  var mode = normalizeLyricDisplayMode(payload && payload.mode || data && data.displayMode || (fx && fx.lyricDisplayMode));
  if (!data || !data.usesTrack || mode === 'single' || !lyricsLines || !lyricsLines.length) return false;
  if (!data.trackPersistent) {
    data.trackPersistent = true;
    data.trackLightweight = false;
    data.trackStart = 0;
    data.trackEnd = lyricsLines.length - 1;
    data.trackScrollWindowKey = data.trackKey || (payload && payload.trackKey) || '';
    if (!isFinite(Number(data.trackScrollOffset))) {
      data.trackScrollOffset = isFinite(Number(data.trackTargetVirtualIndex))
        ? Number(data.trackTargetVirtualIndex)
        : lyricPrimaryVirtualIndex(Number(data.trackTargetLineIndex) || 0);
    }
    data.trackScrollPrimed = true;
    data.trackTextRunwayComplete = false;
    data.trackTextRunwayReadyAt = 0;
    data.trackTextRunwayDirection = 'next';
    var layoutMask = data.activeMask || data.mask || {};
    var stableLayout = typeof stableStageLyricRowMaskLayout === 'function'
      ? stableStageLyricRowMaskLayout()
      : { fontSize: 128, lineHeight: 138 };
    data.persistentMaskLayout = {
      fontSize: Number(layoutMask.logicalFontSize) || Number(stableLayout.fontSize) || 128,
      lineHeight: Number(layoutMask.logicalLineHeight) || Number(stableLayout.lineHeight) || (Number(stableLayout.fontSize) || 128) * 1.08
    };
    data.activeMask = null;
    if (mesh.userData.payload) {
      mesh.userData.payload.trackStart = 0;
      mesh.userData.payload.trackEnd = lyricsLines.length - 1;
      mesh.userData.payload.trackLightweight = false;
    }
    updateStageLyricPersistentResidentBounds(data);
  }
  clearStageLyricFullTrackWarmup();
  ensureStageLyricPersistentTrackRows(mesh, payload && payload.trackIndex != null ? payload.trackIndex : data.trackTargetLineIndex, { reason: 'persistent-track-bootstrap' });
  return true;
}

function stageLyricCurrentUsesLightweightTrack() {
  var data = stageLyrics && stageLyrics.current && stageLyrics.current.userData && stageLyrics.current.userData.lyric;
  return !!(data && data.trackLightweight);
}

function stageLyricTrackRevealReady(mesh) {
  var data = mesh && mesh.userData && mesh.userData.lyric;
  if (!data || !data.usesTrack) return true;
  if (data.renderInitialTextReady !== true) return false;
  var readyAt = Number(data.renderInitialTextReadyAt) || 0;
  return !readyAt || stageLyricNowMs() - readyAt >= 48;
}

function stageLyricShouldHoldOutgoingForReveal(current, incoming) {
  var currentData = current && current.userData && current.userData.lyric;
  var incomingData = incoming && incoming.userData && incoming.userData.lyric;
  return !!(
    currentData && incomingData && currentData.usesTrack && incomingData.usesTrack &&
    currentData.trackKey && currentData.trackKey === incomingData.trackKey &&
    incomingData.renderInitialTextReady !== true
  );
}

function releaseStageLyricRevealHoldsForSuccessor(successor) {
  if (!successor || !stageLyrics || !stageLyrics.outgoing) return;
  for (var i = 0; i < stageLyrics.outgoing.length; i++) {
    var outgoing = stageLyrics.outgoing[i];
    if (!outgoing || !outgoing.userData || outgoing.userData.lyricRevealSuccessor !== successor) continue;
    outgoing.userData.lyricRevealSuccessor = null;
    outgoing.userData.age = 0;
  }
}

function stageLyricLightweightPrewarmAwaitingTakeover() {
  if (!stageLyricPrewarm) return false;
  if (stageLyricPrewarm.build && stageLyricPrewarm.build.lightweight) return true;
  if (
    stageLyricPrewarm.lightweight &&
    (stageLyricPrewarm.timer || stageLyricPrewarm.workTimer || stageLyricPrewarm.workRaf)
  ) return true;
  var prepared = stageLyricPrewarmPayload();
  return !!(
    stageLyricPrewarm.mesh && prepared && prepared.trackLightweight &&
    (!stageLyrics || Number(stageLyrics.currentIdx) < 0)
  );
}

function stageLyricCurrentCanResumeWithoutWarmup() {
  if (!stageLyrics || !stageLyrics.current || !stageLyrics.currentPayload || stageLyrics.currentIdx < 0) return false;
  return !stageLyricCurrentUsesLightweightTrack();
}

function upgradeCurrentStageLyricFromPreparedTrack(reason) {
  if (!stageLyrics || !stageLyrics.current || stageLyrics.currentIdx < 0 || !stageLyricMultiLineWarmupLoad()) return false;
  if (stageLyricPayloadIsSingleLine(stageLyrics.currentPayload)) return false;
  var data = stageLyrics.current.userData && stageLyrics.current.userData.lyric;
  if (!data || !data.trackLightweight) return false;
  var idx = Number(stageLyrics.currentIdx);
  if (!isFinite(idx)) return false;
  var payload = stageLyricPreparedFullPayloadForIndex(idx);
  if (!payload) {
    if ((Number(stageLyricResumeUpgradeDeferUntil) || 0) > stageLyricNowMs()) return false;
    requestStageLyricLightweightUpgrade(reason || 'lightweight-upgrade', 132);
    return false;
  }
  var progress = stageLyrics.current.userData ? (stageLyrics.current.userData.lastLyricProgress || 0) : 0;
  stageLyrics.transitionLineStep = 0;
  if (!showStageLine(payload, false)) return false;
  stageLyrics.currentPayload = payload;
  stageLyrics.currentDisplayKey = payload.key;
  updateLyricMeshProgress(stageLyrics.current, progress);
  if (stageLyrics.current && stageLyrics.current.userData) {
    stageLyrics.current.userData.age = Math.max(Number(stageLyrics.current.userData.age) || 0, 0.36);
  }
  return true;
}

function stageLyricProgressPreviewActive() {
  return typeof isProgressDragPreviewActive === 'function' && isProgressDragPreviewActive();
}
function stageLyricPlaybackSeconds() {
  var preview = typeof getProgressDragPreviewSeconds === 'function' ? getProgressDragPreviewSeconds() : null;
  if (preview != null && isFinite(Number(preview))) return Math.max(0, Number(preview));
  var restoreSeconds = stageLyricRestoreWarmupSeconds();
  if (restoreSeconds != null) return restoreSeconds;
  return audio && isFinite(Number(audio.currentTime)) ? Math.max(0, Number(audio.currentTime)) : 0;
}
function stageLyricProgressSeekVisualReady(seconds) {
  if (!lyricsLines || !lyricsLines.length || !stageLyrics || !stageLyrics.current) return false;
  var t = Math.max(0, Number(seconds) || 0);
  var lyricT = typeof getAdjustedLyricPlaybackTime === 'function' ? getAdjustedLyricPlaybackTime(t) : t;
  var targetIndex = findStageLyricIndexAtTime(lyricT);
  if (targetIndex < 0) return stageLyrics.currentIdx === -2;
  if (Number(stageLyrics.currentIdx) !== Number(targetIndex)) return false;
  var data = stageLyrics.current.userData && stageLyrics.current.userData.lyric;
  if (!data || !data.trackPersistent) return true;
  if (Number(data.trackTargetLineIndex) !== Number(targetIndex)) return false;
  if (data.trackPendingPayload) return false;
  return stageLyricPersistentTargetRowsReady(stageLyrics.current, targetIndex);
}
function chooseStageLyricPrewarmIndex() {
  if (!lyricsLines || !lyricsLines.length) return -1;
  if (
    (Number(stageLyricTrackSwitchBootstrapUntil) || 0) > stageLyricNowMs() &&
    (!stageLyrics || stageLyrics.currentIdx < 0)
  ) {
    return 0;
  }
  var idx = -1;
  try {
    var t = stageLyricPlaybackSeconds();
    var lyricT = typeof getAdjustedLyricPlaybackTime === 'function' ? getAdjustedLyricPlaybackTime(t) : t;
    idx = findStageLyricIndexAtTime(lyricT);
  } catch (e) {
    idx = -1;
  }
  if (idx < 0) idx = 0;
  return Math.max(0, Math.min(lyricsLines.length - 1, idx));
}

function stageLyricSingleLineBootstrapIndex() {
  if (!lyricsLines || !lyricsLines.length) return -1;
  if (normalizeLyricDisplayMode(fx && fx.lyricDisplayMode) !== 'single') return -1;
  if (stageLyrics && stageLyrics.currentIdx >= 0) return Math.max(0, Math.min(lyricsLines.length - 1, stageLyrics.currentIdx));
  return chooseStageLyricPrewarmIndex();
}

function stageLyricShouldBuildCooperatively(payload) {
  return !!(
    payload && normalizeLyricDisplayMode(payload.mode) !== 'single' &&
    Array.isArray(payload.trackEntries) && payload.trackEntries.length > 2 &&
    typeof beginCooperativeLyricMeshBuild === 'function' &&
    typeof stepCooperativeLyricMeshBuild === 'function' &&
    typeof finishCooperativeLyricMeshBuild === 'function'
  );
}

function updateStageLyricBuildStats(job, active, chunkMs) {
  if (typeof window === 'undefined') return;
  var stats = window.__mineradioLyricBuildStats || {};
  var buildState = job && job.state;
  var rowState = job && job.state && job.state.rowState;
  var phase = job && job.lastPhase || buildState && buildState.lastPhase || '';
  stats.active = !!active;
  stats.reason = job && job.reason || stats.reason || '';
  stats.lightweight = !!(job && job.lightweight);
  stats.totalRows = buildState ? Number(buildState.totalRows) || 0 : Number(stats.totalRows) || 0;
  stats.builtRows = rowState ? Number(rowState.cursor) || 0 : (active ? Number(stats.builtRows) || 0 : Number(stats.totalRows) || 0);
  stats.totalPhases = buildState ? Number(buildState.totalPhases) || 0 : Number(stats.totalPhases) || 0;
  stats.builtPhases = buildState ? Number(buildState.completedPhases) || 0 : Number(stats.builtPhases) || 0;
  stats.lastPhase = phase || stats.lastPhase || '';
  stats.lastChunkMs = Number(chunkMs) || 0;
  stats.maxChunkMs = Math.max(Number(stats.maxChunkMs) || 0, Number(chunkMs) || 0);
  stats.phaseMaxMs = stats.phaseMaxMs || {};
  if (phase) stats.phaseMaxMs[phase] = Math.max(Number(stats.phaseMaxMs[phase]) || 0, Number(chunkMs) || 0);
  if (job && job.startedAt) stats.elapsedMs = Math.max(0, stageLyricNowMs() - job.startedAt);
  if (!active && job && job.startedAt) stats.lastBuildMs = Math.max(0, stageLyricNowMs() - job.startedAt);
  window.__mineradioLyricBuildStats = stats;
}

function finishStageLyricCooperativePrewarm(job) {
  if (!job || stageLyricPrewarm.build !== job) return;
  var startedAt = stageLyricNowMs();
  var mesh = null;
  try {
    mesh = finishCooperativeLyricMeshBuild(job.state);
  } catch (e) {
    cancelStageLyricPrewarmBuildOnly();
    return;
  }
  stageLyricPrewarm.build = null;
  stageLyricPrewarm.workTimer = 0;
  stageLyricPrewarm.workRaf = 0;
  job.lastPhase = 'mesh-finalize';
  if (
    !mesh || job.token !== stageLyricPrewarm.token || !fx || !fx.particleLyrics ||
    !lyricsLines || !lyricsLines.length || stageLyricPrewarmBuildGuardKey() !== job.guardKey
  ) {
    if (mesh) disposeLyricMesh(mesh);
    updateStageLyricBuildStats(job, false, stageLyricNowMs() - startedAt);
    return;
  }
  if (typeof applyLyricPaletteToMesh === 'function') applyLyricPaletteToMesh(mesh);
  var finalKey = stageLyricPreparedKey(job.payload);
  if (!finalKey) {
    disposeLyricMesh(mesh);
    updateStageLyricBuildStats(job, false, stageLyricNowMs() - startedAt);
    return;
  }
  if (stageLyricPrewarm.mesh && stageLyricPrewarm.mesh !== mesh) disposeLyricMesh(stageLyricPrewarm.mesh);
  primeLyricMeshOpacity(mesh, 0);
  mesh.visible = false;
  stageLyricPrewarm.mesh = mesh;
  stageLyricPrewarm.key = finalKey;
  stageLyricPrewarm.lightweight = job.lightweight;
  clearStageLyricWarmup();
  if (!job.lightweight && stageLyricCurrentUsesPersistentTrack()) {
    disposeStageLyricPrewarmMesh();
    ensureStageLyricPersistentTrackRows(stageLyrics.current, stageLyrics.currentIdx, { reason: 'discard-full-track-takeover' });
  } else if (!job.lightweight && stageLyricCurrentUsesLightweightTrack()) {
    upgradeCurrentStageLyricFromPreparedTrack(job.reason || 'full-prewarm-ready');
  }
  updateStageLyricBuildStats(job, false, stageLyricNowMs() - startedAt);
}

function stageLyricShouldYieldToPendingInput() {
  try {
    return !!(
      typeof navigator !== 'undefined' && navigator.scheduling && typeof navigator.scheduling.isInputPending === 'function' &&
      navigator.scheduling.isInputPending({ includeContinuous: true })
    );
  } catch (e) {
    return false;
  }
}

function stageLyricCooperativeNextDelay(job, chunkMs) {
  chunkMs = Math.max(0, Number(chunkMs) || 0);
  if (chunkMs >= 8) return 24;
  if (chunkMs >= 5) return 14;
  if (chunkMs >= 3.5) return 8;
  return job && job.lightweight ? 0 : 6;
}

function scheduleStageLyricCooperativeWork(job, delay) {
  if (!job || stageLyricPrewarm.build !== job) return;
  delay = Math.max(0, Number(delay) || 0);
  function runAfterPaint() {
    stageLyricPrewarm.workTimer = 0;
    if (!job || stageLyricPrewarm.build !== job) return;
    var canFrameAlign = typeof document !== 'undefined' && document.visibilityState === 'visible' && typeof requestAnimationFrame === 'function';
    if (!canFrameAlign) {
      stageLyricPrewarm.workTimer = emilyLyricSetTimeout(function () {
        stageLyricPrewarm.workTimer = 0;
        runStageLyricCooperativePrewarm(job);
      }, 12);
      return;
    }
    stageLyricPrewarm.workRaf = emilyLyricRequestAnimationFrame(function () {
      stageLyricPrewarm.workRaf = 0;
      if (!job || stageLyricPrewarm.build !== job) return;
      stageLyricPrewarm.workTimer = emilyLyricSetTimeout(function () {
        stageLyricPrewarm.workTimer = 0;
        runStageLyricCooperativePrewarm(job);
      }, 0);
    });
  }
  if (delay > 0) stageLyricPrewarm.workTimer = emilyLyricSetTimeout(runAfterPaint, delay);
  else runAfterPaint();
}

function runStageLyricCooperativePrewarm(job) {
  stageLyricPrewarm.workTimer = 0;
  if (!job || stageLyricPrewarm.build !== job) return;
  if (
    job.token !== stageLyricPrewarm.token || !fx || !fx.particleLyrics ||
    !lyricsLines || !lyricsLines.length || stageLyricPrewarmBuildGuardKey() !== job.guardKey
  ) {
    cancelStageLyricPrewarmBuildOnly();
    return;
  }
  if (stageLyricShouldYieldToPendingInput()) {
    scheduleStageLyricCooperativeWork(job, 16);
    return;
  }
  if (job.readyToFinish) {
    finishStageLyricCooperativePrewarm(job);
    return;
  }
  var startedAt = stageLyricNowMs();
  var done = false;
  try {
    done = stepCooperativeLyricMeshBuild(job.state, 1, 4.2);
  } catch (e) {
    cancelStageLyricPrewarmBuildOnly();
    return;
  }
  var chunkMs = stageLyricNowMs() - startedAt;
  job.lastPhase = job.state && job.state.lastPhase || '';
  updateStageLyricBuildStats(job, true, chunkMs);
  if (done) {
    job.readyToFinish = true;
    scheduleStageLyricCooperativeWork(job, stageLyricCooperativeNextDelay(job, chunkMs));
    return;
  }
  scheduleStageLyricCooperativeWork(job, stageLyricCooperativeNextDelay(job, chunkMs));
}

function startStageLyricCooperativePrewarm(payload, key, token, lightweight, reason) {
  cancelStageLyricPrewarmBuildOnly();
  var state = beginCooperativeLyricMeshBuild(payload);
  var job = {
    state: state,
    payload: payload,
    key: key,
    guardKey: stageLyricPrewarmBuildGuardKey(),
    token: token,
    lightweight: !!lightweight,
    reason: reason || '',
    startedAt: stageLyricNowMs(),
    lastPhase: 'queued',
    readyToFinish: false
  };
  stageLyricPrewarm.build = job;
  if (typeof window !== 'undefined') {
    window.__mineradioLyricBuildStats = {
      active: true,
      reason: job.reason,
      lightweight: job.lightweight,
      totalRows: Number(state.totalRows) || 0,
      builtRows: 0,
      totalPhases: Number(state.totalPhases) || 0,
      builtPhases: 0,
      lastPhase: 'queued',
      lastChunkMs: 0,
      maxChunkMs: 0,
      phaseMaxMs: {},
      elapsedMs: 0,
      lastBuildMs: 0
    };
  }
  scheduleStageLyricCooperativeWork(job, 0);
}

function scheduleStageLyricPrewarmForIndex(targetIndex, reason, delay) {
  var hasTarget = targetIndex != null && isFinite(Number(targetIndex));
  var prewarmIndex = hasTarget ? Math.round(Number(targetIndex)) : null;
  if (hasTarget && lyricsLines && lyricsLines.length) prewarmIndex = Math.max(0, Math.min(lyricsLines.length - 1, prewarmIndex));
  var lightweight = stageLyricLightPrewarmReason(reason);
  var wait = delay == null ? 90 : Number(delay);
  if (!isFinite(wait)) wait = 90;
  wait = Math.max(0, wait);
  if (lightweight && stageLyricPrewarm.mesh) {
    var guardIndex = prewarmIndex != null ? prewarmIndex : chooseStageLyricPrewarmIndex();
    if (stageLyricPrewarmFullCanServeIndex(guardIndex)) {
      upgradeCurrentStageLyricFromPreparedTrack(reason || 'full-prewarm-before-light');
      return;
    }
  }
  if (!lightweight && stageLyricLightweightPrewarmAwaitingTakeover()) {
    queueStageLyricFullTrackWarmupRetry(reason || 'track-ready', Math.max(96, wait));
    return;
  }
  var dueAt = stageLyricNowMs() + wait;
  if (stageLyricPrewarm.timer && stageLyricPrewarm.targetIndex === prewarmIndex && stageLyricPrewarm.lightweight === lightweight) {
    var existingDueAt = Number(stageLyricPrewarm.dueAt) || 0;
    if (!existingDueAt || dueAt >= existingDueAt - 8) return;
  }
  if (stageLyricPrewarm.build && stageLyricPrewarm.targetIndex === prewarmIndex && stageLyricPrewarm.lightweight === lightweight) return;
  if (stageLyricPrewarm.timer) emilyLyricClearTimeout(stageLyricPrewarm.timer);
  stageLyricPrewarm.timer = 0;
  cancelStageLyricPrewarmBuildOnly();
  stageLyricPrewarm.token += 1;
  stageLyricPrewarm.targetIndex = prewarmIndex;
  stageLyricPrewarm.lightweight = lightweight;
  stageLyricPrewarm.dueAt = dueAt;
  var token = stageLyricPrewarm.token;
  if (!fx || !fx.particleLyrics || !lyricsLines || !lyricsLines.length) {
    disposeStageLyricPrewarmMesh();
    return;
  }
  stageLyricPrewarm.timer = emilyLyricSetTimeout(function () {
    stageLyricPrewarm.timer = 0;
    stageLyricPrewarm.dueAt = 0;
    if (token !== stageLyricPrewarm.token) return;
    if (!fx || !fx.particleLyrics || !lyricsLines || !lyricsLines.length) return;
    var idx = prewarmIndex != null ? prewarmIndex : chooseStageLyricPrewarmIndex();
    if (idx < 0) return;
    if (lightweight && stageLyricPrewarm.mesh && stageLyricPrewarmFullCanServeIndex(idx)) {
      upgradeCurrentStageLyricFromPreparedTrack(reason || 'full-prewarm-before-light');
      return;
    }
    var payload = buildStageLyricDisplayPayload(idx, { lightweightTrack: lightweight });
    var key = stageLyricPreparedKey(payload);
    if (!key || stageLyricCurrentMeshAlreadyPreparedForPayload(payload)) {
      if (stageLyricPrewarm.mesh) disposeStageLyricPrewarmMesh();
      return;
    }
    if (stageLyricPrewarm.mesh && stageLyricPrewarm.key !== key) {
      disposeLyricMesh(stageLyricPrewarm.mesh);
      stageLyricPrewarm.mesh = null;
      stageLyricPrewarm.key = '';
    }
    if (stageLyricPrewarm.mesh && stageLyricPrewarm.key === key) return;
    try {
      if (stageLyricShouldBuildCooperatively(payload)) {
        startStageLyricCooperativePrewarm(payload, key, token, lightweight, reason);
        return;
      }
      var mesh = buildLyricMesh(payload);
      primeLyricMeshOpacity(mesh, 0);
      mesh.visible = false;
      stageLyricPrewarm.mesh = mesh;
      stageLyricPrewarm.key = key;
      stageLyricPrewarm.lightweight = lightweight;
      clearStageLyricWarmup();
      if (!lightweight && stageLyricCurrentUsesPersistentTrack()) {
        disposeStageLyricPrewarmMesh();
        ensureStageLyricPersistentTrackRows(stageLyrics.current, stageLyrics.currentIdx, { reason: 'discard-full-track-takeover' });
      } else if (!lightweight && stageLyricCurrentUsesLightweightTrack()) {
        upgradeCurrentStageLyricFromPreparedTrack(reason || 'full-prewarm-ready');
      }
    } catch (e) {
      disposeStageLyricPrewarmMesh();
    }
  }, wait);
}
function scheduleStageLyricPrewarm(reason, delay) {
  var singleLineIndex = stageLyricSingleLineBootstrapIndex();
  scheduleStageLyricPrewarmForIndex(singleLineIndex >= 0 ? singleLineIndex : null, reason, delay);
}
function stageLyricMultiLineWarmupLoad() {
  var mode = normalizeLyricDisplayMode(fx && fx.lyricDisplayMode);
  return mode !== 'single';
}
function stageLyricFullTrackWarmupDelay(delay, reason) {
  var base = Math.max(64, Number(delay) || 180);
  if (!stageLyricMultiLineWarmupLoad()) return base;
  var reasonText = String(reason || '');
  if (/lyrics-ready-preload/i.test(reasonText)) return Math.max(base, 24);
  if (/lightweight-upgrade|track-ready-fast|playback-resume|playback-started|startup-restore/i.test(reasonText)) return Math.max(base, 420);
  if (/track-demand/i.test(reasonText)) return Math.max(base, 260);
  var total = lyricsLines && lyricsLines.length ? lyricsLines.length : 0;
  var mode = normalizeLyricDisplayMode(fx && fx.lyricDisplayMode);
  var lineCount = lyricDisplayLineCountForMode(mode);
  var translationMode = normalizeLyricTranslationMode(fx && fx.lyricTranslationMode);
  var extra = Math.min(1200, total * (translationMode === 'off' ? 3.0 : 4.8));
  return Math.max(base, 760 + extra + lineCount * 38 + (translationMode === 'multi' ? 260 : 0));
}

function queueStageLyricFullTrackWarmupRetry(reason, delay) {
  var retryDelay = clampRange(Number(delay) || 140, 96, 420);
  var targetAt = stageLyricNowMs() + retryDelay;
  if (
    stageLyricFullTrackWarmupTimer && stageLyricFullTrackWarmupTargetAt &&
    targetAt >= stageLyricFullTrackWarmupTargetAt - 8
  ) return true;
  if (stageLyricFullTrackWarmupTimer) emilyLyricClearTimeout(stageLyricFullTrackWarmupTimer);
  stageLyricFullTrackWarmupTargetAt = targetAt;
  stageLyricFullTrackWarmupTimer = emilyLyricSetTimeout(function () {
    stageLyricFullTrackWarmupTimer = 0;
    stageLyricFullTrackWarmupTargetAt = 0;
    runStageLyricFullTrackWarmup(reason || 'track-ready');
  }, retryDelay);
  return true;
}

function runStageLyricFullTrackWarmup(reason) {
  if (stageLyricCurrentUsesPersistentTrack()) {
    ensureStageLyricPersistentTrackRows(stageLyrics.current, stageLyrics.currentIdx, { reason: reason || 'persistent-track-warmup' });
    return true;
  }
  if (stageLyricLightweightPrewarmAwaitingTakeover()) {
    queueStageLyricFullTrackWarmupRetry(reason || 'track-ready', 140);
    return false;
  }
  var run = function () {
    if (stageLyricLightweightPrewarmAwaitingTakeover()) {
      queueStageLyricFullTrackWarmupRetry(reason || 'track-ready', 140);
      return;
    }
    scheduleStageLyricPrewarm(reason || 'track-ready', stageLyricMultiLineWarmupLoad() ? 96 : 24);
  };
  if (stageLyricMultiLineWarmupLoad() && window.requestIdleCallback) {
    stageLyricFullTrackWarmupIdle = window.emilyLyricRequestIdleCallback(function () {
      stageLyricFullTrackWarmupIdle = 0;
      run();
    }, { timeout: 1500 });
  } else run();
  return true;
}

function scheduleStageLyricFullTrackWarmup(reason, delay) {
  if (stageLyricCurrentUsesPersistentTrack()) {
    ensureStageLyricPersistentTrackRows(stageLyrics.current, stageLyrics.currentIdx, { reason: reason || 'persistent-track-warmup' });
    return true;
  }
  if (stageLyricShouldSkipFullTrackWarmup(reason)) return false;
  if (stageLyricFullTrackWarmupIdle) return true;
  if (stageLyricPrewarm.build && !stageLyricPrewarm.build.lightweight) return true;
  var prepared = stageLyricPrewarmPayload();
  if (prepared && !prepared.trackLightweight) return true;
  var warmupDelay = stageLyricFullTrackWarmupDelay(delay, reason);
  var now = (typeof performance !== 'undefined' && performance.now) ? performance.now() : Date.now();
  var targetAt = now + warmupDelay;
  if (stageLyricFullTrackWarmupTimer && stageLyricFullTrackWarmupTargetAt && targetAt >= stageLyricFullTrackWarmupTargetAt - 8) return;
  if (stageLyricFullTrackWarmupTimer) emilyLyricClearTimeout(stageLyricFullTrackWarmupTimer);
  stageLyricFullTrackWarmupTargetAt = targetAt;
  stageLyricFullTrackWarmupTimer = emilyLyricSetTimeout(function () {
    stageLyricFullTrackWarmupTimer = 0;
    stageLyricFullTrackWarmupTargetAt = 0;
    runStageLyricFullTrackWarmup(reason || 'track-ready');
  }, warmupDelay);
  return true;
}

function showStageLine(text, redrawOnly, options) {
  options = options || {};
  createLyricsParticles();
  if (!stageLyrics.group) return false;
  var payload = normalizeStageLyricPayload(text);
  if (!payload) { clearStageLyrics(); return false; }
  var lineStep = clampRange(Number(stageLyrics.transitionLineStep) || 0, -2, 2);
  var exitDir = lineStep > 0 ? 1 : (lineStep < 0 ? -1 : 0);
  if (!redrawOnly && stageLyrics.current && setLyricTrackTarget(stageLyrics.current, payload)) {
    stageLyrics.currentText = payload.text;
    stageLyrics.currentDisplayKey = payload.key;
    stageLyrics.currentPayload = payload;
    stageLyrics.current.userData.enterDirection = lineStep > 0 ? -1 : (lineStep < 0 ? 1 : 0);
    stageLyrics.current.userData.lastTrackSwitchAt = uniforms && uniforms.uTime ? uniforms.uTime.value : 0;
    return true;
  }
  if (options.noSyncBuild && shouldDeferStageLyricSyncBuild(payload, redrawOnly)) {
    requestStageLyricDemandPrewarm(payload);
    return false;
  }
  var singleLinePayload = stageLyricPayloadIsSingleLine(payload);
  var mesh = takeStageLyricSingleLinePrewarmMesh(payload) || takeStageLyricPrewarmMesh(payload);
  if (!mesh) {
    var singleLineBoundaryNoSyncBuild = options.noSyncBuild && singleLinePayload && !redrawOnly && stageLyrics.current;
    if (singleLineBoundaryNoSyncBuild) {
      requestStageLyricDemandPrewarm(payload);
      return false;
    }
    if (options.noSyncBuild) {
      requestStageLyricDemandPrewarm(payload);
      return false;
    }
    mesh = buildLyricMesh(payload);
  }
  if (!redrawOnly && singleLinePayload && typeof markRenderInteraction === 'function') {
    markRenderInteraction('lyric-swap', 360);
  }
  var outgoingMesh = stageLyrics.current;
  var holdOutgoingForReveal = !redrawOnly && stageLyricShouldHoldOutgoingForReveal(outgoingMesh, mesh);
  releaseStageLyricRevealHoldsForSuccessor(outgoingMesh);
  if (redrawOnly && stageLyrics.current) {
    disposeLyricMesh(stageLyrics.current);
    stageLyrics.current = null;
  } else if (stageLyrics.current) {
    stageLyrics.current.userData.state = 'out';
    stageLyrics.current.userData.age = 0;
    stageLyrics.current.userData.exitDirection = exitDir;
    stageLyrics.current.userData.lyricRevealSuccessor = holdOutgoingForReveal ? mesh : null;
    stageLyrics.outgoing.push(stageLyrics.current);
  }
  stageLyrics.currentText = payload.text;
  stageLyrics.currentDisplayKey = payload.key;
  stageLyrics.currentPayload = payload;
  resetPreparedStageLyricMesh(mesh, payload, lineStep);
  mesh.userData.enterDirection = lineStep > 0 ? -1 : (lineStep < 0 ? 1 : 0);
  if (!redrawOnly) {
    var primeAmount = singleLinePayload ? 0 : (Math.abs(lineStep) > 0 ? 0.34 : 0.24);
    primeLyricMeshOpacity(mesh, primeAmount);
  }
  stageLyrics.group.add(mesh);
  stageLyrics.current = mesh;
  initializeStageLyricPersistentTrack(mesh, payload);
  return true;
}

function refreshCurrentLyricStyle() {
  cancelStageLyricResidentBuild();
  clearStageLyricSingleLinePrewarmCache();
  disposeStageLyricPrewarmMesh();
  if (!stageLyrics || !stageLyrics.currentText || !stageLyrics.current) return;
  var progress = stageLyrics.current.userData ? (stageLyrics.current.userData.lastLyricProgress || 0) : 0;
  stageLyrics.transitionLineStep = 0;
  var redrawPayload = stageLyrics.currentPayload || stageLyrics.currentText;
  if (stageLyrics.currentIdx >= 0) {
    // Always rebuild only the lightweight visible lyric window synchronously on style change,
    // then upgrade the remaining lines cooperatively in the background to prevent frame stalls.
    redrawPayload = buildStageLyricDisplayPayload(stageLyrics.currentIdx, { lightweightTrack: true }) || redrawPayload;
  }
  showStageLine(redrawPayload, true);
  updateLyricMeshProgress(stageLyrics.current, progress);
  if (stageLyrics.current && stageLyrics.current.userData) stageLyrics.current.userData.age = 0.48;
  if (stageLyrics.currentIdx >= 0 && typeof scheduleStageLyricFullTrackWarmup === 'function') {
    scheduleStageLyricFullTrackWarmup('style-refresh', 260);
  }
}

function clearStageLyrics() {
  if (typeof invalidateLyricQualityTextures === 'function') invalidateLyricQualityTextures('clear-stage-lyrics');
  cancelStageLyricResidentBuild();
  clearStageLyricFullTrackWarmup();
  disposeStageLyricPrewarmMesh();
  clearStageLyricSingleLinePrewarmCache();
  clearStageLyricWarmup();
  disposeLyricMesh(stageLyrics.current);
  stageLyrics.current = null;
  stageLyrics.currentIdx = -1;
  stageLyrics.currentText = '';
  stageLyrics.currentDisplayKey = '';
  stageLyrics.currentPayload = null;
  stageLyrics.renderSignature = '';
  stageLyrics.transitionLineStep = 0;
  while (stageLyrics.outgoing.length) disposeLyricMesh(stageLyrics.outgoing.pop());
}

function stageLyricUsesSingleLineSwap(mesh) {
  if (!mesh || !mesh.userData) return false;
  var data = mesh.userData.lyric || {};
  var payload = mesh.userData.payload || null;
  var mode = normalizeLyricDisplayMode(data.displayMode || (payload && payload.mode) || (fx && fx.lyricDisplayMode));
  return mode === 'single' && !data.usesTrack;
}

function updateStageLyrics3D(dt) {
  if (!stageLyrics.group) return;
  if (!fx.particleLyrics && !stageLyrics.current && (!stageLyrics.outgoing || !stageLyrics.outgoing.length)) return;
  resetLyricRenderUploadFrameBudget(true);
  if (!isFinite(stageLyrics.highBloom)) stageLyrics.highBloom = 0;
  if (!isFinite(stageLyrics.beatGlow)) stageLyrics.beatGlow = 0;
  if (!isFinite(stageLyrics.glowFollowX)) stageLyrics.glowFollowX = 0;
  if (!isFinite(stageLyrics.glowFollowY)) stageLyrics.glowFollowY = 0;
  if (!isFinite(stageLyrics.glowFollowRoll)) stageLyrics.glowFollowRoll = 0;
  var t = uniforms.uTime.value;
  var lyricMotion = lyricMotionProfile();
  var previewMotionLock = stageLyricProgressPreviewActive();
  var verticalFloatOn = !previewMotionLock && lyricVerticalFloatEnabled();
  var lyricFloatAmp = verticalFloatOn ? (lyricMotion.floatAmp || 1) : 0;
  var lyricGlowStrength = fx.lyricGlow ? Math.min(0.85, Math.max(0, fx.lyricGlowStrength)) : 0;
  var glowDrive = Math.min(1.7, Math.max(0, lyricGlowStrength / 0.50));
  var glowBreath = lyricGlowStrength > 0 ? (0.5 + 0.5 * Math.sin(t * 1.05)) : 0;
  var musicBloom = Math.max(lyricSunEnergy, beatPulse * 0.10);
  var beatGlowRaw = fx.lyricGlowBeat && lyricGlowStrength > 0
    ? Math.max(beatPulse * 1.22, beatCam.punch * 0.86 + beatCam.radiusKick * 1.85)
    : 0;
  stageLyrics.beatGlow += (beatGlowRaw - stageLyrics.beatGlow) * emilyFrameBlend((beatGlowRaw > stageLyrics.beatGlow ? 0.32 : 0.10), dt);
  if (!isFinite(stageLyrics.beatGlow)) stageLyrics.beatGlow = 0;
  var skullLyricPreset = !!(fx && fx.preset === SKULL_PRESET_INDEX);
  var sonicLyricPreset = !!(typeof SONIC_PRESET_INDEX !== 'undefined' && fx && fx.preset === SONIC_PRESET_INDEX);
  var solarBloom = lyricGlowStrength > 0 ? (0.18 + glowBreath * 0.16 + musicBloom * 0.90 + stageLyrics.beatGlow * 1.18 + Math.sin(t * 0.37 + 1.2) * 0.035) * glowDrive : 0;
  if (skullLyricPreset && lyricGlowStrength > 0) {
    solarBloom = (0.035 + glowBreath * 0.030 + musicBloom * 0.11 + Math.pow(Math.max(0, stageLyrics.beatGlow), 1.26) * 1.45 + Math.pow(Math.max(0, skullBeatFlash || 0), 1.08) * 1.18) * glowDrive;
  }
  solarBloom = Math.max(0, Math.min(1.45, solarBloom));
  stageLyrics.highBloom += (solarBloom - stageLyrics.highBloom) * emilyFrameBlend((solarBloom > stageLyrics.highBloom ? (skullLyricPreset ? 0.22 : 0.075) : (skullLyricPreset ? 0.070 : 0.050)), dt);
  if (!isFinite(stageLyrics.highBloom)) stageLyrics.highBloom = 0;
  updateLyricStarRiver(dt);
  var followDrive = fx.lyricGlowBeat && lyricGlowStrength > 0 ? Math.min(1.35, stageLyrics.beatGlow) : 0;
  var followXTarget = followDrive * (beatCam.thetaKick * 34 + beatCam.rollKick * 8);
  var followYTarget = followDrive * (beatCam.phiKick * 42 - beatCam.radiusKick * 0.48);
  var followRollTarget = followDrive * (beatCam.rollKick * 22 + beatCam.thetaKick * 10);
  stageLyrics.glowFollowX = emilyFrameDampedFollow(stageLyrics.glowFollowX, followXTarget, .26, .92, dt);
  stageLyrics.glowFollowY = emilyFrameDampedFollow(stageLyrics.glowFollowY, followYTarget, .24, .92, dt);
  stageLyrics.glowFollowRoll = emilyFrameDampedFollow(stageLyrics.glowFollowRoll, followRollTarget, .22, .90, dt);
  var layoutScale = clampRange(Number(fx.lyricScale) || 1, 0.35, 1.65);
  var layoutX = clampRange(Number(fx.lyricOffsetX) || 0, -4.0, 4.0);
  var layoutY = clampRange(Number(fx.lyricOffsetY) || 0, -2.4, 2.7);
  var layoutZ = clampRange(Number(fx.lyricOffsetZ) || 0, -3.2, 3.2);
  var layoutTiltX = clampRange(Number(fx.lyricTiltX) || 0, -84, 84);
  var layoutTiltY = clampRange(Number(fx.lyricTiltY) || 0, -84, 84);
  var skullMouthLyrics = !!(camera && fx && fx.preset === SKULL_PRESET_INDEX && skullParticleGroup && skullParticleGroup.visible);
  var shelfDetailOpen = !!(shelfManager && shelfManager.hasOpenContent && shelfManager.hasOpenContent());
  var skullShelfDetailOpen = !!(fx && fx.preset === SKULL_PRESET_INDEX && shelfDetailOpen);
  var normalShelfDetailOpen = !!(shelfDetailOpen && !skullShelfDetailOpen);
  var multiLayerLyricsActive = normalizeLyricDisplayMode(fx && fx.lyricDisplayMode) !== 'single' || normalizeLyricTranslationMode(fx && fx.lyricTranslationMode) !== 'off';
  var stageLyricRenderBase = shelfDetailOpen ? 24 : 260;
  stageLyrics.group.renderOrder = stageLyricRenderBase;
  var shelfDetailLyricProfile = shelfDetailOpen ? {
    opacity: skullShelfDetailOpen ? 0.30 : 0.38,
    readability: skullShelfDetailOpen ? 0.20 : 0.26,
    bloom: skullShelfDetailOpen ? 0.20 : 0.24,
    glowCap: skullShelfDetailOpen ? 0.050 : 0.070,
    outgoing: skullShelfDetailOpen ? 0.34 : 0.42,
    easeDown: 0.34
  } : {
    opacity: 0.96,
    readability: 0.86,
    bloom: 1,
    glowCap: 1.0,
    outgoing: 1,
    easeDown: 0.16
  };
  var shelfLyricAvoid = shouldAvoidStageLyricsForShelf();
  var wallpaperLyricLock = shouldUseWallpaperLyricCameraLock();
  var wallpaperShelfLyrics = wallpaperLyricLock && shouldDimWallpaperForShelf();
  if (wallpaperLyricLock) {
    layoutScale *= wallpaperShelfLyrics ? 0.60 : 0.84;
    layoutX = clampRange(layoutX + (wallpaperShelfLyrics ? -1.34 : 0), -4.0, 4.0);
    layoutY = clampRange(layoutY + (wallpaperShelfLyrics ? -0.04 : 0.08), -2.4, 2.7);
    layoutZ = clampRange(layoutZ + (wallpaperShelfLyrics ? 1.02 : 1.15), -3.2, 3.2);
  } else if (!skullMouthLyrics && shelfLyricAvoid && fx.lyricCameraLock) {
    layoutScale *= 0.72;
    layoutX = clampRange(layoutX - 1.36, -4.0, 4.0);
    layoutY = clampRange(layoutY + 0.06, -2.4, 2.7);
    layoutZ = clampRange(layoutZ + 0.72, -3.2, 3.2);
  } else if (!skullMouthLyrics && shouldOffsetLyricsForShelfDetail()) {
    layoutScale *= normalShelfDetailOpen ? 0.56 : 0.70;
    layoutX = clampRange(layoutX - (normalShelfDetailOpen ? 1.78 : 1.58), -4.0, 4.0);
    layoutY = clampRange(layoutY + (normalShelfDetailOpen ? 0.18 : 0.08), -2.4, 2.7);
    layoutZ = clampRange(layoutZ + 0.84, -3.2, 3.2);
  }
  if (skullMouthLyrics) {
    layoutScale *= skullShelfDetailOpen ? 0.52 : (shelfLyricAvoid ? 0.58 : 0.66);
    if (shelfLyricAvoid && !skullShelfDetailOpen) {
      layoutX = clampRange(layoutX - 0.36, -4.0, 4.0);
      layoutY = clampRange(layoutY + 0.02, -2.4, 2.7);
      layoutZ = clampRange(layoutZ + 0.18, -3.2, 3.2);
    }
  }
  if (sonicLyricPreset && !fx.lyricCameraLock && !wallpaperLyricLock && !skullMouthLyrics) {
    layoutY = clampRange(layoutY - 0.34, -2.4, 2.7);
    layoutZ = clampRange(layoutZ + 0.16, -3.2, 3.2);
  }
  var lockBaseDistance = wallpaperShelfLyrics ? 5.58 : 4.85;
  var lockDistance = lockBaseDistance + layoutZ;
  var cameraLockedLyrics = (fx.lyricCameraLock || wallpaperLyricLock) && camera;
  var skullLyricEdgeGuard = !!(fx && fx.preset === SKULL_PRESET_INDEX && (orbit.centerLocked || orbit.recentering));
  var lockFit = (cameraLockedLyrics || skullLyricEdgeGuard || skullMouthLyrics) ? lyricCameraLockFit(layoutScale, layoutX, layoutY, skullMouthLyrics ? Math.max(2.2, 4.4 + layoutZ) : lockDistance) : 1;
  if (skullMouthLyrics) lockFit = Math.min(lockFit, 1.12);
  if (!isFinite(stageLyrics.lockFitScale)) stageLyrics.lockFitScale = 1;
  stageLyrics.lockFitScale += (lockFit - stageLyrics.lockFitScale) * emilyFrameBlend((lockFit < stageLyrics.lockFitScale ? 0.18 : 0.10), dt);
  stageLyrics.group.scale.setScalar(layoutScale * stageLyrics.lockFitScale);
  if (skullMouthLyrics) {
    stageLyrics.snapCameraLockFrames = 0;
    skullParticleGroup.updateMatrixWorld(true);
    skullLyricMouthTarget.copy(skullLyricMouthLocal).applyMatrix4(skullParticleGroup.matrixWorld);
    skullParticleGroup.getWorldQuaternion(skullLyricMouthQuat);
    skullLyricMouthForward.set(0, 0, 1).applyQuaternion(skullLyricMouthQuat);
    skullLyricMouthTarget.addScaledVector(skullLyricMouthForward, 0.020);
    skullLyricReadableQuat.copy(skullLyricMouthQuat);
    setStageLyricViewBasisFromCameraOrQuaternion(skullLyricMouthQuat);
    lyricLayoutTarget.copy(skullLyricMouthTarget);
    applyStageLyricLayoutOffset(lyricLayoutTarget, layoutX, layoutY, layoutZ);
    stageLyricTargetQuaternion(skullLyricReadableQuat, layoutTiltX, layoutTiltY);
    stageLyrics.group.userData = stageLyrics.group.userData || {};
    if (!stageLyrics.group.userData.skullMouthLocked) {
      stageLyrics.group.position.copy(lyricLayoutTarget);
      stageLyrics.group.quaternion.copy(lyricTargetQuat);
      stageLyrics.group.userData.skullMouthLocked = true;
    } else {
      stageLyrics.group.position.lerp(lyricLayoutTarget, emilyFrameBlend(0.26, dt));
      stageLyrics.group.quaternion.slerp(lyricTargetQuat, emilyFrameBlend(0.30, dt));
    }
  } else if (cameraLockedLyrics) {
    if (stageLyrics.group.userData) stageLyrics.group.userData.skullMouthLocked = false;
    setStageLyricViewBasisFromCameraOrQuaternion(null);
    lyricLayoutBase.copy(camera.position).addScaledVector(lyricCameraDir, lockBaseDistance);
    lyricCameraTarget.copy(lyricLayoutBase);
    applyStageLyricLayoutOffset(lyricCameraTarget, layoutX, layoutY, layoutZ);
    stageLyricTargetQuaternion(camera.quaternion, layoutTiltX, layoutTiltY);
    if (stageLyrics.snapCameraLockFrames > 0) {
      stageLyrics.group.position.copy(lyricCameraTarget);
      stageLyrics.group.quaternion.copy(lyricTargetQuat);
      if (stageLyrics.snapCameraLockFrames > 0) stageLyrics.snapCameraLockFrames -= 1;
    } else {
      var lockPosEase = wallpaperLyricLock ? (wallpaperShelfLyrics ? 0.42 : 0.34) : 0.24;
      var lockQuatEase = wallpaperLyricLock ? (wallpaperShelfLyrics ? 0.44 : 0.36) : 0.22;
      stageLyrics.group.position.lerp(lyricCameraTarget, emilyFrameBlend(lockPosEase, dt));
      stageLyrics.group.quaternion.slerp(lyricTargetQuat, emilyFrameBlend(lockQuatEase, dt));
    }
  } else {
    if (stageLyrics.group.userData) stageLyrics.group.userData.skullMouthLocked = false;
    stageLyrics.snapCameraLockFrames = 0;
    if (particles) {
      songUpdateLyricCoverWorldTransform(particles, lyricCoverWorldPos, lyricCoverWorldQuat);
    } else {
      lyricCoverWorldPos.set(0, 0, 0);
      lyricCoverWorldQuat.identity();
    }
    setStageLyricViewBasisFromCameraOrQuaternion(lyricCoverWorldQuat);
    lyricLayoutBase.copy(lyricCoverWorldPos);
    lyricLayoutTarget.copy(lyricLayoutBase);
    applyStageLyricLayoutOffset(lyricLayoutTarget, layoutX, layoutY, layoutZ);
    stageLyrics.group.position.copy(lyricLayoutTarget);
    stageLyricTargetQuaternion(lyricCoverWorldQuat, layoutTiltX, layoutTiltY);
    stageLyrics.group.quaternion.copy(lyricTargetQuat);
  }
  function tickMesh(mesh, isCurrent) {
    if (!mesh) return false;
    var holdingForLyricReveal = false;
    if (!isCurrent && mesh.userData && mesh.userData.lyricRevealSuccessor) {
      var revealSuccessor = mesh.userData.lyricRevealSuccessor;
      if (stageLyrics.current !== revealSuccessor || !revealSuccessor.parent || stageLyricTrackRevealReady(revealSuccessor)) {
        mesh.userData.lyricRevealSuccessor = null;
        mesh.userData.age = 0;
      } else {
        holdingForLyricReveal = true;
        mesh.userData.age = 0;
      }
    }
    if (!holdingForLyricReveal) mesh.userData.age += dt;
    var a = Math.min(1, mesh.userData.age / (isCurrent ? lyricMotion.enter : lyricMotion.exit));
    a = a * a * (3 - 2 * a);
    var data = mesh.userData.lyric || {};
    if (previewMotionLock) {
      if (!mesh.userData.progressPreviewMotionLocked) {
        mesh.userData.progressPreviewHoldX = Number(mesh.position.x) || 0;
        mesh.userData.progressPreviewHoldY = Number(mesh.position.y) || 0;
        mesh.userData.progressPreviewHoldZ = Number(mesh.position.z) || 0;
        mesh.userData.progressPreviewHoldScale = Number(mesh.scale.x) || 1;
        mesh.userData.progressPreviewHoldRotationZ = Number(mesh.rotation.z) || 0;
        mesh.userData.progressPreviewMotionLocked = true;
      }
      mesh.userData.progressPreviewMotionBlend = 0;
    } else {
      if (mesh.userData.progressPreviewMotionLocked) {
        mesh.userData.progressPreviewMotionLocked = false;
        mesh.userData.progressPreviewMotionBlend = 0;
      }
      if (isFinite(Number(mesh.userData.progressPreviewMotionBlend)) && Number(mesh.userData.progressPreviewMotionBlend) < 1) {
        mesh.userData.progressPreviewMotionBlend = Math.min(1, Number(mesh.userData.progressPreviewMotionBlend) + dt / 0.32);
      } else {
        mesh.userData.progressPreviewMotionBlend = 1;
      }
    }
    var previewMotionBlend = previewMotionLock ? 0 : clampRange(Number(mesh.userData.progressPreviewMotionBlend), 0, 1);
    if (isCurrent && data.trackPersistent && data.trackPendingPayload && stageLyricPersistentTargetRowsReady(mesh, data.trackPendingPayload.trackIndex)) {
      commitStageLyricPersistentPendingTarget(mesh);
    }
    var lineStepWorld = clampRange(Number(data.lineWorldStep) || lyricMotion.slide, 0.20, 0.94);
    var singleLineSwap = stageLyricUsesSingleLineSwap(mesh);
    var style = mesh.userData.motionStyle || lyricMotion.style;
    var seed = mesh.userData.floatSeed || 0;
    var glitchAmount = !previewMotionLock && style === 'glitch' ? clampRange(Number(lyricMotion.glitch) || 0, 0, 1.5) : 0;
    var glitchSlice = style === 'glitch' ? clampRange(Number(lyricMotion.glitchSlice) || 0, 0, 1.4) : 0;
    var glitchRate = style === 'glitch' ? clampRange(Number(lyricMotion.glitchRate) || 1, 0.45, 2.2) : 1;
    var glitchJitter = style === 'glitch' ? clampRange(Number(lyricMotion.glitchJitter) || 0, 0, 1.8) : 0;
    var glitchCameraDrive = 0;
    var glitchPulse = 0;
    if (glitchAmount > 0) {
      var beatShake = clampRange(Math.abs(beatCam.rollKick) * 1.5 + Math.abs(beatCam.thetaKick) * 0.8 + Math.abs(beatCam.radiusKick) * 1.25 + beatCam.punch * 1.05, 0, 1.35);
      var rawBeatDrive = clampRange(Math.max(beatPulse * 1.12, stageLyrics.beatGlow * 0.86, beatShake) * (0.86 + clampRange(Number(fx && fx.cinemaShake) || 0, 0, 1.8) * 0.10), 0, 1.55);
      var beatFollowDrive = lyricMotion.glitchCameraBind ? rawBeatDrive : 0;
      var rhythmGate = lyricMotion.glitchCameraBind ? clampRange((beatFollowDrive - 0.14) / 0.58, 0, 1) : 1;
      glitchCameraDrive = beatFollowDrive;
      if (!isFinite(mesh.userData.glitchNextAt) || mesh.userData.glitchNextAt <= 0) {
        mesh.userData.glitchNextAt = t + (0.09 + Math.random() * 0.34) / (0.62 + glitchRate * 0.42);
      }
      if (lyricMotion.glitchCameraBind && beatFollowDrive > 0.22 && t - (mesh.userData.glitchLastBeatAt || -10) > 0.055) {
        mesh.userData.glitchBurst = Math.max(mesh.userData.glitchBurst || 0, beatFollowDrive * rhythmGate * (0.52 + glitchJitter * 0.18 + Math.random() * 0.58));
        mesh.userData.glitchHold = Math.max(mesh.userData.glitchHold || 0, (0.014 + Math.random() * 0.060) * (0.75 + glitchJitter * 0.20));
        mesh.userData.glitchSeed = Math.random() * 997;
        mesh.userData.glitchLastBeatAt = t;
        mesh.userData.glitchNextAt = Math.min(mesh.userData.glitchNextAt, t + (0.055 + Math.random() * 0.16));
      }
      if (t >= mesh.userData.glitchNextAt) {
        if (!lyricMotion.glitchCameraBind || beatFollowDrive > 0.30) {
          var randomBurst = 0.12 + Math.pow(Math.random(), 0.52) * (lyricMotion.glitchCameraBind ? 0.48 : 0.66);
          randomBurst *= lyricMotion.glitchCameraBind ? rhythmGate : 1;
          mesh.userData.glitchBurst = Math.max(mesh.userData.glitchBurst || 0, randomBurst);
          mesh.userData.glitchHold = Math.max(mesh.userData.glitchHold || 0, (0.010 + Math.random() * 0.076) * (0.80 + glitchJitter * 0.18));
          mesh.userData.glitchSeed = Math.random() * 997;
        }
        mesh.userData.glitchNextAt = t + (lyricMotion.glitchCameraBind ? (0.14 + Math.random() * 0.55) : (0.075 + Math.random() * 0.52)) / (0.58 + glitchRate * 0.46);
      }
      mesh.userData.glitchHold = Math.max(0, (mesh.userData.glitchHold || 0) - dt);
      var decay = mesh.userData.glitchHold > 0 ? Math.pow(0.22, dt) : Math.pow(0.018, dt);
      mesh.userData.glitchBurst = Math.max(0, (mesh.userData.glitchBurst || 0) * decay);
      glitchPulse = clampRange(((mesh.userData.glitchBurst || 0) * rhythmGate + beatFollowDrive * (0.16 + glitchJitter * 0.045)) * glitchAmount, 0, 1.95);
    }
    if (data.textMat && data.textMat.uniforms) {
      if (data.textMat.uniforms.uGlitchBurst) data.textMat.uniforms.uGlitchBurst.value = glitchPulse;
      if (data.textMat.uniforms.uGlitchSeed) data.textMat.uniforms.uGlitchSeed.value = mesh.userData.glitchSeed || seed || 0;
    }
    var glitchJitterSeed = mesh.userData.glitchSeed || seed;
    var jitterScale = 0.50 + glitchJitter * 0.62;
    var textJitterX = glitchPulse ? Math.sin(t * (61.0 + glitchRate * 26.0) + glitchJitterSeed) * (0.011 + glitchSlice * 0.023) * (0.65 + glitchPulse * 0.55) * jitterScale : 0;
    var textJitterY = glitchPulse ? Math.cos(t * (37.0 + glitchRate * 15.0) + glitchJitterSeed * 1.7) * (0.003 + glitchSlice * 0.005) * (0.55 + glitchPulse * 0.45) * jitterScale : 0;
    var shownProgress = mesh.userData.shownLyricProgress || 0;
    if (isCurrent && data.textMat && data.textMat.uniforms && data.textMat.uniforms.uProgress) {
      var targetProgress = clampRange(Number(mesh.userData.targetLyricProgress) || 0, 0, 1);
      shownProgress = clampRange(Number(data.textMat.uniforms.uProgress.value) || 0, 0, 1);
      if (mesh.userData.nativeKaraokeProgress) {
        shownProgress = targetProgress;
      } else {
        var progressDiff = targetProgress - shownProgress;
        var progressEase = Math.abs(progressDiff) > 0.42 ? Math.max(0.52, lyricMotion.progressEase * 1.55) : lyricMotion.progressEase;
        if (mesh.userData.age < 0.16) progressEase = Math.max(progressEase, 0.28);
        shownProgress = clampRange(shownProgress + progressDiff * emilyFrameBlend(progressEase, dt), 0, 1);
      }
      data.textMat.uniforms.uProgress.value = shownProgress;
      mesh.userData.shownLyricProgress = shownProgress;
    }
    var followMix = isCurrent ? 1.0 : 0.64;
    var glowX = stageLyrics.glowFollowX * followMix;
    var glowY = stageLyrics.glowFollowY * followMix;
    var glowRoll = stageLyrics.glowFollowRoll * followMix;
    if (data.textMesh) {
      data.textMesh.position.x += (textJitterX - data.textMesh.position.x) * emilyFrameBlend((glitchPulse ? 0.74 : 0.22), dt);
      data.textMesh.position.y += (textJitterY - data.textMesh.position.y) * emilyFrameBlend((glitchPulse ? 0.74 : 0.22), dt);
    }
    if (data.readability) {
      data.readability.position.x += (textJitterX * 0.46 - data.readability.position.x) * emilyFrameBlend((glitchPulse ? 0.58 : 0.18), dt);
      data.readability.position.y += (textJitterY * 0.40 - data.readability.position.y) * emilyFrameBlend((glitchPulse ? 0.58 : 0.18), dt);
    }
    if (data.context) {
      data.context.position.x += (textJitterX * 0.28 - data.context.position.x) * emilyFrameBlend((glitchPulse ? 0.44 : 0.12), dt);
    }
    if (data.glow) {
      var glowFollowX = data.glowFrameLocked ? 0.045 : 0.14;
      var glowFollowY = data.glowFrameLocked ? 0.040 : 0.12;
      data.glow.visible = !data.suppressStaticGlow;
      if (!data.suppressStaticGlow) {
        data.glow.position.set(glowX * glowFollowX + textJitterX * 0.32, glowY * glowFollowY + textJitterY * 0.36, -0.006);
        data.glow.rotation.z = glowRoll * 0.30;
      }
    }
    if (data.sun) {
      data.sun.visible = !data.suppressStaticGlow;
      if (!data.suppressStaticGlow) {
        data.sun.position.set(glowX * 0.42, 0.02 + glowY * 0.34, -0.035);
        data.sun.rotation.z = glowRoll * 0.36;
      }
    }
    if (data.sparks) {
      data.sparks.position.set(glowX * 0.24, glowY * 0.22, 0.010);
      data.sparks.rotation.z = glowRoll * 0.22;
    }
    var opacity = 0;
    if (isCurrent) {
      var shelfDetailLyricDim = shelfDetailLyricProfile.bloom;
      var lyricOpacityTarget = shelfDetailLyricProfile.opacity;
      if (!isFinite(Number(data.globalOpacity))) data.globalOpacity = data.textMat && data.textMat.uniforms && data.textMat.uniforms.uOpacity ? Number(data.textMat.uniforms.uOpacity.value) || 0 : 0;
      var currentOpacity = data.globalOpacity;
      var opacityEase = shelfDetailOpen && currentOpacity > lyricOpacityTarget ? shelfDetailLyricProfile.easeDown : 0.16;
      opacity = clampRange(currentOpacity + (lyricOpacityTarget - currentOpacity) * emilyFrameBlend(opacityEase, dt), 0, 1);
      data.globalOpacity = opacity;
      if (data.textMat) data.textMat.uniforms.uOpacity.value = opacity;
      if (data.readabilityMat) {
        var readabilityTarget = opacity * shelfDetailLyricProfile.readability;
        var readabilityEase = shelfDetailOpen && data.readabilityMat.opacity > readabilityTarget ? 0.28 : 0.16;
        data.readabilityMat.opacity += (readabilityTarget - data.readabilityMat.opacity) * emilyFrameBlend(readabilityEase, dt);
      }
      var contextIntro = clampRange((mesh.userData.age - 0.04) / 0.48, 0, 1);
      contextIntro = contextIntro * contextIntro * (3 - 2 * contextIntro);
      if (data.contextMat) {
        var contextTarget = opacity * shelfDetailLyricProfile.readability * clampRange(0.74 + lyricContextOpacityValue() * 0.24, 0.78, 0.98) * contextIntro;
        data.contextMat.opacity += (contextTarget - data.contextMat.opacity) * emilyFrameBlend((contextTarget > data.contextMat.opacity ? 0.11 : 0.075), dt);
        if (data.context) {
          data.context.userData = data.context.userData || {};
          if (previewMotionLock) {
            if (!data.context.userData.progressPreviewMotionLocked) {
              data.context.userData.progressPreviewHoldY = Number(data.context.position.y) || 0;
              data.context.userData.progressPreviewHoldScale = Number(data.context.scale.x) || 1;
              data.context.userData.progressPreviewMotionLocked = true;
            }
            data.context.position.y = data.context.userData.progressPreviewHoldY;
            data.context.scale.setScalar(data.context.userData.progressPreviewHoldScale);
          } else {
            data.context.userData.progressPreviewMotionLocked = false;
            var contextY = ((0.5 - shownProgress) * lyricMotion.contextDrift + (style === 'float' && verticalFloatOn ? Math.sin(t * 0.84 + seed) * 0.016 : 0)) * previewMotionBlend + (mesh.userData.enterDirection || 0) * (1 - a) * lineStepWorld * 0.12;
            var contextScale = 1.0 + (verticalFloatOn ? Math.sin(t * 0.72 + seed) * (style === 'float' ? 0.014 : (style === 'smooth' ? 0.002 : 0.005)) * previewMotionBlend : 0);
            data.context.position.y += (contextY - data.context.position.y) * emilyFrameBlend(0.11, dt);
            data.context.scale.setScalar(previewMotionBlend < 1 ? data.context.scale.x + (contextScale - data.context.scale.x) * emilyFrameBlend(0.06, dt) : contextScale);
          }
        }
      }
      var solar = stageLyrics.highBloom * shelfDetailLyricDim;
      var lyricBeatGlow = fx.lyricGlowBeat ? stageLyrics.beatGlow : 0;
      var currentLineGlow = lyricGlowStrength > 0
        ? Math.min(shelfDetailLyricProfile.glowCap * 1.05, (0.10 + solar * 0.40 + lyricBeatGlow * 0.24 * shelfDetailLyricDim + beatPulse * 0.08) * Math.min(2.4, glowDrive) * (lyricMotion.glowLift || 1))
        : 0;
      updateLyricRowLayers(data, {
        opacity: opacity,
        readability: shelfDetailLyricProfile.readability,
        contextIntro: contextIntro,
        shownProgress: shownProgress,
        contextDrift: lyricMotion.contextDrift + Math.abs(lineStepWorld) * 0.030,
        style: style,
        time: t,
        seed: seed,
        jitterX: textJitterX,
        jitterY: textJitterY,
        glitchPulse: glitchPulse,
        targetIndex: data.trackTargetIndex,
        targetLineIndex: data.trackTargetLineIndex,
        targetVirtualIndex: data.trackTargetVirtualIndex,
        rowGlow: currentLineGlow,
        rowGlowBeat: lyricBeatGlow,
        renderBase: stageLyricRenderBase,
        qualityRootPriority: isCurrent ? 0 : 1000,
        deltaTime: dt,
        previewMotionLock: previewMotionLock,
        motionBlend: previewMotionBlend,
        ease: contextIntro < 0.98 ? 0.19 : 0.135
      });
      if (data.textMat && data.textMat.uniforms.uSolar) {
        var solarTarget = stageLyrics.highBloom * shelfDetailLyricDim;
        var solarEase = shelfDetailOpen && data.textMat.uniforms.uSolar.value > solarTarget ? 0.26 : 0.12;
        data.textMat.uniforms.uSolar.value += (solarTarget - data.textMat.uniforms.uSolar.value) * emilyFrameBlend(solarEase, dt);
      }
      solar = stageLyrics.highBloom * shelfDetailLyricDim;
      var warmth = Math.max(0, Math.min(1, solar * 1.10));
      if (data.glowMat) {
        var glowTarget = lyricGlowStrength > 0 ? Math.min(shelfDetailLyricProfile.glowCap, (0.075 + solar * 0.34 + stageLyrics.beatGlow * 0.16 * shelfDetailLyricDim) * Math.min(3.0, glowDrive) * (lyricMotion.glowLift || 1)) : 0;
        if (data.suppressStaticGlow) glowTarget = 0;
        data.glowMat.opacity += (glowTarget - data.glowMat.opacity) * emilyFrameBlend((glowTarget > data.glowMat.opacity ? 0.095 : (shelfDetailOpen ? 0.20 : 0.055)), dt);
        data.glowMat.color.copy(lyricStageGlowThreeColor(stageLyrics.palette, '#9cffdf', 0.36)).lerp(lyricSunHotColor, warmth);
      }
      if (data.sparkMat) {
        var sparkTarget = lyricGlowStrength > 0 && fx.lyricGlowParticles && !shelfDetailOpen ? Math.min(0.42, (0.10 + solar * 0.14 + stageLyrics.beatGlow * 0.10) * Math.min(1.6, glowDrive)) : 0;
        var sparkOpacity = getLyricSparkOpacity(data);
        sparkOpacity += (sparkTarget - sparkOpacity) * emilyFrameBlend((sparkTarget > sparkOpacity ? 0.13 : (shelfDetailOpen ? 0.22 : 0.075)), dt);
        setLyricSparkOpacity(data, sparkOpacity);
        var sparkSizeTarget = fx.lyricGlowParticles && !shelfDetailOpen ? (0.050 + solar * 0.016 + stageLyrics.beatGlow * 0.026 + bass * 0.008) : 0.035;
        setLyricSparkSize(data, getLyricSparkSize(data) + (sparkSizeTarget - getLyricSparkSize(data)) * emilyFrameBlend(0.12, dt));
        var sparkColor = lyricSunHotColor.clone().lerp(lyricSunColor, 0.22 + solar * 0.18);
        setLyricSparkColor(data, sparkColor);
      }
      if (data.sunMat) {
        var sunTarget = lyricGlowStrength > 0 && !shelfDetailOpen ? Math.min(0.88, (Math.pow(Math.min(1.35, solar), 1.08) * 0.28 + stageLyrics.beatGlow * 0.20) * Math.min(2.4, glowDrive) * (style === 'shine' ? 1.18 : 1)) : 0;
        if (data.suppressStaticGlow) sunTarget = 0;
        data.sunMat.opacity += (sunTarget - data.sunMat.opacity) * emilyFrameBlend((shelfDetailOpen ? 0.18 : 0.055), dt);
        data.sunMat.color.copy(lyricSunColor).lerp(lyricSunHotColor, solar * 0.55);
      }
      if (data.sun) {
        var sunPulse = solar;
        var beatScale = fx.lyricGlowBeat ? stageLyrics.beatGlow * 0.24 : 0;
        data.sun.scale.set(0.82 + sunPulse * 0.36 + beatScale + Math.sin(t * 1.6) * sunPulse * 0.018, 0.60 + sunPulse * 0.34 + beatScale * 0.72 + Math.cos(t * 1.25) * sunPulse * 0.020, 1);
        data.sun.rotation.z += Math.sin(t * 0.32 + seed) * 0.010 * sunPulse * emilyFrameScale(dt);
      }
      var breathe = (Math.sin(t * 0.92 + seed) * 0.050 + Math.sin(t * 0.41 + seed * 0.7) * 0.028) * lyricFloatAmp * previewMotionBlend;
      if (previewMotionLock) {
        mesh.position.set(
          Number(mesh.userData.progressPreviewHoldX) || 0,
          Number(mesh.userData.progressPreviewHoldY) || 0,
          Number(mesh.userData.progressPreviewHoldZ) || 0
        );
        mesh.scale.setScalar(Number(mesh.userData.progressPreviewHoldScale) || 1);
        mesh.rotation.z = Number(mesh.userData.progressPreviewHoldRotationZ) || 0;
      } else if (skullMouthLyrics) {
        var mouthMeshY = -0.070 + (Math.sin(t * 0.50 + seed) * 0.018 + Math.sin(t * 1.12 + seed) * 0.006) * previewMotionBlend;
        var mouthMeshZ = 0.018 + Math.cos(t * 0.46 + seed) * 0.007 * previewMotionBlend;
        var mouthMeshScale = 1.08 + a * 0.040 + breathe * 0.12 + bass * 0.024 + beatPulse * 0.014;
        if (!mesh.userData.skullMouthMeshLocked) {
          mesh.position.set(0, mouthMeshY, mouthMeshZ);
          mesh.userData.skullMouthMeshLocked = true;
        } else {
          mesh.position.x += (0 - mesh.position.x) * emilyFrameBlend(0.18, dt);
          mesh.position.y += (mouthMeshY - mesh.position.y) * emilyFrameBlend(0.16, dt);
          mesh.position.z += (mouthMeshZ - mesh.position.z) * emilyFrameBlend(0.18, dt);
        }
        mesh.scale.setScalar(previewMotionBlend < 1 ? mesh.scale.x + (mouthMeshScale - mesh.scale.x) * emilyFrameBlend(0.06, dt) : mouthMeshScale);
        var mouthRotationTarget = (Math.sin(t * 0.30 + seed) * 0.010 + textJitterX * 0.20 + glitchCameraDrive * glitchAmount * 0.012) * previewMotionBlend;
        mesh.rotation.z = previewMotionBlend < 1 ? mesh.rotation.z + (mouthRotationTarget - mesh.rotation.z) * emilyFrameBlend(0.18, dt) : mouthRotationTarget;
      } else {
        mesh.userData.skullMouthMeshLocked = false;
        var rootScaleTarget = 0.96 + a * 0.055 + breathe + bass * 0.038 + beatPulse * 0.014;
        mesh.scale.setScalar(previewMotionBlend < 1 ? mesh.scale.x + (rootScaleTarget - mesh.scale.x) * emilyFrameBlend(0.06, dt) : rootScaleTarget);
        if (singleLineSwap) {
          mesh.position.y += ((0.18 + (verticalFloatOn ? (Math.sin(t * 0.55 + seed) * 0.055 + Math.sin(t * 1.35 + seed) * 0.014) * previewMotionBlend : 0)) - mesh.position.y) * emilyFrameBlend(0.075, dt);
          mesh.position.z += ((1.48 + (verticalFloatOn ? Math.cos(t * 0.48 + seed) * 0.080 * previewMotionBlend : 0)) - mesh.position.z) * emilyFrameBlend(0.080, dt);
        } else {
          var enterDir = mesh.userData.enterDirection || 0;
          var enterOffsetY = enterDir * lineStepWorld * (1 - a);
          var progressLift = -shownProgress * 0.026;
          mesh.position.y += ((0.20 + enterOffsetY + progressLift + (verticalFloatOn ? (Math.sin(t * 0.55 + seed) * 0.046 + Math.sin(t * 1.35 + seed) * 0.012) * previewMotionBlend : 0)) - mesh.position.y) * emilyFrameBlend((enterDir ? 0.115 : 0.080), dt);
          mesh.position.z += ((1.48 - Math.abs(enterDir) * 0.045 * (1 - a) + (verticalFloatOn ? Math.cos(t * 0.48 + seed) * 0.070 * previewMotionBlend : 0)) - mesh.position.z) * emilyFrameBlend(0.090, dt);
        }
        var rootRotationTarget = (Math.sin(t * 0.34 + seed) * (style === 'smooth' ? 0.006 : (style === 'float' ? 0.026 : 0.018)) + textJitterX * 0.18 + glitchCameraDrive * glitchAmount * 0.014) * previewMotionBlend;
        mesh.rotation.z = previewMotionBlend < 1 ? mesh.rotation.z + (rootRotationTarget - mesh.rotation.z) * emilyFrameBlend(0.18, dt) : rootRotationTarget;
      }
      if (data.sparks && data.sparkMat) data.sparks.visible = fx.lyricGlowParticles || getLyricSparkOpacity(data) > 0.015;
      if (data.sparks && data.sparks.visible && data.basePositions) {
        var pos = data.sparks.geometry.attributes.position;
        var arr = pos.array, base = data.basePositions;
        data.sparks.rotation.z += ((fx.lyricGlowParticles ? 0.0009 : 0.00025) + stageLyrics.beatGlow * 0.0007) * (dt * 60);
        data.sparks.rotation.x = Math.sin(t * 0.12 + seed) * 0.012;
        for (var si = 0; si < arr.length / 3; si++) {
          var s = si * 12.989 + seed;
          var particleBeat = fx.lyricGlowParticles ? stageLyrics.beatGlow : 0;
          var dustBreath = fx.lyricGlowParticles ? (0.62 + 0.38 * Math.sin(t * (0.32 + (si % 7) * 0.025) + s)) : 0.18;
          var drift = fx.lyricGlowParticles ? 1 : 0.30;
          arr[si * 3] = base[si * 3] + Math.sin(t * (0.18 + (si % 5) * 0.025) + s) * (0.045 + bass * 0.030 + particleBeat * 0.052) * drift + Math.cos(t * 0.11 + s) * 0.018 * dustBreath;
          arr[si * 3 + 1] = base[si * 3 + 1] + Math.cos(t * (0.16 + (si % 6) * 0.024) + s) * (0.042 + mid * 0.026 + particleBeat * 0.046) * drift + Math.sin(t * 0.13 + s) * 0.016 * dustBreath;
          arr[si * 3 + 2] = base[si * 3 + 2] + Math.sin(t * (0.24 + (si % 4) * 0.035) + s) * (0.036 + particleBeat * 0.028) * drift;
        }
        pos.needsUpdate = true;
      }
      return true;
    }
    opacity = holdingForLyricReveal
      ? clampRange(Number(data.globalOpacity) || shelfDetailLyricProfile.opacity, 0, 1)
      : (1 - a) * 0.72 * shelfDetailLyricProfile.outgoing;
    if (data.textMat) data.textMat.uniforms.uOpacity.value = opacity;
    if (data.readabilityMat) data.readabilityMat.opacity = opacity * (shelfDetailOpen ? shelfDetailLyricProfile.readability : 0.58);
    if (data.contextMat) data.contextMat.opacity = opacity * (shelfDetailOpen ? shelfDetailLyricProfile.readability * 0.72 : clampRange(0.46 + lyricContextOpacityValue() * 0.26, 0.54, 0.76));
    updateLyricRowLayers(data, {
      opacity: opacity,
      readability: shelfDetailOpen ? shelfDetailLyricProfile.readability : 0.58,
      contextIntro: 1,
      shownProgress: shownProgress,
      contextDrift: lyricMotion.contextDrift * 0.42,
      style: style,
      time: t,
      seed: seed,
      jitterX: textJitterX,
      jitterY: textJitterY,
      glitchPulse: glitchPulse,
      targetIndex: data.trackTargetIndex,
      renderBase: stageLyricRenderBase,
      qualityRootPriority: isCurrent ? 0 : 1000,
      deltaTime: dt,
      previewMotionLock: previewMotionLock,
      motionBlend: previewMotionBlend,
      ease: 0.22
    });
    if (data.textMat && data.textMat.uniforms.uSolar) data.textMat.uniforms.uSolar.value *= Math.pow(shelfDetailOpen ? 0.72 : 0.86, emilyFrameScale(dt));
    if (data.glowMat) data.glowMat.opacity = (!data.suppressStaticGlow && lyricGlowStrength > 0) ? (shelfDetailOpen ? Math.min(shelfDetailLyricProfile.glowCap * 0.40, opacity * 0.05 * lyricGlowStrength) : opacity * 0.08 * lyricGlowStrength) : 0;
    if (data.sparkMat) {
      var outgoingSpark = lyricGlowStrength > 0 && fx.lyricGlowParticles && !shelfDetailOpen ? Math.max(opacity * 0.24 * lyricGlowStrength, (1 - a) * 0.18 * lyricGlowStrength) : 0;
      setLyricSparkOpacity(data, outgoingSpark);
      setLyricSparkSize(data, 0.046 + (1 - a) * 0.020);
    }
    if (data.sunMat) data.sunMat.opacity = (!data.suppressStaticGlow && lyricGlowStrength > 0 && !shelfDetailOpen) ? opacity * 0.08 * lyricGlowStrength : 0;
    if (previewMotionLock) {
      mesh.position.set(
        Number(mesh.userData.progressPreviewHoldX) || 0,
        Number(mesh.userData.progressPreviewHoldY) || 0,
        Number(mesh.userData.progressPreviewHoldZ) || 0
      );
      mesh.scale.setScalar(Number(mesh.userData.progressPreviewHoldScale) || 1);
      mesh.rotation.z = Number(mesh.userData.progressPreviewHoldRotationZ) || 0;
      return true;
    }
    if (holdingForLyricReveal) return true;
    if (singleLineSwap) {
      mesh.position.z -= dt * 0.26;
      mesh.position.y += dt * 0.08;
      mesh.scale.setScalar(0.98 - a * 0.06);
      return a < 1;
    }
    if (!isFinite(mesh.userData.exitStartY)) mesh.userData.exitStartY = mesh.position.y;
    if (!isFinite(mesh.userData.exitStartZ)) mesh.userData.exitStartZ = mesh.position.z;
    var exitDir = mesh.userData.exitDirection || 0;
    mesh.position.y += ((mesh.userData.exitStartY + exitDir * lineStepWorld * 1.02 * a + 0.050 * a) - mesh.position.y) * emilyFrameBlend((lyricMotion.style === 'quick' ? 0.24 : 0.18), dt);
    mesh.position.z += ((mesh.userData.exitStartZ - 0.24 * a) - mesh.position.z) * emilyFrameBlend(0.16, dt);
    mesh.scale.setScalar(0.98 - a * 0.06);
    return a < 1;
  }
  tickMesh(stageLyrics.current, true);
  for (var i = stageLyrics.outgoing.length - 1; i >= 0; i--) {
    if (!tickMesh(stageLyrics.outgoing[i], false)) {
      disposeLyricMesh(stageLyrics.outgoing[i]);
      stageLyrics.outgoing.splice(i, 1);
    }
  }
  if (typeof finalizeLyricQualitySelectionFrame === 'function') finalizeLyricQualitySelectionFrame();
}

var lyricKaraokeMeasureCanvas = null;
function lyricKaraokeMeasureContext() {
  if (!lyricKaraokeMeasureCanvas) lyricKaraokeMeasureCanvas = document.createElement('canvas');
  return lyricKaraokeMeasureCanvas.getContext('2d');
}
function lyricKaraokeMetricsKey(line) {
  return [
    line && line.text || '',
    line && line.words && line.words.length || 0,
    normalizeLyricFontKey(fx && fx.lyricFont),
    Math.round(lyricFontWeightValue()),
    Math.round((Number(fx && fx.lyricLetterSpacing) || 0) * 10000)
  ].join('|');
}
function lyricKaraokeWordRanges(line) {
  if (!line || !line.words || !line.words.length || !line.text) return null;
  var key = lyricKaraokeMetricsKey(line);
  if (line._karaokeMetricKey === key && Array.isArray(line._karaokeWordRanges)) return line._karaokeWordRanges;
  var ctx = lyricKaraokeMeasureContext();
  var text = String(line.text || '');
  var fontSize = 128;
  var fullWidth = Math.max(1, lyricMeasureTextAtSize(ctx, text, fontSize, lyricFontWeightValue()));
  var ranges = line.words.map(function (w) {
    var c0 = Math.max(0, Math.min(text.length, Math.floor(Number(w.c0) || 0)));
    var c1 = Math.max(c0, Math.min(text.length, Math.ceil(Number(w.c1) || c0)));
    var p0 = lyricMeasureTextAtSize(ctx, text.slice(0, c0), fontSize, lyricFontWeightValue()) / fullWidth;
    var p1 = lyricMeasureTextAtSize(ctx, text.slice(0, c1), fontSize, lyricFontWeightValue()) / fullWidth;
    if (!isFinite(p0)) p0 = c0 / Math.max(1, line.charCount || text.length);
    if (!isFinite(p1)) p1 = c1 / Math.max(1, line.charCount || text.length);
    return {
      p0: clampRange(p0, 0, 1),
      p1: clampRange(Math.max(p1, p0), 0, 1)
    };
  });
  line._karaokeMetricKey = key;
  line._karaokeWordRanges = ranges;
  return ranges;
}
function lyricLineHasNativeKaraoke(line) {
  return !!(line && Array.isArray(line.words) && line.words.length && Number(line.charCount) > 0);
}
function getLyricLineProgress(line, nextLine, now) {
  if (!line) return 0;
  if (lyricLineHasNativeKaraoke(line)) {
    now = Math.max(0, Number(now) || 0);
    var ranges = lyricKaraokeWordRanges(line);
    var lastP = 0;
    for (var i = 0; i < line.words.length; i++) {
      var w = line.words[i];
      var ws = w.t;
      var we = w.t + Math.max(0.08, w.d || 0.24);
      if (now < ws) return lastP;
      var local = now >= we ? 1 : (now - ws) / Math.max(0.08, we - ws);
      local = Math.max(0, Math.min(1, local));
      var range = ranges && ranges[i] || null;
      var p0 = range ? range.p0 : ((w.c0 || 0) / line.charCount);
      var p1 = range ? range.p1 : ((w.c1 || 0) / line.charCount);
      var p = p0 + (p1 - p0) * local;
      lastP = Math.max(lastP, p);
      if (now < we) return lastP;
    }
    return 1;
  }
  now += 0.020;
  var nextT = nextLine && nextLine.t > line.t ? nextLine.t : Math.min((audio && audio.duration) || now + 4, line.t + (line.duration || 4.8));
  var span = Math.max(0.75, nextT - line.t);
  var prog = Math.max(0, Math.min(1, (now - line.t) / span));
  return prog * prog * (3 - 2 * prog);
}

function lyricLineDisplayTextAt(index) {
  var line = lyricsLines && lyricsLines[index];
  return normalizeStageLyricText(line && line.text);
}
function lyricLineTranslationTextAt(index) {
  var line = lyricsLines && lyricsLines[index];
  return normalizeLyricTranslationText(line && line.translation);
}
function stageLyricContextEntry(index, currentIndex) {
  var line = lyricsLines && lyricsLines[index];
  var text = lyricLineDisplayTextAt(index);
  if (!text) return null;
  var delta = index - currentIndex;
  var abs = Math.abs(delta);
  var translation = normalizeLyricTranslationText(line && line.translation);
  if (delta === 0) return { text: text, role: 'current', alpha: 1, scale: 1, translation: translation, lineIndex: index, virtualIndex: lyricPrimaryVirtualIndex(index) };
  var mode = normalizeLyricDisplayMode(fx && fx.lyricDisplayMode);
  var contextOpacity = lyricContextOpacityValue();
  var nearAlpha = mode === 'cinema' ? contextOpacity : contextOpacity * 0.92;
  var farAlpha = mode === 'cinema' ? contextOpacity * 0.64 : contextOpacity * 0.52;
  var nearScale = mode === 'cinema' ? 0.90 : 0.88;
  var farScale = mode === 'cinema' ? 0.82 : 0.78;
  return {
    text: text,
    role: delta < 0 ? 'prev' : 'next',
    alpha: clampRange(abs > 1 ? farAlpha : nearAlpha, 0.18, 0.92),
    scale: abs > 1 ? farScale : nearScale,
    translation: translation,
    lineIndex: index,
    virtualIndex: lyricPrimaryVirtualIndex(index)
  };
}
function makeStageLyricTranslationEntry(entry, isCurrent) {
  var text = normalizeLyricTranslationText(entry && entry.translation);
  if (!text) return null;
  var parentRole = entry.role || 'context';
  var scale = lyricTranslationScaleValue();
  var parentIndex = entry && entry.lineIndex != null
    ? Number(entry.lineIndex)
    : (entry && entry.parentIndex != null
      ? Number(entry.parentIndex)
      : (entry && entry.virtualIndex != null ? Number(entry.virtualIndex) : 0));
  var baseAlpha = entry.alpha == null ? (isCurrent ? 1 : 0.58) : entry.alpha;
  return {
    text: text,
    role: 'translation',
    parentRole: parentRole,
    translationLine: true,
    alpha: isCurrent ? clampRange(lyricTranslationOpacityValue() + 0.08, 0.48, 1) : clampRange(baseAlpha * 0.62, 0.24, 0.60),
    scale: isCurrent ? clampRange(scale * 1.08, 0.70, 1.12) : clampRange(scale * 0.92, 0.50, 0.96),
    weight: 650,
    lineOffset: 0,
    parentIndex: parentIndex,
    lineIndex: entry && entry.lineIndex != null ? Number(entry.lineIndex) : undefined,
    virtualIndex: lyricTranslationVirtualIndex(parentIndex)
  };
}
function applyLyricTranslationModeToEntries(entries, activeLine, maxRowsOverride) {
  entries = Array.isArray(entries) ? entries : [];
  activeLine = Math.max(0, Math.min(entries.length - 1, activeLine || 0));
  var mode = normalizeLyricTranslationMode(fx && fx.lyricTranslationMode);
  if (mode === 'off' || !entries.length) return { entries: entries, activeLine: activeLine };
  var activeEntry = entries[activeLine];
  var activeTranslation = makeStageLyricTranslationEntry(activeEntry, true);
  if (!activeTranslation) return { entries: entries, activeLine: activeLine };
  if (mode === 'dual') {
    if (entries.length <= 1) return { entries: [activeEntry, activeTranslation], activeLine: 0 };
    var dualOut = [];
    var dualActiveLine = 0;
    for (var di = 0; di < entries.length; di++) {
      var dualEntry = entries[di];
      if (di === activeLine) dualActiveLine = dualOut.length;
      dualOut.push(dualEntry);
      if (di === activeLine) {
        dualOut.push(activeTranslation);
      } else if (di === activeLine + 1) {
        var nextTranslation = makeStageLyricTranslationEntry(dualEntry, false);
        if (nextTranslation) dualOut.push(nextTranslation);
      }
    }
    return { entries: dualOut, activeLine: dualActiveLine };
  }
  var out = [];
  var nextActiveLine = 0;
  var maxRows = Math.max(1, Math.round(Number(maxRowsOverride) || 10));
  for (var i = 0; i < entries.length; i++) {
    var entry = entries[i];
    if (out.length >= maxRows) break;
    if (i === activeLine) nextActiveLine = out.length;
    out.push(entry);
    var shouldTranslate = i === activeLine || mode === 'multi';
    if (shouldTranslate && out.length < maxRows) {
      var tr = makeStageLyricTranslationEntry(entry, i === activeLine);
      if (tr) out.push(tr);
    }
  }
  return { entries: out.length ? out : entries, activeLine: nextActiveLine };
}
function applyLyricTranslationModeToTrackEntries(entries, activeLine, maxRowsOverride) {
  entries = Array.isArray(entries) ? entries : [];
  activeLine = Math.max(0, Math.min(entries.length - 1, activeLine || 0));
  var mode = normalizeLyricTranslationMode(fx && fx.lyricTranslationMode);
  if (mode === 'off' || !entries.length) return { entries: entries, activeLine: activeLine };
  var maxRows = Math.max(1, Math.round(Number(maxRowsOverride) || 24));
  var out = [];
  var nextActiveLine = 0;
  for (var i = 0; i < entries.length && out.length < maxRows; i++) {
    var entry = entries[i];
    var isCurrentEntry = i === activeLine;
    if (isCurrentEntry) nextActiveLine = out.length;
    var rowEntry = isCurrentEntry
      ? cloneStageLyricEntryForLayer(entry, { role: 'current', alpha: 1, scale: 1 })
      : entry;
    out.push(rowEntry);
    var shouldTranslate = mode !== 'off';
    if (shouldTranslate && out.length < maxRows) {
      var tr = makeStageLyricTranslationEntry(rowEntry, isCurrentEntry);
      if (tr) out.push(tr);
    }
  }
  return { entries: out.length ? out : entries, activeLine: nextActiveLine };
}
function stageLyricTrackKeyForMode(mode) {
  mode = normalizeLyricDisplayMode(mode);
  var first = lyricsLines && lyricsLines[0];
  var last = lyricsLines && lyricsLines.length ? lyricsLines[lyricsLines.length - 1] : null;
  var song = Array.isArray(playQueue) && currentIdx >= 0 && playQueue[currentIdx] ? playQueue[currentIdx] : null;
  var songKey = song ? (typeof songProviderKey === 'function' ? songProviderKey(song) : String(song.id || song.mid || song.name || '')) : '';
  return [
    'track',
    songKey,
    stageLyricTrackGeneration,
    mode,
    normalizeLyricTranslationMode(fx && fx.lyricTranslationMode),
    lyricDisplayLineCountForMode(mode),
    Math.round(lyricContextOpacityValue() * 100),
    Math.round(lyricTranslationGapValue() * 100),
    Math.round(lyricTranslationScaleValue() * 100),
    Math.round(lyricTranslationOpacityValue() * 100),
    lyricsLines ? lyricsLines.length : 0,
    first ? Math.round((first.t || 0) * 1000) : 0,
    last ? Math.round((last.t || 0) * 1000) : 0,
    first ? normalizeStageLyricText(first.text).slice(0, 16) : '',
    last ? normalizeStageLyricText(last.text).slice(0, 16) : '',
    lyricsTranslationLines ? lyricsTranslationLines.length : 0,
    first ? normalizeLyricTranslationText(first.translation).slice(0, 16) : '',
    last ? normalizeLyricTranslationText(last.translation).slice(0, 16) : ''
  ].join('|');
}
var stageLyricTrackCache = { key: '', entries: null, lineMap: null, start: 0, end: -1 };
function stageLyricTrackBaseEntry(index) {
  var line = lyricsLines && lyricsLines[index];
  var text = lyricLineDisplayTextAt(index);
  if (!text) return null;
  return {
    text: text,
    role: 'context',
    alpha: clampRange(lyricContextOpacityValue(), 0.18, 0.92),
    scale: 0.88,
    translation: normalizeLyricTranslationText(line && line.translation),
    lineIndex: index,
    virtualIndex: lyricPrimaryVirtualIndex(index)
  };
}
function lyricMeshTrackWindow(index, mode, options) {
  options = options || {};
  var last = lyricsLines && lyricsLines.length ? lyricsLines.length - 1 : -1;
  if (last < 0) return { start: 0, end: -1 };
  var idx = Math.max(0, Math.min(last, Math.round(Number(index) || 0)));
  mode = normalizeLyricDisplayMode(mode);
  var lineCount = lyricDisplayLineCountForMode(mode);
  var translationMode = normalizeLyricTranslationMode(fx && fx.lyricTranslationMode);
  var hasTranslations = translationMode !== 'off';
  var total = last + 1;
  var lightweightTrack = !!options.lightweightTrack;
  if (lightweightTrack) {
    var denseMultiLine = mode !== 'single' || translationMode === 'multi' || translationMode === 'dual';
    var lightFullTrackLimit = hasTranslations ? (denseMultiLine ? 6 : 10) : (denseMultiLine ? 10 : 14);
    if (total <= lightFullTrackLimit) return { start: 0, end: last, lightweight: true };
    var lightPageSize = Math.ceil(lineCount * (hasTranslations ? (denseMultiLine ? 0.88 : 1.22) : (denseMultiLine ? 0.96 : 1.12))) + (hasTranslations ? (denseMultiLine ? 4 : 5) : (denseMultiLine ? 5 : 6));
    if (mode === 'cinema' || mode === 'custom') lightPageSize += Math.ceil(lineCount * 0.30);
    var lightMin = denseMultiLine ? Math.max(lineCount + 2, hasTranslations ? 8 : 9) : (hasTranslations ? 9 : 10);
    var lightMax = denseMultiLine ? Math.max(lightMin, hasTranslations ? lineCount + 4 : lineCount + 6) : (hasTranslations ? 18 : 24);
    lightPageSize = Math.max(lightMin, Math.min(total, lightPageSize));
    lightPageSize = Math.min(lightPageSize, lightMax);
    var lightOverlap = Math.max(2, Math.ceil(lineCount * (hasTranslations ? (denseMultiLine ? 0.30 : 0.45) : (denseMultiLine ? 0.26 : 0.35))) + 2);
    lightOverlap = Math.min(Math.floor(lightPageSize * 0.30), lightOverlap);
    var lightStep = Math.max(5, lightPageSize - lightOverlap);
    var lightStart = Math.floor(idx / lightStep) * lightStep - lightOverlap;
    lightStart = Math.max(0, lightStart);
    var lightEnd = Math.min(last, lightStart + lightPageSize - 1);
    if (lightEnd - lightStart + 1 < lightPageSize && lightStart > 0) lightStart = Math.max(0, lightEnd - lightPageSize + 1);
    return { start: lightStart, end: lightEnd, lightweight: true };
  }
  var denseFullMultiLine = mode !== 'single' || translationMode === 'multi' || translationMode === 'dual';
  var fullTrackLimit = hasTranslations ? (denseFullMultiLine ? 180 : 220) : (denseFullMultiLine ? 260 : 320);
  if (total <= fullTrackLimit) return { start: 0, end: last };
  var pageSize = hasTranslations ? (denseFullMultiLine ? 180 : 152) : (denseFullMultiLine ? 260 : 216);
  if (mode === 'cinema' || mode === 'custom') pageSize += Math.ceil(lineCount * 2.2);
  pageSize = Math.max(pageSize, Math.ceil(lineCount * (hasTranslations ? 7.2 : 6.2)) + (hasTranslations ? 42 : 52));
  pageSize = Math.max(denseFullMultiLine ? 160 : 96, Math.min(total, pageSize));
  var overlap = Math.max(denseFullMultiLine ? 64 : 36, Math.ceil(lineCount * (hasTranslations ? 3.4 : 2.8)) + 22);
  overlap = Math.min(Math.floor(pageSize * 0.58), overlap);
  var step = Math.max(48, pageSize - overlap);
  var start = Math.floor(idx / step) * step - overlap;
  start = Math.max(0, start);
  var end = Math.min(last, start + pageSize - 1);
  if (end - start + 1 < pageSize && start > 0) start = Math.max(0, end - pageSize + 1);
  return { start: start, end: end };
}
function buildStageLyricMeshTrackEntries(index, mode, options) {
  mode = normalizeLyricDisplayMode(mode);
  if (!lyricsLines || !lyricsLines.length || index < 0) return { entries: [], activeLine: 0, start: 0, end: -1 };
  var windowInfo = lyricMeshTrackWindow(index, mode, options);
  var start = windowInfo.start;
  var end = windowInfo.end;
  var entries = [];
  var activeLine = 0;
  for (var i = start; i <= end; i++) {
    var entry = stageLyricTrackBaseEntry(i);
    if (!entry) continue;
    if (i === index) activeLine = entries.length;
    entries.push(entry);
  }
  if (!entries.length) return { entries: [], activeLine: 0, start: start, end: end };
  var translated = applyLyricTranslationModeToTrackEntries(entries, activeLine, entries.length * 2 + 2);
  var lineMap = {};
  for (var ri = 0; ri < translated.entries.length; ri++) {
    var row = translated.entries[ri];
    if (row && !row.translationLine && row.lineIndex != null && isFinite(Number(row.lineIndex))) lineMap[Number(row.lineIndex)] = ri;
  }
  return {
    entries: translated.entries,
    activeLine: isFinite(Number(lineMap[Math.max(0, Math.round(Number(index) || 0))])) ? Number(lineMap[Math.max(0, Math.round(Number(index) || 0))]) : translated.activeLine,
    start: start,
    end: end,
    lightweight: !!windowInfo.lightweight
  };
}
function lyricBufferedTrackWindow(index, mode) {
  var last = lyricsLines && lyricsLines.length ? lyricsLines.length - 1 : -1;
  if (last < 0) return { start: 0, end: -1 };
  // The steady multi-line path must be one mesh for the entire song.  The
  // lightweight first paint is still allowed to use a small page, but once
  // this cooperative build takes over, changing lyric lines must only move
  // the existing scroll target rather than swapping in a new page.
  return { start: 0, end: last };
}
function buildStageLyricTrackEntries(index, mode) {
  mode = normalizeLyricDisplayMode(mode);
  if (!lyricsLines || !lyricsLines.length || index < 0) return { entries: [], activeLine: 0, start: 0, end: -1 };
  var windowInfo = lyricBufferedTrackWindow(index, mode);
  var cacheKey = stageLyricTrackKeyForMode(mode) + '|win=' + windowInfo.start + '-' + windowInfo.end;
  if (stageLyricTrackCache && stageLyricTrackCache.key === cacheKey && Array.isArray(stageLyricTrackCache.entries)) {
    var cachedLine = stageLyricTrackCache.lineMap && stageLyricTrackCache.lineMap[Math.max(0, Math.round(Number(index) || 0))];
    return {
      entries: stageLyricTrackCache.entries,
      activeLine: isFinite(Number(cachedLine)) ? Number(cachedLine) : 0,
      start: stageLyricTrackCache.start,
      end: stageLyricTrackCache.end,
      lightweight: !!stageLyricTrackCache.lightweight
    };
  }
  var start = windowInfo.start;
  var end = windowInfo.end;
  var entries = [];
  var activeLine = 0;
  for (var i = start; i <= end; i++) {
    var entry = stageLyricTrackBaseEntry(i);
    if (!entry) continue;
    if (i === index) activeLine = entries.length;
    entries.push(entry);
  }
  if (!entries.length) return { entries: [], activeLine: 0, start: start, end: end };
  var translated = applyLyricTranslationModeToTrackEntries(entries, activeLine, entries.length * 2 + 2);
  var lineMap = {};
  for (var ri = 0; ri < translated.entries.length; ri++) {
    var row = translated.entries[ri];
    if (row && !row.translationLine && row.lineIndex != null && isFinite(Number(row.lineIndex))) lineMap[Number(row.lineIndex)] = ri;
  }
  stageLyricTrackCache = { key: cacheKey, entries: translated.entries, lineMap: lineMap, start: start, end: end, lightweight: false };
  return {
    entries: translated.entries,
    activeLine: isFinite(Number(lineMap[Math.max(0, Math.round(Number(index) || 0))])) ? Number(lineMap[Math.max(0, Math.round(Number(index) || 0))]) : translated.activeLine,
    start: start,
    end: end,
    lightweight: false
  };
}
function buildStageLyricDisplayPayload(index, options) {
  options = options || {};
  var mode = normalizeLyricDisplayMode(fx && fx.lyricDisplayMode);
  var current = stageLyricContextEntry(index, index);
  if (!current) return null;
  if (mode === 'single') {
    var singleTrack = stageLyricSingleLineTrackStub(index);
    var singleTranslated = applyLyricTranslationModeToEntries([current], 0);
    return {
      mode: mode,
      key: 'single|' + index + '|' + singleTranslated.entries.map(function (entry) { return entry.role + ':' + entry.text; }).join('\n'),
      activeLine: singleTranslated.activeLine,
      entries: singleTranslated.entries,
      trackIndex: index,
      trackKey: '',
      trackEntries: singleTrack.entries,
      trackStart: singleTrack.start,
      trackEnd: singleTrack.end,
      trackLightweight: false
    };
  }
  var track = options.lightweightTrack
    ? buildStageLyricMeshTrackEntries(index, mode, options)
    : buildStageLyricTrackEntries(index, mode);
  var offsets = lyricDisplayOffsetsForMode(mode);
  var entries = [];
  var activeLine = 0;
  for (var i = 0; i < offsets.length; i++) {
    var offset = offsets[i];
    var entry = stageLyricContextEntry(index + offset, index);
    if (!entry) continue;
    if (offset === 0) activeLine = entries.length;
    entries.push(entry);
  }
  if (mode === 'dual' && entries.length < 2) {
    var prev = stageLyricContextEntry(index - 1, index);
    if (prev) {
      entries.unshift(prev);
      activeLine += 1;
    }
  }
  if (!entries.length) entries = [current];
  activeLine = Math.max(0, Math.min(entries.length - 1, activeLine));
  var translated = applyLyricTranslationModeToEntries(entries, activeLine, entries.length * 2 + 2);
  entries = translated.entries;
  activeLine = translated.activeLine;
  return {
    mode: mode,
    key: mode + '|' + index + '|' + activeLine + '|' + entries.map(function (entry) { return entry.role + ':' + entry.text; }).join('\n'),
    activeLine: activeLine,
    entries: entries,
    trackIndex: index,
    trackKey: stageLyricTrackKeyForMode(mode),
    trackEntries: track.entries,
    trackStart: track.start,
    trackEnd: track.end,
    trackLightweight: !!track.lightweight
  };
}
function buildStageLyricPlaybackPayload(index) {
  var needsFirstLineTakeover = stageLyrics && stageLyrics.currentIdx < 0;
  var multiLineWarmup = stageLyricMultiLineWarmupLoad();
  var shouldStartLightweight = needsFirstLineTakeover && multiLineWarmup;
  if (multiLineWarmup) {
    var currentData = stageLyrics && stageLyrics.current && stageLyrics.current.userData && stageLyrics.current.userData.lyric;
    var currentIsLightweight = !!(currentData && currentData.trackLightweight);
    var lightweightPayload = buildStageLyricDisplayPayload(index, { lightweightTrack: true });
    if (needsFirstLineTakeover && (shouldStartLightweight || stageLyricPrewarmCanServePayload(lightweightPayload))) return lightweightPayload;
    if (currentIsLightweight && lightweightPayload && stageLyricMeshCanServePayload(stageLyrics.current, lightweightPayload)) return lightweightPayload;
    var fullPayload = buildStageLyricDisplayPayload(index);
    if (currentIsLightweight && fullPayload && !stageLyricPrewarmCanServePayload(fullPayload) && lightweightPayload) return lightweightPayload;
    return fullPayload;
  }
  return buildStageLyricDisplayPayload(index);
}

function findStageLyricIndexAtTime(t) {
  if (!lyricsLines || !lyricsLines.length) return -1;
  var target = (Number(t) || 0) + 0.05;
  var lo = 0;
  var hi = lyricsLines.length - 1;
  var ans = -1;
  while (lo <= hi) {
    var mid = (lo + hi) >> 1;
    var lineTime = Number(lyricsLines[mid] && lyricsLines[mid].t) || 0;
    if (lineTime <= target) {
      ans = mid;
      lo = mid + 1;
    } else {
      hi = mid - 1;
    }
  }
  return ans;
}

function retireCurrentStageLyricForIdle() {
  if (stageLyrics.current) {
    stageLyrics.current.userData.state = 'out';
    stageLyrics.current.userData.age = 0;
    stageLyrics.outgoing.push(stageLyrics.current);
    stageLyrics.current = null;
    stageLyrics.currentIdx = -1;
    stageLyrics.currentText = '';
    stageLyrics.currentDisplayKey = '';
    stageLyrics.currentPayload = null;
  }
}

function resetStageLyricResumeFrameGates() {
  var now = stageLyricNowMs();
  if (typeof resetFrameGate === 'function' && typeof mainFrameGates !== 'undefined' && mainFrameGates) {
    resetFrameGate(mainFrameGates.lyricsParticles, now);
    resetFrameGate(mainFrameGates.stageLyrics, now);
  }
}

function markStageLyricsPlaybackResume(reason) {
  reason = reason || 'playback-resume';
  stageLyricTrackSwitchBootstrapUntil = 0;
  if (stageLyrics.current && stageLyrics.current.userData) {
    stageLyrics.current.userData.state = 'in';
    stageLyrics.current.userData.age = Math.max(Number(stageLyrics.current.userData.age) || 0, 0.18);
  }
  stageLyrics.lastPlaybackResumeReason = reason;
  var canResumeWithoutWarmup = stageLyricCurrentCanResumeWithoutWarmup();
  var currentIsLightweight = stageLyricCurrentUsesLightweightTrack();
  var now = stageLyricNowMs();
  var idx = stageLyrics && stageLyrics.currentIdx >= 0 ? stageLyrics.currentIdx : chooseStageLyricPrewarmIndex();
  var repeatedResume = idx >= 0 && idx === stageLyricResumeWarmupLastIndex && now - stageLyricResumeWarmupLastAt < 760;
  stageLyricResumeWarmupLastAt = now;
  stageLyricResumeWarmupLastIndex = idx;
  if (canResumeWithoutWarmup) {
    resetStageLyricResumeFrameGates();
    return;
  }
  if (currentIsLightweight) {
    stageLyricResumeUpgradeDeferUntil = Math.max(Number(stageLyricResumeUpgradeDeferUntil) || 0, now + 520);
    if (!repeatedResume) requestStageLyricLightweightUpgrade(reason, 520);
  } else if (!repeatedResume) {
    ensureStageLyricPlaybackWarmup(reason, 96);
  }
  scheduleStageLyricSingleLineBootstrapPrewarm(reason || 'playback-resume', 24);
  resetStageLyricResumeFrameGates();
}

function tickLyricsParticles() {
  if (!fx.particleLyrics) {
    if (stageLyrics.current || stageLyrics.currentText || (stageLyrics.outgoing && stageLyrics.outgoing.length)) clearStageLyrics();
    return;
  }
  var previewingSeek = stageLyricProgressPreviewActive();
  var holdLyricsOnPause = !fx || fx.lyricPauseHold !== false;
  var pausedWithTrack = !!(holdLyricsOnPause && audio && audio.src && audio.paused && !audio.ended && lyricsLines && lyricsLines.length);
  if (!audio || !lyricsLines.length || (audio && audio.ended)) {
    retireCurrentStageLyricForIdle();
    return;
  }
  if (!playing && !previewingSeek) {
    if (pausedWithTrack) {
      if (stageLyrics.current && stageLyrics.current.userData) {
        stageLyrics.current.userData.state = 'in';
        stageLyrics.current.userData.age = Math.max(Number(stageLyrics.current.userData.age) || 0, 0.18);
      }
      return;
    }
    retireCurrentStageLyricForIdle();
    return;
  }
  var t = stageLyricPlaybackSeconds();
  var lyricT = typeof getAdjustedLyricPlaybackTime === 'function' ? getAdjustedLyricPlaybackTime(t) : t;
  var newIdx = findStageLyricIndexAtTime(lyricT);
  if (newIdx < 0) {
    var introText = currentLyricFallbackText();
    if (!introText) {
      clearStageLyrics();
      return;
    }
    if (stageLyrics.currentIdx !== -2 || stageLyrics.currentText !== introText) {
      stageLyrics.currentIdx = -2;
      stageLyrics.transitionLineStep = 0;
      if (previewingSeek && stageLyrics.current) {
        if (lyricsLines && lyricsLines.length) {
          requestStageLyricWarmup('intro-first-line', 100);
          scheduleStageLyricPrewarmForIndex(0, 'intro-first-line', 24);
        }
        return;
      }
      showStageLine(introText);
      if (lyricsLines && lyricsLines.length) {
        requestStageLyricWarmup('intro-first-line', 140);
        scheduleStageLyricPrewarmForIndex(0, 'intro-first-line', 24);
        if (typeof scheduleStageLyricFullTrackWarmup === 'function') scheduleStageLyricFullTrackWarmup('track-ready', 180);
      }
    }
    if (stageLyrics.current) {
      var firstLine = lyricsLines[0];
      var introEnd = firstLine && firstLine.t > 0 ? firstLine.t : Math.min((audio && audio.duration) || 4.8, 4.8);
      var introLine = { t: 0, text: introText, duration: Math.max(0.8, introEnd), charCount: Math.max(1, introText.length), fallback: true };
      updateLyricMeshProgress(stageLyrics.current, getLyricLineProgress(introLine, null, lyricT));
    }
    return;
  }
  if ((stageLyrics.currentIdx < 0 || !stageLyrics.current) && stageLyricWarmupPending()) {
    return;
  }
  var displayPayload = null;
  if (newIdx === stageLyrics.currentIdx && stageLyrics.current && stageLyrics.currentPayload) {
    displayPayload = stageLyrics.currentPayload;
    upgradeCurrentStageLyricFromPreparedTrack('same-line-upgrade');
  } else {
    displayPayload = buildStageLyricPlaybackPayload(newIdx);
  }
  if (!displayPayload) {
    clearStageLyrics();
    return;
  }
  var displayedNewLine = false;
  if (newIdx !== stageLyrics.currentIdx || stageLyrics.currentDisplayKey !== displayPayload.key) {
    stageLyrics.transitionLineStep = stageLyrics.currentIdx >= 0 && newIdx >= 0
      ? clampRange(newIdx - stageLyrics.currentIdx, -2, 2)
      : 0;
    var displayed = showStageLine(displayPayload, false, { noSyncBuild: true });
    if (!displayed && displayPayload && !displayPayload.trackLightweight && stageLyricMultiLineWarmupLoad()) {
      requestStageLyricDemandPrewarm(displayPayload);
      var lightweightFallback = buildStageLyricDisplayPayload(newIdx, { lightweightTrack: true });
      if (lightweightFallback) {
        displayed = showStageLine(lightweightFallback, false, { noSyncBuild: true });
        if (displayed) {
          displayPayload = lightweightFallback;
          if (typeof scheduleStageLyricFullTrackWarmup === 'function') scheduleStageLyricFullTrackWarmup('lightweight-upgrade', 96);
        }
      }
    }
    if (!displayed) {
      requestStageLyricDemandPrewarm(displayPayload);
      return;
    }
    if (displayPayload.trackLightweight && typeof scheduleStageLyricFullTrackWarmup === 'function') {
      scheduleStageLyricFullTrackWarmup('lightweight-upgrade', 96);
    }
    stageLyrics.currentIdx = newIdx;
    displayedNewLine = true;
  }
  if (stageLyrics.current) {
    var curLine = lyricsLines[newIdx] || { t: lyricT };
    var nextLine = lyricsLines[newIdx + 1];
    var progress = getLyricLineProgress(curLine, nextLine, lyricT);
    updateLyricMeshProgress(stageLyrics.current, progress, { nativeKaraoke: lyricLineHasNativeKaraoke(curLine) });
    if (stageLyricPayloadIsSingleLine(displayPayload) && (displayedNewLine || progress > 0.35)) {
      scheduleStageLyricSingleLineNextPrewarm(newIdx, lyricT, displayedNewLine ? 'single-line-next' : 'single-line-tail');
    }
  }
}

function disposeLyricsParticles() {
  clearStageLyrics();
  if (stageLyrics.starRiver) {
    if (stageLyrics.starRiver.parent) stageLyrics.starRiver.parent.remove(stageLyrics.starRiver);
    if (stageLyrics.starRiver.geometry) stageLyrics.starRiver.geometry.dispose();
    if (stageLyrics.starRiver.material) stageLyrics.starRiver.material.dispose();
    stageLyrics.starRiver = null;
  }
  if (stageLyrics.group) {
    scene.remove(stageLyrics.group);
    stageLyrics.group = null;
  }
}

// ============================================================
//  涟漪触发系统 — 3×3 九宫格 + bass 上升沿

/* ===== END UPSTREAM 14-stage-lyrics-rendering.js ===== */

function lyricTranslationTextFromAliases(source) {
  source = source || {};
  return source.tlyric || source.trans || source.translatedLyric || source.translation || source.translated_lyric || '';
}
function isNoLyricText(text) {
  var compact = String(text || '').replace(/\s+/g, '').replace(/[，,。.!！?？、~～]/g, '');
  return !compact ||
    compact === '纯音乐请欣赏' ||
    compact === '暂无歌词' ||
    compact === '暂无歌词敬请期待' ||
    compact === '此歌曲为没有填词的纯音乐请您欣赏';
}
function withLyricFallback(lines) {
  return withLyricFallbackForSong(currentLyricSong(), lines);
}
function lyricsAreFallbackTitleOnly(lines) {
  lines = Array.isArray(lines) ? lines.filter(function (line) { return line && String(line.text || '').trim(); }) : [];
  return lines.length === 1 && !!lines[0].fallback;
}
function lyricTagTimeToSeconds(min, sec, frac) {
  var t = (parseInt(min, 10) || 0) * 60 + (parseInt(sec, 10) || 0);
  if (frac) t += (parseInt(frac, 10) || 0) / Math.pow(10, Math.min(3, frac.length));
  return t;
}
function finalizeLyricLineDurations(lines) {
  lines.sort(function (a, b) { return a.t - b.t; });
  for (var i = 0; i < lines.length; i++) {
    var next = lines[i + 1];
    var inferred = next && next.t > lines[i].t ? next.t - lines[i].t : 4.8;
    if (!isFinite(lines[i].duration) || lines[i].duration <= 0) lines[i].duration = inferred;
    lines[i].duration = Math.max(0.45, Math.min(12, lines[i].duration));
    lines[i].charCount = Math.max(1, lines[i].charCount || String(lines[i].text || '').length);
  }
  return lines;
}
function parseLyricText(text) {
  var lines = [], reg = /\[(\d{1,2}):(\d{1,2})(?:\.(\d{1,3}))?\]/g;
  text.split(/\r?\n/).forEach(function (line) {
    var tags = [], times = [], m;
    reg.lastIndex = 0;
    while ((m = reg.exec(line))) {
      var t = lyricTagTimeToSeconds(m[1], m[2], m[3]);
      times.push(t);
      tags.push({ t: t, index: m.index, end: reg.lastIndex });
    }
    if (!times.length) return;
    var hasInterleavedText = false;
    for (var i = 0; i < tags.length - 1; i++) {
      if (line.slice(tags[i].end, tags[i + 1].index).trim()) {
        hasInterleavedText = true;
        break;
      }
    }
    if (hasInterleavedText) {
      for (var si = 0; si < tags.length; si++) {
        var segment = line.slice(tags[si].end, si + 1 < tags.length ? tags[si + 1].index : line.length).trim();
        if (segment) lines.push({ t: tags[si].t, text: segment, source: 'lrc' });
      }
      return;
    }
    var txt = line.replace(reg, '').trim();
    if (!txt) return;
    times.forEach(function (t) { lines.push({ t: t, text: txt, source: 'lrc' }); });
  });
  return finalizeLyricLineDurations(lines);
}
function normalizeLyricTranslationText(text) {
  text = normalizeStageLyricText(text);
  if (!text || isNoLyricText(text)) return '';
  return text;
}
function usableLyricTranslationLines(lines) {
  return (Array.isArray(lines) ? lines : []).filter(function (line) {
    return line && normalizeLyricTranslationText(line.text);
  });
}
function isLyricCreditLineText(text) {
  var raw = normalizeStageLyricText(text);
  if (!raw || raw.length > 96) return false;
  if (/[\u3400-\u9fff\u3040-\u30ff\uac00-\ud7af]/.test(raw)) return false;
  var cleaned = raw
    .replace(/^[\s"'([{]+|[\s"'\])}]+$/g, '')
    .replace(/[.:：;；]+$/g, '')
    .trim();
  if (!cleaned) return false;
  var hasCreditPunctuation = /[:：]\s*$/.test(raw);
  var split = cleaned.split(/\s*(?:\/|,|&|\+|;|\band\b|\bfeat\.?\b|\bft\.?\b|\bwith\b)\s*/i);
  var tokens = [];
  split.forEach(function (part) {
    String(part || '').split(/\s+/).forEach(function (token) {
      token = token.replace(/^[^A-Za-z0-9]+|[^A-Za-z0-9.'-]+$/g, '');
      if (token) tokens.push(token);
    });
  });
  if (!tokens.length || tokens.length > 10) return false;
  var lyricWords = /\b(?:i|me|my|mine|you|your|yours|we|us|our|ours|he|him|his|she|her|they|them|it|love|die|want|need|know|gotta|gonna|wanna|would|could|should|can|cant|can't|dont|don't|ain't|is|are|am|be|been|being|was|were|do|does|did|go|come|make|take|throw|lock|away|world|force|key|place|baby|girl|boy|night|heart|life)\b/i;
  if (!hasCreditPunctuation && tokens.length > 1 && lyricWords.test(cleaned)) return false;
  var nameLike = 0;
  tokens.forEach(function (token) {
    if (/^(?:the|and|feat|ft|with)$/i.test(token)) {
      nameLike++;
    } else if (/^[A-Z0-9][A-Z0-9.'-]*$/.test(token) || /^[A-Z][A-Za-z0-9.'-]*$/.test(token)) {
      nameLike++;
    }
  });
  if (hasCreditPunctuation) return nameLike >= Math.max(1, tokens.length - 1);
  if (tokens.length <= 2 && /^[A-Z0-9 .,'-]+[.:]?$/.test(raw)) return true;
  return tokens.length >= 2 && nameLike >= tokens.length - 1 && /(?:\/|,|&|\+|\band\b|\bfeat\.?\b|\bft\.?\b|\bwith\b)/i.test(cleaned);
}
function markLyricLineSource(lines, source) {
  return usableLyricTranslationLines(lines || []).map(function (line) {
    var copy = Object.assign({}, line);
    if (Array.isArray(line.words)) copy.words = line.words.map(function (w) { return Object.assign({}, w); });
    copy.source = source || copy.source || 'translation';
    return copy;
  });
}
function mergeLyricTranslationLineSources() {
  var out = [];
  function hasSameLine(candidate) {
    var candidateText = normalizeLyricTranslationText(candidate && candidate.text);
    var candidateTime = Number(candidate && candidate.t) || 0;
    for (var i = 0; i < out.length; i++) {
      var item = out[i];
      if (Math.abs((Number(item.t) || 0) - candidateTime) <= 0.12 &&
        normalizeLyricTranslationText(item.text) === candidateText) return true;
    }
    return false;
  }
  for (var s = 0; s < arguments.length; s++) {
    var lines = usableLyricTranslationLines(arguments[s] || []);
    for (var i = 0; i < lines.length; i++) {
      if (!hasSameLine(lines[i])) out.push(lines[i]);
    }
  }
  return finalizeLyricLineDurations(out);
}
function buildLyricTranslationPayload(response) {
  response = response || {};
  var lrcTranslations = markLyricLineSource(parseLyricText(lyricTranslationTextFromAliases(response)), 'tlyric');
  var yrcTranslations = markLyricLineSource(parseYrcText(response.ytlrc || ''), 'ytlrc');
  var lines = mergeLyricTranslationLineSources(lrcTranslations, yrcTranslations);
  var sources = [];
  if (lrcTranslations.length) sources.push('tlyric');
  if (yrcTranslations.length) sources.push('ytlrc');
  return { lines: lines, source: sources.length ? sources.join('+') : 'none' };
}
function attachLyricTranslations(primaryLines, translationLines) {
  var primary = cloneLyricLines(primaryLines || []);
  var translations = usableLyricTranslationLines(translationLines || []);
  if (!primary.length || !translations.length) return primary;
  var assignments = {};
  var usedTranslations = {};
  function translationToleranceForLine(line) {
    var lineDuration = Math.max(0.9, Math.min(5.5, Number(line && line.duration) || 3.2));
    return Math.max(0.55, Math.min(2.4, lineDuration * 0.62 + 0.18));
  }
  function canUseTranslation(line, tr) {
    var translated = normalizeLyricTranslationText(tr && tr.text);
    return !!(line && tr && translated &&
      !isLyricCreditLineText(line.text) &&
      !isLyricCreditLineText(translated) &&
      translated !== normalizeStageLyricText(line.text));
  }
  function assignTranslation(lineIndex, trIndex, delta, phase) {
    var line = primary[lineIndex];
    var tr = translations[trIndex];
    if (!canUseTranslation(line, tr) || usedTranslations[trIndex]) return false;
    assignments[lineIndex] = { line: tr, delta: delta, index: trIndex, phase: phase || 'time' };
    usedTranslations[trIndex] = true;
    return true;
  }
  primary.forEach(function (line, lineIndex) {
    if (!line || line.fallback) return;
    var bestIndex = -1;
    var bestDelta = Infinity;
    for (var trIndex = 0; trIndex < translations.length; trIndex++) {
      if (usedTranslations[trIndex]) continue;
      var tr = translations[trIndex];
      if (!canUseTranslation(line, tr)) continue;
      var delta = Math.abs((Number(tr.t) || 0) - (Number(line.t) || 0));
      if (delta > translationToleranceForLine(line)) continue;
      if (delta < bestDelta) {
        bestIndex = trIndex;
        bestDelta = delta;
      }
    }
    if (bestIndex >= 0) assignTranslation(lineIndex, bestIndex, bestDelta, 'time');
  });
  if (translations.length >= Math.max(2, primary.length * 0.58)) {
    var orderedPrimaryIndexes = [];
    primary.forEach(function (line, lineIndex) {
      if (line && !line.fallback && !isLyricCreditLineText(line.text)) orderedPrimaryIndexes.push(lineIndex);
    });
    var primaryDen = Math.max(1, orderedPrimaryIndexes.length - 1);
    var translationDen = Math.max(1, translations.length - 1);
    orderedPrimaryIndexes.forEach(function (lineIndex, orderPos) {
      var line = primary[lineIndex];
      if (!line || line.fallback || assignments[lineIndex]) return;
      var expected = Math.round((orderPos / primaryDen) * translationDen);
      var bestIndex = -1;
      var bestScore = Infinity;
      var bestDelta = Infinity;
      for (var trIndex = 0; trIndex < translations.length; trIndex++) {
        if (usedTranslations[trIndex]) continue;
        var tr = translations[trIndex];
        if (!canUseTranslation(line, tr)) continue;
        var orderGap = Math.abs(trIndex - expected);
        if (orderGap > 5 && translations.length <= primary.length * 1.25) continue;
        var delta = Math.abs((Number(tr.t) || 0) - (Number(line.t) || 0));
        var fallbackTolerance = Math.max(translationToleranceForLine(line) * 1.35, 2.8);
        if (delta > fallbackTolerance && orderGap > 2) continue;
        var score = orderGap * 0.72 + Math.min(delta, 8) * 0.22;
        if (score < bestScore) {
          bestIndex = trIndex;
          bestScore = score;
          bestDelta = delta;
        }
      }
      if (bestIndex >= 0) assignTranslation(lineIndex, bestIndex, bestDelta, 'order');
    });
  }
  Object.keys(assignments).forEach(function (key) {
    var lineIndex = Number(key);
    var line = primary[lineIndex];
    var best = assignments[key] && assignments[key].line;
    if (line && best) {
      var translated = normalizeLyricTranslationText(best.text);
      if (translated && translated !== normalizeStageLyricText(line.text)) {
        line.translation = translated;
        line.translationTime = best.t;
        line.translationSource = best.source || 'tlyric';
        line.translationMatch = assignments[key].phase || 'time';
      }
    }
  });
  return primary;
}
function parseYrcText(text) {
  var lines = [];
  String(text || '').split(/\r?\n/).forEach(function (line) {
    var m = line.match(/^\[(\d+),(\d+)\](.*)$/);
    if (!m) return;
    var lineStartMs = parseInt(m[1], 10) || 0;
    var lineDurMs = parseInt(m[2], 10) || 0;
    var body = m[3] || '';
    var words = [], fullText = '';
    var reg = /\((\d+),(\d+),\d+\)([^()]*)/g, wm;
    while ((wm = reg.exec(body))) {
      var txt = (wm[3] || '').replace(/\s+/g, ' ');
      if (!txt) continue;
      var rawStart = parseInt(wm[1], 10) || 0;
      var rawDur = parseInt(wm[2], 10) || 0;
      var absStartMs = rawStart >= lineStartMs - 500 ? rawStart : lineStartMs + rawStart;
      var c0 = fullText.length;
      fullText += txt;
      words.push({ text: txt, t: absStartMs / 1000, d: Math.max(0.06, rawDur / 1000), c0: c0, c1: fullText.length });
    }
    if (!fullText) fullText = body.replace(/\(\d+,\d+,\d+\)/g, '').replace(/\s+/g, ' ');
    var leading = (fullText.match(/^\s+/) || [''])[0].length;
    fullText = fullText.replace(/\s+/g, ' ').trim();
    if (!fullText) return;
    if (words.length) {
      words.forEach(function (w) {
        w.c0 = Math.max(0, Math.min(fullText.length, w.c0 - leading));
        w.c1 = Math.max(w.c0, Math.min(fullText.length, w.c1 - leading));
      });
      words = words.filter(function (w) { return w.c1 > w.c0; });
    }
    lines.push({ t: lineStartMs / 1000, duration: lineDurMs / 1000, text: fullText, words: words, charCount: Math.max(1, fullText.length), source: words.length ? 'yrc-word' : 'yrc-line' });
  });
  return finalizeLyricLineDurations(lines);
}
function renderLyrics(options) {
  options = options || {};
  var renderSignature = typeof stageLyricRenderSignatureForCurrentState === 'function' ? stageLyricRenderSignatureForCurrentState() : '';
  if (options.preserveSame && typeof stageLyricCanPreserveSameRender === 'function' && stageLyricCanPreserveSameRender(renderSignature)) {
    if (typeof markStageLyricsPlaybackResume === 'function') markStageLyricsPlaybackResume(options.reason || 'preserve-same-lyrics');
    return;
  }
  var fallbackTitleOnly = lyricsAreFallbackTitleOnly(lyricsLines);
  var warmupReason = fallbackTitleOnly ? 'renderLyrics-title' : 'renderLyrics';
  var restoreWarmup = typeof stageLyricRestoreWarmupSeconds === 'function' && stageLyricRestoreWarmupSeconds() != null;
  var prewarmReason = restoreWarmup ? 'startup-restore-lyrics' : warmupReason;
  if (typeof invalidateStageLyricPayloadForNewLyrics === 'function') invalidateStageLyricPayloadForNewLyrics('renderLyrics');
  else clearStageLyrics();
  if (typeof stageLyrics !== 'undefined' && stageLyrics && renderSignature) stageLyrics.renderSignature = renderSignature;
  if (typeof requestStageLyricWarmup === 'function') requestStageLyricWarmup(prewarmReason, fallbackTitleOnly ? 120 : 900);
  if (restoreWarmup && typeof scheduleStageLyricRestorePrewarm === 'function') {
    scheduleStageLyricRestorePrewarm(prewarmReason, fallbackTitleOnly ? 40 : 16);
  } else if (typeof scheduleStageLyricPrewarm === 'function') {
    scheduleStageLyricPrewarm(warmupReason, fallbackTitleOnly ? 56 : 32);
  }
  if (!fallbackTitleOnly && typeof scheduleStageLyricSingleLineBootstrapPrewarm === 'function') {
    scheduleStageLyricSingleLineBootstrapPrewarm(prewarmReason, restoreWarmup ? 24 : 44);
  }
  if (!fallbackTitleOnly && typeof scheduleStageLyricFullTrackWarmup === 'function') {
    scheduleStageLyricFullTrackWarmup(restoreWarmup ? 'track-ready-fast' : 'lyrics-ready-preload', restoreWarmup ? 120 : 24);
  }
  // v8: 歌词渲染由 stageLyrics 在每帧 tickLyricsParticles 里推动
}
/* ===== Android standalone lyric import / transport boundary ===== */
(function(){
  function initialized(){
    if(!scene||!camera||!renderer||!uniforms)throw new Error('EmilyLyrics.init requires EmilyScene.init first');
    if(!emilyLyricsInitialized){
      emilyLyricScheduleClosed=false;
      Object.assign(fxDefaults,fx);
      createLyricsParticles();
      scheduleLyricTextMeasureWarmup(0);
      emilyLyricsInitialized=true;
    }
  }
  function lyricString(value){
    if(typeof value==='string')return value;
    if(value&&typeof value.lyric==='string')return value.lyric;
    if(value&&typeof value.text==='string')return value.text;
    return '';
  }
  function normalizeImportedLines(lines){
    return finalizeLyricLineDurations((Array.isArray(lines)?lines:[]).map(function(value){
      var line=Object.assign({},value||{});
      line.t=Math.max(0,Number(line.t!=null?line.t:line.time)||0);
      line.text=String(line.text||'').trim();
      if(Array.isArray(line.words)){
        var cursor=0;
        line.words=line.words.map(function(word){
          var w=Object.assign({},word||{});w.text=String(w.text||'');
          w.t=Math.max(0,Number(w.t!=null?w.t:line.t)||0);
          w.d=Math.max(.06,Number(w.d!=null?w.d:w.duration)||.06);
          w.c0=w.c0==null?cursor:Number(w.c0)||0;
          w.c1=w.c1==null?w.c0+w.text.length:Number(w.c1)||0;
          cursor=w.c1;return w;
        });
        if(!line.text)line.text=line.words.map(function(w){return w.text;}).join('').trim();
      }
      line.source=line.source||(line.words&&line.words.length?'yrc-word':'lrc');
      return line;
    }).filter(function(line){return !!line.text&&isFinite(line.t);}));
  }
  function translationLines(value){
    return Array.isArray(value)?normalizeImportedLines(value):parseLyricText(lyricString(value));
  }
  function parseInput(input,format){
    var value=input;format=String(format||'').toLowerCase();
    if(typeof value==='string'&&(format==='json'||/^\s*\{/.test(value)||/^\s*\[\s*[\[{\"]/.test(value))){
      try{value=JSON.parse(value);}catch(error){throw new Error('歌词JSON格式无效：'+error.message);}
    }
    var data={lines:[],translationLines:[],format:'lrc',title:'',offset:0};
    if(Array.isArray(value)){data.lines=normalizeImportedLines(value);data.format='structured';return data;}
    if(value&&typeof value==='object'){
      data.title=String(value.title||'');
      data.offset=Number(value.offsetSeconds)||0;
      if(Array.isArray(value.lines)){data.lines=normalizeImportedLines(value.lines);data.format='structured';}
      else{
        var yrc=lyricString(value.yrc||value.karaoke);
        var lrc=lyricString(value.lrc||value.lyric||value.text);
        data.lines=yrc?parseYrcText(yrc):parseLyricText(lrc);data.format=yrc?'yrc':'lrc';
      }
      var tr=value.translationLines||value.translation||value.tlyric||value.translatedLyric||value.translations;
      data.translationLines=translationLines(tr);
      return data;
    }
    var text=String(value||'');
    var yrcFormat=format==='yrc'||/^\s*\[\d+,\d+\]/m.test(text);
    data.lines=yrcFormat?parseYrcText(text):parseLyricText(text);data.format=yrcFormat?'yrc':'lrc';
    var offset=/\[offset\s*:\s*([+-]?\d+)\]/i.exec(text);
    if(offset)data.offset=(Number(offset[1])||0)/1000;
    return data;
  }
  function resetStage(reason){
    emilyLyricGeneration++;
    lyricPrimaryVirtualKeyMemo=null;
    emilyLyricPreviewRequested=false;
    emilyLyricSeekPreviewActive=false;
    clearStageLyrics();
    cancelStageLyricResidentDemand();
    clearStageLyricRestoreWarmup();
    stageLyricTrackCache={key:'',entries:null,lineMap:null,start:0,end:-1};
    lyricPrimaryVirtualPrefixCache={key:'',values:[0]};
    stageLyricTextLoadCache={key:'',info:null};
  }
  function state(){
    var current=stageLyrics.current;
    var data=current&&current.userData&&current.userData.lyric;
    var progressUniform=data&&data.textMat&&data.textMat.uniforms&&data.textMat.uniforms.uProgress;
    var translatedCount=lyricsLines.filter(function(line){return !!normalizeLyricTranslationText(line.translation);}).length;
    return {loaded:lyricsLines.length>0,lineCount:lyricsLines.length,translationCount:Math.max(lyricsTranslationLines.length,lyricsLines.filter(function(line){return !!normalizeLyricTranslationText(line.translation);}).length),
      index:stageLyrics.currentIdx,text:stageLyrics.currentText||'',
      progress:progressUniform?Number(progressUniform.value)||0:0,
      targetProgress:current&&current.userData?Number(current.userData.targetLyricProgress)||0:0,
      translatedLineCount:translatedCount,
      nativeKaraoke:lyricsHasNativeKaraoke,format:lyricsTimingSource,offset:emilyLyricOffset,
      visible:!!current,displayMode:normalizeLyricDisplayMode(fx&&fx.lyricDisplayMode),
      motionStyle:normalizeLyricMotionStyle(fx&&fx.lyricMotionStyle)};
  }
  function importLyrics(input,format){
    initialized();var data=parseInput(input,format);
    if(!data.lines.length)throw new Error('未找到有效的带时间歌词，请选择LRC、YRC或标准歌词JSON');
    resetStage('import');
    lyricsLines=data.translationLines.length?attachLyricTranslations(data.lines,data.translationLines):data.lines;
    lyricsTranslationLines=data.translationLines;
    lyricsHasNativeKaraoke=lyricsLines.some(lyricLineHasNativeKaraoke);
    lyricsTimingSource=data.format;lyricsTranslationSource=data.translationLines.length?'import':'none';
    lyricsVisible=!!lyricsLines.length;emilyLyricOffset=data.offset;emilyLyricTitle=data.title;
    if(lyricsLines.length){renderLyrics({reason:'lyrics-import'});emilyLyricPreviewRequested=true;}
    return state();
  }
  function setTranslation(input){
    initialized();var tr=translationLines(input);
    if(!tr.length)throw new Error('未找到有效的带时间翻译，原歌词已保留');
    var primary=cloneLyricLines(lyricsLines);
    primary.forEach(function(line){delete line.translation;delete line.translationTime;delete line.translationSource;delete line.translationMatch;});
    resetStage('translation');lyricsLines=attachLyricTranslations(primary,tr);lyricsTranslationLines=tr;
    lyricsTranslationSource=tr.length?'import':'none';
    if(lyricsLines.length){renderLyrics({reason:'translation-import'});emilyLyricPreviewRequested=true;}
    return state();
  }
  function clear(){
    resetStage('clear');lyricsLines=[];lyricsTranslationLines=[];lyricsHasNativeKaraoke=false;
    lyricsTimingSource=lyricsTranslationSource='none';lyricsVisible=false;emilyLyricTitle='';emilyLyricOffset=0;
    return state();
  }
  function step(dt){
    if(!emilyLyricsInitialized||!fx.particleLyrics)return;
    // The upstream worker intentionally advances one phase after each paint.
    // On a phone the initial 16-row/281-phase build otherwise leaves ~4.7s
    // completely blank. This host-only bootstrap shares the original builder
    // state and 4.2ms budget; rendering formulas, textures and final meshes match.
    var bootstrap=stageLyricPrewarm&&stageLyricPrewarm.build;
    if(!stageLyrics.current&&bootstrap&&!bootstrap.readyToFinish
        &&bootstrap.token===stageLyricPrewarm.token
        &&stageLyricPrewarmBuildGuardKey()===bootstrap.guardKey
        &&!stageLyricShouldYieldToPendingInput()){
      var buildStart=stageLyricNowMs();
      var buildDone=stepCooperativeLyricMeshBuild(bootstrap.state,8,4.2);
      bootstrap.lastPhase=bootstrap.state&&bootstrap.state.lastPhase||'';
      updateStageLyricBuildStats(bootstrap,true,stageLyricNowMs()-buildStart);
      if(buildDone)bootstrap.readyToFinish=true;
    }
    // A newly imported paused track can show its prepared current line without
    // changing transport state; subsequent pause/hold behavior is the original code.
    if(emilyLyricPreviewRequested&&audio&&audio.paused&&lyricsLines.length){
      var previewTime=getAdjustedLyricPlaybackTime(getProgressDragPreviewSeconds());
      var idx=Math.max(0,findStageLyricIndexAtTime(previewTime));
      var payload=buildStageLyricPlaybackPayload(idx);
      if(payload&&showStageLine(payload,false,{noSyncBuild:true})){
        stageLyrics.currentIdx=idx;emilyLyricPreviewRequested=false;
        updateLyricMeshProgress(stageLyrics.current,getLyricLineProgress(lyricsLines[idx],lyricsLines[idx+1],previewTime),{nativeKaraoke:lyricLineHasNativeKaraoke(lyricsLines[idx])});
      }
    }
    tickLyricsParticles();
    updateStageLyrics3D(Math.max(0,Math.min(.05,Number(dt)||0)));
  }
  window.EmilyLyrics={
    init:function(){initialized();return state();},setLyrics:importLyrics,setTranslation:setTranslation,clear:clear,step:step,state:state,
    setHostActive:emilyLyricSetHostActive,
    parse:function(input,format){return parseInput(input,format);},
    previewSeek:function(seconds,active){
      emilyLyricSeekPreviewSeconds=Math.max(0,Number(seconds)||0);
      emilyLyricSeekPreviewActive=!!active;
      emilyLyricPreviewRequested=true;
      return state();
    },
    onPlaybackResume:function(reason){if(emilyLyricsInitialized)markStageLyricsPlaybackResume(reason||'playback-resume');},
    setOffset:function(seconds){emilyLyricOffset=clampRange(Number(seconds)||0,-30,30);emilyLyricPreviewRequested=true;return state();},
    setCoverCanvas:function(canvas){if(canvas&&canvas.getContext)updateLyricPaletteFromCover(canvas);},
    setOptions:function(options){
      options=options||{};
      Object.keys(options).forEach(function(key){if(/^lyric/.test(key)||key==='particleLyrics')fx[key]=options[key];});
      if(!fx.particleLyrics)clearStageLyrics();
      else if(stageLyrics.current)refreshCurrentLyricStyle();
      else if(lyricsLines.length){renderLyrics({reason:'lyric-options'});emilyLyricPreviewRequested=true;}
      return state();
    },
    dispose:function(){clear();emilyLyricCloseSchedules();disposeLyricsParticles();emilyLyricsInitialized=false;}
  };
})();

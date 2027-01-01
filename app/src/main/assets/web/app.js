/* Interfaz del kiosco P1S. Habla con el motor nativo via window.Native. */

const N = window.Native || null;             // puente nativo (null en navegador)
const inApp = !!N;

const S = {
  tab: 'panel',
  mode: 'lan',
  light: true,
  cfg: { ip:'', serial:'', access:'', orientation:'auto', presence:true, ai:false, extcam:'', slicer:'' },
  connected: false,
  net: { state: 'preview', msg: '' },   // preview|idle|connecting|connected|noprinter|offline|error
  cloud: { email:'', loggedIn:false, region:'global', pending:null, msg:'', devices:[] },
  app: { version:'0.2.0', versionCode:'—', serial:'vista previa' },
  print: { state:'IDLE', file:'—', pct:0, remain:0, layer:0, layers:0,
           nozzle:0, nozzleT:0, bed:0, bedT:0 },
  ams: [],
};

let viewer = null;   // GcodeViewer (pestaña Modelo)

// ---- utilidades --------------------------------------------------------
const $ = s => document.querySelector(s);
function esc(s){ return (''+s).replace(/[&<>']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;',"'":'&#39;'}[c])); }
function call(fn, ...a){ try{ if(N && N[fn]) N[fn](...a); }catch(e){ console.warn(e); } }

const STATE_ES = { RUNNING:'Imprimiendo', PAUSE:'En pausa', FINISH:'Terminado', IDLE:'En espera', PREPARE:'Preparando', SLICING:'Procesando', FAILED:'Fallo' };

// ---- arranque ----------------------------------------------------------
function init(){
  if (inApp) {
    try { Object.assign(S.cfg, JSON.parse(N.getConfig())); } catch(e){}
    try { Object.assign(S.app, JSON.parse(N.appInfo())); } catch(e){}
    try { if (N.getCloudInfo) Object.assign(S.cloud, JSON.parse(N.getCloudInfo())); } catch(e){}
    S.mode = S.cfg.mode || 'lan';
    const cloudReady = S.mode === 'cloud' && S.cloud.loggedIn && !!S.cfg.serial;
    S.net.state = (cloudReady || (S.mode !== 'cloud' && S.cfg.ip)) ? 'connecting' : 'idle';
  } else {
    // En el navegador (vista previa) tomamos la versión del propio <meta>.
    const mv = document.querySelector('meta[name=app-version]');
    if (mv){ S.app.version = mv.content || S.app.version; S.app.versionCode = mv.dataset.code || '—'; }
  }
  bindHeader(); bindNav();
  renderBanner(); renderTab();
  const cloudReady = S.mode === 'cloud' && S.cloud.loggedIn && !!S.cfg.serial;
  if (inApp && (cloudReady || (S.mode !== 'cloud' && S.cfg.ip))) call('connect');
}

function bindHeader(){
  document.querySelectorAll('#connSeg button').forEach(b => {
    b.onclick = () => { S.mode = b.dataset.mode; call('saveConfig', S.cfg.ip, S.cfg.serial, S.cfg.access, S.mode); renderHeader(); renderBanner(); };
  });
  $('#lightBtn').onclick = () => { S.light = !S.light; call('setLight', S.light); renderHeader(); };
  renderHeader();
}
// Estados visuales de conexión: clase del chip + etiqueta + ¿punto parpadeante?
const NET = {
  preview:    { cls:'info', txt:'Vista previa',          pulse:false },
  idle:       { cls:'mut',  txt:'Sin configurar',        pulse:false },
  connecting: { cls:'warn', txt:'Conectando…',           pulse:true  },
  connected:  { cls:'ok',   txt:'Conectada',             pulse:false },
  noprinter:  { cls:'err',  txt:'Impresora no encontrada',pulse:false },
  offline:    { cls:'err',  txt:'Sin red',               pulse:false },
  error:      { cls:'err',  txt:'Error de acceso',       pulse:false },
};
function renderHeader(){
  document.querySelectorAll('#connSeg button').forEach(b => {
    const on = b.dataset.mode === S.mode;
    b.classList.toggle('on', on);
    b.style.background = on ? (S.mode==='cloud' ? 'var(--cloud)' : 'var(--accent)') : 'transparent';
  });
  $('#lightBtn').style.background = S.light ? 'var(--accent)' : 'var(--card2)';
  $('#lightBtn').querySelector('svg').setAttribute('stroke', S.light ? '#0f1419' : '#8b98a5');
  const vt = $('#verTag'); if (vt) vt.textContent = 'v' + (S.app.version || '');
  renderStatusChip();
}
function renderStatusChip(){
  const chip = $('#statusChip'); if (!chip) return;
  const s = NET[S.net.state] || NET.idle;
  chip.className = 'status ' + s.cls;
  chip.querySelector('.sdot').className = 'sdot' + (s.pulse ? ' pulse' : '');
  $('#statusTxt').textContent = s.txt;
}
function renderBanner(){
  const b = $('#banner'); const cloud = S.mode === 'cloud';
  const s = NET[S.net.state] || NET.idle;
  const dotCol = { ok:'var(--accent)', warn:'var(--warn)', err:'var(--danger)', info:'var(--cloud)', mut:'var(--mut)' }[s.cls];
  b.style.background = cloud ? '#0b2233' : '#0d2318';
  b.style.color = cloud ? '#9fd3ee' : '#9fe3bd';
  b.style.borderColor = cloud ? 'rgba(14,165,233,.35)' : 'rgba(34,197,94,.3)';
  const base = cloud
    ? 'Nube · acceso remoto con tu cuenta Bambu'
    : 'LAN · todo local · requiere Developer Mode en la P1S';
  const extra = S.net.msg ? ' · ' + S.net.msg : '';
  b.innerHTML = `<span class="bdot" style="background:${dotCol}"></span><span>${esc(base)}${esc(extra)}</span>`;
}
function bindNav(){
  document.querySelectorAll('#nav button').forEach(b => {
    b.onclick = () => { S.tab = b.dataset.tab; document.querySelectorAll('#nav button').forEach(x=>x.classList.toggle('on', x===b)); renderTab(); };
  });
}

// ---- recepcion de estado desde la impresora ----------------------------
window.onPrinterReport = function(jsonStr){
  let d; try { d = JSON.parse(jsonStr); } catch(e){ return; }
  const p = d.print || {};
  const m = S.print;
  // La impresora confirma o rechaza las ordenes: si rechaza, lo mostramos.
  if (p.result === 'fail' && p.reason && p.reason !== 'success') toast('La impresora rechazó la orden: ' + p.reason);
  // Errores con codigo (err_code), traducidos igual que tools/bambu_test.py.
  if (p.err_code && p.command !== 'push_status'){
    const hex = ('00000000' + ((+p.err_code) >>> 0).toString(16).toUpperCase()).slice(-8);
    let msg = 'La impresora devolvió el error ' + hex.slice(0,4) + '-' + hex.slice(4);
    if ((+p.err_code) === 0x05024007) msg += ' — activa "Solo LAN" y "Modo desarrollador" en la impresora';
    toast(msg);
  }
  if ('gcode_state' in p) m.state = p.gcode_state;
  if ('mc_percent' in p) m.pct = +p.mc_percent;
  if ('mc_remaining_time' in p) m.remain = +p.mc_remaining_time;
  if ('layer_num' in p) m.layer = +p.layer_num;
  if ('total_layer_num' in p) m.layers = +p.total_layer_num;
  if ('nozzle_temper' in p) m.nozzle = Math.round(p.nozzle_temper);
  if ('nozzle_target_temper' in p) m.nozzleT = Math.round(p.nozzle_target_temper);
  if ('bed_temper' in p) m.bed = Math.round(p.bed_temper);
  if ('bed_target_temper' in p) m.bedT = Math.round(p.bed_target_temper);
  if (p.subtask_name) m.file = p.subtask_name;
  else if (p.gcode_file) m.file = p.gcode_file;
  if (d.ams && d.ams.ams) S.ams = parseAms(d.ams);
  if (S.tab==='panel' || S.tab==='model' || S.tab==='control' || S.tab==='ams') renderTab();
};
// El lado nativo informa del estado. Firma nueva: (connected, msg, state).
// state ∈ connecting|connected|noprinter|offline|error. Si no llega, se deduce.
window.onConnStatus = function(connected, msg, state){
  S.connected = !!connected;
  S.net.state = state || (connected ? 'connected' : 'noprinter');
  S.net.msg = msg || '';
  renderHeader(); renderBanner();
  if (S.tab==='panel' || S.tab==='settings') renderTab();
};
function parseAms(ams){
  const out = [];
  (ams.ams||[]).forEach(unit => (unit.tray||[]).forEach(t => {
    out.push({ n: out.length+1, name: t.tray_type || 'Vacío', color: t.tray_color ? '#'+t.tray_color.slice(0,6) : '#28333e' });
  }));
  return out;
}

// ---- render de pestañas ------------------------------------------------
function renderTab(){
  const v = $('#view'); v.scrollTop = 0;
  v.innerHTML = ({ panel:tPanel, control:tControl, model:tModel, ams:tAms, files:tFiles, cam:tCam, settings:tSettings }[S.tab] || tPanel)();
  wireTab();
}

function tPanel(){
  const m = S.print; const st = STATE_ES[m.state] || m.state;
  const printing = m.state==='RUNNING';
  return `
  <div class="card" style="padding:16px;margin-bottom:12px">
    <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:12px">
      <span style="font-size:13px;font-weight:600;color:var(--accent)">● ${esc(st)}</span>
      <span style="font-size:12px;color:var(--mut)">${esc(m.file)}</span>
    </div>
    <div class="bar"><div style="width:${printing?m.pct:0}%"></div></div>
    <div style="display:flex;justify-content:space-between;margin-top:10px;font-size:12px;color:var(--mut)">
      <span><b style="color:var(--tx)">${m.pct}%</b> · capa ${m.layer}/${m.layers}</span>
      <span>⏱ ${fmtMin(m.remain)}</span>
    </div>
  </div>
  <button class="card" id="goModel" style="padding:0;margin-bottom:12px;width:100%;overflow:hidden;display:block">
    <div style="height:120px;background:linear-gradient(135deg,#1f2a33,#12181e);display:flex;align-items:center;justify-content:center;position:relative">
      <span style="position:absolute;top:8px;left:10px;font-size:10px;color:var(--mut)">MODELO 3D</span>
      <svg width="34" height="34" viewBox="0 0 24 24" fill="none" stroke="#49556b" stroke-width="1.5"><path d="M12 2l9 5v10l-9 5-9-5V7z"/><path d="M12 12l9-5M12 12v10M12 12L3 7"/></svg>
    </div>
  </button>
  <div class="row" style="margin-bottom:12px">
    ${tempCard('Boquilla', m.nozzle, m.nozzleT)}
    ${tempCard('Cama', m.bed, m.bedT)}
  </div>
  <div class="row">
    <button class="qa pri" id="pBtn">${printing?svgPause():svgPlay()}${printing?'Pausar':'Reanudar'}</button>
    <button class="qa danger" id="sBtn">${svgStop()}Parar</button>
    <button class="qa" id="goCam2">${svgCam()}Cámara</button>
  </div>`;
}
function tempCard(label, cur, tgt){
  return `<div class="card" style="flex:1;padding:12px">
    <div style="font-size:11px;color:var(--mut)">${label}</div>
    <div style="font-size:19px;font-weight:700;color:var(--heat);margin-top:2px">${cur}°<span style="font-size:12px;color:var(--mut);font-weight:400"> / ${tgt}°</span></div>
  </div>`;
}

function tControl(){
  const m = S.print;
  return `
  <div class="card" style="padding:14px;margin-bottom:12px">
    <div style="font-size:12px;color:var(--mut);margin-bottom:10px">Temperatura boquilla</div>
    <div style="display:flex;align-items:center;justify-content:space-between">
      <button class="stepb" data-t="nozzle" data-d="-5">−</button>
      <span style="font-size:26px;font-weight:700;color:var(--heat)" id="nz">${m.nozzleT}°</span>
      <button class="stepb" data-t="nozzle" data-d="5">+</button>
    </div>
  </div>
  <div class="card" style="padding:14px;margin-bottom:12px">
    <div style="font-size:12px;color:var(--mut);margin-bottom:10px">Temperatura cama</div>
    <div style="display:flex;align-items:center;justify-content:space-between">
      <button class="stepb" data-t="bed" data-d="-5">−</button>
      <span style="font-size:26px;font-weight:700;color:var(--heat)" id="bd">${m.bedT}°</span>
      <button class="stepb" data-t="bed" data-d="5">+</button>
    </div>
  </div>
  <div class="card" style="padding:14px">
    <div style="font-size:12px;color:var(--mut);margin-bottom:10px">Mover ejes</div>
    <div style="display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:8px">
      <div></div>
      <button class="ax" data-ax="Y" data-d="10">↑</button>
      <button class="ax z" data-ax="Z" data-d="10">Z↑</button>
      <button class="ax" data-ax="X" data-d="-10">←</button>
      <button class="ax home" id="homeBtn">⌂</button>
      <button class="ax" data-ax="X" data-d="10">→</button>
      <div></div>
      <button class="ax" data-ax="Y" data-d="-10">↓</button>
      <button class="ax z" data-ax="Z" data-d="-10">Z↓</button>
    </div>
  </div>`;
}

function tModel(){
  const m = S.print;
  return `
  <div class="card" style="padding:0;overflow:hidden;margin-bottom:12px">
    <canvas id="cv" style="height:320px"></canvas>
  </div>
  <div class="card" style="padding:13px">
    <div style="display:flex;justify-content:space-between;font-size:12px;color:var(--mut)">
      <span>Capa <b style="color:var(--tx)">${m.layer}</b> / ${m.layers||'—'}</span>
      <span><b style="color:var(--accent)">${m.pct}%</b></span>
    </div>
    <div class="bar" style="margin-top:9px"><div style="width:${m.pct}%"></div></div>
    <div style="font-size:11px;color:var(--mut);margin-top:10px;line-height:1.45">
      Vista del modelo laminado (como en la P2S). Cuando lances un fichero desde Archivos, se carga su G-code y verás construirse la pieza capa a capa.
    </div>
  </div>`;
}

function tAms(){
  const slots = S.ams.length ? S.ams : [
    {n:1,name:'PLA Básico',color:'#1f2937'},{n:2,name:'PLA Básico',color:'#9ca3af'},
    {n:3,name:'PETG',color:'#8a1c2b'},{n:4,name:'Vacío',color:'#28333e'} ];
  return `<div style="font-size:12px;color:var(--mut);margin:4px 2px 12px">AMS · ${slots.length} bandejas</div>` +
    slots.map(s => `
    <div class="card" style="display:flex;align-items:center;gap:12px;padding:12px;margin-bottom:10px">
      <span style="width:34px;height:34px;border-radius:9px;flex-shrink:0;background:${esc(s.color)};box-shadow:0 0 0 1px var(--border)"></span>
      <div style="flex:1"><div style="font-size:14px;font-weight:600">${esc(s.name)}</div>
      <div style="font-size:11px;color:var(--mut)">Bandeja ${s.n}</div></div>
    </div>`).join('');
}

function tFiles(){
  const files = [
    {name:'benchy.gcode.3mf', size:'1,2 MB · laminado'},
    {name:'soporte_movil.gcode.3mf', size:'3,8 MB · laminado'},
    {name:'pieza_v2.gcode.3mf', size:'5,1 MB · laminado'} ];
  return `
  <button class="primary" id="mw" style="margin:4px 0 10px;display:flex;align-items:center;justify-content:center;gap:8px">
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="#0f1419" stroke-width="2"><path d="M12 2l9 5v10l-9 5-9-5V7z"/><path d="M12 12l9-5M12 12v10M12 12L3 7"/></svg>
    Buscar modelos en MakerWorld</button>
  <button class="primary" id="laminar" style="background:var(--card2);color:var(--tx);margin-bottom:10px">Laminar un modelo…</button>
  <button class="primary" id="subir" style="background:var(--card2);color:var(--tx);margin-bottom:14px">Subir archivo laminado</button>
  ` + files.map(f => `
    <div class="card" style="display:flex;align-items:center;gap:12px;padding:12px;margin-bottom:10px">
      <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="var(--accent)" stroke-width="1.8"><path d="M14 2H6a2 2 0 00-2 2v16a2 2 0 002 2h12a2 2 0 002-2V8z"/><path d="M14 2v6h6"/></svg>
      <div style="flex:1"><div style="font-size:14px;font-weight:600">${esc(f.name)}</div>
      <div style="font-size:11px;color:var(--mut)">${esc(f.size)}</div></div>
      <button class="imprimir" data-f="${esc(f.name)}" style="padding:7px 14px;border-radius:9px;background:var(--card2);color:var(--accent);font-size:12px;font-weight:700">Imprimir</button>
    </div>`).join('') +
    `<div style="font-size:11px;color:#6b7785;text-align:center;margin-top:10px;line-height:1.5">
      «Laminar» usa tu servidor de laminado (PC con Orca/Cura) configurado en Ajustes.</div>`;
}

function tCam(){
  const ext = S.cfg.extcam;
  const body = ext
    ? `<img src="${esc(ext)}" style="width:100%;height:300px;object-fit:cover;border-radius:14px" alt="Cámara externa">`
    : `<img id="camImg" alt="Cámara P1S" style="width:100%;height:300px;object-fit:cover;background:#0b0f14;display:block">
       <div id="camState" style="position:absolute;inset:0;display:flex;align-items:center;justify-content:center;padding:20px;text-align:center;color:var(--mut);font-size:13px">Conectando con la cámara…</div>`;
  return `
  <div class="card" style="padding:0;overflow:hidden;margin-bottom:12px;position:relative">
    ${body}
    <span style="position:absolute;top:10px;left:12px;font-size:11px;background:#0f1419cc;padding:4px 9px;border-radius:7px">${ext?'CÁMARA EXTERNA':'CÁMARA P1S · LAN · ~1 img/s'}</span>
  </div>
  <div class="card" style="padding:14px">
    <div style="display:flex;align-items:center;justify-content:space-between">
      <span style="font-size:14px;font-weight:600">Vigilancia IA</span>
      ${sw('ai', S.cfg.ai)}
    </div>
    <div style="font-size:12px;color:var(--mut);margin-top:10px;line-height:1.5">${S.cfg.ai
      ? 'Un modelo de visión local revisa la cámara y puede pausar la impresión si detecta spaghetti o despegues.'
      : 'Desactivada. No se revisan las imágenes de la cámara.'}</div>
  </div>`;
}

function tSettings(){
  const c = S.cfg;
  const s = NET[S.net.state] || NET.idle;
  const dotCol = { ok:'var(--accent)', warn:'var(--warn)', err:'var(--danger)', info:'var(--cloud)', mut:'var(--mut)' }[s.cls];
  return `
  <div class="card" style="padding:14px;margin-bottom:12px">
    <div style="display:flex;align-items:center;justify-content:space-between;gap:10px">
      <div style="display:flex;align-items:center;gap:10px;min-width:0">
        <span class="dot" style="width:12px;height:12px;background:${dotCol};box-shadow:0 0 10px ${dotCol}"></span>
        <div style="min-width:0">
          <div style="font-size:15px;font-weight:800">${esc(s.txt)}</div>
          <div style="font-size:11px;color:var(--mut);white-space:nowrap;overflow:hidden;text-overflow:ellipsis">${esc(S.net.msg || (inApp?'':'Conecta la app a la impresora en modo LAN'))}</div>
        </div>
      </div>
      <button id="reconnect" style="padding:9px 14px;border-radius:11px;background:var(--card2);border:1px solid var(--border);font-size:12px;font-weight:800;color:var(--accent)">Reconectar</button>
    </div>
  </div>
  <div class="card" style="padding:14px;margin-bottom:12px">
    <div style="font-size:13px;font-weight:700;margin-bottom:4px">Impresora (modo LAN)</div>
    <label>IP de la impresora</label><input id="f_ip" value="${esc(c.ip)}" placeholder="192.168.1.50">
    <label>Número de serie</label><input id="f_serial" value="${esc(c.serial)}" placeholder="01S00A...">
    <label>Código de acceso LAN</label><input id="f_access" value="${esc(c.access)}" placeholder="8 dígitos de la pantalla de la P1S">
    <button id="scanCfg" style="margin-top:12px;width:100%;display:flex;align-items:center;justify-content:center;gap:9px;padding:13px;border-radius:12px;background:var(--card2);border:1px solid var(--border);color:var(--accent);font-weight:800;font-size:13px">${svgScan()} Escanear pantalla de la P1S</button>
    <div style="font-size:11px;color:var(--mut);margin-top:8px;line-height:1.5">Apunta la cámara a <b style="color:var(--tx)">Ajustes → Red</b> y <b style="color:var(--tx)">Dispositivo</b> de la P1S: la IP, el nº de serie y el código se rellenan solos.</div>
    <button class="primary" id="saveConn" style="margin-top:14px">Guardar y conectar</button>
  </div>
  ${cloudCard()}
  <div class="card" style="padding:14px;margin-bottom:12px">
    <div style="font-size:13px;font-weight:700;margin-bottom:8px">Pantalla</div>
    <label>Orientación</label>
    <select id="f_orient">
      <option value="auto"${c.orientation==='auto'?' selected':''}>Automática (giroscopio)</option>
      <option value="portrait"${c.orientation==='portrait'?' selected':''}>Fija vertical</option>
      <option value="landscape"${c.orientation==='landscape'?' selected':''}>Fija apaisada</option>
    </select>
    <div style="display:flex;align-items:center;justify-content:space-between;margin-top:14px">
      <span style="font-size:13px">Encender al detectar presencia</span>${sw('presence', c.presence)}
    </div>
  </div>
  <div class="card" style="padding:14px">
    <div style="font-size:13px;font-weight:700;margin-bottom:4px">Cámara y laminado</div>
    <label>Cámara externa (RTSP/MJPEG, opcional)</label><input id="f_extcam" value="${esc(c.extcam)}" placeholder="http://192.168.1.60:8080/video">
    <label>Servidor de laminado (PC con Orca/Cura)</label><input id="f_slicer" value="${esc(c.slicer)}" placeholder="http://192.168.1.30:8099">
    <button class="primary" id="saveExtras" style="background:var(--card2);color:var(--tx);margin-top:14px">Guardar</button>
  </div>
  <div class="card" style="padding:14px;margin-top:12px">
    <div style="display:flex;align-items:center;justify-content:space-between;gap:10px">
      <div>
        <div style="font-size:12px;color:var(--mut)">Versión instalada</div>
        <div style="font-size:22px;font-weight:800;margin-top:2px">v${esc(S.app.version)} <span style="font-size:13px;color:var(--mut);font-weight:600">(código ${esc(''+S.app.versionCode)})</span></div>
      </div>
      <span class="dot" style="width:10px;height:10px;background:var(--accent);box-shadow:0 0 8px var(--accent)"></span>
    </div>
    <div style="font-size:11px;color:var(--mut);margin-top:8px">Serie de compilación: <b style="color:var(--tx)">${esc(S.app.serial)}</b></div>
    <button class="primary ghost" id="checkUpd" style="margin-top:14px">Buscar actualizaciones</button>
    <div style="font-size:11px;color:#6b7785;margin-top:10px;line-height:1.5">Se actualiza sola desde GitHub al abrir la app. Bambu Dashboard · com.kiosco.p1s</div>
  </div>`;
}

// Tarjeta de la cuenta Bambu (modo Nube / control remoto).
function cloudCard(){
  const cl = S.cloud;
  let inner;
  if (cl.pending){
    inner = `
      <div style="font-size:12px;color:var(--mut);margin-bottom:10px;line-height:1.5">${esc(cl.msg||'Introduce el código de verificación.')}</div>
      <label>Código de verificación</label>
      <input id="c_code" inputmode="numeric" autocomplete="one-time-code" placeholder="Código recibido">
      <div style="display:flex;gap:8px;margin-top:12px">
        <button id="cloudCancel" style="flex:1;padding:12px;border-radius:12px;background:var(--card2);border:1px solid var(--border);color:var(--tx);font-weight:700">Cancelar</button>
        <button class="primary" id="cloudCode" style="flex:1;margin:0">Validar código</button>
      </div>`;
  } else if (cl.loggedIn){
    const devs = cl.devices || [];
    const list = devs.length ? devs.map(d => {
      const sn = d.dev_id || d.serial || '';
      const on = d.online ? 'var(--accent)' : 'var(--mut)';
      const sel = sn === S.cfg.serial;
      return `<button class="cdev" data-sn="${esc(sn)}" style="width:100%;text-align:left;display:flex;align-items:center;gap:10px;padding:12px;margin-top:8px;border-radius:12px;background:${sel?'rgba(34,197,94,.14)':'var(--card2)'};border:1px solid ${sel?'var(--accent)':'var(--border)'};color:var(--tx)">
        <span class="dot" style="width:9px;height:9px;background:${on}"></span>
        <span style="flex:1;min-width:0"><b>${esc(d.name||d.dev_model_name||'Impresora')}</b><br><span style="font-size:11px;color:var(--mut)">${esc(sn)}</span></span>
        ${sel?'<span style="color:var(--accent);font-weight:800">✓</span>':''}
      </button>`;
    }).join('') : `<div style="font-size:12px;color:var(--mut);margin-top:4px">Impresora seleccionada: <b style="color:var(--tx)">${esc(S.cfg.serial||'—')}</b></div>`;
    inner = `
      <div style="display:flex;align-items:center;gap:8px;margin-bottom:4px"><span class="dot" style="width:9px;height:9px;background:var(--accent)"></span><span style="font-size:13px">Sesión: <b>${esc(cl.email||'cuenta Bambu')}</b></span></div>
      ${list}
      ${cl.diag ? `<div style="font-size:10px;color:var(--mut);margin-top:10px;word-break:break-all;line-height:1.4">Diagnóstico: ${esc(cl.diag)}</div>` : ''}
      <button class="primary" id="cloudConnect" style="margin-top:14px">Conectar por la nube</button>
      <button id="cloudLogout" style="width:100%;margin-top:10px;padding:11px;border-radius:12px;background:transparent;border:1px solid var(--border);color:var(--danger);font-weight:700">Cerrar sesión</button>`;
  } else {
    inner = `
      <label>Región</label>
      <select id="c_region"><option value="global"${cl.region!=='china'?' selected':''}>Global (fuera de China)</option><option value="china"${cl.region==='china'?' selected':''}>China</option></select>
      <label>Correo de la cuenta Bambu</label><input id="c_email" type="email" autocomplete="username" value="${esc(cl.email||'')}" placeholder="tucorreo@ejemplo.com">
      <label>Contraseña</label><input id="c_pass" type="password" autocomplete="current-password" placeholder="••••••••">
      <button class="primary" id="cloudLogin" style="margin-top:14px">Iniciar sesión</button>
      <div style="font-size:11px;color:var(--mut);margin-top:10px;line-height:1.5">Control remoto desde cualquier lugar vía los servidores de Bambu. Puede pedir un <b style="color:var(--tx)">código</b> enviado a tu correo (o de tu app de autenticación 2FA).</div>`;
  }
  return `<div class="card" style="padding:14px;margin-bottom:12px">
    <div style="font-size:13px;font-weight:700;margin-bottom:10px">☁ Cuenta Bambu · control remoto</div>
    ${inner}
  </div>`;
}

// ---- helpers de render -------------------------------------------------
function sw(key, on){ return `<button class="sw" data-sw="${key}" role="switch" aria-checked="${on}" style="background:${on?'var(--accent)':'#3a4650'}"><span style="left:${on?'24px':'3px'}"></span></button>`; }
function fmtMin(min){ if(!min) return '—'; const h=Math.floor(min/60), m=min%60; return h?`${h}:${String(m).padStart(2,'0')}`:`${m} min`; }
function svgPause(){ return '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="#e6edf3" stroke-width="2"><rect x="6" y="4" width="4" height="16" rx="1"/><rect x="14" y="4" width="4" height="16" rx="1"/></svg>'; }
function svgPlay(){ return '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="#e6edf3" stroke-width="2" stroke-linejoin="round"><path d="M6 4l14 8-14 8V4z"/></svg>'; }
function svgStop(){ return '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="#ef4444" stroke-width="2"><rect x="5" y="5" width="14" height="14" rx="2"/></svg>'; }
function svgCam(){ return '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="#e6edf3" stroke-width="2"><path d="M23 7l-7 5 7 5V7z"/><rect x="1" y="5" width="15" height="14" rx="2"/></svg>'; }
function svgScan(){ return '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 7V5a2 2 0 0 1 2-2h2M17 3h2a2 2 0 0 1 2 2v2M21 17v2a2 2 0 0 1-2 2h-2M7 21H5a2 2 0 0 1-2-2v-2"/><rect x="7" y="8" width="10" height="8" rx="1.5"/><circle cx="12" cy="12" r="2"/></svg>'; }

// ---- enganche de eventos por pestaña -----------------------------------
function wireTab(){
  if (S.tab==='panel'){
    $('#goModel') && ($('#goModel').onclick = () => go('model'));
    $('#goCam2') && ($('#goCam2').onclick = () => go('cam'));
    $('#pBtn') && ($('#pBtn').onclick = () => { S.print.state==='RUNNING'?call('pause'):call('resume'); });
    $('#sBtn') && ($('#sBtn').onclick = () => twoTap($('#sBtn'), 'Parar impresión', () => call('stop')));
  }
  if (S.tab==='control'){
    document.querySelectorAll('.stepb').forEach(b => b.onclick = () => {
      const t=b.dataset.t, d=+b.dataset.d;
      if(t==='nozzle'){ S.print.nozzleT=Math.max(0,Math.min(300,S.print.nozzleT+d)); $('#nz').textContent=S.print.nozzleT+'°'; call('setNozzleTemp',S.print.nozzleT); }
      else { S.print.bedT=Math.max(0,Math.min(110,S.print.bedT+d)); $('#bd').textContent=S.print.bedT+'°'; call('setBedTemp',S.print.bedT); }
    });
    document.querySelectorAll('.ax[data-ax]').forEach(b => b.onclick = () => call('moveAxis', b.dataset.ax, +b.dataset.d));
    $('#homeBtn') && ($('#homeBtn').onclick = () => call('home'));
  }
  if (S.tab==='model'){
    const cv = $('#cv'); if (cv){ viewer = new GcodeViewer(cv); viewer.setProgressPct(S.print.pct); }
  }
  if (S.tab==='cam'){
    if (inApp && !S.cfg.extcam) call('startCamera');
    const s = document.querySelector('[data-sw="ai"]'); s && (s.onclick = () => toggleSw('ai'));
  }
  if (S.tab==='files'){
    document.querySelectorAll('.imprimir').forEach(b => b.onclick = () => { call('printFile', b.dataset.f); go('panel'); });
    $('#mw') && ($('#mw').onclick = () => inApp ? call('openMakerWorld') : window.open('https://makerworld.com/es','_blank'));
    $('#laminar') && ($('#laminar').onclick = () => alert('Abre el selector de modelo y usa el servidor de laminado configurado en Ajustes. (Módulo de laminado — fase en desarrollo.)'));
    $('#subir') && ($('#subir').onclick = () => alert('Selector de archivo del dispositivo → subida por FTPS a la impresora.'));
  }
  if (S.tab==='settings'){
    $('#saveConn').onclick = () => {
      S.cfg.ip=$('#f_ip').value; S.cfg.serial=$('#f_serial').value; S.cfg.access=$('#f_access').value;
      S.cfg.orientation=$('#f_orient').value;
      call('saveConfig', S.cfg.ip, S.cfg.serial, S.cfg.access, S.mode);
      call('setOrientation', S.cfg.orientation);
      if (inApp && S.cfg.ip){ S.net.state='connecting'; S.net.msg=''; renderHeader(); renderBanner(); renderTab(); }
      call('connect');
      toast('Guardado. Conectando…');
    };
    $('#f_orient').onchange = () => { S.cfg.orientation=$('#f_orient').value; call('setOrientation', S.cfg.orientation); };
    $('#saveExtras').onclick = () => {
      S.cfg.extcam=$('#f_extcam').value; S.cfg.slicer=$('#f_slicer').value;
      call('setExternalCam', S.cfg.extcam); call('setSlicerServer', S.cfg.slicer); toast('Guardado.');
    };
    $('#reconnect') && ($('#reconnect').onclick = () => {
      if (!inApp) { toast('Conexión disponible en la app instalada.'); return; }
      S.net.state = 'connecting'; S.net.msg = ''; renderHeader(); renderBanner(); renderTab();
      call('connect');
    });
    $('#checkUpd') && ($('#checkUpd').onclick = () => inApp ? call('checkUpdate') : webCheckUpdate(true));
    $('#scanCfg') && ($('#scanCfg').onclick = () => {
      if (!inApp) { toast('El escaneo con cámara está disponible en la app instalada.'); return; }
      toast('Abriendo cámara…'); call('scanConfig', 'all');
    });
    // ---- Cuenta Bambu (modo Nube) ----
    $('#c_region') && ($('#c_region').onchange = () => { S.cloud.region=$('#c_region').value; call('setCloudRegion', S.cloud.region); });
    $('#cloudLogin') && ($('#cloudLogin').onclick = () => {
      const em=($('#c_email').value||'').trim(), pw=$('#c_pass').value||'';
      if(!em||!pw){ toast('Introduce correo y contraseña.'); return; }
      if(!inApp){ toast('El control por la nube está disponible en la app instalada.'); return; }
      S.cloud.email=em; call('setCloudRegion', S.cloud.region); toast('Iniciando sesión…'); call('cloudLogin', em, pw);
    });
    $('#cloudCode') && ($('#cloudCode').onclick = () => {
      const code=($('#c_code').value||'').trim(); if(!code){ toast('Introduce el código.'); return; }
      toast('Validando…'); call('cloudLoginCode', code);
    });
    $('#cloudCancel') && ($('#cloudCancel').onclick = () => { S.cloud.pending=null; S.cloud.msg=''; renderTab(); });
    $('#cloudLogout') && ($('#cloudLogout').onclick = (e) => twoTap(e.currentTarget, 'Cerrar sesión', () => call('cloudLogout')));
    $('#cloudConnect') && ($('#cloudConnect').onclick = () => {
      if(!S.cfg.serial){ toast('Elige una impresora de tu cuenta.'); return; }
      S.mode='cloud'; call('saveConfig', S.cfg.ip, S.cfg.serial, S.cfg.access, 'cloud');
      S.net.state='connecting'; S.net.msg=''; renderHeader(); renderBanner(); renderTab(); call('connect');
    });
    document.querySelectorAll('.cdev').forEach(b => b.onclick = () => {
      S.cfg.serial=b.dataset.sn; S.mode='cloud';
      call('saveConfig', S.cfg.ip, S.cfg.serial, S.cfg.access, 'cloud'); renderTab();
    });
    document.querySelectorAll('[data-sw]').forEach(s => s.onclick = () => toggleSw(s.dataset.sw));
  }
}

/* Resultado del login en la nube de Bambu (lo invoca la app nativa). */
window.onCloudLogin = function(jsonStr){
  let d = {}; try { d = JSON.parse(jsonStr); } catch(e){}
  if (d.status === 'ok'){
    S.cloud.loggedIn = true; S.cloud.pending = null; S.cloud.msg = '';
    if (d.email) S.cloud.email = d.email;
    if (d.devices) S.cloud.devices = d.devices;
    if (d.serial) S.cfg.serial = d.serial;
    S.cloud.diag = d.diag || '';
    if (d.userOk === false) toast('Sesión iniciada, pero no pude leer el usuario.');
    else toast('Sesión iniciada en Bambu.');
  } else if (d.status === 'needCode'){
    S.cloud.pending = d.kind || 'verifyCode'; S.cloud.msg = d.msg || '';
    toast(d.msg || 'Introduce el código de verificación.');
  } else if (d.status === 'loggedOut'){
    S.cloud = { email:'', loggedIn:false, region:S.cloud.region, pending:null, msg:'', devices:[] };
    toast('Sesión cerrada.');
  } else {
    S.cloud.pending = null; S.cloud.msg = d.msg || 'Error';
    if (d.diag) S.cloud.diag = d.diag;
    toast(d.msg || 'No se pudo iniciar sesión.');
  }
  if (S.tab === 'settings') renderTab();
};

/* Resultado del escaner de camara (lo invoca la app nativa). Rellena los campos
   detectados, guarda y, si estan los tres, conecta. */
window.onScanConfig = function(jsonStr){
  let d = {}; try { d = JSON.parse(jsonStr); } catch(e){}
  if (S.tab !== 'settings'){ go('settings'); setTimeout(() => window.onScanConfig(jsonStr), 80); return; }
  const got = [];
  if (d.ip)     { S.cfg.ip = d.ip;         got.push('IP'); }
  if (d.serial) { S.cfg.serial = d.serial; got.push('nº de serie'); }
  if (d.access) { S.cfg.access = d.access; got.push('código'); }
  if (!got.length){ toast('No se detectó ningún dato. Acércate a la pantalla y reintenta.'); return; }
  call('saveConfig', S.cfg.ip, S.cfg.serial, S.cfg.access, S.mode);
  const full = S.cfg.ip && S.cfg.serial && S.cfg.access;
  if (full && inApp){ S.net.state = 'connecting'; S.net.msg = ''; }
  renderHeader(); renderBanner(); renderTab();
  // Resaltar brevemente los campos rellenados.
  [['ip','#f_ip'],['serial','#f_serial'],['access','#f_access']].forEach(([k,sel]) => {
    if (S.cfg[k] && $(sel)){ const el=$(sel); el.style.transition='background .5s'; el.style.background='rgba(34,197,94,.20)'; setTimeout(()=>el.style.background='',1100); }
  });
  if (full){ call('connect'); toast('Detectado: '+got.join(', ')+'. Conectando…'); }
  else toast('Detectado: '+got.join(', ')+'. Falta algún dato, vuelve a escanear.');
};
function toggleSw(key){
  if (key==='ai'){ S.cfg.ai=!S.cfg.ai; call('setAiWatch', S.cfg.ai); }
  else if (key==='presence'){ S.cfg.presence=!S.cfg.presence; call('setPresenceWake', S.cfg.presence); }
  renderTab();
}
function go(tab){
  if (S.tab === 'cam' && tab !== 'cam') call('stopCamera');   // no gastar la camara fuera de su pestaña
  S.tab=tab; document.querySelectorAll('#nav button').forEach(x=>x.classList.toggle('on', x.dataset.tab===tab)); renderTab();
}
// Fotogramas de la camara (los envia la app nativa, ~1 img/s).
window.onCam = function(kind, data){
  const im = $('#camImg'); const st = $('#camState');
  if (kind === 'frame' && im){ im.src = 'data:image/jpeg;base64,' + data; if (st) st.style.display = 'none'; }
  else if (kind === 'error' && st){ st.textContent = data; st.style.display = ''; }
};
function toast(msg){ if(inApp) call('log', msg); else console.log(msg); }

// Confirmación en dos toques (sin confirm(): el WebView de Android no lo muestra).
// Primer toque: el botón pide confirmar. Segundo toque (en 4 s): ejecuta la acción.
function twoTap(btn, label, action){
  if (btn.dataset.armed === '1'){
    clearTimeout(+btn.dataset.armT); btn.dataset.armed = '0';
    action();
    return;
  }
  const original = btn.textContent;
  btn.dataset.armed = '1';
  btn.textContent = 'Toca otra vez para: ' + label;
  btn.dataset.armT = setTimeout(() => { btn.dataset.armed = '0'; btn.textContent = original; }, 4000);
}

// ---- Auto-actualización (patrón portado de "Bajo y piano") --------------
// El flujo NATIVO robusto sigue en Updater.kt (DownloadManager + instalación).
// Esto añade: banner en pantalla y, sin puente nativo, abrir la página de
// releases. Versión y repo salen del <meta name="app-version">.
const VER = (() => {
  const v = document.querySelector('meta[name=app-version]');
  const name = v ? v.content : (S.app.version || '');
  return { name, repo: v ? (v.dataset.repo || '') : '', busy:false, rel:null };
})();
function verNewer(remote, local){
  const r=(''+remote).replace(/^v/,'').split('.').map(x=>parseInt(x,10)||0);
  const l=(''+local).replace(/^v/,'').split('.').map(x=>parseInt(x,10)||0);
  for(let i=0;i<Math.max(r.length,l.length);i++){ const a=r[i]||0,b=l[i]||0; if(a!==b) return a>b; }
  return false;
}
async function webCheckUpdate(force){
  if(!VER.repo || !/^[\w.-]+\/[\w.-]+$/.test(VER.repo)){ if(force) toastUi('Repositorio de actualizaciones no configurado.'); return; }
  if(VER.busy) return; VER.busy=true;
  try{
    const r=await fetch(`https://api.github.com/repos/${VER.repo}/releases/latest`,{headers:{Accept:'application/vnd.github+json'},cache:'no-store'});
    if(!r.ok){ if(force) toastUi(r.status===404?'Aún no hay ninguna versión publicada.':'No se pudo comprobar.'); return; }
    const j=await r.json();
    const local=inApp ? (S.app.version||VER.name) : VER.name;
    if(!verNewer(j.tag_name, local)){ if(force) toastUi(`Ya tienes la última versión (v${local}).`); return; }
    const page=`https://github.com/${VER.repo}/releases/latest`;
    const apk=(j.assets||[]).find(a=>/\.apk$/i.test(a.name));
    VER.rel={ title:String(j.name||j.tag_name), notes:String(j.body||'').slice(0,600), apk:apk?apk.browser_download_url:null, page, local };
    showUpdBanner();
  }catch(e){ if(force) toastUi('No se pudo comprobar actualizaciones.'); }
  finally{ VER.busy=false; }
}
function showUpdBanner(){
  const r=VER.rel, b=$('#upd'); if(!r||!b) return;
  $('#updT').textContent='Hay una versión nueva: '+r.title;
  $('#updN').textContent=r.notes||'Mejoras y correcciones.';
  $('#updMsg').textContent=`Tienes la v${r.local}.`;
  b.hidden=false;
}
function toastUi(msg){ // aviso breve usando el propio banner
  const b=$('#upd'); if(!b){ toast(msg); return; }
  $('#updT').textContent='Actualizaciones'; $('#updN').textContent=''; $('#updMsg').textContent=msg;
  VER.rel=null; b.hidden=false;
}
function wireUpd(){
  const b=$('#upd'); if(!b) return;
  $('#updGo').onclick=()=>{
    if(!VER.rel){ b.hidden=true; return; }
    if(inApp){ call('checkUpdate'); b.hidden=true; }           // instalación nativa robusta
    else if(VER.rel.page){ window.open(VER.rel.page,'_blank'); } // navegador: página de releases
  };
  $('#updLater').onclick=()=>{ b.hidden=true; };
}

document.addEventListener('DOMContentLoaded', () => {
  init();
  wireUpd();
  // En vista previa (sin puente nativo) comprobamos desde JS, como "Bajo y piano".
  // En la app instalada, Updater.kt ya comprueba al arrancar.
  if(!inApp) setTimeout(()=>webCheckUpdate(false), 1500);
});

/*
 * Visor del modelo de la pieza (estilo P2S): dibuja el recorrido laminado en 3D
 * isometrico sobre un <canvas> y resalta la capa actual segun avanza la impresion.
 *
 * - loadGcode(texto): parsea G0/G1 X Y Z E y guarda los segmentos de extrusion por capa.
 * - setLayer(actual, total): resalta hasta la capa actual (lo ya impreso) y atenua el resto.
 * - Si no hay G-code cargado, muestra una pieza de demostracion que se llena con el %.
 *
 * Nota: para modelos muy grandes se submuestrea para que vaya fluido incluso en moviles.
 */
class GcodeViewer {
  constructor(canvas) {
    this.c = canvas;
    this.ctx = canvas.getContext('2d');
    this.segments = [];     // {x,y,z,x2,y2,z2,layer}
    this.layers = 0;
    this.cur = 0;
    this.bounds = null;
    this.demo = true;
    this._buildDemo();
    this._resize();
    window.addEventListener('resize', () => this._resize());
  }

  _resize() {
    const r = this.c.getBoundingClientRect();
    const dpr = window.devicePixelRatio || 1;
    this.c.width = Math.max(1, r.width * dpr);
    this.c.height = Math.max(1, r.height * dpr);
    this.ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    this.w = r.width; this.h = r.height;
    this.render();
  }

  loadGcode(text) {
    const segs = [];
    let x = 0, y = 0, z = 0, e = 0, abs = true, layer = 0, lastZ = 0;
    const lines = text.split('\n');
    const step = lines.length > 120000 ? Math.ceil(lines.length / 120000) : 1;
    for (let i = 0; i < lines.length; i += step) {
      const ln = lines[i];
      if (ln.startsWith('G90')) abs = true;
      else if (ln.startsWith('G91')) abs = false;
      else if (ln.startsWith('G0') || ln.startsWith('G1')) {
        let nx = x, ny = y, nz = z, ne = e, ext = false;
        ln.split(' ').forEach(t => {
          const v = parseFloat(t.slice(1));
          if (isNaN(v)) return;
          if (t[0] === 'X') nx = abs ? v : x + v;
          else if (t[0] === 'Y') ny = abs ? v : y + v;
          else if (t[0] === 'Z') nz = abs ? v : z + v;
          else if (t[0] === 'E') { ne = abs ? v : e + v; ext = ne > e; }
        });
        if (nz > lastZ + 0.04) { layer++; lastZ = nz; }
        if (ext && (nx !== x || ny !== y)) segs.push({ x, y, z, x2: nx, y2: ny, z2: nz, layer });
        x = nx; y = ny; z = nz; e = ne;
      }
    }
    this.segments = segs;
    this.layers = Math.max(1, layer);
    this.demo = segs.length === 0;
    if (this.demo) this._buildDemo();
    this._computeBounds();
    this.render();
  }

  _buildDemo() {
    // Pieza de demostracion: una espiral tipo "vaso" para ver el llenado por capas.
    const segs = []; const turns = 40, perTurn = 48, rr = 30;
    for (let l = 0; l < turns; l++) {
      for (let k = 0; k < perTurn; k++) {
        const a0 = (k / perTurn) * Math.PI * 2, a1 = ((k + 1) / perTurn) * Math.PI * 2;
        const r = rr * (0.5 + 0.5 * Math.sin(l / turns * Math.PI));
        segs.push({ x: Math.cos(a0)*r, y: Math.sin(a0)*r, z: l, x2: Math.cos(a1)*r, y2: Math.sin(a1)*r, z2: l, layer: l });
      }
    }
    this.segments = segs; this.layers = turns; this._computeBounds();
  }

  _computeBounds() {
    let minx=1e9,maxx=-1e9,miny=1e9,maxy=-1e9;
    for (const s of this.segments) {
      minx=Math.min(minx,s.x,s.x2); maxx=Math.max(maxx,s.x,s.x2);
      miny=Math.min(miny,s.y,s.y2); maxy=Math.max(maxy,s.y,s.y2);
    }
    this.bounds = { minx, maxx, miny, maxy, cx:(minx+maxx)/2, cy:(miny+maxy)/2 };
  }

  setLayer(cur, total) {
    if (total) this.layers = total;
    this.cur = cur;
    this.render();
  }
  setProgressPct(pct) { this.setLayer(Math.round((pct/100) * this.layers), this.layers); }

  _project(x, y, z) {
    // Isometrico simple
    const b = this.bounds;
    const sx = (x - b.cx), sy = (y - b.cy);
    const span = Math.max(b.maxx-b.minx, b.maxy-b.miny, 1);
    const scale = (Math.min(this.w, this.h) * 0.62) / span;
    const iso = 0.5;
    const px = this.w/2 + (sx - sy) * scale;
    const py = this.h*0.62 - ((sx + sy) * scale * iso) - z * scale * 0.9;
    return [px, py];
  }

  render() {
    const ctx = this.ctx; if (!ctx || !this.bounds) return;
    ctx.clearRect(0, 0, this.w, this.h);
    const curLayer = this.cur || 0;
    for (const s of this.segments) {
      const done = s.layer <= curLayer;
      ctx.strokeStyle = done ? '#22c55e' : 'rgba(120,140,160,.18)';
      ctx.lineWidth = done ? 1.4 : 1;
      const p0 = this._project(s.x, s.y, s.z);
      const p1 = this._project(s.x2, s.y2, s.z2);
      ctx.beginPath(); ctx.moveTo(p0[0], p0[1]); ctx.lineTo(p1[0], p1[1]); ctx.stroke();
    }
  }
}
window.GcodeViewer = GcodeViewer;

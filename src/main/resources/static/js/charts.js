/* charts.js — графики на canvas без библиотек: столбцы, горизонтальные столбцы, «бублик». Выгрузка в PNG. */
(() => {
  const root = document.documentElement;
  const css = n => getComputedStyle(root).getPropertyValue(n).trim();
  const nf = new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 0 });
  const MONO = '"IBM Plex Mono", ui-monospace, Menlo, Consolas, monospace';

  function nice(max) {                                   // «круглый» верхний предел оси
    if (max <= 0) return 1;
    const p = Math.pow(10, Math.floor(Math.log10(max))), f = max / p;
    return (f <= 1 ? 1 : f <= 2 ? 2 : f <= 5 ? 5 : 10) * p;
  }
  const cut = (g, s, w) => { while (s.length > 1 && g.measureText(s).width > w) s = s.slice(0, -2) + '…'; return s; };

  function draw(cv) {
    const cfg = JSON.parse(cv.dataset.chart);
    cv.dataset.h = cv.dataset.h || cv.getAttribute('height');
    const dpr = window.devicePixelRatio || 1, w = Math.max(cv.parentElement.clientWidth - 2, 260), h = +cv.dataset.h;
    cv.width = w * dpr; cv.height = h * dpr; cv.style.width = w + 'px'; cv.style.height = h + 'px';
    const g = cv.getContext('2d');
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    const ink = css('--ink'), ink2 = css('--ink-2'), faint = css('--faint'), sheet = css('--sheet');
    const pal = [css('--ink'), css('--red'), css('--green'), css('--blue'), css('--amber')];
    g.fillStyle = sheet; g.fillRect(0, 0, w, h);
    g.fillStyle = ink; g.font = '600 14px ' + MONO; g.textBaseline = 'alphabetic';
    g.fillText(cfg.title, 14, 24);

    const labels = cfg.labels, series = cfg.series;
    const vals = series.flatMap(s => s.values.map(Number));
    if (!labels.length || !vals.some(v => v > 0)) {
      g.fillStyle = ink2; g.font = 'italic 14px ' + MONO; g.textAlign = 'center';
      g.fillText('нет данных за период', w / 2, h / 2); g.textAlign = 'left'; return;
    }
    if (cfg.type === 'donut') return donut(g, cfg, w, h, pal, ink, ink2, sheet);
    if (cfg.type === 'hbar') return hbar(g, cfg, w, h, pal, ink, ink2, faint);
    bars(g, cfg, w, h, pal, ink, ink2, faint);
  }

  function legend(g, series, pal, x, y, ink2) {
    g.font = '11px ' + MONO;
    series.forEach((s, i) => {
      g.fillStyle = pal[i % pal.length]; g.fillRect(x, y - 9, 10, 10);
      g.fillStyle = ink2; g.fillText(s.name, x + 15, y);
      x += 24 + g.measureText(s.name).width;
    });
  }

  function bars(g, cfg, w, h, pal, ink, ink2, faint) {
    const L = 64, R = 14, T = 62, B = 34, pw = w - L - R, ph = h - T - B;
    const max = nice(Math.max(...cfg.series.flatMap(s => s.values.map(Number))));
    legend(g, cfg.series, pal, 14, 44, ink2);
    g.font = '11px ' + MONO; g.textAlign = 'right';
    for (let i = 0; i <= 4; i++) {
      const y = T + ph - ph * i / 4;
      g.strokeStyle = faint; g.lineWidth = 1; g.beginPath(); g.moveTo(L, y); g.lineTo(w - R, y); g.stroke();
      g.fillStyle = ink2; g.fillText(nf.format(max * i / 4), L - 8, y + 4);
    }
    g.textAlign = 'center';
    const n = cfg.labels.length, gw = pw / n, bw = Math.min(46, gw * 0.7 / cfg.series.length);
    cfg.labels.forEach((lab, i) => {
      const x0 = L + gw * i + (gw - bw * cfg.series.length) / 2;
      cfg.series.forEach((s, k) => {
        const v = Number(s.values[i]) || 0, bh = ph * v / max, x = x0 + bw * k;
        g.fillStyle = pal[k % pal.length]; g.fillRect(x, T + ph - bh, bw - 2, bh);
        if (v > 0 && bw > 24) { g.fillStyle = ink; g.font = '10px ' + MONO; g.fillText(nf.format(v), x + bw / 2 - 1, T + ph - bh - 5); }
      });
      g.fillStyle = ink2; g.font = '11px ' + MONO; g.fillText(cut(g, lab, gw - 4), L + gw * i + gw / 2, h - 12);
    });
    g.textAlign = 'left';
  }

  function hbar(g, cfg, w, h, pal, ink, ink2, faint) {
    const L = 138, R = 56, T = 48, rowH = (h - T - 16) / cfg.labels.length, max = Math.max(...cfg.series[0].values.map(Number));
    g.font = '12px ' + MONO;
    cfg.labels.forEach((lab, i) => {
      const v = Number(cfg.series[0].values[i]) || 0, y = T + rowH * i, bh = Math.min(30, rowH * 0.6), len = (w - L - R) * v / max;
      g.fillStyle = ink2; g.textAlign = 'right'; g.fillText(cut(g, lab, L - 14), L - 10, y + bh / 2 + 4);
      g.fillStyle = pal[i === 0 ? 0 : i % pal.length]; g.fillRect(L, y, Math.max(len, 2), bh);
      g.fillStyle = ink; g.textAlign = 'left'; g.fillText(nf.format(v), L + len + 8, y + bh / 2 + 4);
    });
  }

  function donut(g, cfg, w, h, pal, ink, ink2, sheet) {
    const vals = cfg.series[0].values.map(Number), total = vals.reduce((a, b) => a + b, 0);
    const narrow = w < 440;                                   // узкая карточка: легенда под диаграммой
    const r = narrow ? Math.min(w * 0.26, 66) : Math.min(w * 0.3, (h - 70) / 2);
    const cx = narrow ? w / 2 : Math.min(r + 24, w * 0.4), cy = 46 + r;
    let a = -Math.PI / 2;
    vals.forEach((v, i) => {
      const da = 2 * Math.PI * v / total;
      g.beginPath(); g.moveTo(cx, cy); g.arc(cx, cy, r, a, a + da); g.closePath();
      g.fillStyle = pal[i % pal.length]; g.fill(); g.strokeStyle = sheet; g.lineWidth = 2; g.stroke();
      a += da;
    });
    g.beginPath(); g.arc(cx, cy, r * 0.58, 0, 2 * Math.PI); g.fillStyle = sheet; g.fill();
    g.fillStyle = ink; g.textAlign = 'center'; g.font = 'italic 28px "Instrument Serif", Georgia, serif'; g.fillText(nf.format(total), cx, cy + 6);
    g.font = '10px ' + MONO; g.fillStyle = ink2; g.fillText('всего', cx, cy + 21); g.textAlign = 'left';
    const lx = narrow ? 18 : cx + r + 24, y0 = narrow ? cy + r + 24 : 80, step = narrow ? 19 : 24;
    g.font = '12px ' + MONO;
    cfg.labels.forEach((lab, i) => {
      const y = y0 + i * step;
      g.fillStyle = pal[i % pal.length]; g.fillRect(lx, y - 10, 11, 11);
      g.fillStyle = ink; g.fillText(cut(g, lab + ' — ' + nf.format(vals[i]), w - lx - 24), lx + 18, y);
    });
  }

  const all = () => document.querySelectorAll('canvas[data-chart]');
  const redraw = () => all().forEach(draw);
  let t; window.addEventListener('resize', () => { clearTimeout(t); t = setTimeout(redraw, 150); });
  document.addEventListener('ghost-theme', redraw);
  if (document.fonts && document.fonts.ready) document.fonts.ready.then(redraw);
  redraw();

  document.addEventListener('click', e => {               // выгрузка графика в PNG
    const b = e.target.closest('[data-png]');
    if (!b) return;
    const cv = document.getElementById(b.dataset.png);
    cv.toBlob(blob => {
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob); a.download = 'ghost_chart_' + b.dataset.png + '.png';
      document.body.append(a); a.click(); a.remove(); setTimeout(() => URL.revokeObjectURL(a.href), 2000);
    });
  });
})();
